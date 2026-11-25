package com.mastergray.weather

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.abs

private val navy = Color(0xff000080)
private val silver = Color(0xffc0c0c0)
private val charcoal = Color(0xff404040)

class MainActivity : ComponentActivity() {
    private val model: PlacesModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = navy, surface = silver, background = silver)) {
                WeatherScreen(model)
            }
        }
    }
}

@Composable
internal fun Command(label: String, modifier: Modifier = Modifier, enabled: Boolean = true, action: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val top = if (pressed) charcoal else Color.White
    val bottom = if (pressed) Color.White else charcoal
    Box(modifier.defaultMinSize(minHeight = 48.dp).background(silver).drawBehind {
        val edge = 2.dp.toPx()
        drawLine(top, Offset.Zero, Offset(size.width, 0f), edge)
        drawLine(top, Offset.Zero, Offset(0f, size.height), edge)
        drawLine(bottom, Offset(0f, size.height), Offset(size.width, size.height), edge)
        drawLine(bottom, Offset(size.width, 0f), Offset(size.width, size.height), edge)
    }.clickable(interactionSource = interaction, indication = null, enabled = enabled,
        role = Role.Button, onClick = action).padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center) {
        Text(label, color = if (enabled) Color.Black else charcoal)
    }
}

private enum class WeatherTab { Today, Forecast, Radar, Alerts }

@Composable
private fun WeatherScreen(model: PlacesModel) {
    val data by model.state.collectAsStateWithLifecycle()
    val message by model.message.collectAsStateWithLifecycle()
    val saving by model.saving.collectAsStateWithLifecycle()
    val metric by model.metric.collectAsStateWithLifecycle()
    val alertChecks by model.alertChecks.collectAsStateWithLifecycle()
    val refreshStates by model.refreshStates.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(WeatherTab.Today) }
    val statuses by model.pointStatus.collectAsStateWithLifecycle()
    var manage by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = manage) { manage = false }

    Column(Modifier.fillMaxSize().background(silver).safeDrawingPadding().imePadding().padding(8.dp)) {
        val state = data ?: return@Column
        val place = state.selected
        Row(Modifier.fillMaxWidth().background(navy), verticalAlignment = Alignment.CenterVertically) {
            Text(if (manage) "Saved places" else place?.name ?: "Personal Weather",
                Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp),
                color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp)
            if (!manage && place != null) Command("Places") { manage = true }
        }
        if (manage || place == null) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (manage) {
                    Command("Done") { manage = false }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Metric weather units", Modifier.weight(1f))
                        Switch(checked = metric, onCheckedChange = model::setMetric)
                    }
                }
                var input by rememberSaveable { mutableStateOf("") }
                Text("Add a place", style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(input, { input = it.filter { ch -> ch in '0'..'9' }.take(5) },
                    singleLine = true, label = { Text("US ZIP code") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth())
                Command(if (saving) "Saving…" else "Save ZIP", enabled = input.length == 5 && !saving) {
                    model.add(input)
                }
                for ((index, saved) in state.places.withIndex()) {
                    key(saved.zip) {
                        PlaceRow(saved, saved.zip == state.defaultZip, index, state.places.size, model) {
                            model.select(saved.zip)
                            manage = false
                        }
                    }
                }
            }
        } else {
            LaunchedEffect(place.zip, place.forecastUrl, place.hourlyUrl, place.stationsUrl) { model.refresh(place) }
            if (tab == WeatherTab.Today || tab == WeatherTab.Alerts) {
                key(place.zip, tab) {
                    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                        model.refreshAlerts(place)
                    }
                }
            }
            androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { model.refresh(place) }
            if (tab == WeatherTab.Radar) {
                key(place.zip) { RadarPage(place, Modifier.weight(1f)) }
            } else {
                val pager = rememberPagerState(initialPage = state.places.indexOf(place)) { state.places.size }
                LaunchedEffect(place.zip, state.places.map { it.zip }) {
                    pager.scrollToPage(state.places.indexOf(place))
                }
                LaunchedEffect(pager) {
                    snapshotFlow { pager.settledPage }.collect { index ->
                        val current = model.state.value
                        current?.places?.getOrNull(index)?.let { model.select(it.zip) }
                    }
                }
                HorizontalPager(pager, modifier = Modifier.weight(1f), key = { state.places[it].zip }) { page ->
                    val current = state.places[page]
                    val alerts = remember(current.zip) { model.alerts(current.zip) }
                    val snapshot by alerts.collectAsStateWithLifecycle(initialValue = AlertSnapshot())
                    val check = alertChecks[current.zip] ?: AlertCheck.Idle
                    if (tab == WeatherTab.Alerts) {
                        AlertsPage(current, snapshot, check) { model.refreshAlerts(current) }
                    } else {
                        WeatherPage(current, tab == WeatherTab.Forecast, metric, model,
                            refreshStates[current.zip] ?: WeatherRefresh(), statuses[current.zip], snapshot, check) {
                            model.select(current.zip)
                            tab = WeatherTab.Alerts
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (item in WeatherTab.entries) {
                    Command(item.name, Modifier.weight(1f), enabled = tab != item) { tab = item }
                }
            }
        }
    }
    message?.let { text ->
        AlertDialog(onDismissRequest = { model.message.value = null }, text = { Text(text) },
            confirmButton = { TextButton(onClick = { model.message.value = null }) { Text("OK") } })
    }
}

