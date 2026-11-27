package com.mastergray.weather

import org.junit.Assert.assertEquals  // Compares expected and actual test results
import org.junit.Test  // Marks a runnable test case

// Checks how timeline and map states govern radar playback controls.
class RadarControlsTest {
    /*
     * Instance Methods
     */
    // :: VOID -> UNIT
    // Requires both a selected scan and a ready map before enabling playback.
    @Test fun controlsWaitForBothScanAndRenderedMap() {
        assertEquals(RadarControls.Waiting, radarControls(MapStatus.Ready, hasFrame = false, feedError = false))
        assertEquals(RadarControls.Waiting, radarControls(MapStatus.Loading, hasFrame = true, feedError = false))
        assertEquals(RadarControls.Available, radarControls(MapStatus.Ready, hasFrame = true, feedError = false))
    }

    // :: VOID -> UNIT
    // Checks retry states and preserves controls when a displayed frame survives a feed error.
    @Test fun timeoutAndUnavailableImageryReplaceControlsWithRetry() {
        for (status in listOf(MapStatus.TimedOut, MapStatus.MissingTiles, MapStatus.BaseError, MapStatus.OutsideCoverage)) {
            assertEquals(RadarControls.Retry, radarControls(status, hasFrame = true, feedError = false))
        }
        assertEquals(RadarControls.Retry, radarControls(MapStatus.Loading, hasFrame = false, feedError = true))
        assertEquals(RadarControls.Available, radarControls(MapStatus.Ready, hasFrame = true, feedError = true))
    }
}
