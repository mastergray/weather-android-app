package com.mastergray.weather

import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapView

@RunWith(AndroidJUnit4::class)
@LargeTest
class RadarRenderingTest {
    // Live integration test against a fixed archived scan. In tile 8/58/96 the ZIP pixel
    // (78,38) is transparent and the control pixel (62,105) is green.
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

    private fun findMap(view: View): MapView? {
        if (view is MapView) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) {
            findMap(view.getChildAt(index))?.let { return it }
        }
        return null
    }
}
