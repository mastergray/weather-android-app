package com.mastergray.weather

import org.junit.Assert.assertEquals
import org.junit.Test

class RadarControlsTest {
    @Test fun controlsWaitForBothScanAndRenderedMap() {
        assertEquals(RadarControls.Waiting, radarControls(MapStatus.Ready, hasFrame = false, feedError = false))
        assertEquals(RadarControls.Waiting, radarControls(MapStatus.Loading, hasFrame = true, feedError = false))
        assertEquals(RadarControls.Available, radarControls(MapStatus.Ready, hasFrame = true, feedError = false))
    }

    @Test fun timeoutAndUnavailableImageryReplaceControlsWithRetry() {
        for (status in listOf(MapStatus.TimedOut, MapStatus.MissingTiles, MapStatus.BaseError, MapStatus.OutsideCoverage)) {
            assertEquals(RadarControls.Retry, radarControls(status, hasFrame = true, feedError = false))
        }
        assertEquals(RadarControls.Retry, radarControls(MapStatus.Loading, hasFrame = false, feedError = true))
        assertEquals(RadarControls.Available, radarControls(MapStatus.Ready, hasFrame = true, feedError = true))
    }
}
