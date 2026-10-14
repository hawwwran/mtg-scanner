package com.hawwwran.mtgscanner

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hawwwran.mtgscanner.vision.CardHasher
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.android.OpenCVLoader
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc

/**
 * CardHasher.kt must produce exactly the bits tools/carddb/cardhash.py does, or the image
 * database is useless on the phone. testdata/hash_golden.tsv holds the Python hashes of
 * the JPEGs in testdata/refs/ (gitignored; copy any Scryfall `normal` images there and rerun
 * golden.py). Decoding goes through OpenCV on both sides so the pixels are identical too.
 */
@RunWith(AndroidJUnit4::class)
class HashParityTest {

    @Test
    fun kotlinHashesMatchPython() {
        assertEquals(true, OpenCVLoader.initLocal())
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val refs = assets.list("refs").orEmpty().toSet()
        assumeTrue("testdata/refs/ is empty", refs.isNotEmpty())

        val rows = assets.open("hash_golden.tsv").bufferedReader().readLines().drop(1)
            .filter { it.isNotBlank() }.map { it.split("\t") }
        // Every reference image must have a golden row, or a stale golden file passes silently.
        assertEquals("refs without golden hashes (rerun golden.py)", refs, rows.map { it[0] }.filter { it in refs }.toSet())
        for ((file, fullHex, artHex) in rows.filter { it[0] in refs }) {
            val bytes = assets.open("refs/$file").use { it.readBytes() }
            val bgr = Imgcodecs.imdecode(MatOfByte(*bytes), Imgcodecs.IMREAD_COLOR)
            val rgb = Mat().also { Imgproc.cvtColor(bgr, it, Imgproc.COLOR_BGR2RGB) }
            val hashes = CardHasher.hash(rgb)
            assertEquals("$file full", fullHex, hex(hashes.full))
            assertEquals("$file art", artHex, hex(hashes.art))
        }
    }

    private fun hex(longs: LongArray) = longs.joinToString("") { "%016x".format(it) }
}
