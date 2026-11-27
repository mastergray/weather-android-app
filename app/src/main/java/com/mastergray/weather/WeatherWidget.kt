package com.mastergray.weather

import android.app.PendingIntent  // Lets the launcher invoke widget actions
import android.appwidget.AppWidgetManager  // Reads widget IDs and sizes and sends launcher updates
import android.appwidget.AppWidgetProvider  // Receives widget lifecycle broadcasts
import android.content.ComponentName  // Identifies the widget provider to Android
import android.content.Context  // Provides access to Android services and resources
import android.content.Intent  // Carries widget actions and navigation arguments
import android.os.Build  // Selects widget APIs supported by the device version
import android.os.Bundle  // Carries activity state or launcher sizing options
import android.util.SizeF  // Expresses launcher widget dimensions in dp
import android.util.TypedValue  // Converts between Android display units
import android.view.View  // Provides Android view measurement and visibility APIs
import android.widget.RemoteViews  // Describes widget content for the launcher process
import androidx.datastore.preferences.core.booleanPreferencesKey  // Identifies a persisted true-or-false preference
import androidx.datastore.preferences.core.edit  // Updates DataStore preferences atomically
import androidx.work.*  // Schedules and runs background widget updates
import java.time.Duration  // Computes elapsed time and refresh intervals
import java.time.Instant  // Represents an absolute observation, issue, or scan time
import java.time.ZoneId  // Applies the saved place's time zone
import java.time.ZoneOffset  // Supplies a fixed offset for UTC timestamps
import java.time.format.DateTimeFormatter  // Parses or displays provider timestamps
import java.util.Locale  // Fixes locale-sensitive formatting or matching
import java.util.concurrent.TimeUnit  // Specifies time units for intervals and timeouts
import kotlin.math.roundToInt  // Rounds calculated values to whole numbers
import kotlinx.coroutines.*  // Runs and coordinates asynchronous work
import kotlinx.coroutines.flow.first  // Reads a single snapshot from a flow
import kotlinx.coroutines.sync.Mutex  // Serializes competing operations in coroutines
import kotlinx.coroutines.sync.withLock  // Releases the coroutine lock when its operation finishes

// Identifies the in-app screen opened by a widget tap.
internal enum class WidgetDestination { Today, Forecast, Alerts, Add }

// CONSTRUCTOR :: place?, placeWeather, alertSnapshot, BOOL -> widgetReading
// Collects the default place, its weather and alerts, and the selected units for rendering.
internal data class WidgetReading(
    val place: Place?, val weather: PlaceWeather = PlaceWeather(),
    val alerts: AlertSnapshot = AlertSnapshot(), val metric: Boolean = false,
)

// :: weatherDatabase.(STRING?) -> SUSPEND(place?)
// Looks up the preferred ZIP and falls back to the first saved place.
private suspend fun WeatherDatabase.defaultPlace(preferred: String?): Place? {
    val places = places().observe().first()
    return places.find { it.zip == preferred } ?: places.firstOrNull()
}

// :: weatherDatabase, STRING?, BOOL, instant -> SUSPEND(widgetReading)
// Reads the same cached products as the app and filters alerts at the supplied time.
internal suspend fun widgetReading(db: WeatherDatabase, preferred: String?, metric: Boolean, now: Instant): WidgetReading {
    val place = db.defaultPlace(preferred) ?: return WidgetReading(null)
    return WidgetReading(place, WeatherRepository(db.weather(), Nws.api).observe(place.zip).first(),
        db.alerts().observe(place.zip).first().snapshot(now.toEpochMilli()), metric)
}

