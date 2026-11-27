package com.mastergray.weather

import androidx.compose.foundation.*  // Supplies drawing, input, and scrolling primitives
import androidx.compose.foundation.layout.*  // Sizes, spaces, and arranges screen elements
import androidx.compose.foundation.lazy.*  // Builds scrollable lists and tracks their visible items
import androidx.compose.material3.*  // Supplies the screen's Material controls and text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox  // Handles pull gestures that refresh weather data
import androidx.compose.runtime.*  // Tracks composition state and manages effects
import androidx.compose.runtime.saveable.rememberSaveable  // Retains UI state across activity recreation
import androidx.compose.ui.Alignment  // Positions content within its layout
import androidx.compose.ui.Modifier  // Configures layout, drawing, and interaction
import androidx.compose.ui.graphics.Color  // Defines colors for window chrome and content
import androidx.compose.ui.graphics.Path  // Outlines shapes for drawing on the Compose canvas
import androidx.compose.ui.platform.LocalDensity  // Converts between screen pixels and Compose dimensions
import androidx.compose.ui.semantics.contentDescription  // Supplies an accessible description for visual content
import androidx.compose.ui.semantics.semantics  // Attaches accessibility information to a layout node
import androidx.compose.ui.semantics.Role  // Identifies the kind of control to accessibility services
import androidx.compose.ui.text.SpanStyle  // Styles a selected run of text
import androidx.compose.ui.text.buildAnnotatedString  // Combines labels and values with different text styles
import androidx.compose.ui.text.withStyle  // Applies styling only to the enclosed text
import androidx.compose.ui.text.font.FontWeight  // Sets emphasis for text
import androidx.compose.ui.unit.*  // Supplies density-independent sizes and text units
import androidx.lifecycle.compose.collectAsStateWithLifecycle  // Collects flows while the UI is active
import java.time.Instant  // Represents an absolute observation, issue, or scan time
import java.time.LocalDate  // Identifies each day in the selected ZIP's forecast
import java.time.ZoneId  // Applies the saved place's time zone
import java.time.ZoneOffset  // Supplies a fixed offset for UTC timestamps
import java.time.format.DateTimeFormatter  // Parses or displays provider timestamps
import java.util.Locale  // Fixes locale-sensitive formatting or matching
import kotlin.math.roundToInt  // Rounds calculated values to whole numbers
import kotlinx.coroutines.launch  // Starts lifecycle- or operation-scoped coroutine work
import kotlinx.coroutines.delay  // Waits without blocking the running thread

// :: place.() -> zoneId
// Resolves the saved time zone with UTC as the fallback.
private fun Place.zone() = timeZone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneOffset.UTC

// :: VOID -> instant
// Provides a clock reading refreshed every minute while the UI is composed.
@Composable
private fun currentMinute(): Instant {
    val now by produceState(Instant.now()) { while (true) { value = Instant.now(); delay(60_000) } }
    return now
}

// :: place, placeWeather, BOOL -> UNIT
// Displays the current observation alongside the local day's forecast high and low.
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

