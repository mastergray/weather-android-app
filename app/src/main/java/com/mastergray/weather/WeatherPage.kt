package com.mastergray.weather

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

private val paper = Color(0xfff4f4ed)
private val rule = Color(0xff808080)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WeatherPage(place: Place, forecastTab: Boolean, metric: Boolean, model: PlacesModel,
                status: WeatherRefresh, pointStatus: String?, alertSnapshot: AlertSnapshot,
                alertCheck: AlertCheck, openAlerts: () -> Unit) {
    val flow = remember(place.zip) { model.weather(place.zip) }
    val weather by flow.collectAsStateWithLifecycle(initialValue = PlaceWeather())
    val zone = remember(place.timeZone) {
        place.timeZone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.of("UTC")
    }
    val now by produceState(Instant.now(), place.zip) {
        while (true) { value = Instant.now(); kotlinx.coroutines.delay(60_000) }
    }
    val retry = {
        model.refresh(place, force = true)
        if (!forecastTab) model.refreshAlerts(place)
    }
    var showArea by rememberSaveable(place.zip) { mutableStateOf(false) }
    PullToRefreshBox(isRefreshing = status.loading, onRefresh = retry, modifier = Modifier.fillMaxSize()) {
        key(forecastTab) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(listOfNotNull(place.locality, "ZIP ${place.zip}").joinToString(" · "),
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

                if (!forecastTab) TodayAlerts(alertSnapshot, alertCheck, zone, openAlerts)
                if (place.office == null || place.locality == null) {
                    Text(pointStatus ?: "Looking up forecast area…")
                    Command("Retry lookup") { model.resolve(place) }
                }
                if (status.failures.isNotEmpty()) {
                    val failed = status.failures.joinToString(", ") { it.label }
                    Text("Couldn’t refresh: $failed. Available saved readings are shown.")
                }
                if (!forecastTab) {
                    Section("Current conditions") {
                        val obs = weather.current
                        if (obs == null) {
                            Waiting(status, WeatherKind.CURRENT)
                        } else {
                            Text(obs.temperature?.fahrenheit().degrees(metric), fontSize = 46.sp,
                                lineHeight = 50.sp, fontWeight = FontWeight.Bold)
                            Text(obs.textDescription.ifBlank { "Sky conditions unavailable" },
                                style = MaterialTheme.typography.titleLarge)
                            val feels = obs.heatIndex?.fahrenheit() ?: obs.windChill?.fahrenheit() ?: obs.temperature?.fahrenheit()
                            Text("Feels like  ${feels.degrees(metric)}")
                            Text("Wind  ${obs.wind(metric)}")
                            Text("Humidity  ${percent(obs.relativeHumidity)}")
                            Text("Observed ${localTime(obs.timestamp, zone, "EEE, MMM d · h:mm a z")} · ${obs.station.substringAfterLast('/')}",
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                val hours = if (forecastTab) 48 else 12
                Section("Next $hours hours") {
                    val hourly = weather.hourly
                    if (hourly == null) Waiting(status, WeatherKind.HOURLY) else {
                        val periods = hourly.visiblePeriods(now).take(hours)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(periods, key = { it.startTime }) { p ->
                                Column(Modifier.width(120.dp).background(Color.White).border(1.dp, rule).padding(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(localTime(p.startTime, zone, "EEE h a"), fontWeight = FontWeight.Bold)
                                    Text(p.degreesF().degrees(metric), style = MaterialTheme.typography.titleLarge)
                                    Text(p.shortForecast.ifBlank { "Unavailable" })
                                    Text("Precip. ${percent(p.probabilityOfPrecipitation)}",
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        ForecastTime(hourly, zone, now)
                    }
                }
                if (forecastTab) {
                    Section("7-day forecast") {
                        val daily = weather.daily
                        if (daily == null) Waiting(status, WeatherKind.DAILY) else {
                            var expanded by rememberSaveable(place.zip) { mutableStateOf<String?>(null) }
                            for ((date, periods) in daily.visiblePeriods(now).byDay(zone)) {
                                val high = periods.firstOrNull { it.isDaytime }?.degreesF()
                                val low = periods.firstOrNull { !it.isDaytime }?.degreesF()
                                val dateKey = date.toString()
                                val open = expanded == dateKey
                                Column(Modifier.fillMaxWidth().clickable(role = Role.Button,
                                    onClickLabel = if (open) "Collapse forecast" else "Read full forecast") {
                                    expanded = if (open) null else dateKey
                                }.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    val heading = date.format(DateTimeFormatter.ofPattern("EEEE, MMM d", Locale.US))
                                    Text("${if (open) "▾" else "▸"}  $heading", fontWeight = FontWeight.Bold)
                                    Text(listOfNotNull(
                                        high?.let { "High ${it.degrees(metric)}" },
                                        low?.let { "Low ${it.degrees(metric)}" }
                                    ).joinToString("   ").ifEmpty { "Temperature unavailable" })
                                    periods.forEach { p ->
                                        Text("${p.name} · ${p.shortForecast} · Precip. ${percent(p.probabilityOfPrecipitation)}",
                                            style = MaterialTheme.typography.bodyMedium)
                                        if (open && p.detailedForecast.isNotBlank()) Text(p.detailedForecast)
                                    }
                                }
                                HorizontalDivider(color = rule)
                            }
                            ForecastTime(daily, zone, now)
                        }
                    }
                }
                Command("Refresh weather", enabled = !status.loading, action = retry)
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
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().border(1.dp, rule).background(paper)) {
        Text(title, Modifier.fillMaxWidth().background(Color(0xff000080)).padding(horizontal = 10.dp, vertical = 5.dp),
            color = Color.White, fontWeight = FontWeight.Bold)
        Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
    }
}

@Composable
private fun Waiting(state: WeatherRefresh, kind: WeatherKind) {
    Text(if (kind in state.failures) "No saved ${kind.label.lowercase(Locale.US)}."
        else if (state.loading) "Loading…" else "Waiting for weather data")
}

@Composable
private fun ForecastTime(forecast: Forecast, zone: ZoneId, now: Instant) {
    val expired = forecast.periods.lastOrNull()?.let { Instant.parse(it.endTime) <= now } == true
    val prefix = if (expired) "Expired forecast · Issued" else "Issued"
    Text("$prefix ${localTime(forecast.updateTime, zone, "EEE, MMM d · h:mm a z")}",
        style = MaterialTheme.typography.bodySmall)
}

private fun percent(m: Measurement?): String = m?.value?.let { "${it.roundToInt()}%" } ?: "Unavailable"
