package com.mastergray.weather

import androidx.compose.foundation.background  // Paints a surface behind content
import androidx.compose.foundation.clickable  // Attaches tap handling to a Compose element
import androidx.compose.foundation.layout.*  // Sizes, spaces, and arranges screen elements
import androidx.compose.foundation.lazy.LazyColumn  // Lays out a vertically scrolling list
import androidx.compose.foundation.lazy.items  // Adds collection entries to a lazy list
import androidx.compose.material3.MaterialTheme  // Reads typography from the current Compose theme
import androidx.compose.material3.Text  // Displays labels and weather readings
import androidx.compose.runtime.*  // Tracks composition state and manages effects
import androidx.compose.runtime.saveable.rememberSaveable  // Retains UI state across activity recreation
import androidx.compose.ui.Modifier  // Configures layout, drawing, and interaction
import androidx.compose.ui.graphics.Color  // Defines colors for window chrome and content
import androidx.compose.ui.semantics.Role  // Identifies the kind of control to accessibility services
import androidx.compose.ui.text.font.FontWeight  // Sets emphasis for text
import androidx.compose.ui.unit.dp  // Expresses layout dimensions in density-independent pixels
import java.time.Instant  // Represents an absolute observation, issue, or scan time
import java.time.ZoneId  // Applies the saved place's time zone
import java.time.ZoneOffset  // Supplies a fixed offset for UTC timestamps
import java.time.format.DateTimeFormatter  // Parses or displays provider timestamps
import java.util.Locale  // Fixes locale-sensitive formatting or matching

// :: LONG, zoneId -> STRING
// Formats an alert timestamp in the saved place's time zone.
private fun alertTime(time: Long, zone: ZoneId): String =
    DateTimeFormatter.ofPattern("EEE, MMM d · h:mm a z", Locale.US).withZone(zone).format(Instant.ofEpochMilli(time))

// :: alertSnapshot, alertCheck, zoneId, (VOID -> UNIT) -> UNIT
// Presents the leading alert and links to the full alert list.
@Composable
internal fun TodayAlerts(snapshot: AlertSnapshot, check: AlertCheck, zone: ZoneId, open: () -> Unit) {
    val first = snapshot.active.firstOrNull()
    if (first != null) {
        val severe = first.severity in listOf("Severe", "Extreme") || first.event.endsWith("Warning", ignoreCase = true)
        Column(Modifier.fillMaxWidth().background(if (severe) Color(0xff990000) else Color(0xffffc060))
            .clickable(role = Role.Button, onClickLabel = "Open alerts", onClick = open)
            .heightIn(min = 48.dp).padding(10.dp)) {
            val ink = if (severe) Color.White else Color.Black
            val extra = if (snapshot.active.size > 1) " (+${snapshot.active.size - 1} more)" else ""
            Text(first.event + extra, color = ink, fontWeight = FontWeight.Bold)
            Text("View alert details", color = ink)
        }
    }
    if (check == AlertCheck.Failed) {
        Text(failedCheckText(snapshot, zone), Modifier.clickable(role = Role.Button, onClick = open).padding(4.dp))
    }
}

// :: alertSnapshot, zoneId -> STRING
// Includes the last successful check time when current alert status is unknown.
private fun failedCheckText(snapshot: AlertSnapshot, zone: ZoneId): String {
    val last = snapshot.checkedAt?.let { "Last successful check: ${alertTime(it, zone)}." }
        ?: "No successful check yet."
    return "Couldn’t check NWS. Current alert status is unknown. $last"
}

// :: place, alertSnapshot, alertCheck, (VOID -> UNIT) -> UNIT
// Displays severity-ordered alerts with expandable instructions for the selected ZIP.
@Composable
internal fun AlertsPage(place: Place, snapshot: AlertSnapshot, check: AlertCheck, refresh: () -> Unit) {
    val zone = remember(place.timeZone) {
        place.timeZone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneOffset.UTC
    }
    var selected by rememberSaveable(place.zip, snapshot.active.size > 1) { mutableStateOf<String?>(null) }
    val selectedId = selected ?: snapshot.active.singleOrNull()?.id
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Caption("Weather Alerts") }
        item {
            val summary = when {
                check == AlertCheck.Failed -> failedCheckText(snapshot, zone)
                check == AlertCheck.Checking || snapshot.checkedAt == null -> "Checking NWS alerts…"
                snapshot.active.isEmpty() -> "No active alerts for this ZIP."
                snapshot.active.size == 1 -> "1 active alert"
                else -> "${snapshot.active.size} active alerts"
            }
            Text(summary)
            if (check != AlertCheck.Failed) snapshot.checkedAt?.let {
                Text("Last successful check: ${alertTime(it, zone)}", style = MaterialTheme.typography.bodySmall)
            }
        }
        item { Command("Refresh alerts", enabled = check != AlertCheck.Checking, icon = R.drawable.w95_refresh, action = refresh) }
        items(snapshot.active, key = { it.id }) { alert ->
            val expanded = selectedId == alert.id
            Column(Modifier.fillMaxWidth().background(Color.White).bevel(inset = true).padding(2.dp)) {
                Column(Modifier.fillMaxWidth().background(Color(0xff990000)).clickable(role = Role.Button,
                    onClickLabel = if (expanded) "Collapse alert" else "Read full alert") {
                    selected = if (expanded) "" else alert.id
                }.heightIn(min = 48.dp).padding(8.dp), verticalArrangement = Arrangement.Center) {
                    Text("${if (expanded) "▾" else "▸"}  ${alert.event}", color = Color.White, fontWeight = FontWeight.Bold)
                    Text("Severity: ${alert.severity}", color = Color.White)
                    Text("Issued ${alertTime(alert.issuedAt, zone)}", color = Color.White, style = MaterialTheme.typography.bodySmall)
                    Text("Expires ${alertTime(alert.expiresAt, zone)}", color = Color.White, style = MaterialTheme.typography.bodySmall)
                }
                if (expanded) Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    alert.headline?.takeIf { it.isNotBlank() }?.let { Text(it, fontWeight = FontWeight.Bold) }
                    if (alert.area.isNotBlank()) Text(alert.area)
                    Text(alert.description)
                    alert.instruction?.takeIf { it.isNotBlank() }?.let {
                        Text("NWS instructions", fontWeight = FontWeight.Bold)
                        Text(it)
                    }
                }
            }
        }
    }
}
