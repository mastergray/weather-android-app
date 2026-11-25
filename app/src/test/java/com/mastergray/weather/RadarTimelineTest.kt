package com.mastergray.weather

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

class RadarTimelineTest {
    @Test fun usesPublishedFramesAcrossMidnightAndPreservesGaps() {
        val end = Instant.parse("2026-11-26T00:05:00Z")
        val links = listOf("202611252300", "202611252305", "202611252355", "202611260005",
            "202611260005", "202611260007", "202611260010").joinToString { """<a href="n0q_${it}.png">image</a>""" }
        val frames = radarHour(archiveFrames(links), end.plusSeconds(150))
        assertEquals(listOf(end.minusSeconds(3600), end.minusSeconds(600), end), frames)
        assertEquals("https://mesonet.agron.iastate.edu/c/tile.py/1.0.0/ridge::USCOMP-N0Q-202611260005/{z}/{x}/{y}.png",
            radarTileUrl(frames.last()))
    }

    @Test fun nativeTileSetAcceptsTheMosaicFootprint() {
        assertEquals(listOf(-126f, 23f, -65f, 50f), radarTiles(Instant.EPOCH).bounds?.toList())
    }

    @Test fun samplesTheSavedZipInTheSameXyzTileAsTheMap() {
        assertEquals(RadarPixel("8/58/96", 78, 38), radarPixel(40.822012, -98.006221))
        assertEquals(RadarPixel("8/58/96", 62, 105), radarPixel(40.542, -98.096))
        assertEquals(null, radarPixel(61.22, -149.90))
    }

    @Test fun missingImagesAreNotInvented() {
        assertEquals(emptyList<Instant>(), archiveFrames("""<a href="n0q_202611260005.wld">coordinates</a>"""))
    }
}
