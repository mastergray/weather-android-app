package com.mastergray.weather

import java.time.Instant  // Represents an absolute observation, issue, or scan time
import org.junit.Assert.assertEquals  // Compares expected and actual test results
import org.junit.Test  // Marks a runnable test case

// Checks validity, ordering, and update references in saved alert snapshots.
class AlertSnapshotTest {
    private val issued = "2026-11-22T22:34:00Z"
    private val expires = "2026-11-22T23:00:00Z"
    private val now = Instant.parse(issued).toEpochMilli()
    private val base = AlertMessage("a", "Flood Watch", "Moderate", "Actual", "Alert",
        issued, expires, description = "Watch details")
    private val place = Place("71671", 33.61, -92.06, "Warren", lastAlertCheck = now)

    /*
     * Instance Methods
     */
    // :: VOID -> UNIT
    // Checks that the earlier end or expiry retires a warning and test messages are excluded.
    @Test fun sortBySeverityAndRetireAtEndOrExpiry() {
        val collection = AlertCollection(listOf(
            base, base.copy(id = "b", severity = "Extreme", ends = "2026-11-22T22:35:00Z"),
            base.copy(id = "test", status = "Test"),
        ).map(::AlertFeature))
        val saved = SavedAlerts(place, collection.records(place.zip, now))
        assertEquals(listOf("b", "a"), saved.snapshot(now).active.map { it.id })
        assertEquals(listOf("a"), saved.snapshot(now + 60_000).active.map { it.id })
        assertEquals(AlertSnapshot(now), saved.snapshot(Instant.parse(expires).toEpochMilli()))
    }

    // :: VOID -> UNIT
    // Checks that references distinguish separate incidents with the same event name.
    @Test fun referencesRetireOnlyTheAlertTheyReplaceOrCancel() {
        val update = base.copy(id = "new", messageType = "Update", references = listOf(AlertReference("a")))
        val separate = base.copy(id = "other")
        val cancel = base.copy(id = "end", messageType = "Cancel", references = listOf(AlertReference("new")))
        // :: [alertMessage] -> [STRING]
        // Returns the surviving identifiers for a test sequence of CAP messages.
        fun ids(vararg alerts: AlertMessage) =
            AlertCollection(alerts.map(::AlertFeature)).records(place.zip, now).map { it.id }
        assertEquals(listOf("new", "other"), ids(base, update, separate))
        assertEquals(listOf("other"), ids(base, update, separate, cancel))
    }
}
