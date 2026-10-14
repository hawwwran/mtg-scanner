package com.hawwwran.mtgscanner

import android.graphics.ImageDecoder
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hawwwran.mtgscanner.data.decodeForScan
import com.hawwwran.mtgscanner.vision.VisualMatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Image matching alone (no OCR) on the test photos against the app's bundled database
 * (skipped when the app was built without one). A confident match to the wrong card name
 * fails; no match is fine (the `expect` column is about text recognition and doesn't apply).
 * Per-photo details go to logcat.
 */
@RunWith(AndroidJUnit4::class)
class VisualMatchTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val testAssets = instrumentation.context.assets
    private val app = instrumentation.targetContext.applicationContext as MtgScannerApp

    @Test
    fun matchesTestPhotosByImage() = runBlocking {
        val photos = testAssets.list("photos").orEmpty().toSet()
        assumeTrue("testdata/photos/ is empty", photos.isNotEmpty())
        val visual = app.container.visual
        visual.awaitInitialized()
        val index = visual.index.value
        assumeTrue("app built without the image database", index != null)
        Log.i(TAG, "image database: ${index!!.size} entries")
        val matcher = VisualMatcher(index)

        val rows = testAssets.open("expected.tsv").bufferedReader().readLines().drop(1)
            .filter { it.isNotBlank() }.map { it.split("\t") }.filter { it[0] in photos }
        val wrong = mutableListOf<String>()
        var right = 0
        for (row in rows) {
            val (file, set, number, name) = row
            val bitmap = decodeForScan(ImageDecoder.createSource(testAssets, "photos/$file"))
            val started = SystemClock.elapsedRealtime()
            val hit = matcher.match(bitmap)
            val ms = SystemClock.elapsedRealtime() - started
            val confident = hit != null && VisualMatcher.isConfident(hit, null)
            val verdict = when {
                hit == null || !confident -> "none"
                hit.name != name -> "WRONG"
                hit.setCode == set && hit.collectorNumber == number -> "exact"
                else -> "name"
            }
            Log.i(
                TAG,
                "$verdict $file -> ${hit?.setCode}/${hit?.collectorNumber} ${hit?.name} " +
                    "dist=${hit?.distance} margin=${hit?.nameMargin} [$ms ms]",
            )
            if (verdict == "WRONG") wrong += "$file: ${hit?.name}"
            if (verdict == "exact" || verdict == "name") right++
        }
        Log.i(TAG, "right $right of ${rows.size}")
        assertTrue("confident wrong matches: $wrong", wrong.isEmpty())
    }

    private companion object {
        const val TAG = "VisualMatchTest"
    }
}
