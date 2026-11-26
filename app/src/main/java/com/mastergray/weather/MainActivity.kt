package com.mastergray.weather

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {
    private val model: PlacesModel by viewModels()

    private var widgetRequest by mutableStateOf<Pair<WidgetDestination, String?>?>(null)

    private fun acceptWidgetIntent(intent: Intent) {
        val dest = WidgetDestination.entries.find { intent.action == "com.mastergray.weather.widget.${it.name}" } ?: return
        widgetRequest = dest to intent.data?.lastPathSegment
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        acceptWidgetIntent(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) acceptWidgetIntent(intent)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = navy, surface = silver, background = silver,
                onSurface = Color.Black, onBackground = Color.Black)) {
                WeatherScreen(model, { moveTaskToBack(true) }, ::finish, widgetRequest) { widgetRequest = null }
            }
        }
    }
}

private enum class WeatherTab(val icon: Int) {
    Today(R.drawable.w95_today), Forecast(R.drawable.w95_forecast),
    Radar(R.drawable.w95_radar), Alerts(R.drawable.w95_alert)
}

@Composable
private fun WindowButton(label: String, glyph: String, action: () -> Unit) {
    Box(Modifier.size(48.dp).clickable(role = Role.Button, onClick = action)
        .clearAndSetSemantics { contentDescription = label; role = Role.Button; onClick { action(); true } },
        contentAlignment = Alignment.Center) {
        Box(Modifier.size(34.dp, 29.dp).background(silver).bevel(), contentAlignment = Alignment.Center) {
            Text(glyph, fontSize = 20.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold, color = Color.Black)
        }
    }
}