// Handles launcher events and coordinates refresh and repaint work across widget instances.
class WeatherWidget : AppWidgetProvider() {
    /*
     * Overrides
     */
    // :: context, intent -> UNIT
    // Routes manual refreshes and validates the widget ID before changing its forecast mode.
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            REFRESH -> if (installed(context)) refreshSoon(context, force = true)
            SHOW_HOURLY, SHOW_WEEKLY -> {
                val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
                val provider = AppWidgetManager.getInstance(context).getAppWidgetInfo(id)?.provider
                if (provider == ComponentName(context, WeatherWidget::class.java)) runAsync {
                    context.settings.edit { it[hourlyKey(id)] = intent.action == SHOW_HOURLY }
                    render(context)
                }
            }
            else -> super.onReceive(context, intent)
        }
    }

    // :: context, appWidgetManager, [INT] -> UNIT
    // Schedules the network-constrained periodic refresh and renders cached data immediately.
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<WidgetRefreshWorker>(15, TimeUnit.MINUTES).setConstraints(network).build())
        runAsync { render(context) }
    }

    // :: context, appWidgetManager, INT, bundle -> UNIT
    // Rebuilds the widget layouts for the launcher's updated size.
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        runAsync { render(context) }
    }

    // :: context, [INT] -> UNIT
    // Removes the forecast-mode preference for each deleted widget.
    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        runAsync { context.settings.edit { prefs -> appWidgetIds.forEach { prefs.remove(hourlyKey(it)) } } }
    }

    /*
     * Private Methods
     */
    // :: (VOID -> SUSPEND(UNIT)) -> UNIT
    // Holds the broadcast open until the background update completes.
    private fun runAsync(block: suspend () -> Unit) {
        val result = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try { block() } finally { result.finish() }
        }
    }

    /*
     * Overrides
     */
    // :: context -> UNIT
    // Cancels scheduled refresh and repaint work after the last widget is removed.
    override fun onDisabled(context: Context) {
        WorkManager.getInstance(context).apply {
            cancelUniqueWork(PERIODIC)
            cancelUniqueWork(IMMEDIATE)
            cancelAllWorkByTag(REPAINT)
        }
    }

    companion object {
        private const val REPAINT = "widget-repaint"
        internal const val SHOW_HOURLY = "com.mastergray.weather.WIDGET_SHOW_HOURLY"
        internal const val SHOW_WEEKLY = "com.mastergray.weather.WIDGET_SHOW_WEEKLY"
        // :: INT -> preferences.key<BOOL>
        // Builds the DataStore key for one widget's forecast mode.
        internal fun hourlyKey(id: Int) = booleanPreferencesKey("widget_hourly_$id")
        private const val PERIODIC = "widget-periodic-refresh"
        private const val IMMEDIATE = "widget-refresh"
        internal const val REFRESH = "com.mastergray.weather.REFRESH_WIDGET"
        private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        private val renderLock = Mutex()

        // :: context -> BOOL
        // Checks whether the launcher has any instances of this provider.
        internal fun installed(context: Context) = AppWidgetManager.getInstance(context)
            .getAppWidgetIds(ComponentName(context, WeatherWidget::class.java)).isNotEmpty()

        // :: context, BOOL -> UNIT
        // Enqueues a network-constrained refresh shared by all widget instances.
        internal fun refreshSoon(context: Context, force: Boolean = false) {
            WorkManager.getInstance(context).enqueueUniqueWork(IMMEDIATE, ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<WidgetRefreshWorker>().setConstraints(network)
                    .setInputData(workDataOf("force" to force)).build())
        }

        // :: context -> SUSPEND(UNIT)
        // Reads cached data once for all widget sizes and schedules a repaint at the next alert or freshness change.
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
            for (id in ids) {
                val hourly = prefs[hourlyKey(id)] ?: false
                // :: widgetSize -> remoteViews
                // Builds one size variant with this widget's ID and saved mode.
                fun layout(size: WidgetSize) = widgetViews(context, reading, now, size, id, hourly)
                if (Build.VERSION.SDK_INT >= 31) {
                    val layouts = mapOf(
                        SizeF(240f, 48f) to layout(WidgetSize.Row),
                        SizeF(240f, 64f) to layout(WidgetSize.RoomyRow),
                        SizeF(240f, 151f) to layout(WidgetSize.Standard),
                        SizeF(260f, 175f) to layout(WidgetSize.Tall),
                        SizeF(480f, 151f) to layout(WidgetSize.Wide)
                    )
                    manager.updateAppWidget(id, RemoteViews(layouts))
                } else {
                    val options = manager.getAppWidgetOptions(id)
                    // :: STRING, STRING -> remoteViews
                    // Chooses the layout for the supplied legacy launcher bounds.
                    fun forBounds(widthKey: String, heightKey: String): RemoteViews {
                        val width = options.getInt(widthKey)
                        val height = options.getInt(heightKey)
                        val size = when {
                            height < 64 -> WidgetSize.Row
                            height < 151 -> WidgetSize.RoomyRow
                            width >= 480 -> WidgetSize.Wide
                            height >= 175 -> WidgetSize.Tall
                            else -> WidgetSize.Standard
                        }
                        return layout(size)
                    }
                    val portrait = forBounds(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
                    val landscape = forBounds(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT)
                    manager.updateAppWidget(id, RemoteViews(landscape, portrait))
                }
            }
        }
    }
}

