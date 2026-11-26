package com.mastergray.weather

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import androidx.work.*
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class WidgetDestination { Today, Forecast, Alerts, Add }

internal data class WidgetReading(
    val place: Place?, val weather: PlaceWeather = PlaceWeather(),
    val alerts: AlertSnapshot = AlertSnapshot(), val metric: Boolean = false,
)

private suspend fun WeatherDatabase.defaultPlace(preferred: String?): Place? {
    val places = places().observe().first()
    return places.find { it.zip == preferred } ?: places.firstOrNull()
}

internal suspend fun widgetReading(db: WeatherDatabase, preferred: String?, metric: Boolean, now: Instant): WidgetReading {
    val place = db.defaultPlace(preferred) ?: return WidgetReading(null)
    return WidgetReading(place, WeatherRepository(db.weather(), Nws.api).observe(place.zip).first(),
        db.alerts().observe(place.zip).first().snapshot(now.toEpochMilli()), metric)
}

class WeatherWidget : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == REFRESH) {
            if (installed(context)) refreshSoon(context, force = true)
        } else super.onReceive(context, intent)
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<WidgetRefreshWorker>(15, TimeUnit.MINUTES).setConstraints(network).build())
        renderAsync(context)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        renderAsync(context)
    }

    private fun renderAsync(context: Context) {
        val result = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try { render(context) } finally { result.finish() }
        }
    }

    override fun onDisabled(context: Context) {
        WorkManager.getInstance(context).apply {
            cancelUniqueWork(PERIODIC)
            cancelUniqueWork(IMMEDIATE)
            cancelAllWorkByTag(REPAINT)
        }
    }

    companion object {
        private const val REPAINT = "widget-repaint"
        private const val PERIODIC = "widget-periodic-refresh"
        private const val IMMEDIATE = "widget-refresh"
        internal const val REFRESH = "com.mastergray.weather.REFRESH_WIDGET"
        private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        private val renderLock = Mutex()

        internal fun installed(context: Context) = AppWidgetManager.getInstance(context)
            .getAppWidgetIds(ComponentName(context, WeatherWidget::class.java)).isNotEmpty()

        internal fun refreshSoon(context: Context, force: Boolean = false) {
            WorkManager.getInstance(context).enqueueUniqueWork(IMMEDIATE, ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<WidgetRefreshWorker>().setConstraints(network)
                    .setInputData(workDataOf("force" to force)).build())
        }

        internal suspend fun render(context: Context) = renderLock.withLock {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, WeatherWidget::class.java))
            if (ids.isEmpty()) return@withLock
            val now = Instant.now()
            val prefs = context.settings.data.first()
            val reading = widgetReading(WeatherDatabase.open(context), prefs[defaultKey], prefs[metricKey] ?: false, now)
            val nextChange = listOfNotNull(
                reading.alerts.active.minOfOrNull { it.activeUntil() },
                reading.alerts.checkedAt?.plus(Duration.ofMinutes(30).toMillis())
            ).filter { it > now.toEpochMilli() }.minOrNull()
            if (nextChange != null) {
                val repaint = OneTimeWorkRequestBuilder<WidgetRepaintWorker>().addTag(REPAINT)
                    .setInitialDelay(nextChange - now.toEpochMilli(), TimeUnit.MILLISECONDS).build()
                WorkManager.getInstance(context).enqueueUniqueWork("$REPAINT-$nextChange", ExistingWorkPolicy.KEEP, repaint)
            }
            val small = widgetViews(context, reading, now, wide = false)
            val large = widgetViews(context, reading, now, wide = true)
            if (Build.VERSION.SDK_INT >= 31) {
                val tall = widgetViews(context, reading, now, wide = false, tall = true)
                manager.updateAppWidget(ids, RemoteViews(mapOf(SizeF(240f, 90f) to small,
                    SizeF(260f, 145f) to tall, SizeF(480f, 100f) to large)))
            } else for (id in ids) {
                val options = manager.getAppWidgetOptions(id)
                val width = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
                val height = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT)
                manager.updateAppWidget(id, widgetViews(context, reading, now, wide = width >= 480, tall = height >= 145))
            }
        }
    }
}

class WidgetRepaintWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        WeatherWidget.render(applicationContext)
        return Result.success()
    }
}

class WidgetRefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val context = applicationContext
        if (!WeatherWidget.installed(context)) return Result.success()
        val db = WeatherDatabase.open(context)
        val place = db.defaultPlace(context.settings.data.first()[defaultKey])
        if (place == null) {
            WeatherWidget.render(context)
            return Result.success()
        }
        val check = AlertRepository(db.alerts(), Nws.api).refresh(place)
        WeatherWidget.render(context)
        var target = place
        val repo = WeatherRepository(db.weather(), Nws.api)
        try {
            if (target.forecastUrl == null) target = db.places().resolvePoint(target)
            var failures = repo.refresh(target, force = inputData.getBoolean("force", false))
            if (failures.any { it.mappingExpired }) failures = repo.refresh(db.places().resolvePoint(target), force = false)
            return if (failures.isEmpty() && check != AlertCheck.Failed) Result.success() else Result.retry()
        } catch (e: java.io.IOException) {
            return Result.retry()
        } catch (e: retrofit2.HttpException) {
            return Result.retry()
        } catch (e: kotlinx.serialization.SerializationException) {
            return Result.retry()
        } finally { WeatherWidget.render(context) }
    }
}

