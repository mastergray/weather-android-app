package com.mastergray.weather

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private fun alertTime(time: Long, zone: ZoneId): String =
    DateTimeFormatter.ofPattern("EEE, MMM d · h:mm a z", Locale.US).withZone(zone).format(Instant.ofEpochMilli(time))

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

private fun failedCheckText(snapshot: AlertSnapshot, zone: ZoneId): String {
    val last = snapshot.checkedAt?.let { "Last successful check: ${alertTime(it, zone)}." }
        ?: "No successful check yet."
    return "Couldn’t check NWS. Current alert status is unknown. $last"
}

@Composable
internal fun AlertsPage(place: Place, snapshot: AlertSnapshot, check: AlertCheck, refresh: () -> Unit) {
    val zone = remember(place.timeZone) {
        place.timeZone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneOffset.UTC
    }
    var selected by rememberSaveable(place.zip) { mutableStateOf<String?>(null) }
    val selectedId = selected ?: snapshot.active.firstOrNull()?.id
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Text(listOfNotNull(place.locality, "ZIP ${place.zip}").joinToString(" · "),
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
        item {
            Text("Weather alerts", Modifier.fillMaxWidth().background(Color(0xff000080)).padding(8.dp),
                color = Color.White, fontWeight = FontWeight.Bold)
        }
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
        item { Command("Refresh alerts", enabled = check != AlertCheck.Checking, action = refresh) }
        items(snapshot.active, key = { it.id }) { alert ->
            val expanded = selectedId == alert.id
            Column(Modifier.fillMaxWidth().background(Color(0xfff4f4ed)).border(1.dp, Color.Gray).padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Column(Modifier.fillMaxWidth().clickable(role = Role.Button,
                    onClickLabel = if (expanded) "Collapse alert" else "Read full alert") {
                    selected = if (expanded) "" else alert.id
                }.heightIn(min = 48.dp), verticalArrangement = Arrangement.Center) {
                    Text("${if (expanded) "▾" else "▸"}  ${alert.event}", fontWeight = FontWeight.Bold)
                    Text("Severity: ${alert.severity}")
                    Text("Issued ${alertTime(alert.issuedAt, zone)}", style = MaterialTheme.typography.bodySmall)
                    Text("Expires ${alertTime(alert.expiresAt, zone)}", style = MaterialTheme.typography.bodySmall)
                }
                if (expanded) {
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