// :: place, BOOL, BOOL, placesModel, weatherRefresh, STRING?, alertSnapshot, alertCheck, BOOL, (VOID -> UNIT) -> UNIT
// Presents the cached Today or Forecast view and routes refreshes to the relevant feeds.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WeatherPage(place: Place, forecastTab: Boolean, metric: Boolean, model: PlacesModel,
                status: WeatherRefresh, pointStatus: String?, alertSnapshot: AlertSnapshot,
                alertCheck: AlertCheck, showSummary: Boolean, openAlerts: () -> Unit) {
    val weather by remember(place.zip) { model.weather(place.zip) }.collectAsStateWithLifecycle(initialValue = PlaceWeather())
    val zone = remember(place.timeZone) { place.zone() }
    val now = currentMinute()
    val today = now.atZone(zone).toLocalDate()
    val daily = weather.daily
    val outlook = remember(daily, now, zone) { daily?.dailyOutlook(now, zone).orEmpty() }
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
                        if (daily == null) Waiting(status, WeatherKind.DAILY)
                        else {
                            val upcoming = outlook - today
                            if (upcoming.isEmpty()) Text("No forecast available after today.", Modifier.padding(6.dp))
                            else DayStrip(upcoming, metric)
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
                    Section("Today’s Forecast") {
                        if (daily == null) Waiting(status, WeatherKind.DAILY)
                        else {
                            val periods = outlook[today].orEmpty()
                            if (periods.isEmpty()) Text("No forecast available for the rest of today.", Modifier.padding(6.dp))
                            else Column(Modifier.padding(6.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                for (p in periods) {
                                    val label = if (Instant.parse(p.startTime).atZone(zone).toLocalDate() < today) "Overnight" else p.name
                                    ForecastPeriodText(p, label)
                                }
                            }
                            ForecastTime(daily, zone, now)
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

// :: ARRAY<localDate, [period]>, BOOL -> UNIT
// Displays upcoming local dates as selectable day and night forecasts.
@Composable
private fun DayStrip(days: Map<LocalDate, List<Period>>, metric: Boolean) {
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
            for (p in periods) ForecastPeriodText(p)
        }
    }
}

// :: period, STRING -> UNIT
// Shows the NWS summary, precipitation chance, and full text for one forecast period.
@Composable
private fun ForecastPeriodText(period: Period, label: String = period.name) {
    Text("$label · ${period.shortForecast} · Precip. ${percent(period.probabilityOfPrecipitation)}", fontWeight = FontWeight.Medium)
    if (period.detailedForecast.isNotBlank()) Text(period.detailedForecast)
}

// :: [period], zoneId, BOOL -> UNIT
// Displays hourly cells with a selectable condition and precipitation detail.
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

// :: STRING, INT, INT, dp, (lazyListScope.(dp) -> UNIT) -> UNIT
// Shares single-period stepping and end-of-list handling between both forecast strips.
@Composable
private fun ForecastStrip(period: String, count: Int, visibleCells: Int, minCellWidth: Dp,
                          cells: LazyListScope.(Dp) -> Unit) {
    val scroll = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // :: INT -> UNIT
    // Scrolls by one cell in the requested direction, bounded by the available items.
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

// :: modifier, STRING, BOOL, BOOL, (VOID -> UNIT) -> UNIT
// Draws a directional rail and exposes its action to accessibility services.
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

// :: period -> UNIT
// Displays condition artwork with the forecast wording as its fallback.
@Composable
private fun ConditionGlyph(period: Period) {
    val icon = conditionIcon(period.shortForecast, period.isDaytime)
    if (icon == null) Text(period.shortForecast.ifBlank { "—" }, fontSize = 12.sp, lineHeight = 14.sp)
    else PixelIcon(icon, 32.dp, period.shortForecast)
}

// :: STRING, (columnScope.() -> UNIT) -> UNIT
// Groups related controls or readings under a navy header.
@Composable
internal fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(Color.White).bevel(inset = true).padding(2.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Caption(title)
        content()
    }
}

// :: weatherRefresh, weatherKind -> UNIT
// Distinguishes an empty weather cache from an active or failed refresh.
@Composable
private fun Waiting(state: WeatherRefresh, kind: WeatherKind) {
    Text(if (kind in state.failures) "No saved ${kind.label.lowercase(Locale.US)}."
        else if (state.loading) "Loading…" else "Waiting for weather data", Modifier.padding(6.dp))
}

// :: forecast, zoneId, instant -> UNIT
// Displays the forecast issue time and identifies an expired final period.
@Composable
private fun ForecastTime(forecast: Forecast, zone: ZoneId, now: Instant) {
    val expired = forecast.periods.lastOrNull()?.let { Instant.parse(it.endTime) <= now } == true
    val prefix = if (expired) "Expired forecast · Issued" else "Issued"
    Text("$prefix ${localTime(forecast.updateTime, zone, "EEE, MMM d · h:mm a z")}",
        Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall)
}

// :: measurement? -> STRING
// Formats the reported percentage or displays a dash for missing data.
private fun percent(m: Measurement?): String = m?.value?.let { "${it.roundToInt()}%" } ?: "—"