@Composable
private fun WeatherScreen(model: PlacesModel, minimize: () -> Unit, close: () -> Unit,
                          request: Pair<WidgetDestination, String?>?, handled: () -> Unit) {
    val state = model.state.collectAsStateWithLifecycle().value ?: return
    val place = state.selected
    val metric by model.metric.collectAsStateWithLifecycle()
    val statuses by model.pointStatus.collectAsStateWithLifecycle()
    val checks by model.alertChecks.collectAsStateWithLifecycle()
    val refreshes by model.refreshStates.collectAsStateWithLifecycle()
    val message by model.message.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(WeatherTab.Today) }
    var dialog by rememberSaveable { mutableStateOf<LocationDialog?>(null) }
    var optionsOpen by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    LaunchedEffect(request) {
        val (dest, zip) = request ?: return@LaunchedEffect
        optionsOpen = false
        state.places.find { it.zip == zip }?.let { model.select(it.zip) }
        dialog = if (dest == WidgetDestination.Add && state.places.isEmpty()) LocationDialog.Add else null
        tab = when (dest) {
            WidgetDestination.Alerts -> WeatherTab.Alerts
            WidgetDestination.Forecast -> WeatherTab.Forecast
            else -> WeatherTab.Today
        }
        handled()
    }
    var menu by remember { mutableStateOf(false) }
    var maximized by rememberSaveable { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxSize().background(desktop).safeDrawingPadding().imePadding()
        .padding(if (maximized) 0.dp else 6.dp)) {
        val compact = maxHeight < 510.dp || LocalDensity.current.fontScale > 1.45f
        Column(Modifier.fillMaxSize().background(silver).bevel().padding(4.dp)) {
            Row(Modifier.fillMaxWidth().background(navy), verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(5.dp))
                PixelIcon(R.drawable.w95_app, 25.dp)
                Text(stringResource(R.string.app_name), Modifier.weight(1f).padding(start = 6.dp), color = Color.White,
                    fontSize = 19.sp, fontWeight = FontWeight.Bold)
                WindowButton("Minimize", "−", minimize)
                WindowButton(if (maximized) "Restore window" else "Maximize window",
                    if (maximized) "▣" else "□") { maximized = !maximized }
                WindowButton("Close window", "×", close)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                MenuAction("Locations…") { dialog = LocationDialog.Manage }
                MenuAction("Options…") { optionsOpen = true }
                MenuAction("Add widget…") {
                    val widgets = AppWidgetManager.getInstance(context)
                    if (!widgets.isRequestPinAppWidgetSupported ||
                        !widgets.requestPinAppWidget(ComponentName(context, WeatherWidget::class.java), null, null)) {
                        model.message.value = "Open the home-screen widget picker and select RetroWeather '95."
                    }
                }
            }
            Column(Modifier.fillMaxSize().bevel(inset = true).padding(6.dp)) {
                if (place == null) {
                    Command("Add a location…", icon = R.drawable.w95_locations) { dialog = LocationDialog.Add }
                    if (dialog == null) Text("Enter a US ZIP code to see its weather.", Modifier.padding(8.dp))
                } else {
                    LaunchedEffect(place.zip, place.forecastUrl, place.hourlyUrl, place.stationsUrl) { model.refresh(place) }
                    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.refresh(place) }
                    val lifecycle = LocalLifecycleOwner.current.lifecycle
                    LaunchedEffect(lifecycle, place.zip, tab) {
                        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                            while (true) {
                                model.refreshAlerts(place)
                                delay(5 * 60_000L)
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.weight(1f)) {
                            Command(place.displayLabel() + "  ▾") { menu = true }
                            DropdownMenu(menu, onDismissRequest = { menu = false }, modifier = Modifier.background(silver).bevel()) {
                                for (saved in state.places) DropdownMenuItem(text = { Text(saved.displayLabel()) },
                                    onClick = { menu = false; model.select(saved.zip) })
                                HorizontalDivider()
                                DropdownMenuItem(text = { Text("Manage locations…") }, onClick = { menu = false; dialog = LocationDialog.Manage })
                                DropdownMenuItem(text = { Text("Add location…") }, onClick = { menu = false; dialog = LocationDialog.Add })
                            }
                        }
                        key(place.zip) {
                            val alerts by remember(place.zip) { model.alerts(place.zip) }
                                .collectAsStateWithLifecycle(initialValue = AlertSnapshot())
                            val count = alerts.active.size
                            if (count > 0) {
                                Row(Modifier.heightIn(min = 48.dp).background(Color(0xff990000)).bevel()
                                    .clickable(role = Role.Button, onClickLabel = "Open alerts for ${place.zip}") { tab = WeatherTab.Alerts }
                                    .padding(horizontal = 7.dp), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    PixelIcon(R.drawable.w95_alert, 18.dp)
                                    Text(if (count == 1) "1 alert" else "$count alerts", color = Color.White,
                                        fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                    val weather by remember(place.zip) { model.weather(place.zip) }
                        .collectAsStateWithLifecycle(initialValue = PlaceWeather())
                    val summaryVisible = !maximized && !compact
                    if (summaryVisible) WeatherSummary(place, weather, metric)
                    Row(Modifier.fillMaxWidth().selectableGroup().padding(top = 4.dp)) {
                        for (item in WeatherTab.entries) {
                            val selected = tab == item
                            Row(Modifier.weight(1f).heightIn(min = 48.dp).bevel().tabFocus(selected)
                                .selectable(selected, role = Role.Tab) { tab = item }
                                .padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally)) {
                                if (LocalDensity.current.fontScale <= 1.15f) PixelIcon(item.icon, 14.dp)
                                Text(item.name, fontSize = 14.sp, lineHeight = 17.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                            }
                        }
                    }
                    Box(Modifier.fillMaxSize().bevel().padding(4.dp)) {
                        if (tab == WeatherTab.Radar) key(place.zip, state.radarSource) { RadarPage(place, state.radarSource, Modifier.fillMaxSize()) }
                        else key(place.zip) {
                            val snapshot by remember(place.zip) { model.alerts(place.zip) }
                                .collectAsStateWithLifecycle(initialValue = AlertSnapshot())
                            val check = checks[place.zip] ?: AlertCheck.Idle
                            if (tab == WeatherTab.Alerts) AlertsPage(place, snapshot, check) { model.refreshAlerts(place) }
                            else WeatherPage(place, tab == WeatherTab.Forecast, metric, model,
                                refreshes[place.zip] ?: WeatherRefresh(), statuses[place.zip], snapshot, check,
                                showSummary = !summaryVisible) { tab = WeatherTab.Alerts }
                        }
                    }
                }
            }
        }
    }
    if (optionsOpen) OptionsWindow(state.radarSource, metric, model) { optionsOpen = false }
    if (dialog != null) LocationsWindow(dialog!!, state, model, { dialog = it }, { dialog = null })
    message?.let {
        ClassicDialog(stringResource(R.string.app_name), { model.message.value = null }) {
            Text(it)
            Command("OK") { model.message.value = null }
        }
    }
}

@Composable
private fun MenuAction(label: String, action: () -> Unit) {
    Text(label, Modifier.clickable(role = Role.Button, onClick = action)
        .heightIn(min = 48.dp).wrapContentHeight().padding(horizontal = 10.dp))
}

@Composable
private fun OptionsWindow(source: RadarSource, metric: Boolean, model: PlacesModel, close: () -> Unit) {
    ClassicDialog("Options", close, bodyColor = Color.White) {
        Section("Radar source") {
            Column(Modifier.selectableGroup()) {
                for (option in RadarSource.entries) {
                    OptionChoice(option.label, option == source) { model.setRadarSource(option) }
                }
            }
        }
        Section("Weather units") {
            Column(Modifier.selectableGroup()) {
                OptionChoice("US (°F, mph)", !metric) { model.setMetric(false) }
                OptionChoice("Metric (°C, km/h)", metric) { model.setMetric(true) }
            }
        }
    }
}

@Composable
private fun OptionChoice(label: String, selected: Boolean, choose: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .selectable(selected, role = Role.RadioButton, onClick = choose).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        RadioButton(selected = selected, onClick = null)
        Text(label)
    }
}
