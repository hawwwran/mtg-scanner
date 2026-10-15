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
import com.hawwwran.mtgscanner.vision.VisualHit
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
import kotlin.math.hypot

/** Everything recognition got out of one image, before any network lookup. */
data class FrameReading(
    val lines: List<OcrLine>,
    val collector: CollectorInfo?,
    val name: NameMatch?,
    val details: PrintedDetails = PrintedDetails.from(lines),
) {
    val observation: Observation get() = Observation(collector?.key, name?.name)

    /**
     * An emblem card: its type line reads "Emblem" (or "Emblem — Chandra") and its title is its
     * planeswalker's name. A planeswalker's own rules text says "...you get an emblem." in lower case.
     */
    val isEmblem: Boolean get() = lines.any { it.text.trim().let { t -> t == "Emblem" || t.startsWith("Emblem ") } }
    val ocrText: String get() = lines.joinToString("\n") { it.text }
}

/**
 * [printingRank]: how directly the printing was read. 0 = inferred (picture, small print,
 * Scryfall's default), 1 = a number read without its set (unique among the printings, but a
 * misread digit can land on another), 2 = set + number read. [byPicture]: the picture chose
 * the printing (reliable up to same-scan twins, e.g. a surge foil and its regular printing).
 * [byHand]: the user picked the printing on the scan's detail screen.
 */
enum class Method(val printingRank: Int = 0, val byPicture: Boolean = false, val byHand: Boolean = false) {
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

    /** Picked by the user from the card's printings. */
    MANUAL(byHand = true),
    ;

    /** The printing was read off the card or chosen by the user, not inferred. */
    val exactPrinting: Boolean get() = printingRank > 0 || byHand
}

sealed interface Resolution {
    /** [starLine]: the bottom line of the text the card was resolved from, if read with the foil star. */
    data class Found(val card: ScryfallCard, val method: Method, val nameAgrees: Boolean?, val starLine: StarLine? = null) : Resolution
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
     * down: the printing of a title-only read, a card with no readable text at all, and which
     * card the text belongs to when another card is in view.
     */
    suspend fun resolve(reading: FrameReading, hints: PrintedDetails? = null, photo: Bitmap? = null): Resolution {
        val scope = scannedCard(reading, photo)
        if (scope == null || !scope.narrowed) return resolveText(reading, hints, photo, seen = scope?.card).withStar(reading)
        val title = reading.name?.name
        val titleKept = scope.reading.name?.name == title
        if (!titleKept) Log.d(TAG, "Title $title is another card's; the scanned card reads ${scope.reading.name?.name}")
        // Pooled small print was read over whole frames, the other card's included: kept only when
        // narrowing left this card's title and bottom line as they were (a stray outside line).
        val sameText = titleKept && scope.reading.collector?.key == reading.collector?.key
        val result = resolveText(scope.reading, hints.takeIf { sameText }, photo, seen = scope.card)
        if (result !is Resolution.Found || !result.card.isNamed(scope.card.name)) {
            // The scanned card's own text, narrowed by the picture, names another card or none:
            // a misread on it (a digit of the set line), and the picture is the better witness.
            Log.d(TAG, "Narrowed text gives ${(result as? Resolution.Found)?.card?.name}; picture shows ${scope.card.name}")
            // Without the number read, which is likely the misread itself.
            val details = scope.reading.details.copy(collectorNumber = null)
            scryfall.cardByName(scope.card.name, null)?.let { return printingOf(it, details, photo, scope.card).copy(nameAgrees = false).withStar(scope.reading) }
        }
        // The title the frame read first was another card's: worth a look.
        val flagged = if (result is Resolution.Found && title != null && !titleKept) result.copy(nameAgrees = false) else result
        return flagged.withStar(scope.reading)
    }

    /**
     * The star line read with the text the card was resolved from (narrowed or not). Whether it
     * is the card's own (a title can win over another card's bottom line) is up to [StarLine.isOf].
     */
    private fun Resolution.withStar(reading: FrameReading): Resolution =
        if (this is Resolution.Found) copy(starLine = reading.collector?.starLine) else this

