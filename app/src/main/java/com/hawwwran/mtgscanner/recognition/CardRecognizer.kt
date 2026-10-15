package com.hawwwran.mtgscanner.recognition

import android.graphics.Bitmap
import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.hawwwran.mtgscanner.data.scryfall.CardCatalog
import com.hawwwran.mtgscanner.data.scryfall.Printings
import com.hawwwran.mtgscanner.data.scryfall.ScryfallCard
import com.hawwwran.mtgscanner.data.scryfall.ScryfallClient
import com.hawwwran.mtgscanner.data.scryfall.preferredPrinting
import com.hawwwran.mtgscanner.vision.VisualDatabase
import com.hawwwran.mtgscanner.vision.VisualMatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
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

/**
 * [printingRank]: how directly the printing was read. 0 = inferred (picture, small print,
 * Scryfall's default), 1 = a number read without its set (unique among the printings, but a
 * misread digit can land on another), 2 = set + number read. [byPicture]: the picture chose
 * the printing (reliable up to same-scan twins, e.g. a surge foil and its regular printing).
 */
enum class Method(val printingRank: Int = 0, val byPicture: Boolean = false) {
    /** Set + collector number from the bottom line: exact printing. */
    COLLECTOR_LINE(printingRank = 2),

    /** Title + set code (number unreadable): right set, printing chosen by Scryfall. */
    SET_AND_NAME,

    /** The number read found no card, or a different one; title + set decided instead. */
    TITLE_OVER_NUMBER,

    /** Title + the number printed after the copyright (frames without a set line): exact printing. */
    TITLE_AND_NUMBER(printingRank = 1),

    /** Title + picture compared against that card's printings. */
    TITLE_AND_IMAGE(byPicture = true),

    /** Title + small print (artist credit, copyright year, a number several printings share): most likely printing. */
    TITLE_AND_DETAILS,

    /** Title only: right card, printing is Scryfall's default and may differ. */
    NAME_ONLY,

    /** No usable text; the picture alone matched a card in the image database. */
    IMAGE(byPicture = true),
    ;

