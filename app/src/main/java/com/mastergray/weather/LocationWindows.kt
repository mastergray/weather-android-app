package com.mastergray.weather

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlin.math.abs

internal enum class LocationDialog { Manage, Add, Edit, Remove }

@Composable
internal fun ClassicDialog(title: String, dismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = dismiss) {
        Column(Modifier.fillMaxWidth().background(silver).bevel().padding(4.dp)) {
            Row(Modifier.fillMaxWidth().background(navy), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f).padding(start = 6.dp), color = Color.White, fontWeight = FontWeight.Bold)
                WindowClose(dismiss)
            }
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
        }
    }
}

@Composable
private fun WindowClose(dismiss: () -> Unit) {
    Box(Modifier.size(48.dp).clickable(onClickLabel = "Close dialog", onClick = dismiss),
        contentAlignment = Alignment.Center) {
        Text("×", Modifier.background(silver).bevel().padding(horizontal = 6.dp), fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun Field(value: String, change: (String) -> Unit, label: String, numeric: Boolean = false,
                  modifier: Modifier = Modifier, enabled: Boolean = true) {
    Text(label)
    TextField(value, change, modifier.fillMaxWidth().background(Color.White).bevel(inset = true).padding(2.dp),
        enabled = enabled, singleLine = true, shape = RectangleShape,
        keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text),
        colors = TextFieldDefaults.colors(focusedContainerColor = Color.White, unfocusedContainerColor = Color.White))
}

@Composable
internal fun LocationsWindow(dialog: LocationDialog, state: PlacesState, model: PlacesModel, metric: Boolean,
                             navigate: (LocationDialog) -> Unit, dismiss: () -> Unit) {
    var selectedZip by rememberSaveable { mutableStateOf(state.selected?.zip) }
    val selected = state.places.find { it.zip == selectedZip } ?: state.selected
    val index = state.places.indexOf(selected)
    val back = { navigate(LocationDialog.Manage) }
    when (dialog) {
        LocationDialog.Manage -> ClassicDialog("Locations", dismiss) {
            val listScroll = rememberScrollState()
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Column(Modifier.weight(1f).height(252.dp).background(Color.White)
                    .bevel(inset = true).padding(3.dp).verticalScroll(listScroll)) {
                    for ((i, place) in state.places.withIndex()) key(place.zip) {
                        val chosen = place.zip == selected?.zip
                        val latestIndex by rememberUpdatedState(i)
                        val count by rememberUpdatedState(state.places.size)
                        val swipe = rememberSwipeToDismissBoxState(confirmValueChange = {
                            if (it != SwipeToDismissBoxValue.Settled) { selectedZip = place.zip; navigate(LocationDialog.Remove) }
                            false
                        })
                        SwipeToDismissBox(swipe, backgroundContent = {}, enableDismissFromStartToEnd = false) {
                            Row(Modifier.fillMaxWidth().background(if (chosen) navy else Color.White)
                                .clickable { selectedZip = place.zip }.heightIn(min = 48.dp)
                                .pointerInput(place.zip) {
                                    var distance = 0f
                                    detectDragGesturesAfterLongPress(onDragStart = { distance = 0f }) { change, drag ->
                                        distance += drag.y
                                        change.consume()
                                        val step = if (distance > 0) 1 else -1
                                        if (abs(distance) >= 48.dp.toPx() && latestIndex + step in 0 until count) {
                                            model.move(place.zip, step)
                                            distance = 0f
                                        }
                                    }
                                }.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column {
                                    Text(place.displayLabel(), color = if (chosen) Color.White else Color.Black,
                                        fontSize = 15.sp, lineHeight = 18.sp)
                                    if (place.zip == state.defaultZip) Text("Default", fontSize = 12.sp,
                                        color = if (chosen) Color.White else Color.DarkGray)
                                }
                            }
                        }
                    }
                }
                Column(Modifier.width(IntrinsicSize.Max), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Command("Add…", Modifier.fillMaxWidth()) { navigate(LocationDialog.Add) }
                    Command("Edit…", Modifier.fillMaxWidth(), enabled = selected != null) { navigate(LocationDialog.Edit) }
                    Command("Remove", Modifier.fillMaxWidth(), enabled = selected != null) { navigate(LocationDialog.Remove) }
                    Command("Move up", Modifier.fillMaxWidth(), enabled = index > 0) { selected?.let { model.move(it.zip, -1) } }
                    Command("Move down", Modifier.fillMaxWidth(), enabled = index >= 0 && index < state.places.lastIndex) { selected?.let { model.move(it.zip, 1) } }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(state.useLast, onCheckedChange = model::useLastPlace)
                Text("Use last location on startup")
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(metric, onCheckedChange = model::setMetric)
                Text("Metric weather units")
            }
            var sourceMenu by remember { mutableStateOf(false) }
            Box {
                Command("Radar source: ${state.radarSource.label}  ▾") { sourceMenu = true }
                DropdownMenu(sourceMenu, onDismissRequest = { sourceMenu = false },
                    modifier = Modifier.background(silver).bevel()) {
                    RadarSource.entries.forEach { source ->
                        DropdownMenuItem(text = { Text(source.label) }, onClick = {
                            sourceMenu = false
                            model.setRadarSource(source)
                        })
                    }
                }
            }
            val context = LocalContext.current
            val widgets = remember(context) { AppWidgetManager.getInstance(context) }
            if (widgets.isRequestPinAppWidgetSupported) {
                Command("Add home-screen widget…") {
                    widgets.requestPinAppWidget(ComponentName(context, WeatherWidget::class.java), null, null)
                }
            }
            Command("OK", Modifier.align(Alignment.End).widthIn(min = 72.dp)) { selected?.let { model.select(it.zip) }; dismiss() }
        }
        LocationDialog.Add -> {
            var zip by rememberSaveable { mutableStateOf("") }
            var lookupZip by rememberSaveable { mutableStateOf<String?>(null) }
            val zipFocus = remember { FocusRequester() }
            var valid by remember { mutableStateOf(false) }
            var preview by remember { mutableStateOf<String?>(null) }
            var submitted by rememberSaveable { mutableStateOf<String?>(null) }
            val saving by model.saving.collectAsState()
            LaunchedEffect(submitted, state.places, saving) {
                if (!saving && submitted != null && state.places.any { it.zip == submitted }) {
                    selectedZip = submitted
                    dismiss()
                }
            }
            LaunchedEffect(lookupZip) {
                val code = lookupZip ?: return@LaunchedEffect
                val match = state.places.find { it.zip == code } ?: model.lookupZip(code)
                valid = match != null
                preview = match?.let { "ZIP ${it.zip} found" } ?: "No weather region for ZIP $code."
                if (match != null) {
                    val label = match.locality ?: model.previewLocality(match)
                    if (label != null) preview = "$label ($code)"
                }
            }
            ClassicDialog("Add Location", back) {
                Field(zip, { zip = it.filter { ch -> ch in '0'..'9' }.take(5); lookupZip = null; preview = null; valid = false },
                    "US ZIP code", numeric = true, modifier = Modifier.focusRequester(zipFocus), enabled = !saving)
                preview?.let { Text(it, Modifier.fillMaxWidth().bevel(inset = true).padding(8.dp)) }
                if (valid && lookupZip == zip) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Command(if (saving) "Adding…" else "Add", enabled = !saving) {
                            submitted = zip
                            model.add(zip)
                        }
                        Command("Cancel", enabled = !saving) {
                            zip = ""
                            lookupZip = null
                            preview = null
                            valid = false
                            submitted = null
                            zipFocus.requestFocus()
                        }
                    }
                } else {
                    Command("Lookup", enabled = zip.length == 5 && lookupZip != zip && !saving) {
                        preview = "Looking up ZIP…"
                        lookupZip = zip
                    }
                }
            }
        }
        LocationDialog.Edit -> selected?.let { place ->
            var name by rememberSaveable(place.zip) { mutableStateOf(place.name.takeUnless { it == place.zip }.orEmpty()) }
            var preferred by rememberSaveable(place.zip) { mutableStateOf(place.zip == state.defaultZip) }
            ClassicDialog("Edit Location", back) {
                Text("ZIP code  ${place.zip}")
                Field(name, { name = it }, "Display name (optional)")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(preferred, enabled = place.zip != state.defaultZip, onCheckedChange = { preferred = it })
                    Text("Use as default location")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Command("OK") { model.rename(place.zip, name); if (preferred) model.makeDefault(place.zip); back() }
                    Command("Cancel", action = back)
                }
            }
        }
        LocationDialog.Remove -> selected?.let { place ->
            ClassicDialog("Remove Location", back) {
                Text("Remove ${place.displayLabel()}?")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Command("Remove") { model.remove(place.zip); back() }
                    Command("Cancel", action = back)
                }
            }
        }
    }
}
