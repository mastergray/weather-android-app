package com.mastergray.weather

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.delay

@Composable
internal fun RadarPage(place: Place, modifier: Modifier = Modifier) {
    val owner = LocalLifecycleOwner.current
    val timeFormat = remember(place.timeZone) {
        val zone = place.timeZone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneOffset.UTC
        DateTimeFormatter.ofPattern("EEE h:mm a z", Locale.US).withZone(zone)
    }
    var frames by remember { mutableStateOf(emptyList<Instant>()) }
    var frame by remember { mutableStateOf<Instant?>(null) }
    var playing by remember { mutableStateOf(false) }
    var mapStatus by remember { mutableStateOf(MapStatus.Loading) }
    var feedError by remember { mutableStateOf(false) }
    var checkedAt by remember { mutableStateOf(Instant.now()) }
    var retry by remember { mutableIntStateOf(0) }
    var recenter by remember { mutableIntStateOf(0) }
    val pixel = remember(place.latitude, place.longitude) { radarPixel(place.latitude, place.longitude) }
    val samples = remember(pixel) { mutableStateMapOf<Instant, Boolean>() }
    var failedSample by remember(pixel) { mutableStateOf<Instant?>(null) }
    LaunchedEffect(pixel, frame, retry, checkedAt) {
        val selected = frame ?: return@LaunchedEffect
        if (pixel == null || selected in samples) return@LaunchedEffect
        failedSample = null
        try {
            samples[selected] = RadarTimeline.hasReturn(selected, pixel)
            samples.keys.retainAll(frames.toSet())
        } catch (e: IOException) {
            failedSample = selected
        }
    }
    LaunchedEffect(owner, retry) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                checkedAt = Instant.now()
                try {
                    val updated = RadarTimeline.load(checkedAt)
                    val followLatest = frame == frames.lastOrNull() && !playing
                    if (frame !in updated || followLatest) frame = updated.lastOrNull()
                    frames = updated
                    feedError = updated.isEmpty()
                    if (updated.size < 2) playing = false
                } catch (e: IOException) {
                    feedError = true
                }
                delay(60_000)
            }
        }
    }
    LaunchedEffect(frame, mapStatus, retry) {
        if (mapStatus == MapStatus.Loading) {
            delay(20_000)
            if (mapStatus == MapStatus.Loading) mapStatus = MapStatus.MissingTiles
        }
    }
    LaunchedEffect(owner, playing, frame, mapStatus, frames) {
        if (playing && frames.isNotEmpty() && mapStatus != MapStatus.Loading) {
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                delay(if (frame == frames.last() || mapStatus != MapStatus.Ready) 1500 else 850)
                mapStatus = MapStatus.Loading
                frame = frames[(frames.indexOf(frame) + 1) % frames.size]
            }
        }
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(listOfNotNull(place.locality, "ZIP ${place.zip}").joinToString(" · "),
            Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.titleMedium)
        key(retry) {
            RadarMap(place, frame, frames, recenter, { mapStatus = it }, Modifier.fillMaxWidth().weight(1f))
        }
        val frameText = frame?.let(timeFormat::format) ?: "Waiting for imagery"
        val old = frame?.let { Duration.between(frames.lastOrNull() ?: it, checkedAt).toMinutes() > 15 } == true
        Text("Radar · $frameText", style = MaterialTheme.typography.titleMedium)
        val status = when {
            mapStatus == MapStatus.BaseError -> "Base map unavailable."
            mapStatus == MapStatus.OutsideCoverage -> "Outside the contiguous US radar area."
            feedError && frames.isEmpty() -> "Radar imagery unavailable."
            feedError -> "Couldn’t refresh the radar times."
            mapStatus == MapStatus.MissingTiles -> "Map or radar tiles unavailable for this view."
            mapStatus == MapStatus.Loading || frames.isEmpty() -> "Loading map and radar…"
            old -> "Latest available scan is over 15 minutes old."
            frames.size < 13 -> "${13 - frames.size} missing five-minute frames in the past hour."
            else -> null
        }
        val sample = samples[frame]
        val pointStatus = when {
            pixel == null -> "Saved ZIP is outside this radar mosaic."
            sample == true -> "Radar echo at ZIP ${place.zip}"
            sample == false -> "No colored return at ZIP ${place.zip} · coverage can vary"
            failedSample == frame && frame != null -> "ZIP radar reading unavailable"
            else -> "Checking ZIP ${place.zip}…"
        }
        Text(status ?: pointStatus, style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("dBZ", style = MaterialTheme.typography.labelMedium)
            for ((dbz, color) in listOf(-10 to 0xffcfd2b4, 0 to 0xff9098b4, 10 to 0xff4568a6, 20 to 0xff43d67e,
                30 to 0xff0b840e, 40 to 0xffffe200, 50 to 0xfff80000, 60 to 0xffffeaff)) {
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.fillMaxWidth().height(6.dp).background(Color(color)))
                    Text(dbz.toString(), style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Command(if (playing) "Pause" else "Play", Modifier.weight(1f),
                enabled = frames.size > 1 && mapStatus != MapStatus.BaseError) {
                playing = !playing
                if (playing && frame == frames.last()) { mapStatus = MapStatus.Loading; frame = frames.first() }
            }
            Command("Recenter", Modifier.weight(1f)) { recenter++ }
            if (feedError || mapStatus in listOf(MapStatus.BaseError, MapStatus.MissingTiles)) {
                Command("Retry", Modifier.weight(1f)) { mapStatus = MapStatus.Loading; retry++ }
            }
        }
    }
}