    /** [seen]: what the picture already showed of this card, when it was matched on the same photo. */
    private suspend fun resolveText(reading: FrameReading, hints: PrintedDetails?, photo: Bitmap?, seen: VisualHit? = null): Resolution {
        val collector = reading.collector
        val ocrName = reading.name
        // Artist and year from this frame first (they only veto or weigh); the number, the
        // hardest read and the one that decides alone, from the majority of the frames pooled,
        // this one included.
        val details = reading.details.orElse(hints).let { d -> hints?.collectorNumber?.let { d.copy(collectorNumber = it) } ?: d }

        val number = collector?.collectorNumber
        if (collector != null && number != null) {
            val card = byCollector(collector, number, ocrName)
            if (card != null) {
                val agrees = ocrName?.let { card.isNamed(it.name) }
                // A misread digit can land on a real but different card. Trust an exact
                // title read over it when the title is also in that set, but only a line that
                // sits where the title bar is: rules and flavor text near the bottom can hold
                // other card names too.
                if (agrees == false && ocrName.exact && isTitlePosition(ocrName.line, collector)) {
                    titleInSet(ocrName.name, collector.setCode, Method.TITLE_OVER_NUMBER, details, photo, seen)?.let { return it }
                }
                return Resolution.Found(card, Method.COLLECTOR_LINE, agrees)
            }
        }
        if (ocrName != null) {
            // An emblem shares its set with its planeswalker, whose name is its title: the set+name
            // lookups below would find the planeswalker.
            if (reading.isEmblem) {
                emblemOf(ocrName.name, collector?.setCode)?.let { return printingOf(it, details, photo) }
            }
            if (collector != null) {
                // Reaching here with a number means it found no card.
                val method = if (number != null) Method.TITLE_OVER_NUMBER else Method.SET_AND_NAME
                titleInSet(ocrName.name, collector.setCode, method, details, photo, seen)?.let { return it }
            }
            val default = scryfall.cardByName(ocrName.name, null)
            if (default != null) return printingOf(default, details, photo, seen)
        }
        if (collector?.key == null && ocrName == null) {
            imageMatch(photo, null, details, null)?.let { return Resolution.Found(it.card, Method.IMAGE, nameAgrees = null) }
        }
        return Resolution.NotFound(
            when {
                collector?.key != null -> "No card ${collector.scryfallSet.uppercase()} #${collector.collectorNumber}"
                ocrName != null -> "No card named ${ocrName.name}"
                else -> "No card text recognised"
            },
        )
    }

    /**
     * The title's printing in [set]. A set can hold several (showcase, borderless frames) and
     * Scryfall's pick is its default, so the picture chooses among the set's when it can.
     */
    private suspend fun titleInSet(
        title: String,
        set: String,
        method: Method,
        details: PrintedDetails,
        photo: Bitmap?,
        seen: VisualHit?,
    ): Resolution.Found? {
        val inSet = scryfall.cardByName(title, set) ?: return null
        val shown = imageMatch(photo, inSet, details, null, set = inSet.set, seen = seen)?.card ?: return Resolution.Found(inSet, method, nameAgrees = true)
        // A number that named another card stays on record: the title won over it, worth a look.
        return Resolution.Found(shown, if (method == Method.SET_AND_NAME) Method.TITLE_AND_IMAGE else method, nameAgrees = true)
    }

    /**
     * When another card's text can be in view (the frame reads two card names, or the
     * title and the bottom line name different cards), the frame's text narrowed to the card the
     * picture confidently shows, re-read ([Scope.narrowed] false when that changes nothing; the
     * match still spares matching the photo again). Null when it can't be told. Every
     * path of [resolveText] then sees one card's text: title, set line, small print.
     *
     * The title read can lie outside the card the picture matched: on a card behind it (mostly
     * hidden, so the picture can't match it), or on a whole card beside it (a binder page) that
     * the picture simply matched less well. If the title's own card is matched as a whole too,
     * the one nearer the middle of the frame is the one being scanned.
     */
    private class Scope(val reading: FrameReading, val card: VisualHit, val narrowed: Boolean)

