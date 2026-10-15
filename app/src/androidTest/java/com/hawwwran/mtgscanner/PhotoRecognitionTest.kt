package com.hawwwran.mtgscanner

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.SystemClock
import android.util.Log
import androidx.core.graphics.scale
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.mlkit.vision.common.InputImage
import com.hawwwran.mtgscanner.data.decodeForScan
import com.hawwwran.mtgscanner.recognition.Resolution
import com.hawwwran.mtgscanner.recognition.await
import com.hawwwran.mtgscanner.recognition.toOcrLines
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runs the real recognition chain (ML Kit OCR → parse → Scryfall) over the photos listed in
 * testdata/expected.tsv. Each photo is tried as the gallery path decodes it and scaled to
 * 1440 px wide, the size of a continuous-scan camera frame.
 *
 * The `expect` column says what text recognition can promise for a photo: `exact` (right
 * printing), `card` (right card; printing is best effort and reported, not asserted), or
 * `none` (nothing readable; returning no card is fine, a wrong card is not). An online-only
 * printing always fails.
 *
 * Needs network (Scryfall) and the photos in testdata/photos/, which are not committed.
 * Image matching runs too when the app was built with the bundled database
 * (tools/carddb/out/app-assets). The per-photo report, with raw OCR, is in logcat:
 * `adb logcat -d -s PhotoRecognitionTest:I`.
 */
@RunWith(AndroidJUnit4::class)
class PhotoRecognitionTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val testAssets = instrumentation.context.assets
    private val app = instrumentation.targetContext.applicationContext as MtgScannerApp

    @Test
    fun recognisesTestPhotos() = runBlocking {
        val photos = testAssets.list("photos").orEmpty().toSet()
        assumeTrue("testdata/photos/ is empty", photos.isNotEmpty())

        val container = app.container
        checkNotNull(container.catalog.ensureLoaded()) { "card catalog unavailable (network?)" }
        container.visual.awaitInitialized()
        Log.i(TAG, "image database: ${container.visual.index.value?.size ?: "none"}")

        // Tab-separated: card names contain commas ("Jace, the Mind Sculptor").
        val rows = testAssets.open("expected.tsv").bufferedReader().readLines().drop(1)
            .filter { it.isNotBlank() }
            .map { it.split("\t") }
            .filter { it[0] in photos }

        val failures = mutableListOf<String>()
        for (row in rows) {
            val (file, set, number, name) = row
            val expect = row[4]
            // Same decode as the gallery path: EXIF applied, long side capped.
            val full = decodeForScan(ImageDecoder.createSource(testAssets, "photos/$file"))
            val variants = listOf("full" to full, "1440w" to full.scaledToWidth(1440))
            for ((variant, bitmap) in variants) {
                val started = SystemClock.elapsedRealtime()
                val text = container.recognizer.textRecognizer.process(InputImage.fromBitmap(bitmap, 0)).await()
                val ocrMs = SystemClock.elapsedRealtime() - started
                val reading = container.recognizer.interpret(text.toOcrLines())
                val matchMs = SystemClock.elapsedRealtime() - started - ocrMs
                val result = container.recognizer.resolve(reading, photo = bitmap)

                val found = result as? Resolution.Found
                val exact = found != null && found.card.set == set && found.card.collectorNumber == number
                val rightCard = found != null && found.card.name == name
                val verdict = when {
                    found?.card?.digital == true -> "FAIL" // online-only printings must never come back
                    exact -> "PASS"
                    expect == "exact" -> "FAIL"
                    rightCard -> "OK (other printing)"
                    expect == "card" -> "FAIL"
                    found == null -> "OK (nothing read)"
                    else -> "FAIL"
                }
                val ok = verdict != "FAIL"
                val outcome = if (found != null) {
                    "${found.card.name} ${found.card.set}/${found.card.collectorNumber} via ${found.method}, title agrees=${found.nameAgrees}"
                } else {
                    (result as Resolution.NotFound).reason
                }
                val line = "$verdict $file [$variant ${bitmap.width}x${bitmap.height}, OCR ${ocrMs} ms, match ${matchMs} ms] " +
                    "collector=${reading.collector} title=${reading.name?.name}(${reading.name?.score}) -> $outcome"
                // With boxes: title matching weighs where a line sits.
                val ocr = reading.lines.joinToString("\n") { l ->
                    "    | ${l.text}" + (l.box?.let { "  [${it.left},${it.top},${it.right},${it.bottom}]" } ?: "")
                }
                Log.i(TAG, "$line\n$ocr")
                if (!ok) failures += "$file [$variant]: expected $name $set/$number, got $outcome"
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    private fun Bitmap.scaledToWidth(w: Int): Bitmap = scale(w, height * w / width)

    private companion object {
        const val TAG = "PhotoRecognitionTest"
    }
}
