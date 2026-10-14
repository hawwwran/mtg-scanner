package com.hawwwran.mtgscanner.recognition

import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.hawwwran.mtgscanner.data.scryfall.CardCatalog
import com.hawwwran.mtgscanner.data.scryfall.ScryfallCard
import com.hawwwran.mtgscanner.data.scryfall.ScryfallClient
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerializationException
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Everything recognition got out of one image, before any network lookup. */
data class FrameReading(
    val lines: List<OcrLine>,
    val collector: CollectorInfo?,
    val name: NameMatch?,
    val details: PrintedDetails = PrintedDetails.from(lines),
) {
    val observation: Observation get() = Observation(collector?.key, name?.name)
    val ocrText: String get() = lines.joinToString("\n") { it.text }
}

enum class Method {
    /** Set + collector number from the bottom line: exact printing. */
    COLLECTOR_LINE,

    /** Title + set code (number unreadable): right set, printing chosen by Scryfall. */
    SET_AND_NAME,

    /** The number read found no card, or a different one; title + set decided instead. */
    TITLE_OVER_NUMBER,

    /** Title + artist credit / copyright year (old frames): most likely printing. */
    TITLE_AND_DETAILS,

    /** Title only: right card, printing is Scryfall's default and may differ. */
    NAME_ONLY,
}

sealed interface Resolution {
    data class Found(val card: ScryfallCard, val method: Method, val nameAgrees: Boolean?) : Resolution
    data class NotFound(val reason: String) : Resolution
}

class CardRecognizer(private val catalog: CardCatalog, private val scryfall: ScryfallClient) {

    val textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    suspend fun read(image: InputImage): FrameReading = interpret(textRecognizer.process(image).await().toOcrLines())

    fun interpret(lines: List<OcrLine>): FrameReading {
        val cat = catalog.catalog.value
        // Without the set list (first launch offline) accept any well-formed code and let the
        // Scryfall lookup reject a bad one.
        val parser = CollectorLineParser { code -> cat?.setCodes?.contains(code) ?: true }
        return FrameReading(lines, parser.parse(lines), cat?.names?.bestMatch(lines))
    }

    /** [hints] adds artist/year small print read in other frames of the same card. */
    suspend fun resolve(reading: FrameReading, hints: PrintedDetails? = null): Resolution {
        val collector = reading.collector
        val ocrName = reading.name

        val number = collector?.collectorNumber
        if (collector != null && number != null) {
            val card = scryfall.cardByCollector(collector.setCode, number, collector.lang)
            if (card != null) {
                val agrees = ocrName?.let { card.isNamed(it.name) }
                // A misread digit can land on a real but different card. Trust an exact
                // title read over it when the title is also in that set, but only a line that
                // sits where the title bar is: rules and flavor text near the bottom can hold
                // other card names too.
                if (agrees == false && ocrName.exact && isTitlePosition(ocrName.line, collector)) {
                    scryfall.cardByName(ocrName.name, collector.setCode)?.let {
                        return Resolution.Found(it, Method.TITLE_OVER_NUMBER, nameAgrees = true)
                    }
                }
                return Resolution.Found(card, Method.COLLECTOR_LINE, agrees)
            }
        }
        if (ocrName != null) {
            if (collector != null) {
                // Reaching here with a number means it found no card.
                val method = if (number != null) Method.TITLE_OVER_NUMBER else Method.SET_AND_NAME
                scryfall.cardByName(ocrName.name, collector.setCode)?.let {
                    return Resolution.Found(it, method, nameAgrees = true)
                }
            }
            val default = scryfall.cardByName(ocrName.name, null)
            if (default != null) {
                val details = reading.details.orElse(hints)
                val chosen = if (details.isEmpty) null else chooseByDetails(default, details)
                return chosen?.let { Resolution.Found(it, Method.TITLE_AND_DETAILS, nameAgrees = true) }
                    ?: Resolution.Found(default, Method.NAME_ONLY, nameAgrees = true)
            }
        }
        return Resolution.NotFound(
            when {
                collector?.key != null -> "No card ${collector.setCode.uppercase()} #${collector.collectorNumber}"
                ocrName != null -> "No card named ${ocrName.name}"
                else -> "No card text recognised"
            },
        )
    }

    /** Best effort: a failed printings search must not fail a lookup the default printing answers. */
    private suspend fun chooseByDetails(default: ScryfallCard, details: PrintedDetails): ScryfallCard? {
        val oracleId = default.oracleId ?: return null
        return try {
            PrintingChooser.choose(scryfall.printings(oracleId), details)
        } catch (e: IOException) {
            Log.w(TAG, "Printings of ${default.name} unavailable", e)
            null
        } catch (e: SerializationException) {
            Log.w(TAG, "Unexpected printings payload for ${default.name}", e)
            null
        }
    }

    private companion object {
        const val TAG = "CardRecognizer"
    }
}

/**
 * On a card the title bar is ~60 collector-line heights above the collector line, the
 * lowest rules text under ~10. Without boxes there is nothing to judge, so trust the title.
 */
private fun isTitlePosition(title: OcrLine, collector: CollectorInfo): Boolean {
    val t = title.box ?: return true
    val c = collector.box ?: return true
    return c.top - t.bottom > TITLE_MIN_DISTANCE_IN_LINES * c.height
}

private const val TITLE_MIN_DISTANCE_IN_LINES = 20

fun Text.toOcrLines(): List<OcrLine> = textBlocks.flatMap { block ->
    block.lines.map { line ->
        OcrLine(line.text, line.boundingBox?.let { Box(it.left, it.top, it.right, it.bottom) })
    }
}

suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
    addOnCompleteListener { task ->
        val error = task.exception
        when {
            error != null -> cont.resumeWithException(error)
            task.isCanceled -> cont.cancel()
            else -> cont.resume(task.result)
        }
    }
}