    private suspend fun scannedCard(reading: FrameReading, photo: Bitmap?): Scope? {
        if (photo == null || visual.index.value == null || !mayShowAnotherCard(reading)) return null
        var card = pictureOf(photo, null) ?: return null
        val title = reading.name
        if (title != null && !card.covers(title.line.box)) {
            // A card behind overlaps the front one; cards side by side don't.
            val titleCard = pictureOf(photo, title.name)?.takeIf { it.covers(title.line.box) && it.apartFrom(card) }
            if (titleCard != null && titleCard.offCentre(photo) < card.offCentre(photo)) card = titleCard
        }
        // The scanned card is the one the camera points at. A matched card off to the side means
        // the middle one couldn't be matched (newer than the database, glare): the text decides.
        if (!card.covers(photo.width / 2.0, photo.height / 2.0)) return null
        val lines = reading.lines.filter { card.covers(it.box) }
        if (lines.size == reading.lines.size) return Scope(reading, card, narrowed = false)
        return Scope(withContext(Dispatchers.Default) { interpret(lines) }, card, narrowed = true)
    }

    /**
     * The card a bottom line names. Tokens (T) and emblems (E) live in the set's token set, but
     * Secret Lair keeps its own and a rarity letter can be misread: the other set is tried too,
     * and the one agreeing with the title wins.
     */
    private suspend fun byCollector(collector: CollectorInfo, number: String, title: NameMatch?): ScryfallCard? {
        var first: ScryfallCard? = null
        for (set in listOf(collector.scryfallSet, collector.setCode).distinct()) {
            val card = scryfall.cardByCollector(set, number, collector.lang) ?: continue
            if (title == null || card.isNamed(title.name)) return card
            if (first == null) first = card
        }
        return first
    }

    /**
     * Scryfall names an emblem "<planeswalker> Emblem" (the name catalog doesn't list it); a
     * double-faced planeswalker's emblem takes one face's name. Emblems live in the set's token
     * set when the set line was read.
     */
    private suspend fun emblemOf(title: String, set: String?): ScryfallCard? =
        title.split(" // ").firstNotNullOfOrNull { face ->
            (set?.let { scryfall.cardByName("$face Emblem", "t$it") } ?: scryfall.cardByName("$face Emblem", null))
                ?.takeIf { it.layout == "emblem" }
        }

    private suspend fun mayShowAnotherCard(reading: FrameReading): Boolean {
        val matcher = catalog.catalog.value?.names ?: return false
        // Fuzzy too: the scanned card's own title is often the misread one ("Black Lorus").
        if (withContext(Dispatchers.Default) { matcher.names(reading.lines) }.size >= 2) return true
        val collector = reading.collector
        val title = reading.name ?: return false
        val number = collector?.collectorNumber ?: return false
        // Cached: resolveText asks for the same card.
        return scryfall.cardByCollector(collector.scryfallSet, number, collector.lang)?.isNamed(title.name) == false
    }

    private fun VisualHit.covers(box: Box?): Boolean = box == null || covers(box.centerX.toDouble(), box.centerY.toDouble())

    private fun VisualHit.centre(): Pair<Double, Double>? {
        val o = outline ?: return null
        return (0 until 4).sumOf { o[2 * it] } / 4 to (0 until 4).sumOf { o[2 * it + 1] } / 4
    }

    private fun VisualHit.offCentre(photo: Bitmap): Double {
        val (x, y) = centre() ?: return Double.MAX_VALUE
        return hypot(x - photo.width / 2.0, y - photo.height / 2.0)
    }

    /** Neither card's middle lies on the other. */
    private fun VisualHit.apartFrom(other: VisualHit): Boolean {
        val (x, y) = centre() ?: return false
        val (ox, oy) = other.centre() ?: return false
        return !other.covers(x, y) && !covers(ox, oy)
    }