// CONSTRUCTOR :: context, workerParameters -> widgetRepaintWorker
// Repaints from cached data when an alert expires or its last check ages.
class WidgetRepaintWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    /*
     * Overrides
     */
    // :: VOID -> SUSPEND(result)
    // Renders the current widget snapshot without fetching new data.
    override suspend fun doWork(): Result {
        WeatherWidget.render(applicationContext)
        return Result.success()
    }
}

// CONSTRUCTOR :: context, workerParameters -> widgetRefreshWorker
// Refreshes the default place's alerts and weather for installed widgets.
class WidgetRefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    /*
     * Overrides
     */
    // :: VOID -> SUSPEND(result)
    // Rechecks alerts, refreshes weather, and requests a retry for recoverable failures.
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

// :: context, STRING?, widgetDestination -> pendingIntent
// Identifies the target ZIP and tab in an immutable activity pending intent.
private fun widgetIntent(context: Context, zip: String?, destination: WidgetDestination): PendingIntent {
    val intent = Intent(context, MainActivity::class.java).setAction("com.mastergray.weather.widget.${destination.name}")
        .setData(android.net.Uri.parse("retroweather://widget/${zip.orEmpty()}"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
}

// Distinguishes one-row and expanded layouts supplied to launcher hosts.
internal enum class WidgetSize { Row, RoomyRow, Standard, Tall, Wide }

// :: context, widgetReading, instant, widgetSize, INT, BOOL -> remoteViews
// Binds the weather, forecast cells, alert status, and click actions for one widget size.
internal fun widgetViews(context: Context, reading: WidgetReading, now: Instant, size: WidgetSize,
                         widgetId: Int, hourly: Boolean): RemoteViews {
    val (place, weather, alerts, metric) = reading
    val row = size == WidgetSize.Row || size == WidgetSize.RoomyRow
    val periodCount = if (row) 3 else 5
    val views = RemoteViews(context.packageName, if (row) R.layout.weather_widget_row else R.layout.weather_widget)
    // :: INT, BOOL -> UNIT
    // Shows a view or removes it from the widget layout.
    fun visible(id: Int, show: Boolean) = views.setViewVisibility(id, if (show) View.VISIBLE else View.GONE)
    // :: INT, widgetDestination -> UNIT
    // Routes a widget view's tap to the target screen for its place.
    fun link(id: Int, dest: WidgetDestination) = views.setOnClickPendingIntent(id, widgetIntent(context, place?.zip, dest))
    val compact = size == WidgetSize.Row
    if (row) {
        val padding = ((if (compact) 2 else 4) * context.resources.displayMetrics.density).roundToInt()
        views.setViewPadding(android.R.id.background, padding, padding, padding, padding)
        val controlText = if (compact) 10f else 13f
        views.setTextViewTextSize(R.id.widget_mode, TypedValue.COMPLEX_UNIT_SP, controlText)
        views.setTextViewTextSize(R.id.widget_refresh_label, TypedValue.COMPLEX_UNIT_SP, controlText)
    }
    val refresh = Intent(context, WeatherWidget::class.java).setAction(WeatherWidget.REFRESH)
    views.setOnClickPendingIntent(R.id.widget_refresh, PendingIntent.getBroadcast(context, 0, refresh, PendingIntent.FLAG_IMMUTABLE))
    link(R.id.widget_window, if (place == null) WidgetDestination.Add else WidgetDestination.Today)
    visible(R.id.widget_empty, place == null)
    visible(R.id.widget_body, place != null)
    visible(R.id.widget_mode, place != null)
    if (place == null) {
        if (row) {
            views.setTextViewText(R.id.widget_place, context.getString(R.string.app_name))
            views.setContentDescription(R.id.widget_place, null)
        }
        views.setTextViewText(R.id.widget_time, "")
        visible(R.id.widget_icon, false)
        if (!row) visible(R.id.widget_compact_stats, false)
        visible(R.id.widget_alert, false)
        return views
    }
    val target = if (hourly) "Weekly" else "Hourly"
    val switch = Intent(context, WeatherWidget::class.java)
        .setAction(if (hourly) WeatherWidget.SHOW_WEEKLY else WeatherWidget.SHOW_HOURLY)
        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
    views.setTextViewText(R.id.widget_mode, "$target forecast")
    views.setContentDescription(R.id.widget_mode, "Switch to $target forecast")
    views.setOnClickPendingIntent(R.id.widget_mode, PendingIntent.getBroadcast(context, widgetId, switch, PendingIntent.FLAG_IMMUTABLE))
    val zone = place.timeZone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneOffset.UTC
    val obs = weather.current
    val temp = obs?.temperature?.fahrenheit()
    val today = weather.daily?.periods.orEmpty().filter { Instant.parse(it.startTime).atZone(zone).toLocalDate() == now.atZone(zone).toLocalDate() }
    // :: period? -> STRING
    // Formats a period temperature for a compact widget cell.
    fun degrees(p: Period?) = p?.degreesF()?.degrees(metric)?.dropLast(1) ?: "—"
    val observationTime = obs?.let { Instant.parse(it.timestamp) } ?: now
    val isDay = weather.hourly?.periods?.find {
        observationTime >= Instant.parse(it.startTime) && observationTime < Instant.parse(it.endTime)
    }?.isDaytime ?: (observationTime.atZone(zone).hour in 6..17)
    val title = if (row && place.name == place.zip) place.locality ?: place.displayLabel()
        else if (row) place.name.ifBlank { place.displayLabel() } else place.displayLabel()
    views.setTextViewText(R.id.widget_place, title)
    views.setContentDescription(R.id.widget_place, place.displayLabel())
    views.setTextViewText(R.id.widget_temp, temp?.degrees(metric) ?: "—")
    val icon = conditionIcon(obs?.textDescription.orEmpty(), isDay)
    views.setViewVisibility(R.id.widget_icon, if (icon != null) View.VISIBLE else if (row) View.INVISIBLE else View.GONE)
    icon?.let { views.setImageViewResource(R.id.widget_icon, it) }
    val condition = obs?.textDescription?.takeIf { it.isNotBlank() } ?: "Conditions unavailable"
    views.setContentDescription(R.id.widget_icon, condition)
    if (row) views.setContentDescription(R.id.widget_temp, "${temp?.degrees(metric) ?: "Unavailable"}, $condition")
    else views.setTextViewText(R.id.widget_condition, condition)
    val timePattern = if (row && observationTime.atZone(zone).toLocalDate() == now.atZone(zone).toLocalDate()) "h:mm a" else "EEE h:mm a"
    views.setTextViewText(R.id.widget_time, obs?.let { (if (row) "" else "Obs. ") + localTime(it.timestamp, zone, timePattern) } ?: "—")
    val alert = alerts.active.firstOrNull { it.activeUntil() > now.toEpochMilli() }
    val unknown = place.lastAlertFailure != null || alerts.checkedAt == null ||
        now.toEpochMilli() - alerts.checkedAt >= Duration.ofMinutes(30).toMillis()
    if (row) {
        views.setTextViewTextSize(R.id.widget_place, TypedValue.COMPLEX_UNIT_SP, if (compact) 10f else 13f)
        views.setTextViewTextSize(R.id.widget_temp, TypedValue.COMPLEX_UNIT_SP, if (compact) 14f else 19f)
    }
    if (!row) {
        visible(R.id.widget_stats, size == WidgetSize.Wide && alert != null)
        visible(R.id.widget_compact_stats, size == WidgetSize.Tall && alert != null)
        val stats = listOf("H: " + degrees(today.find { it.isDaytime }),
            "L: " + degrees(today.find { !it.isDaytime }), "RH: " + (obs?.relativeHumidity?.value?.let { "${it.roundToInt()}%" } ?: "—"),
            obs?.wind(metric) ?: "Wind —")
        views.setTextViewText(R.id.widget_stats, stats.joinToString("\n"))
        views.setTextViewText(R.id.widget_compact_stats, stats.joinToString("    "))
    }
    views.removeAllViews(R.id.widget_days)
    link(R.id.widget_days, WidgetDestination.Forecast)
    val cells = if (hourly) {
        weather.hourly?.periods.orEmpty().filter { Instant.parse(it.endTime) > now }.take(periodCount).map { p ->
            val hour = if (row) localTime(p.startTime, zone, "h a")
                else localTime(p.startTime, zone, "ha").lowercase(Locale.US).removeSuffix("m")
            ForecastCell(hour, p, degrees(p))
        }
    } else {
        weather.daily?.periods.orEmpty().filter { Instant.parse(it.endTime) > now }.byDay(zone).entries.take(periodCount).map { (date, periods) ->
            ForecastCell(date.format(DateTimeFormatter.ofPattern("EEE", Locale.US)), periods.first(),
                degrees(periods.find { it.isDaytime }), degrees(periods.find { !it.isDaytime }))
        }
    }
    for ((label, period, temperature, low) in cells) {
        val cell = RemoteViews(context.packageName, if (row) R.layout.weather_widget_day_row else R.layout.weather_widget_day)
        cell.setTextViewText(R.id.widget_weekday, label)
        val iconId = conditionIcon(period.shortForecast, period.isDaytime)
        cell.setViewVisibility(R.id.widget_day_icon, if (iconId == null) View.INVISIBLE else View.VISIBLE)
        iconId?.let { cell.setImageViewResource(R.id.widget_day_icon, it) }
        cell.setContentDescription(R.id.widget_day_icon, period.shortForecast)
        if (row) {
            val textSize = if (compact) 10f else 12f
            cell.setTextViewTextSize(R.id.widget_weekday, TypedValue.COMPLEX_UNIT_SP, textSize)
            cell.setTextViewTextSize(R.id.widget_range, TypedValue.COMPLEX_UNIT_SP, textSize)
            cell.setTextViewText(R.id.widget_range, if (low == null) temperature else "${temperature.removeSuffix("°")}/$low")
            cell.setContentDescription(R.id.widget_range, if (low == null) temperature else "High $temperature, low $low")
        } else {
            cell.setTextViewText(R.id.widget_high, temperature)
            cell.setViewVisibility(R.id.widget_low, if (low == null) View.GONE else View.VISIBLE)
            cell.setTextViewText(R.id.widget_low, low)
        }
        views.addView(R.id.widget_days, cell)
    }
    if (cells.isEmpty()) {
        val empty = RemoteViews(context.packageName, R.layout.weather_widget_note)
        empty.setTextViewText(R.id.widget_note, if (hourly) "Hourly forecast unavailable" else "Weekly forecast unavailable")
        views.addView(R.id.widget_days, empty)
    }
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

// CONSTRUCTOR :: STRING, period, STRING, STRING? -> forecastCell
// Holds the label, icon source, and temperatures for one widget forecast cell.
private data class ForecastCell(val label: String, val period: Period, val temperature: String, val low: String? = null)
