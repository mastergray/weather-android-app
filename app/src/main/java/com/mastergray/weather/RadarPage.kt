package com.mastergray.weather

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlin.math.roundToInt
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

internal enum class RadarControls { Waiting, Available, Retry }

internal fun radarControls(status: MapStatus, hasFrame: Boolean, feedError: Boolean): RadarControls = when (status) {
    MapStatus.Ready, MapStatus.Loading -> when {
        !hasFrame && feedError -> RadarControls.Retry
        hasFrame && status == MapStatus.Ready -> RadarControls.Available
        else -> RadarControls.Waiting
    }
    MapStatus.BaseError, MapStatus.MissingTiles, MapStatus.TimedOut, MapStatus.OutsideCoverage -> RadarControls.Retry
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RadarPage(place: Place, source: RadarSource, modifier: Modifier = Modifier) {
    val owner = LocalLifecycleOwner.current
    val timeFormat = remember(place.timeZone) {
        val zone = place.timeZone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneOffset.UTC
        DateTimeFormatter.ofPattern("EEE h:mm a z", Locale.US).withZone(zone)
    }
    var frames by remember { mutableStateOf(emptyList<Instant>()) }
    var frame by remember { mutableStateOf<Instant?>(null) }
    var followNewest by remember { mutableStateOf(true) }
    var playing by remember { mutableStateOf(false) }
    var mapStatus by remember { mutableStateOf(MapStatus.Loading) }
    var feedError by remember { mutableStateOf(false) }
    var checkedAt by remember { mutableStateOf(Instant.now()) }
    var retry by remember { mutableIntStateOf(0) }
    var recenter by remember { mutableIntStateOf(0) }
    val controls = radarControls(mapStatus, frame != null, feedError)
    fun selectFrame(selected: Instant?) {
        if (frame != selected) {
            mapStatus = MapStatus.Loading
            frame = selected
        }
    }
    val pixel = remember(place.latitude, place.longitude) { radarPixel(place.latitude, place.longitude) }
    val samples = remember(pixel) { mutableStateMapOf<Instant, Boolean>() }
    var failedSample by remember(pixel) { mutableStateOf<Instant?>(null) }
    LaunchedEffect(pixel, frame, retry, checkedAt) {
        val selected = frame ?: return@LaunchedEffect
        if (pixel == null || selected in samples) return@LaunchedEffect
        failedSample = null
        try {
            samples[selected] = RadarTimeline.hasReturn(selected, pixel, source)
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
                    val updated = RadarTimeline.load(checkedAt, source)
                    if (frame !in updated || (followNewest && !playing)) selectFrame(updated.lastOrNull())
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
    LaunchedEffect(controls, retry) {
        if (controls == RadarControls.Waiting) {
            delay(20_000)
            mapStatus = MapStatus.TimedOut
        } else if (controls == RadarControls.Retry) {
            playing = false
        }
    }
    LaunchedEffect(owner, playing, frame, controls, frames) {
        if (playing && frames.size > 1 && controls == RadarControls.Available) {
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                delay(if (frame == frames.last()) 1500 else 850)
                selectFrame(frames[(frames.indexOf(frame) + 1) % frames.size])
            }
        }
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Caption("Weather Radar")
        key(retry) {
            RadarMap(place, frame, frames, recenter, { mapStatus = it }, Modifier.fillMaxWidth().weight(1f), source)
        }
        val frameText = frame?.let(timeFormat::format) ?: "Waiting for imagery"
        val old = frame?.let { Duration.between(frames.lastOrNull() ?: it, checkedAt).toMinutes() > 15 } == true
        Text("${source.label} · $frameText", style = MaterialTheme.typography.titleMedium)
        val status = when {
            mapStatus == MapStatus.BaseError -> "Base map unavailable."
            mapStatus == MapStatus.OutsideCoverage -> "Outside the contiguous US radar area."
            mapStatus == MapStatus.TimedOut -> "Radar imagery timed out."
            feedError && frames.isEmpty() -> "Radar imagery unavailable."
            mapStatus == MapStatus.MissingTiles -> "Map or radar tiles unavailable for this view."
            controls == RadarControls.Waiting -> "Loading radar imagery…"
            feedError -> "Couldn’t refresh the radar times."
            old -> "Latest available scan is over 15 minutes old."
            source == RadarSource.Mesonet && frames.size < 13 -> "${13 - frames.size} missing five-minute frames in the past hour."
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
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (controls == RadarControls.Waiting) {
                CircularProgressIndicator(Modifier.size(18.dp), color = navy, strokeWidth = 2.dp)
            }
            Text(status ?: pointStatus, style = MaterialTheme.typography.bodySmall)
        }
        if (source == RadarSource.NOAA) {
            Image(painterResource(R.drawable.noaa_radar_legend), "Reflectivity in dBZ, from −20 to 70",
                Modifier.fillMaxWidth().height(24.dp))
        } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("dBZ", style = MaterialTheme.typography.labelMedium)
            for ((dbz, color) in listOf(-10 to 0xffcfd2b4, 0 to 0xff9098b4, 10 to 0xff4568a6, 20 to 0xff43d67e,
                30 to 0xff0b840e, 40 to 0xffffe200, 50 to 0xfff80000, 60 to 0xffffeaff)) {
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.fillMaxWidth().height(6.dp).background(Color(color)))
                    Text(dbz.toString(), style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        if (controls == RadarControls.Retry) {
            Command("Retry", Modifier.fillMaxWidth(), icon = R.drawable.w95_refresh) {
                playing = false
                frames = emptyList()
                frame = null
                feedError = false
                mapStatus = MapStatus.Loading
                retry++
            }
        } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            val ready = controls == RadarControls.Available
            val canPlay = ready && frames.size > 1
            var scrubFrame by remember { mutableStateOf<Instant?>(null) }
            val interaction = remember { MutableInteractionSource() }
            val dragging by interaction.collectIsDraggedAsState()
            LaunchedEffect(dragging) { if (dragging) { playing = false; followNewest = false } }
            Command(if (playing) "Pause" else "Play",
                enabled = canPlay, icon = if (playing) null else R.drawable.w95_play) {
                playing = !playing
                followNewest = false
                if (playing && frame == frames.last()) selectFrame(frames.first())
            }
            val lastIndex = frames.lastIndex.coerceAtLeast(1)
            Slider(value = frames.indexOf(scrubFrame ?: frame).coerceAtLeast(0).toFloat(), onValueChange = { value ->
                playing = false
                followNewest = false
                scrubFrame = frames.getOrNull(value.roundToInt())
            }, onValueChangeFinished = {
                scrubFrame?.takeIf { it in frames }?.let(::selectFrame)
                scrubFrame = null
            }, valueRange = 0f..lastIndex.toFloat(), steps = lastIndex - 1,
                enabled = canPlay, interactionSource = interaction,
                thumb = { Box(Modifier.size(18.dp, 28.dp).background(if (canPlay) silver else Color.LightGray).bevel(inset = !canPlay)) },
                track = { Box(Modifier.fillMaxWidth().height(6.dp).background(silver).bevel(inset = true)) },
                modifier = Modifier.weight(1f).semantics { contentDescription = "Radar scan time, $frameText" })
            Command("Recenter", enabled = ready, icon = R.drawable.w95_center) { recenter++ }
        }
    }
}
