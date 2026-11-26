package com.mastergray.weather

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

private fun Place.zone() = timeZone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneOffset.UTC

@Composable
private fun currentMinute(): Instant {
    val now by produceState(Instant.now()) { while (true) { value = Instant.now(); delay(60_000) } }
    return now
}

@Composable
internal fun WeatherSummary(place: Place, weather: PlaceWeather, metric: Boolean) {
    val obs = weather.current
    val zone = remember(place.timeZone) { place.zone() }
    val now = currentMinute()
    val today = now.atZone(zone).toLocalDate()
    val todayPeriods = weather.daily?.periods.orEmpty().filter { Instant.parse(it.startTime).atZone(zone).toLocalDate() == today }
    val high = todayPeriods.firstOrNull { it.isDaytime }?.degreesF()
    val low = todayPeriods.firstOrNull { !it.isDaytime }?.degreesF()
    Row(Modifier.fillMaxWidth().padding(horizontal = 3.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        val isDay = weather.hourly?.periods?.find {
            now >= Instant.parse(it.startTime) && now < Instant.parse(it.endTime)
        }?.isDaytime ?: (now.atZone(zone).hour in 6..17)
        val icon = obs?.let { conditionIcon(it.textDescription, isDay) }
        if (icon != null) PixelIcon(icon, 58.dp)
        Column(Modifier.weight(1f)) {
            Text(obs?.temperature?.fahrenheit()?.degrees(metric) ?: "—", fontSize = 40.sp, lineHeight = 44.sp)
            Text(obs?.textDescription?.takeIf { it.isNotBlank() } ?: "Conditions unavailable",
                fontSize = 14.sp, lineHeight = 17.sp)
        }
        Spacer(Modifier.width(1.dp).height(60.dp).background(Color.Gray))
        Column(Modifier.widthIn(max = 131.dp).padding(start = 6.dp)) {
            for ((label, value) in listOf("High" to high?.degrees(metric), "Low" to low?.degrees(metric),
                "Humidity" to percent(obs?.relativeHumidity), "Wind" to obs?.wind(metric))) {
                Text(buildAnnotatedString {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(label) }
                    append("  ")
                    append(value ?: "—")
                }, fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WeatherPage(place: Place, forecastTab: Boolean, metric: Boolean, model: PlacesModel,
                status: WeatherRefresh, pointStatus: String?, alertSnapshot: AlertSnapshot,
                alertCheck: AlertCheck, showSummary: Boolean, openAlerts: () -> Unit) {
    val weather by remember(place.zip) { model.weather(place.zip) }.collectAsStateWithLifecycle(initialValue = PlaceWeather())
    val zone = remember(place.timeZone) { place.zone() }
    val now = currentMinute()
    val retry = {
        model.refresh(place, force = true)
        if (!forecastTab) model.refreshAlerts(place)
    }
    var showArea by rememberSaveable(place.zip) { mutableStateOf(false) }
    PullToRefreshBox(isRefreshing = status.loading, onRefresh = retry, modifier = Modifier.fillMaxSize()) {
        key(forecastTab) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(6.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (showSummary) WeatherSummary(place, weather, metric)
                if (!forecastTab) TodayAlerts(alertSnapshot, alertCheck, zone, openAlerts)
                if (place.office == null || place.locality == null) {
                    Text(pointStatus ?: "Looking up forecast area…")
                    Command("Retry lookup") { model.resolve(place) }
                }
                if (status.failures.isNotEmpty()) {
                    Text("Couldn’t refresh: ${status.failures.joinToString(", ") { it.label }}. Available saved readings are shown.")
                }
                if (forecastTab) {
                    Section("7-Day Forecast") {
                        val daily = weather.daily
                        if (daily == null) Waiting(status, WeatherKind.DAILY)
                        else {
                            DayStrip(daily, now, zone, metric)
                            ForecastTime(daily, zone, now)
                        }
                    }
                } else {
                    Section("Current Conditions") {
                        val obs = weather.current
                        if (obs == null) Waiting(status, WeatherKind.CURRENT) else {
                            val feels = obs.heatIndex?.fahrenheit() ?: obs.windChill?.fahrenheit() ?: obs.temperature?.fahrenheit()
                            Text("Feels like  ${feels.degrees(metric)}", Modifier.padding(horizontal = 6.dp))
                            Text("Observed ${localTime(obs.timestamp, zone, "EEE, MMM d · h:mm a z")} · ${obs.station.substringAfterLast('/')}",
                                Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                val hours = if (forecastTab) 48 else 12
                Section("Hourly Forecast ($hours hours)") {
                    val hourly = weather.hourly
                    if (hourly == null) Waiting(status, WeatherKind.HOURLY) else {
                        HourStrip(hourly.visiblePeriods(now).take(hours), zone, metric)
                        ForecastTime(hourly, zone, now)
                    }
                }
                Command("Refresh weather", enabled = !status.loading, icon = R.drawable.w95_refresh, action = retry)
                if (place.office != null) {
                    TextButton(onClick = { showArea = !showArea }) {
                        Text(if (showArea) "Hide NWS forecast area" else "NWS forecast area")
                    }
                    if (showArea) {
                        Text("Forecast grid  ${place.office} · ${place.gridX}, ${place.gridY}")
                        place.forecastZone?.let { Text("Forecast zone  ${it.substringAfterLast('/')}") }
                        place.countyZone?.let { Text("County zone  ${it.substringAfterLast('/')}") }
                        place.timeZone?.let { Text(it) }
                    }
                }
            }
        }
    }
}

@Composable
private fun DayStrip(daily: Forecast, now: Instant, zone: ZoneId, metric: Boolean) {
    val days = daily.visiblePeriods(now).byDay(zone)
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    ForecastStrip("day", days.size, 5, 62.dp) { width ->
        for ((date, periods) in days) item(key = date.toString()) {
            val day = periods.firstOrNull { it.isDaytime }
            val night = periods.firstOrNull { !it.isDaytime }
            val period = day ?: periods.first()
            val open = selected == date.toString()
            Column(Modifier.width(width).background(silver).bevel(open).clickable(role = Role.Button, onClickLabel = "Read full forecast") {
                selected = if (open) null else date.toString()
            }.padding(horizontal = 2.dp, vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(date.format(DateTimeFormatter.ofPattern("EEE", Locale.US)), fontWeight = FontWeight.Bold)
                ConditionGlyph(period)
                Text(day?.degreesF()?.degrees(metric) ?: "—", fontWeight = FontWeight.Bold)
                Text(night?.degreesF()?.degrees(metric) ?: "—")
            }
        }
    }
    days.entries.find { it.key.toString() == selected }?.let { (date, periods) ->
        Column(Modifier.fillMaxWidth().background(Color.White).bevel(inset = true).padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(date.format(DateTimeFormatter.ofPattern("EEEE, MMM d", Locale.US)), fontWeight = FontWeight.Bold)
            for (p in periods) {
                Text("${p.name} · ${p.shortForecast} · Precip. ${percent(p.probabilityOfPrecipitation)}", fontWeight = FontWeight.Medium)
                if (p.detailedForecast.isNotBlank()) Text(p.detailedForecast)
            }
        }
    }
}

@Composable
private fun HourStrip(hours: List<Period>, zone: ZoneId, metric: Boolean) {
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val minCellWidth = with(LocalDensity.current) { 46.sp.toDp() }.coerceAtLeast(48.dp)
    ForecastStrip("hour", hours.size, 6, minCellWidth) { cellWidth ->
        items(hours, key = { it.startTime }) { p ->
            Column(Modifier.width(cellWidth).background(silver).bevel(selected == p.startTime).clickable(role = Role.Button) {
                selected = p.startTime.takeUnless { it == selected }
            }.padding(vertical = 5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(localTime(p.startTime, zone, "h a"), fontSize = 14.sp)
                ConditionGlyph(p)
                Text(p.degreesF().degrees(metric), fontWeight = FontWeight.Bold)
            }
        }
    }
    hours.find { it.startTime == selected }?.let { p ->
        Text("${localTime(p.startTime, zone, "EEE h a")} · ${p.shortForecast} · Precip. ${percent(p.probabilityOfPrecipitation)}",
            Modifier.padding(horizontal = 6.dp))
    }
}

@Composable
private fun ForecastStrip(period: String, count: Int, visibleCells: Int, minCellWidth: Dp,
                          cells: LazyListScope.(Dp) -> Unit) {
    val scroll = rememberLazyListState()
    val scope = rememberCoroutineScope()
    fun advance(step: Int) {
        if (count == 0) return
        val target = (scroll.firstVisibleItemIndex + step).coerceIn(0, count - 1)
        scope.launch { scroll.animateScrollToItem(target) }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val arrowWidth = 16.dp
        val cellWidth = ((maxWidth - arrowWidth * 2) / visibleCells).coerceAtLeast(minCellWidth)
        LazyRow(Modifier.fillMaxWidth().padding(horizontal = arrowWidth), state = scroll) { cells(cellWidth) }
        Row(Modifier.matchParentSize(), horizontalArrangement = Arrangement.SpaceBetween) {
            val rail = Modifier.width(arrowWidth).fillMaxHeight()
            ForecastArrow(rail, "Previous $period", false, scroll.canScrollBackward) { advance(-1) }
            ForecastArrow(rail, "Next $period", true, scroll.canScrollForward) { advance(1) }
        }
    }
}

@Composable
private fun ForecastArrow(modifier: Modifier, label: String, forward: Boolean, enabled: Boolean, action: () -> Unit) {
    Box(modifier.background(silver).bevel().semantics { contentDescription = label }
        .clickable(enabled = enabled, role = Role.Button, onClick = action),
        contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(7.dp, 12.dp)) {
            val tip = if (forward) size.width else 0f
            val base = size.width - tip
            val triangle = Path().apply {
                moveTo(base, 0f)
                lineTo(tip, size.height / 2)
                lineTo(base, size.height)
                close()
            }
            drawPath(triangle, if (enabled) Color.Black else Color.Gray)
        }
    }
}

@Composable
private fun ConditionGlyph(period: Period) {
    val icon = conditionIcon(period.shortForecast, period.isDaytime)
    if (icon == null) Text(period.shortForecast.ifBlank { "—" }, fontSize = 12.sp, lineHeight = 14.sp)
    else PixelIcon(icon, 32.dp, period.shortForecast)
}

@Composable
internal fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(Color.White).bevel(inset = true).padding(2.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Caption(title)
        content()
    }
}

@Composable
private fun Waiting(state: WeatherRefresh, kind: WeatherKind) {
    Text(if (kind in state.failures) "No saved ${kind.label.lowercase(Locale.US)}."
        else if (state.loading) "Loading…" else "Waiting for weather data", Modifier.padding(6.dp))
}

@Composable
private fun ForecastTime(forecast: Forecast, zone: ZoneId, now: Instant) {
    val expired = forecast.periods.lastOrNull()?.let { Instant.parse(it.endTime) <= now } == true
    val prefix = if (expired) "Expired forecast · Issued" else "Issued"
    Text("$prefix ${localTime(forecast.updateTime, zone, "EEE, MMM d · h:mm a z")}",
        Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall)
}

private fun percent(m: Measurement?): String = m?.value?.let { "${it.roundToInt()}%" } ?: "—"