    /**
     * The card the picture confidently shows (restricted to [name]'s printings when given, in
     * [set] if that's given too), with its outline. Null otherwise, also on any failure: the text
     * read then stands.
     */
    private suspend fun pictureOf(photo: Bitmap, name: String?, set: String? = null): VisualHit? {
        val index = visual.index.value ?: return null
        return try {
            val hit = withContext(Dispatchers.Default) { VisualMatcher(index).match(photo, name, set) } ?: return null
            Log.d(TAG, "Image match ${hit.setCode}/${hit.collectorNumber} ${hit.name}: ${hit.distance} bits, name margin ${hit.nameMargin}")
            hit.takeIf { VisualMatcher.isConfident(it, name) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Deliberately wide, like imageMatch: the picture only arbitrates between text reads.
            Log.w(TAG, "Image matching failed", e)
            null
        }
    }

    /** The printing of a title read: the number by the copyright, the picture, then the small print. */
    private suspend fun printingOf(default: ScryfallCard, details: PrintedDetails, photo: Bitmap?, seen: VisualHit? = null): Resolution.Found =
        coroutineScope {
            // Fetched at most once (a failure isn't retried and timed out again by each step that
            // wants the list). With a number read the list is needed for sure, so the search
            // (network) starts alongside the picture match (CPU); started and then not needed, it
            // would hold the answer until its HTTP call returns, as cancelling can't interrupt it.
            val printings = async(start = CoroutineStart.LAZY) { fetchPrintings(default) }
            try {
                if (details.collectorNumber != null) printings.start()
                val byImage = imageMatch(photo, default, details, printings, seen = seen)
                val byNumber = details.collectorNumber?.let { printings.await()?.takeIf { it.complete } }
                    ?.let { PrintingChooser.byNumber(it.cards, details) }
                // A number read off the card beats a picture's similarity. A picture "decisive"
                // enough to overrule it was tried: aligning the crop toward one printing inflates
                // its lead, so no margin measured that way was trustworthy.
                if (byNumber != null) {
                    if (byImage != null && byNumber.id !in byImage.tied) {
                        Log.d(TAG, "Number says ${byNumber.set}/${byNumber.collectorNumber}, picture ${byImage.card.set}/${byImage.card.collectorNumber}")
                    }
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

    /** [tied]: ids of the printings the picture couldn't tell from [card] (same-art reprints). */
    private class ImageChoice(val card: ScryfallCard, val tied: Set<String>)

    /**
     * The card the picture shows, if the image database is present and the match is
     * confident. With [title] (the default printing of a title read, whose [printings] are
     * passed along) it only chooses among that card's printings, in [set] if given. [seen]: a
     * confident match already made on this photo, used when it fits instead of matching again.
     * Best effort: any failure here returns null so the text-based answer still stands.
     */
    private suspend fun imageMatch(
        photo: Bitmap?,
        title: ScryfallCard?,
        details: PrintedDetails,
        printings: Deferred<Printings?>?,
        set: String? = null,
        seen: VisualHit? = null,
    ): ImageChoice? {
        val index = visual.index.value ?: return null
        if (photo == null) return null
        val name = title?.name
        if (name != null && index.printingCount(name, set) <= 1) return null // nothing to choose between
        return try {
            // The best of all entries, when it is in the subset, is the best of the subset too.
            val hit = seen?.takeIf { it.name == name && (set == null || it.setCode == set) } ?: pictureOf(photo, name, set) ?: return null
            val card = if (hit.scryfallId == title?.id) title else scryfall.cardById(hit.scryfallId) ?: return null
            // A match reused from the whole photo tied across all sets.
            val tied = (if (set != null && hit === seen) index.tiesIn(hit, set) else hit.ties).toSet()
            if (tied.size <= 1) return ImageChoice(card, tied)
            // Same-art reprints tie on the picture; the printed small print and the usual
            // preferences (regular set over promo, oldest first) choose among them.
            val all = if (printings != null) printings.await() else fetchPrintings(card)
            val candidates = all?.cards.orEmpty().filter { it.id in tied }
            // Unreadable or misread small print: still the usual preference.
            val chosen = PrintingChooser.choose(candidates, details) ?: candidates.preferredPrinting()
            ImageChoice(chosen ?: card, tied)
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
