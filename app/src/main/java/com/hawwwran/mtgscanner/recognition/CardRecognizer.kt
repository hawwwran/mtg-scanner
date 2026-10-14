package com.hawwwran.mtgscanner.recognition

import android.graphics.Bitmap
import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.hawwwran.mtgscanner.data.scryfall.CardCatalog
import com.hawwwran.mtgscanner.data.scryfall.ScryfallCard
import com.hawwwran.mtgscanner.data.scryfall.ScryfallClient
import com.hawwwran.mtgscanner.vision.VisualDatabase
import com.hawwwran.mtgscanner.vision.VisualMatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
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

    /** Title + picture compared against that card's printings. */
    TITLE_AND_IMAGE,

    /** Title + artist credit / copyright year (old frames): most likely printing. */
    TITLE_AND_DETAILS,

    /** Title only: right card, printing is Scryfall's default and may differ. */
    NAME_ONLY,

    /** No usable text; the picture alone matched a card in the image database. */
    IMAGE,
}

sealed interface Resolution {
    data class Found(val card: ScryfallCard, val method: Method, val nameAgrees: Boolean?) : Resolution
    data class NotFound(val reason: String) : Resolution
}

class CardRecognizer(
    private val catalog: CardCatalog,
    private val scryfall: ScryfallClient,
    private val visual: VisualDatabase,
) {

    val textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    suspend fun read(image: InputImage): FrameReading = interpret(textRecognizer.process(image).await().toOcrLines())

    fun interpret(lines: List<OcrLine>): FrameReading {
        val cat = catalog.catalog.value
        // Without the set list (first launch offline) accept any well-formed code and let the
        // Scryfall lookup reject a bad one.
        val parser = CollectorLineParser { code -> cat?.setCodes?.contains(code) ?: true }
        return FrameReading(lines, parser.parse(lines), cat?.names?.bestMatch(lines))
    }

    /**
     * [hints] adds artist/year small print read in other frames of the same card. [photo]
     * enables image matching (when the image database is installed) for what text can't pin
     * down: the printing of a title-only read, or a card with no readable text at all.
     */
    suspend fun resolve(reading: FrameReading, hints: PrintedDetails? = null, photo: Bitmap? = null): Resolution {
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
                imageMatch(photo, default, details)?.let { return Resolution.Found(it, Method.TITLE_AND_IMAGE, nameAgrees = true) }
                val chosen = if (details.isEmpty) null else chooseByDetails(default, details)
                return chosen?.let { Resolution.Found(it, Method.TITLE_AND_DETAILS, nameAgrees = true) }
                    ?: Resolution.Found(default, Method.NAME_ONLY, nameAgrees = true)
            }
        }
        if (collector?.key == null && ocrName == null) {
            imageMatch(photo, null, reading.details.orElse(hints))?.let { return Resolution.Found(it, Method.IMAGE, nameAgrees = null) }
        }
        return Resolution.NotFound(
            when {
                collector?.key != null -> "No card ${collector.setCode.uppercase()} #${collector.collectorNumber}"
                ocrName != null -> "No card named ${ocrName.name}"
                else -> "No card text recognised"
            },
        )
    }

    /**
     * The card the picture shows, if the image database is present and the match is
     * confident. With [title] (the default printing of a title read) it only chooses among
     * that card's printings. Best effort: any failure here returns null so the text-based
     * answer still stands.
     */
    private suspend fun imageMatch(photo: Bitmap?, title: ScryfallCard?, details: PrintedDetails): ScryfallCard? {
        val index = visual.index.value ?: return null
        if (photo == null) return null
        val name = title?.name
        if (name != null && index.printingCount(name) <= 1) return null // nothing to choose between
        return try {
            val hit = withContext(Dispatchers.Default) { VisualMatcher(index).match(photo, name) } ?: return null
            Log.d(TAG, "Image match ${hit.setCode}/${hit.collectorNumber} ${hit.name}: ${hit.distance} bits, name margin ${hit.nameMargin}")
            if (!VisualMatcher.isConfident(hit, name)) return null
            val card = if (hit.scryfallId == title?.id) title else scryfall.cardById(hit.scryfallId) ?: return null
            if (hit.ties.size <= 1) return card
            // Same-art reprints tie on the picture; the printed small print and the usual
            // preferences (regular set over promo, oldest first) choose among them.
            val tied = hit.ties.toSet()
            val narrow = { printings: List<ScryfallCard> -> printings.filter { it.id in tied } }
            // Unreadable or misread small print: still prefer a regular printing, then the oldest.
            chooseByDetails(card, details, narrow) ?: chooseByDetails(card, PrintedDetails(null, null), narrow) ?: card
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Deliberately wide: image matching is an extra on top of the text result (network,
            // OpenCV and bitmap handling can all fail); any failure must leave that result standing.
            Log.w(TAG, "Image matching failed", e)
            null
        }
    }

    /**
     * Best effort: a failed printings search must not fail a lookup the default printing
     * answers. [narrow] limits the printings considered (e.g. to those the picture allows).
     */
    private suspend fun chooseByDetails(
        default: ScryfallCard,
        details: PrintedDetails,
        narrow: (List<ScryfallCard>) -> List<ScryfallCard> = { it },
    ): ScryfallCard? {
        val oracleId = default.oracleId ?: return null
        return try {
            PrintingChooser.choose(narrow(scryfall.printings(oracleId)), details)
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