@Composable
private fun PlaceRow(place: Place, isDefault: Boolean, index: Int, count: Int, model: PlacesModel, open: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var rename by rememberSaveable { mutableStateOf(false) }
    var remove by rememberSaveable { mutableStateOf(false) }
    val latestIndex by rememberUpdatedState(index)
    val latestCount by rememberUpdatedState(count)
    val swipe = rememberSwipeToDismissBoxState(confirmValueChange = {
        if (it != SwipeToDismissBoxValue.Settled) remove = true
        false
    })
    SwipeToDismissBox(state = swipe, backgroundContent = {}, enableDismissFromStartToEnd = false) {
        Row(Modifier.fillMaxWidth().background(silver), verticalAlignment = Alignment.CenterVertically) {
            if (count > 1) {
                Text("↕", Modifier.pointerInput(place.zip) {
                    var distance = 0f
                    detectDragGesturesAfterLongPress(onDragStart = { distance = 0f }) { change, amount ->
                        change.consume()
                        distance += amount.y
                        val direction = if (distance > 0) 1 else -1
                        if (abs(distance) >= 48.dp.toPx() && latestIndex + direction in 0 until latestCount) {
                            model.move(place.zip, direction)
                            distance = 0f
                        }
                    }
                }.padding(12.dp))
            }
            Column(Modifier.weight(1f).clickable(onClick = open).padding(6.dp)) {
                Text(place.name, fontWeight = FontWeight.Bold)
                val details = listOfNotNull(place.locality, place.zip.takeIf { it != place.name },
                    "Default".takeIf { isDefault }).joinToString(" · ")
                if (details.isNotEmpty()) Text(details)
            }
            Box {
                Command("Edit") { menu = true }
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    fun close(action: () -> Unit) { menu = false; action() }
                    DropdownMenuItem(text = { Text("Rename") }, onClick = { close { rename = true } })
                    DropdownMenuItem(text = { Text("Open first") }, enabled = !isDefault,
                        onClick = { close { model.makeDefault(place.zip) } })
                    DropdownMenuItem(text = { Text("Move up") }, enabled = index > 0,
                        onClick = { close { model.move(place.zip, -1) } })
                    DropdownMenuItem(text = { Text("Move down") }, enabled = index + 1 < count,
                        onClick = { close { model.move(place.zip, 1) } })
                    DropdownMenuItem(text = { Text("Delete") }, onClick = { close { remove = true } })
                }
            }
        }
    }
    if (rename) {
        var name by rememberSaveable { mutableStateOf(place.name) }
        AlertDialog(onDismissRequest = { rename = false }, title = { Text("Rename ${place.zip}") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Place name") }) },
            confirmButton = { TextButton(onClick = { model.rename(place.zip, name); rename = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { rename = false }) { Text("Cancel") } })
    }
    if (remove) {
        AlertDialog(onDismissRequest = { remove = false }, title = { Text("Delete ${place.name}?") },
            confirmButton = { TextButton(onClick = { remove = false; model.remove(place.zip) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { remove = false }) { Text("Cancel") } })
    }
}