private fun widgetIntent(context: Context, zip: String?, destination: WidgetDestination): PendingIntent {
    val intent = Intent(context, MainActivity::class.java).setAction("com.mastergray.weather.widget.${destination.name}")
        .setData(android.net.Uri.parse("retroweather://widget/${zip.orEmpty()}"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
}

internal fun widgetViews(context: Context, reading: WidgetReading, now: Instant, wide: Boolean, tall: Boolean = false): RemoteViews {
    val (place, weather, alerts, metric) = reading
    val views = RemoteViews(context.packageName, R.layout.weather_widget)
    fun visible(id: Int, show: Boolean) = views.setViewVisibility(id, if (show) View.VISIBLE else View.GONE)
    fun link(id: Int, dest: WidgetDestination) = views.setOnClickPendingIntent(id, widgetIntent(context, place?.zip, dest))
    val refresh = Intent(context, WeatherWidget::class.java).setAction(WeatherWidget.REFRESH)
    views.setOnClickPendingIntent(R.id.widget_refresh, PendingIntent.getBroadcast(context, 0, refresh, PendingIntent.FLAG_IMMUTABLE))
    link(R.id.widget_window, if (place == null) WidgetDestination.Add else WidgetDestination.Today)
    visible(R.id.widget_empty, place == null)
    visible(R.id.widget_body, place != null)
    if (place == null) {
        visible(R.id.widget_compact_stats, false)
        visible(R.id.widget_alert, false)
        return views
    }
    val zone = place.timeZone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneOffset.UTC
    val obs = weather.current
    val temp = obs?.temperature?.fahrenheit()
    val days = weather.daily?.periods.orEmpty().filter { Instant.parse(it.endTime) > now }.byDay(zone)
    val today = weather.daily?.periods.orEmpty().filter { Instant.parse(it.startTime).atZone(zone).toLocalDate() == now.atZone(zone).toLocalDate() }
    fun degrees(p: Period?) = p?.degreesF()?.degrees(metric)?.dropLast(1) ?: "—"
    val isDay = weather.hourly?.periods?.find { now >= Instant.parse(it.startTime) && now < Instant.parse(it.endTime) }
        ?.isDaytime ?: (now.atZone(zone).hour in 6..17)
    views.setTextViewText(R.id.widget_place, place.displayLabel())
    views.setTextViewText(R.id.widget_temp, temp?.degrees(metric) ?: "—")
    val icon = conditionIcon(obs?.textDescription.orEmpty(), isDay)
    visible(R.id.widget_icon, icon != null)
    icon?.let { views.setImageViewResource(R.id.widget_icon, it) }
    views.setTextViewText(R.id.widget_condition, obs?.textDescription?.takeIf { it.isNotBlank() } ?: "Conditions unavailable")
    views.setTextViewText(R.id.widget_time, obs?.let { "Obs. " + localTime(it.timestamp, zone, "EEE h:mm a") } ?: "No observation")
    val alert = alerts.active.firstOrNull { it.activeUntil() > now.toEpochMilli() }
    visible(R.id.widget_stats, wide && alert != null)
    visible(R.id.widget_compact_stats, !wide && tall && alert != null)
    val stats = listOf("H: " + degrees(today.find { it.isDaytime }),
        "L: " + degrees(today.find { !it.isDaytime }), "RH: " + (obs?.relativeHumidity?.value?.let { "${it.roundToInt()}%" } ?: "—"),
        obs?.wind(metric) ?: "Wind —")
    views.setTextViewText(R.id.widget_stats, stats.joinToString("\n"))
    views.setTextViewText(R.id.widget_compact_stats, stats.joinToString("    "))
    views.removeAllViews(R.id.widget_days)
    link(R.id.widget_days, WidgetDestination.Forecast)
    for ((date, periods) in days.entries.take(5)) {
        val p = periods.first()
        val cell = RemoteViews(context.packageName, R.layout.weather_widget_day)
        cell.setTextViewText(R.id.widget_weekday, date.format(DateTimeFormatter.ofPattern("EEE", Locale.US)))
        val dayIcon = conditionIcon(p.shortForecast, p.isDaytime)
        cell.setViewVisibility(R.id.widget_day_icon, if (dayIcon == null) View.INVISIBLE else View.VISIBLE)
        dayIcon?.let { cell.setImageViewResource(R.id.widget_day_icon, it) }
        cell.setContentDescription(R.id.widget_day_icon, p.shortForecast)
        cell.setTextViewText(R.id.widget_high, degrees(periods.find { it.isDaytime }))
        cell.setTextViewText(R.id.widget_low, degrees(periods.find { !it.isDaytime }))
        views.addView(R.id.widget_days, cell)
    }
    if (days.isEmpty()) {
        val empty = RemoteViews(context.packageName, R.layout.weather_widget_note)
        views.addView(R.id.widget_days, empty)
    }
    val unknown = place.lastAlertFailure != null || alerts.checkedAt == null ||
        now.toEpochMilli() - alerts.checkedAt >= Duration.ofMinutes(30).toMillis()
    visible(R.id.widget_alert, alert != null || unknown)
    val message = alert?.let {
        val until = DateTimeFormatter.ofPattern("EEE h:mm a", Locale.US).withZone(zone).format(Instant.ofEpochMilli(it.activeUntil()))
        "${it.event} · Until $until"
    }
    views.setTextViewText(R.id.widget_alert_text, listOfNotNull("Alert status unknown".takeIf { unknown }, message).joinToString(" · "))
    views.setInt(R.id.widget_alert, "setBackgroundColor", if (alert == null) 0xff614200.toInt() else 0xffaf0909.toInt())
    link(R.id.widget_alert, WidgetDestination.Alerts)
    return views
}