    /** The printing was read off the card, not inferred. */
    val exactPrinting: Boolean get() = printingRank > 0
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
     * [hints]: small print (artist, year, number) pooled over the frames of the same card. [photo]
     * enables image matching (when the image database is installed) for what text can't pin
     * down: the printing of a title-only read, or a card with no readable text at all.
     */
    suspend fun resolve(reading: FrameReading, hints: PrintedDetails? = null, photo: Bitmap? = null): Resolution {
        val collector = reading.collector
        val ocrName = reading.name
        // Artist and year from this frame first (they only veto or weigh); the number, the
        // hardest read and the one that decides alone, from the majority of the frames pooled,
        // this one included.
        val details = reading.details.orElse(hints).let { d -> hints?.collectorNumber?.let { d.copy(collectorNumber = it) } ?: d }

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
            if (default != null) return printingOf(default, details, photo)
        }
        if (collector?.key == null && ocrName == null) {
            imageMatch(photo, null, details, null)?.let { return Resolution.Found(it.card, Method.IMAGE, nameAgrees = null) }
        }
        return Resolution.NotFound(
            when {
                collector?.key != null -> "No card ${collector.setCode.uppercase()} #${collector.collectorNumber}"
                ocrName != null -> "No card named ${ocrName.name}"
                else -> "No card text recognised"
            },
        )
    }

    /** The printing of a title read: the number by the copyright, the picture, then the small print. */
    private suspend fun printingOf(default: ScryfallCard, details: PrintedDetails, photo: Bitmap?): Resolution.Found =
        coroutineScope {
            // Fetched at most once (a failure isn't retried and timed out again by each step that
            // wants the list). With a number read the list is needed for sure, so the search
            // (network) starts alongside the picture match (CPU); started and then not needed, it
            // would hold the answer until its HTTP call returns, as cancelling can't interrupt it.
            val printings = async(start = CoroutineStart.LAZY) { fetchPrintings(default) }
            try {
                if (details.collectorNumber != null) printings.start()
                val byImage = imageMatch(photo, default, details, printings)
                val byNumber = details.collectorNumber?.let { printings.await()?.takeIf { it.complete } }
                    ?.let { PrintingChooser.byNumber(it.cards, details) }
                // Disagreeing, one of them is wrong: a misread digit lands on another real printing
                // more easily than a crop clearly closer to one scan than to all the others does.
                // A printing without a scan in the database can't win on the picture at all.
                val pictureCanOverrule = byImage != null && byImage.decisive && byNumber != null &&
                    byNumber.id !in byImage.tied && visual.index.value?.hasPrinting(default.name, byNumber.id) == true
                if (byNumber != null && !pictureCanOverrule) {
                    return@coroutineScope Resolution.Found(byNumber, Method.TITLE_AND_NUMBER, nameAgrees = true)
                }
                byImage?.let { return@coroutineScope Resolution.Found(it.card, Method.TITLE_AND_IMAGE, nameAgrees = true) }
                val chosen = if (details.isEmpty) null else printings.await()?.cards
                    ?.takeIf { PrintingChooser.informative(it, details) }
                    ?.let { PrintingChooser.choose(it, details) }
                chosen?.let { Resolution.Found(it, Method.TITLE_AND_DETAILS, nameAgrees = true) }
                    ?: Resolution.Found(default, Method.NAME_ONLY, nameAgrees = true)
            } finally {
                // An unstarted lazy child would keep the scope open forever.
                printings.cancel()
            }
        }

    /**
     * [tied]: ids of the printings the picture couldn't tell from [card] (same-art reprints).
     * [decisive]: the picture beat every other scan of the card clearly.
     */
    private class ImageChoice(val card: ScryfallCard, val tied: Set<String>, val decisive: Boolean)

    /**
     * The card the picture shows, if the image database is present and the match is
     * confident. With [title] (the default printing of a title read, whose [printings] are
     * passed along) it only chooses among that card's printings. Best effort: any failure
     * here returns null so the text-based answer still stands.
     */
    private suspend fun imageMatch(photo: Bitmap?, title: ScryfallCard?, details: PrintedDetails, printings: Deferred<Printings?>?): ImageChoice? {
        val index = visual.index.value ?: return null
        if (photo == null) return null
        val name = title?.name
        if (name != null && index.printingCount(name) <= 1) return null // nothing to choose between
        return try {
            val hit = withContext(Dispatchers.Default) { VisualMatcher(index).match(photo, name) } ?: return null
            Log.d(TAG, "Image match ${hit.setCode}/${hit.collectorNumber} ${hit.name}: ${hit.distance} bits, name margin ${hit.nameMargin}")
            if (!VisualMatcher.isConfident(hit, name)) return null
            val card = if (hit.scryfallId == title?.id) title else scryfall.cardById(hit.scryfallId) ?: return null
            val tied = hit.ties.toSet()
            val decisive = (hit.printingMargin ?: 0) >= VisualMatcher.MIN_PRINTING_MARGIN
            if (tied.size <= 1) return ImageChoice(card, tied, decisive)
            // Same-art reprints tie on the picture; the printed small print and the usual
            // preferences (regular set over promo, oldest first) choose among them.
            val all = if (printings != null) printings.await() else fetchPrintings(card)
            val candidates = all?.cards.orEmpty().filter { it.id in tied }
            // Unreadable or misread small print: still the usual preference.
            val chosen = PrintingChooser.choose(candidates, details) ?: candidates.preferredPrinting()
            ImageChoice(chosen ?: card, tied, decisive)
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
     * answers. Run as a child coroutine, an escaping exception would cancel the whole lookup.
     */
    private suspend fun fetchPrintings(card: ScryfallCard): Printings? {
        val oracleId = card.oracleId ?: return null
        return try {
            scryfall.printings(oracleId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Deliberately wide, like imageMatch: the list only refines an answer already found.
            Log.w(TAG, "Printings of ${card.name} unavailable", e)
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
