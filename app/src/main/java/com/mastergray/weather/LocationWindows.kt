package com.mastergray.weather

import androidx.compose.foundation.*  // Supplies drawing, input, and scrolling primitives
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress  // Detects drag gestures after a list item is held
import androidx.compose.foundation.layout.*  // Sizes, spaces, and arranges screen elements
import androidx.compose.ui.focus.FocusRequester  // Requests keyboard focus for a control
import androidx.compose.ui.focus.focusRequester  // Attaches the focus target to its requester
import androidx.compose.ui.graphics.RectangleShape  // Keeps panel and control corners square
import androidx.compose.foundation.text.KeyboardOptions  // Configures the soft keyboard for text entry
import androidx.compose.material3.*  // Supplies the screen's Material controls and text
import androidx.compose.runtime.*  // Tracks composition state and manages effects
import androidx.compose.runtime.saveable.rememberSaveable  // Retains UI state across activity recreation
import androidx.compose.ui.Alignment  // Positions content within its layout
import androidx.compose.ui.Modifier  // Configures layout, drawing, and interaction
import androidx.compose.ui.graphics.Color  // Defines colors for window chrome and content
import androidx.compose.ui.input.pointer.pointerInput  // Handles pointer gestures on a Compose element
import androidx.compose.ui.text.font.FontWeight  // Sets emphasis for text
import androidx.compose.ui.text.input.KeyboardType  // Selects the input keyboard for a field
import androidx.compose.ui.unit.dp  // Expresses layout dimensions in density-independent pixels
import androidx.compose.ui.unit.sp  // Expresses font sizes in scalable pixels
import androidx.compose.ui.window.Dialog  // Presents a modal Compose window
import kotlin.math.abs  // Computes the magnitude of a difference

// Identifies the management, ZIP lookup, and removal dialogs.
internal enum class LocationDialog { Manage, Add, Remove }

// :: STRING, (VOID -> UNIT), (columnScope.() -> UNIT) -> UNIT
// Hosts scrollable dialog content in the shared grey window and navy title bar.
@Composable
internal fun ClassicDialog(title: String, dismiss: () -> Unit,
                           content: @Composable ColumnScope.() -> Unit) {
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

// :: (VOID -> UNIT) -> UNIT
// Gives the small window glyph a full-sized dismiss target.
@Composable
private fun WindowClose(dismiss: () -> Unit) {
    Box(Modifier.size(48.dp).clickable(onClickLabel = "Close dialog", onClick = dismiss),
        contentAlignment = Alignment.Center) {
        Text("×", Modifier.background(silver).bevel().padding(horizontal = 6.dp), fontWeight = FontWeight.Bold)
    }
}

// :: STRING, (STRING -> UNIT), STRING, BOOL, modifier, BOOL -> UNIT
// Presents a single-line input with the appropriate keyboard for ZIP or text entry.
@Composable
private fun Field(value: String, change: (String) -> Unit, label: String, numeric: Boolean = false,
                  modifier: Modifier = Modifier, enabled: Boolean = true) {
    Text(label)
    TextField(value, change, modifier.fillMaxWidth().background(Color.White).bevel(inset = true).padding(2.dp),
        enabled = enabled, singleLine = true, shape = RectangleShape,
        keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text),
        colors = TextFieldDefaults.colors(focusedContainerColor = Color.White, unfocusedContainerColor = Color.White))
}

// :: locationDialog, placesState, placesModel, (locationDialog -> UNIT), (VOID -> UNIT) -> UNIT
// Manages the highlighted list entry separately from the ZIP displayed on the main screen.
@Composable
internal fun LocationsWindow(dialog: LocationDialog, state: PlacesState, model: PlacesModel,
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
                    if (selected != null && selected.zip == state.defaultZip) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).background(silver).bevel(inset = true).padding(5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)) {
                            PixelIcon(R.drawable.w95_default_star, 20.dp)
                            Text("Default", color = navy, fontWeight = FontWeight.Bold)
                        }
                    } else {
                        Command("Set default", Modifier.fillMaxWidth(), enabled = selected != null) {
                            selected?.let { model.makeDefault(it.zip) }
                        }
                    }
                    Command("Remove", Modifier.fillMaxWidth(), enabled = selected != null) { navigate(LocationDialog.Remove) }
                    Command("Move up", Modifier.fillMaxWidth(), enabled = index > 0) { selected?.let { model.move(it.zip, -1) } }
                    Command("Move down", Modifier.fillMaxWidth(), enabled = index >= 0 && index < state.places.lastIndex) { selected?.let { model.move(it.zip, 1) } }
                }
            }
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
