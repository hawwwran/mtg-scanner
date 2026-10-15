package com.hawwwran.mtgscanner

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hawwwran.mtgscanner.vision.CardDetector
import com.hawwwran.mtgscanner.vision.Quad
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.android.OpenCVLoader
import org.opencv.core.Point

/**
 * The bottom-left strip the app OCRs (CardDetector.bottomLeftRegion) must be the one
 * tools/carddb/detect_card.py cuts, or the offline strip check (bottom_strips.py) shows something
 * else than the phone reads. testdata/strip_golden.tsv holds Python's regions (strip_golden.py).
 */
@RunWith(AndroidJUnit4::class)
class StripParityTest {

    @Test
    fun kotlinRegionsMatchPython() {
        assertEquals(true, OpenCVLoader.initLocal())
        val rows = InstrumentationRegistry.getInstrumentation().context.assets.open("strip_golden.tsv")
            .bufferedReader().readLines().drop(1).filter { it.isNotBlank() }.map { it.split("\t") }
        assertEquals(6, rows.size)
        for ((name, upsideDown, quad, region) in rows) {
            val got = CardDetector.bottomLeftRegion(quadOf(quad), upsideDown == "1")
            val want = quadOf(region)
            for (i in 0 until 4) {
                assertEquals("$name $upsideDown x$i", want.pts[i].x, got.pts[i].x, 0.01)
                assertEquals("$name $upsideDown y$i", want.pts[i].y, got.pts[i].y, 0.01)
            }
        }
    }

    private fun quadOf(flat: String): Quad {
        val v = flat.split(",").map { it.toDouble() }
        return Quad(Array(4) { Point(v[2 * it], v[2 * it + 1]) })
    }
}
