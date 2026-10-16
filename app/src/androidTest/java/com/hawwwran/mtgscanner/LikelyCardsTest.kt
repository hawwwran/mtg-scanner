package com.hawwwran.mtgscanner

import android.graphics.ImageDecoder
import android.os.SystemClock
import android.util.Log
import androidx.core.graphics.scale
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.mlkit.vision.common.InputImage
import com.hawwwran.mtgscanner.data.decodeForScan
import com.hawwwran.mtgscanner.recognition.await
import com.hawwwran.mtgscanner.recognition.toOcrLines
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The likely cards offered for each photo in testdata/expected.tsv as a camera frame (1440 px
 * wide), as if the scanner couldn't identify it: where the right card ranks, and whether its
 * printing is among those offered for it. Every photo showing a card must list it. Report:
 * `adb logcat -d -s LikelyCardsTest:I`.
 */
@RunWith(AndroidJUnit4::class)
class LikelyCardsTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val testAssets = instrumentation.context.assets
    private val app = instrumentation.targetContext.applicationContext as MtgScannerApp

    @Test
    fun listsTheRightCard() = runBlocking {
        val photos = testAssets.list("photos").orEmpty().toSet()
        assumeTrue("testdata/photos/ is empty", photos.isNotEmpty())
        val container = app.container
        checkNotNull(container.catalog.ensureLoaded()) { "card catalog unavailable (network?)" }
        container.visual.awaitInitialized()

        val rows = testAssets.open("expected.tsv").bufferedReader().readLines().drop(1)
            .filter { it.isNotBlank() }
            .map { it.split("\t") }
            .filter { it[0] in photos }
        val missing = mutableListOf<String>()
        val ranks = mutableListOf<Int>()
        for (row in rows) {
            val (file, set, number, name) = row
            val expect = row[4]
            val full = decodeForScan(ImageDecoder.createSource(testAssets, "photos/$file"))
            val frame = full.scale(1440, full.height * 1440 / full.width)
            val started = SystemClock.elapsedRealtime()
            val reading = container.recognizer.interpret(container.recognizer.textRecognizer.process(InputImage.fromBitmap(frame, 0)).await().toOcrLines())
            val choices = container.recognizer.alternatives(frame, reading, withCrop = true)
            val ms = SystemClock.elapsedRealtime() - started
            val rank = choices.cards.indexOfFirst { it.name == name }
            val printing = choices.cards.getOrNull(rank)?.printings?.indexOfFirst { it.set == set && it.collectorNumber == number } ?: -1
            val list = choices.cards.joinToString("\n") { c ->
                "    ${c.name} [${c.printings.joinToString(" ") { "${it.set}/${it.collectorNumber}" }}] ${c.support}"
            }
            val verdict = when {
                rank == 0 -> "FIRST"
                rank > 0 -> "RANK ${rank + 1}"
                expect == "none" -> "OK (nothing to find)"
                else -> "MISSING"
            }
            Log.i(TAG, "$verdict $file ($name $set/$number; printing ${if (printing >= 0) "#${printing + 1}" else "not offered"}) " +
                "${ms} ms, crop ${choices.crop != null}\n$list")
            if (rank >= 0) ranks += rank
            if (verdict == "MISSING") missing += "$file: $name not among ${choices.cards.map { it.name }}"
        }
        Log.i(TAG, "Summary: ${ranks.count { it == 0 }} first, ${ranks.count { it > 0 }} lower, ${missing.size} missing of ${rows.size}")
        assertTrue(missing.joinToString("\n"), missing.isEmpty())
    }

    private companion object {
        const val TAG = "LikelyCardsTest"
    }
}
