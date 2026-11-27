package com.mastergray.weather

import androidx.activity.compose.setContent  // Installs the Compose content in the activity
import androidx.compose.runtime.*  // Tracks composition state and manages effects
import androidx.compose.ui.test.*  // Locates, interacts with, and asserts on Compose nodes
import androidx.compose.ui.test.junit4.createAndroidComposeRule  // Runs Compose assertions against a launched activity
import androidx.room.Room  // Builds the app or test database
import androidx.test.ext.junit.runners.AndroidJUnit4  // Runs JUnit tests on Android
import androidx.test.platform.app.InstrumentationRegistry  // Accesses the instrumentation environment and arguments
import java.io.IOException  // Represents failures reading remote data
import java.time.Instant  // Represents an absolute observation, issue, or scan time
import java.time.ZoneId  // Applies the saved place's time zone
import kotlinx.coroutines.flow.first  // Reads a single snapshot from a flow
import kotlinx.coroutines.runBlocking  // Runs suspending calls from a synchronous test
import org.junit.Assert.*  // Checks expected outcomes in tests
import org.junit.Rule  // Registers the activity test fixture with JUnit
import org.junit.Test  // Marks a runnable test case
import org.junit.runner.RunWith  // Selects the test runner

// Exercises the alert repository and detail screen together against a recorded NWS warning.
@RunWith(AndroidJUnit4::class)
class AlertFlowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    /*
     * Instance Methods
     */
    // :: VOID -> UNIT
    // Checks alert navigation, expansion, expiry text, and retention after a failed refresh.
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
