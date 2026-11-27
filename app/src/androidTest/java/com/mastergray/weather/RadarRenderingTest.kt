package com.mastergray.weather

import android.graphics.Color  // Extracts color channels from bitmap pixels
import android.view.View  // Provides Android view measurement and visibility APIs
import android.view.ViewGroup  // Exposes child views for layout inspection
import androidx.activity.compose.setContent  // Installs the Compose content in the activity
import androidx.compose.foundation.layout.fillMaxSize  // Expands content to the available bounds
import androidx.compose.ui.Modifier  // Configures layout, drawing, and interaction
import androidx.test.core.app.ActivityScenario  // Drives an activity during instrumentation
import androidx.test.ext.junit.runners.AndroidJUnit4  // Runs JUnit tests on Android
import androidx.test.filters.LargeTest  // Marks an integration test for instrumentation filtering
import java.time.Instant  // Represents an absolute observation, issue, or scan time
import java.util.concurrent.CountDownLatch  // Waits for an asynchronous test callback
import java.util.concurrent.TimeUnit  // Specifies time units for intervals and timeouts
import java.util.concurrent.atomic.AtomicInteger  // Tracks a counter across callbacks
import kotlin.math.roundToInt  // Rounds calculated values to whole numbers
import org.junit.Assert.assertTrue  // Checks a test condition
import org.junit.Test  // Marks a runnable test case
import org.junit.runner.RunWith  // Selects the test runner
import org.maplibre.android.geometry.LatLng  // Supplies geographic coordinates to the map
import org.maplibre.android.maps.MapView  // Hosts the native map renderer

// Checks a known archived radar echo in an actual MapLibre render.
@RunWith(AndroidJUnit4::class)
@LargeTest
class RadarRenderingTest {
    /*
     * Instance Methods
     */
    // :: VOID -> UNIT
    // Samples the rendered map near a known echo to catch tile projection or layer-order regressions.
    // NOTE: In archived tile 8/58/96 the ZIP pixel (78,38) is transparent and the control pixel (62,105) is green.
    @Test fun archivedEchoSouthOfAuroraAppearsInTheNativeMap() {
        val archived = Instant.parse("2026-11-25T18:55:00Z")
        val place = Place("68818", 40.822012, -98.006221, "Aurora")
        val control = LatLng(40.542, -98.096)
        val ready = CountDownLatch(1)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    RadarMap(place, archived, listOf(archived), 0, {
                        if (it == MapStatus.Ready) ready.countDown()
                    }, Modifier.fillMaxSize())
                }
            }
            assertTrue("Archived frame did not finish loading", ready.await(45, TimeUnit.SECONDS))
            val snapshotReady = CountDownLatch(1)
            val green = AtomicInteger()
            scenario.onActivity { activity ->
                val view = requireNotNull(findMap(activity.window.decorView))
                view.getMapAsync { map ->
                    val point = map.projection.toScreenLocation(control)
                    map.snapshot { image ->
                        if (image != null) {
                            val x = (point.x * image.width / view.width).roundToInt()
                            val y = (point.y * image.height / view.height).roundToInt()
                            val radius = (4 * view.resources.displayMetrics.density).roundToInt()
                            for (row in (y-radius).coerceAtLeast(0)..(y+radius).coerceAtMost(image.height-1)) {
                                for (col in (x-radius).coerceAtLeast(0)..(x+radius).coerceAtMost(image.width-1)) {
                                    val rgb = image.getPixel(col, row)
                                    if (Color.green(rgb) > maxOf(Color.red(rgb), Color.blue(rgb)) + 45) {
                                        green.incrementAndGet()
                                    }
                                }
                            }
                        }
                        snapshotReady.countDown()
                    }
                }
            }
            assertTrue("No rendered map snapshot", snapshotReady.await(15, TimeUnit.SECONDS))
            assertTrue("The known green return is missing from the rendered overlay", green.get() > 0)
        }
    }

    /*
     * Private Methods
     */
    // :: view -> mapView?
    // Walks the activity's view tree to locate the native map hosted by Compose.
    private fun findMap(view: View): MapView? {
        if (view is MapView) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) {
            findMap(view.getChildAt(index))?.let { return it }
        }
        return null
    }
}
