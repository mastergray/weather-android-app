package com.mastergray.weather

import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlertFlowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun recordedWarningOpensFromTodayAndFailedChecksPreserveIt(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val warning = instrumentation.context.assets.open("recorded-warning.json").bufferedReader().use {
            weatherJson.decodeFromString<AlertCollection>(it.readText())
        }
        val place = Place("71671", 33.61, -92.06, "Warren", timeZone = "America/Chicago")
        val other = place.copy(zip = "68818")
        var time = Instant.parse("2026-11-22T22:36:00Z").toEpochMilli()
        var result = warning
        var offline = false
        val feed = AlertFeed { point ->
            assertEquals("33.61,-92.06", point)
            if (offline) throw IOException("Offline")
            result
        }
        val db = Room.inMemoryDatabaseBuilder(instrumentation.targetContext, WeatherDatabase::class.java).build()
        try {
            db.places().append(place)
            db.places().append(other)
            val repo = AlertRepository(db.alerts(), feed) { time }
            val check = mutableStateOf(repo.refresh(place))
            val snapshot = mutableStateOf(repo.observe(place.zip).first())
            assertEquals(AlertCheck.Idle, check.value)
            assertEquals(time, snapshot.value.checkedAt)
            assertEquals(AlertSnapshot(), repo.observe(other.zip).first())
            ui.runOnUiThread {
                ui.activity.setContent {
                    var details by remember { mutableStateOf(false) }
                    if (details) AlertsPage(place, snapshot.value, check.value) {}
                    else TodayAlerts(snapshot.value, check.value, ZoneId.of("America/Chicago")) { details = true }
                }
            }
            ui.onNodeWithText("Severe Thunderstorm Warning").performClick()
            ui.onNodeWithText("Issued Sun, Nov 22 · 4:34 PM CST", useUnmergedTree = true).assertExists()
            ui.onNodeWithText("Expires Sun, Nov 22 · 5:00 PM CST", useUnmergedTree = true).assertExists()
            ui.onNodeWithText(warning.features.single().properties.description).assertExists()
            ui.onNodeWithText(warning.features.single().properties.instruction!!).assertExists()

            val original = snapshot.value
            val first = original.active.single()
            val second = first.copy(id = "second", event = "Flood Warning", description = "Second alert details")
            ui.runOnIdle { snapshot.value = original.copy(active = listOf(first, second)) }
            ui.onNodeWithText(first.description).assertDoesNotExist()
            ui.onNodeWithText(second.description).assertDoesNotExist()
            ui.onNodeWithText("▸  Flood Warning").performScrollTo().performClick()
            ui.onNodeWithText(second.description).assertExists()
            ui.onNodeWithText(first.description).assertDoesNotExist()
            ui.runOnIdle { snapshot.value = original }
            ui.onNodeWithText(first.description).assertExists()

            offline = true
            time += 60_000
            val failed = repo.refresh(place)
            assertEquals(AlertCheck.Failed, failed)
            assertEquals(original, repo.observe(place.zip).first())
            ui.runOnIdle { check.value = failed }
            ui.onNodeWithText("Current alert status is unknown", substring = true).assertExists()

            offline = false
            result = AlertCollection(emptyList())
            assertEquals(AlertCheck.Idle, repo.refresh(place))
            val empty = repo.observe(place.zip).first()
            assertEquals(AlertSnapshot(time, emptyList()), empty)
            ui.runOnIdle { check.value = AlertCheck.Idle; snapshot.value = empty }
            ui.onNodeWithText("No active alerts for this ZIP.").assertExists()
            ui.onNodeWithText("Severe Thunderstorm Warning", substring = true).assertDoesNotExist()

            offline = true
            assertEquals(AlertCheck.Failed, repo.refresh(place))
            ui.runOnIdle { check.value = AlertCheck.Failed }
            ui.onNodeWithText("No active alerts for this ZIP.").assertDoesNotExist()
            ui.onNodeWithText("Current alert status is unknown", substring = true).assertExists()
        } finally {
            db.close()
        }
    }
}
