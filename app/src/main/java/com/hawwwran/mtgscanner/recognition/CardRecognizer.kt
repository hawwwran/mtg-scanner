package com.hawwwran.mtgscanner.recognition

import android.graphics.Bitmap
import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.hawwwran.mtgscanner.data.bestEffort
import com.hawwwran.mtgscanner.data.isIoOrDbFailure
import com.hawwwran.mtgscanner.data.scryfall.CardCatalog
import com.hawwwran.mtgscanner.data.scryfall.Catalog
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
import java.io.IOException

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

    /**
     * Enough text that a card is in view, readable or not: an unreadable card still yields
     * scraps of words, an empty table or box floor a stray glyph or none.
     */
    val readsText: Boolean get() = lines.sumOf { line -> line.text.count(Char::isLetter) } >= MIN_TEXT_LETTERS

    private companion object {
        const val MIN_TEXT_LETTERS = 10
    }
}

/**
 * [printingRank]: how directly the printing was read. 0 = inferred (picture, small print,
 * Scryfall's default), 1 = read once and maybe misread (a number without its set, unique
 * among the printings; or set + number off one zoomed strip), so a later read can correct it,
 * 2 = set + number read in the voted frames. [byPicture]: the picture chose
 * the printing (reliable up to same-scan twins, e.g. a surge foil and its regular printing).
 * [byHand]: the user picked the printing on the scan's detail screen.
 */
enum class Method(val printingRank: Int = 0, val byPicture: Boolean = false, val byHand: Boolean = false) {
    /** Set + collector number from the bottom line: exact printing. */
    COLLECTOR_LINE(printingRank = 2),

    /** Title + set code (number unreadable): right set, printing chosen by Scryfall. */
    SET_AND_NAME,

    /**
     * The number read found no card, or a different one; title + set decided instead, with the
     * printing whose number is one character off when only one is.
     */
    TITLE_OVER_NUMBER,

    /** Title + the number printed after the copyright (frames without a set line): exact printing. */
    TITLE_AND_NUMBER(printingRank = 1),

    /**
     * Set + number read off an enlarged strip of the card's bottom-left, naming a printing of the
     * card text and picture found: exact printing, but one read of one strip, so a bottom line
     * the frames read themselves still corrects it.
     */
    ZOOMED_LINE(printingRank = 1),

    /** Title + picture compared against that card's printings. */
    TITLE_AND_IMAGE(byPicture = true),

    /** Title + small print (artist credit, copyright year, a number several printings share): most likely printing. */
    TITLE_AND_DETAILS,

    /** Title only: right card, printing is Scryfall's default and may differ. */
    NAME_ONLY,

    /** No usable text; the picture alone matched a card in the image database. */
    IMAGE(byPicture = true),

    /** Picked by the user: another printing of the card, or another card. */
    MANUAL(byHand = true),

    /** Added by name with the printing the user picked in the edition sheet; no photo. */
    SEARCH(byHand = true),

    /** Added by name with Scryfall's default printing, which may not be the card in hand; no photo. */
    SEARCH_DEFAULT,
    ;

    /** The printing was read off the card or chosen by the user, not inferred. */
    val exactPrinting: Boolean get() = printingRank > 0 || byHand
}

sealed interface Resolution {
    /**
     * [starLine]: the bottom line of the text the card was resolved from, if read with the foil
     * star. [zoomText]: what OCR read off the enlarged bottom-left strip, kept with the scan.
     */
    data class Found(
        val card: ScryfallCard,
        val method: Method,
        val nameAgrees: Boolean?,
        val starLine: StarLine? = null,
        val zoomText: String? = null,
    ) : Resolution
    data class NotFound(val reason: String) : Resolution
}

/** A card the photo may show, with the printings to offer for it (the first shown) and why it is offered. */
data class CardChoice(val name: String, val printings: List<ScryfallCard>, val support: Support)

/** The cards to offer, likeliest first; [crop]: the card cut out of the photo, when asked for and found. */
class Choices(val cards: List<CardChoice>, val crop: Bitmap?)

class CardRecognizer(
    private val catalog: CardCatalog,
    private val scryfall: ScryfallClient,
    private val visual: VisualDatabase,
) {

    val textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    suspend fun read(image: InputImage): FrameReading = interpret(textRecognizer.process(image).ocrLines())

    fun interpret(lines: List<OcrLine>): FrameReading {
        val cat = catalog.catalog.value
        return FrameReading(lines, parser(cat).parse(lines), cat?.names?.bestMatch(lines))
    }

    // Without the set list (first launch offline) accept any well-formed code and let the
    // Scryfall lookup reject a bad one.
    private fun parser(cat: Catalog?) = CollectorLineParser { code -> cat?.setCodes?.contains(code) ?: true }

    /**
     * [hints]: small print (artist, year, number) pooled over the frames of the same card. [photo]
     * enables image matching (when the image database is installed) for what text can't pin
     * down: the printing of a title-only read, a card with no readable text at all, and which
     * card the text belongs to when another card is in view.
     */
    suspend fun resolve(reading: FrameReading, hints: PrintedDetails? = null, photo: Bitmap? = null): Resolution {
        val pictures = photo?.takeIf { visual.index.value != null }?.let { Pictures(it) }
        val scope = scannedCard(reading, pictures)
        if (scope == null || !scope.narrowed) {
            return resolveText(reading, hints, pictures).zoomed(reading, hints, pictures, scope?.card).withStar(reading)
        }
        val title = reading.name?.name
        val titleKept = scope.reading.name?.name == title
        if (!titleKept) Log.d(TAG, "Title $title is another card's; the scanned card reads ${scope.reading.name?.name}")
        // Pooled small print was read over whole frames, the other card's included: kept only when
        // narrowing left this card's title and bottom line as they were (a stray outside line).
        val sameText = titleKept && scope.reading.collector?.key == reading.collector?.key
        val ownHints = hints.takeIf { sameText }
        return narrowedResult(scope, ownHints, pictures, titleChanged = title != null && !titleKept)
            .zoomed(scope.reading, ownHints, pictures, scope.card)
            .withStar(scope.reading)
    }

    /**
     * The cards [photo] may show, likeliest first ([Alternatives]), for the user to pick from
     * when recognition may be wrong: [chosen] (the scan's printing), the card the set line names,
     * every title read (in [reading], and [titles] from earlier frames of the card) and the
     * picture's nearest cards. [withCrop]: the card cut out of the photo too. The cards' details
     * come from Scryfall, whose failures propagate; picture matching is best effort.
     */
    suspend fun alternatives(
        photo: Bitmap,
        reading: FrameReading,
        chosen: CardRef? = null,
        titles: List<NameMatch> = emptyList(),
        withCrop: Boolean = false,
    ): Choices {
        val matcher = catalog.catalog.value?.names
        val read = matcher?.let { withContext(Dispatchers.Default) { it.matches(reading.lines) } }.orEmpty() + titles
        val setLine = reading.collector?.let { c -> c.collectorNumber?.let { byCollector(c, it, reading.name?.name) } }
        val names = (read.map { it.name } + listOfNotNull(setLine?.name, chosen?.name)).distinct()
        val looks = lookalikes(photo, names, withCrop)
        val offered = Alternatives.of(
            chosen,
            setLine?.let { CardRef(it.name, it.id) },
            read,
            looks?.nearest.orEmpty(),
            looks?.printings.orEmpty(),
        )
        val cards = scryfall.cardsById(offered.flatMap { it.printingIds }) + listOfNotNull(setLine).associateBy { it.id }
        val choices = offered.mapNotNull { alt ->
            // A name the picture couldn't place (newer than the image database): Scryfall's printing.
            val printings = alt.printingIds.mapNotNull { cards[it] }.ifEmpty { listOfNotNull(scryfall.cardByName(alt.name, null)) }
                // The scan's printing in its language and the same one in English, listed once.
                .distinctBy { it.set to it.collectorNumber }
            if (printings.isEmpty()) null else CardChoice(alt.name, printings, alt.support)
        }
        return Choices(choices, looks?.crop)
    }

    /**
     * How many bits the card in [photo] is nearer printing [to] than printing [from], both of
     * [name] (set and collector number each). Null when the picture can't tell: no image
     * database, no card found or placed, a printing the database lacks, or a failure.
     */
    suspend fun pictureGap(photo: Bitmap, name: String, from: Pair<String, String>, to: Pair<String, String>): Int? {
        val index = visual.index.value ?: return null
        val printings = try {
            withContext(Dispatchers.Default) { VisualMatcher(index).printingsOf(photo, name) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Deliberately wide, like pictureOf: without a verdict the text's rules decide.
            Log.w(TAG, "Picture check failed", e)
            null
        } ?: return null
        if (printings.first().distance > VisualMatcher.MAX_DISTANCE) return null
        fun distanceTo(p: Pair<String, String>) =
            printings.firstOrNull { it.setCode == p.first && sameCollectorNumber(it.collectorNumber, p.second) }?.distance
        val gap = (distanceTo(from) ?: return null) - (distanceTo(to) ?: return null)
        Log.d(TAG, "Picture of $name: ${to.first}/${to.second} nearer than ${from.first}/${from.second} by $gap bits")
        return gap
    }

    /** Best effort, like [pictureOf]: null without the image database or on failure, and the text's cards still stand. */
    private suspend fun lookalikes(photo: Bitmap, names: List<String>, withCrop: Boolean): VisualMatcher.Lookalikes? {
        val index = visual.index.value ?: return null
        return try {
            withContext(Dispatchers.Default) { VisualMatcher(index).lookalikes(photo, names, NEAREST_NAMES, withCrop) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Deliberately wide: OpenCV and bitmap handling can fail in many ways.
            Log.w(TAG, "Lookalikes failed", e)
            null
        }
    }

    private suspend fun narrowedResult(scope: Scope, hints: PrintedDetails?, pictures: Pictures?, titleChanged: Boolean): Resolution {
        val result = resolveText(scope.reading, hints, pictures)
        if (result !is Resolution.Found || !result.card.isNamed(scope.card.name)) {
            // The scanned card's own text, narrowed by the picture, names another card or none:
            // a misread on it (a digit of the set line), and the picture is the better witness.
            Log.d(TAG, "Narrowed text gives ${(result as? Resolution.Found)?.card?.name}; picture shows ${scope.card.name}")
            // Without the number read, which is likely the misread itself.
            val details = scope.reading.details.copy(collectorNumber = null)
            scryfall.cardByName(scope.card.name, null)?.let { return printingOf(it, details, pictures).copy(nameAgrees = false) }
        }
        // The title the frame read first was another card's: worth a look.
        return if (result is Resolution.Found && titleChanged) result.copy(nameAgrees = false) else result
    }

    /** A picture match outcome: [hit] null when no card was confidently found. */
    private class Matched(val hit: VisualHit?)

    /**
     * The picture matches made on one photo during one resolve, by restriction (card name, set),
     * so no step repeats another's; a match that found nothing is remembered too, one that failed
     * (memory, OpenCV) isn't. A match to a wider question answers a narrower one its hit fits:
     * the best of a set of cards is the best of any subset holding it. Not for concurrent use.
     */
    private inner class Pictures(val photo: Bitmap) {
        private val made = HashMap<Pair<String?, String?>, VisualHit?>()

        /** [reuse] false: only this very question's own match (another quad may win it). */
        suspend fun of(name: String?, set: String? = null, reuse: Boolean = true): VisualHit? {
            val key = name to set
            if (key in made) return made[key]
            if (reuse) wider(name, set)?.let { return it }
            val matched = pictureOf(photo, name, set) ?: return null
            made[key] = matched.hit
            return matched.hit
        }

        private fun wider(name: String?, set: String?): VisualHit? {
            if (name == null) return null
            val fits = { hit: VisualHit -> hit.name == name && (set == null || hit.setCode == set) }
            return made[null to null]?.takeIf(fits) ?: set?.let { made[name to null]?.takeIf(fits) }
        }
    }

    /**
     * The bottom line zoom where it can still add something: the printing (and its star) when it
     * wasn't read off the card. Runs after the text's lookups, reusing their picture match.
     * (Zooming exact reads to settle a "*" separator was tried: the strip read Rocco's foil star
     * as "*" once and not at all once, so it cost many cards a match for no star.)
     */
    private suspend fun Resolution.zoomed(reading: FrameReading, hints: PrintedDetails?, pictures: Pictures?, known: VisualHit?): Resolution {
        if (this !is Resolution.Found || method.byHand || method.printingRank >= Method.ZOOMED_LINE.printingRank) return this
        val lines = zoom(pictures, known, card.name) ?: return this
        return refinedBy(lines, reading, hints)
    }

    /**
     * OCR of the card's bottom-left strip, enlarged and straightened: at the usual scanning
     * distance that line is about 1 % of the frame, too small for OCR (docs/plans/bottom-line-zoom.md).
     * Needs the picture to say where the card is: [known], or a match restricted to [name], the
     * card resolved. Best effort: null when nothing was read or anything failed.
     */
    private suspend fun zoom(pictures: Pictures?, known: VisualHit?, name: String): List<OcrLine>? {
        if (pictures == null) return null
        val hit = known ?: pictures.of(name) ?: return null
        val outline = hit.outline ?: return null
        val lines = try {
            // The strip goes to OCR in the block that made it, its recycling hooked to the task:
            // a result handed back across the dispatcher switch can be dropped on cancellation.
            val task = withContext(Dispatchers.Default) {
                val strip = VisualMatcher.bottomLeftStrip(pictures.photo, outline, hit.upsideDown) ?: return@withContext null
                try {
                    textRecognizer.process(InputImage.fromBitmap(strip, 0)).also { t -> t.addOnCompleteListener { strip.recycle() } }
                } catch (e: Exception) {
                    strip.recycle()
                    throw e
                }
            } ?: return null
            task.ocrLines()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Deliberately wide, like pictureOf: OpenCV, bitmaps and ML Kit can fail many ways,
            // and the frame's own read stands without the strip.
            Log.w(TAG, "Bottom line zoom failed", e)
            return null
        }
        return lines.takeIf { it.isNotEmpty() }
    }

    private suspend fun Task<Text>.ocrLines(): List<OcrLine> = await().toOcrLines()

    /**
     * Evidence, not the answer: the card stays the one text and picture found. The strip is read
     * against that card's printings ([ZoomedLine]), only in the set the frames read if they read
     * one; a printing it pins must pass the small print's veto (PrintingChooser.contradicted), and
     * its star counts for that printing. Without a complete list of the candidates (offline, rate
     * limited, a basic land's printings in no set read) the strip can only confirm the card's own
     * printing, by its exact number.
     */
    private suspend fun Resolution.Found.refinedBy(lines: List<OcrLine>, reading: FrameReading, hints: PrintedDetails?): Resolution {
        val noted = copy(zoomText = lines.joinToString("\n") { it.text })
        if (!ZoomedLine.mayHoldSetLine(lines)) {
            Log.d(TAG, "Bottom line zoom: no set line")
            return noted
        }
        val frameSets = reading.collector?.setCode?.let { listOf(it, "t$it") }
        val complete = if (frameSets == null) fetchPrintings(card)?.takeIf { it.complete }?.cards else printingsIn(card, frameSets)
        val candidates = complete ?: listOf(card).filter { frameSets == null || it.set in frameSets }
        val read = ZoomedLine.read(lines, candidates, maxOff = if (complete == null) 0 else 1)
        val pinned = read?.printing?.takeUnless { PrintingChooser.contradicted(it, candidates, reading.details.orElse(hints)) }
        Log.d(TAG, "Bottom line zoom: ${read?.set?.uppercase() ?: "no set line of ${card.name}"} ${pinned?.collectorNumber ?: "(no printing)"}${if (read?.star == true) " ★" else ""}")
        if (read == null || pinned == null) return noted
        val star = StarLine(pinned.set, pinned.collectorNumber).takeIf { read.star }
        val samePrinting = pinned.set == card.set && pinned.collectorNumber == card.collectorNumber
        // The physical card's language, when Scryfall has the printing in it.
        val printing = if (samePrinting && read.lang == card.lang) {
            card
        } else if (read.lang == pinned.lang) {
            pinned
        } else {
            bestEffort { scryfall.cardByCollector(pinned.set, pinned.collectorNumber, read.lang) } ?: pinned
        }
        return noted.copy(card = printing, method = Method.ZOOMED_LINE, starLine = star)
    }

    /**
     * The star line read with the text the card was resolved from (narrowed or not). Whether it
     * is the card's own (a title can win over another card's bottom line) is up to [StarLine.isOf].
     */
    private fun Resolution.withStar(reading: FrameReading): Resolution =
        if (this is Resolution.Found) copy(starLine = reading.collector?.starLine ?: starLine) else this

    /** [pictures]: picture matching on the frame, when it has a photo and the image database is there. */
    private suspend fun resolveText(reading: FrameReading, hints: PrintedDetails?, pictures: Pictures?): Resolution {
        val collector = reading.collector
        val ocrName = reading.name
        // Artist and year from this frame first (they only veto or weigh); the number, the
        // hardest read and the one that decides alone, from the majority of the frames pooled,
        // this one included.
        val details = reading.details.orElse(hints).let { d -> hints?.collectorNumber?.let { d.copy(collectorNumber = it) } ?: d }

        val number = collector?.collectorNumber
        if (collector != null && number != null) {
            val card = byCollector(collector, number, ocrName?.name)
            if (card != null) {
                val agrees = ocrName?.let { card.isNamed(it.name) }
                // A misread digit can land on a real but different card. Trust an exact
                // title read over it when the title is also in that set, but only a line that
                // sits where the title bar is: rules and flavor text near the bottom can hold
                // other card names too.
                if (agrees == false && ocrName.exact && isTitlePosition(ocrName.line, collector)) {
                    titleInSet(ocrName.name, collector.setCode, Method.TITLE_OVER_NUMBER, details, pictures)?.let { return it }
                    titleNearLine(ocrName.name, collector, number)?.let { return it }
                }
                if (agrees == false) {
                    Log.d(TAG, "${collector.key} is ${card.name}, the title reads ${ocrName.name} (exact ${ocrName.exact}, " +
                        "title position ${isTitlePosition(ocrName.line, collector)})")
                }
                return Resolution.Found(card, Method.COLLECTOR_LINE, agrees)
            }
        }
        if (ocrName != null) {
            // An emblem shares its set with its planeswalker, whose name is its title: the set+name
            // lookups below would find the planeswalker.
            if (reading.isEmblem) {
                emblemOf(ocrName.name, collector?.setCode)?.let { return printingOf(it, details, pictures) }
            }
            if (collector != null) {
                // Reaching here with a number means it found no card.
                if (number != null) nearNumber(ocrName.name, collector, number)?.let { return it }
                val method = if (number != null) Method.TITLE_OVER_NUMBER else Method.SET_AND_NAME
                titleInSet(ocrName.name, collector.setCode, method, details, pictures)?.let { return it }
            }
            val default = scryfall.cardByName(ocrName.name, null)
            if (default != null) return printingOf(default, details, pictures)
        }
        if (collector?.key == null && ocrName == null) {
            imageMatch(pictures, null, details, null)?.let { return Resolution.Found(it.card, Method.IMAGE, nameAgrees = null) }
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
     * The title's printing a collector line naming another card was read off, when the title
     * isn't in the set read: the set misread by a letter (Gut Shot's MM2 117 read as MH2 187,
     * Breathless Knight), or the number printed under a set Scryfall files apart (an FNM promo
     * prints "FNM", Scryfall has Hordeling Outburst's under F15; FNM 3 is Longbow Archer).
     * Only one printing so close: anything vaguer leaves the line as read, and so does a failed
     * lookup (the line's card is an answer already).
     */
    private suspend fun titleNearLine(title: String, collector: CollectorInfo, number: String): Resolution.Found? {
        val default = try {
            scryfall.cardByName(title, null)
        } catch (e: IOException) {
            Log.w(TAG, "$title unavailable", e)
            null
        } ?: return null
        val printings = fetchPrintings(default)?.cards ?: return null
        val sameNumber = { p: ScryfallCard -> p.collectorNumber.trimStart('0') == number.trimStart('0') }
        val nearSet = { p: ScryfallCard -> NameMatcher.boundedLevenshtein(p.set, collector.scryfallSet, 1) <= 1 }
        val card = printings.singleOrNull { sameNumber(it) && nearSet(it) }
            ?: printings.singleOrNull { sameNumber(it) && it.promo }
            ?: printings.singleOrNull(nearSet)
            ?: return null
        Log.d(TAG, "${collector.key} read as ${card.set}/${card.collectorNumber}, the title's printing nearest to it")
        return Resolution.Found(card, Method.TITLE_OVER_NUMBER, nameAgrees = true)
    }

    /**
     * The title's printing in the set read whose number is nearest the number read, which found
     * no card: OCR read LTR Forest's "L 0280" as "L9280", and the set's default Forest, a
     * foil-only surge foil with the same picture, took its place. Only a printing uniquely
     * closest ([ZoomedLine.closest]); a number further off is left to the title and picture.
     */
    private suspend fun nearNumber(title: String, collector: CollectorInfo, number: String): Resolution.Found? {
        val inSet = scryfall.cardByName(title, collector.setCode) ?: return null
        val printings = printingsIn(inSet, listOf(collector.setCode, collector.scryfallSet).distinct()) ?: return null
        val card = ZoomedLine.closest(number, printings, maxOff = 1) ?: return null
        Log.d(TAG, "${collector.key} read as ${card.set}/${card.collectorNumber}, the nearest number of the title's in the set")
        return Resolution.Found(card, Method.TITLE_OVER_NUMBER, nameAgrees = true)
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
        pictures: Pictures?,
    ): Resolution.Found? {
        val inSet = scryfall.cardByName(title, set) ?: return null
        val shown = imageMatch(pictures, inSet, details, null, set = inSet.set)?.card ?: return Resolution.Found(inSet, method, nameAgrees = true)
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

    private suspend fun scannedCard(reading: FrameReading, pictures: Pictures?): Scope? {
        if (pictures == null || !mayShowAnotherCard(reading)) return null
        val photo = pictures.photo
        var card = pictures.of(null) ?: return null
        val title = reading.name
        if (title != null && !card.covers(title.line.box)) {
            // A card behind overlaps the front one; cards side by side don't.
            // Its own search: the unrestricted match may be this very card's other copy.
            val titleCard = pictures.of(title.name, reuse = false)?.takeIf { it.covers(title.line.box) && it.apartFrom(card) }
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
    private suspend fun byCollector(collector: CollectorInfo, number: String, title: String?): ScryfallCard? {
        var first: ScryfallCard? = null
        for (set in listOf(collector.scryfallSet, collector.setCode).distinct()) {
            val card = scryfall.cardByCollector(set, number, collector.lang) ?: continue
            if (title == null || card.isNamed(title)) return card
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
     * [set] if that's given too), with its outline: [Matched.hit] null when there is none. Null
     * when matching failed (memory, OpenCV): the text read then stands, and a retry may work.
     */
    private suspend fun pictureOf(photo: Bitmap, name: String?, set: String? = null): Matched? {
        val index = visual.index.value ?: return Matched(null)
        return try {
            val hit = withContext(Dispatchers.Default) { VisualMatcher(index).match(photo, name, set) } ?: return Matched(null)
            Log.d(TAG, "Image match ${hit.setCode}/${hit.collectorNumber} ${hit.name}: ${hit.distance} bits, name margin ${hit.nameMargin}")
            Matched(hit.takeIf { VisualMatcher.isConfident(it, name) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Deliberately wide, like imageMatch: the picture only arbitrates between text reads.
            Log.w(TAG, "Image matching failed", e)
            null
        }
    }

    /** The printing of a title read: the number by the copyright, the picture, then the small print. */
    private suspend fun printingOf(default: ScryfallCard, details: PrintedDetails, pictures: Pictures?): Resolution.Found =
        coroutineScope {
            // Fetched at most once (a failure isn't retried and timed out again by each step that
            // wants the list). With a number read the list is needed for sure, so the search
            // (network) starts alongside the picture match (CPU); started and then not needed, it
            // would hold the answer until its HTTP call returns, as cancelling can't interrupt it.
            val printings = async(start = CoroutineStart.LAZY) { fetchPrintings(default) }
            try {
                if (details.collectorNumber != null) printings.start()
                val byImage = imageMatch(pictures, default, details, printings)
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
     * passed along) it only chooses among that card's printings, in [set] if given. Best effort:
     * any failure here returns null so the text-based answer still stands.
     */
    private suspend fun imageMatch(
        pictures: Pictures?,
        title: ScryfallCard?,
        details: PrintedDetails,
        printings: Deferred<Printings?>?,
        set: String? = null,
    ): ImageChoice? {
        val index = visual.index.value ?: return null
        if (pictures == null) return null
        val name = title?.name
        if (name != null && index.printingCount(name, set) <= 1) return null // nothing to choose between
        return try {
            val hit = pictures.of(name, set) ?: return null
            val card = if (hit.scryfallId == title?.id) title else scryfall.cardById(hit.scryfallId) ?: return null
            // A match reused from a wider question tied across all sets.
            val tied = (if (set != null) index.tiesIn(hit, set) else hit.ties).toSet()
            if (tied.size <= 1) return ImageChoice(card, tied)
            // Same-art reprints tie on the picture; the printed small print and the usual
            // preferences (regular set over promo, oldest first) choose among them.
            val all = if (printings != null) printings.await() else fetchPrintings(card)
            var candidates = all?.cards.orEmpty().filter { it.id in tied }
            // A basic land's list is cut off before its recent sets: LTR's Forest 280 was missing,
            // and the hit, its surge foil 721, stood.
            if (candidates.size < tied.size) {
                printingsIn(card, index.setsOf(card.name, tied))?.let { inSets -> candidates = inSets.filter { it.id in tied } }
            }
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

    /**
     * [card]'s printings in [sets], all of them: from its whole list when that is complete, else
     * a search of those sets alone (a basic land's list is cut off). Null when unavailable.
     */
    private suspend fun printingsIn(card: ScryfallCard, sets: List<String>): List<ScryfallCard>? {
        fetchPrintings(card)?.takeIf { it.complete }?.let { all -> return all.cards.filter { it.set in sets } }
        val oracleId = card.oracleId ?: return null
        return try {
            scryfall.printingsIn(oracleId, sets).takeIf { it.complete }?.cards
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Deliberately wide, like fetchPrintings.
            Log.w(TAG, "Printings of ${card.name} in $sets unavailable", e)
            null
        }
    }

    private companion object {
        const val TAG = "CardRecognizer"

        /** Picture lookalikes to offer besides the text's cards. */
        const val NEAREST_NAMES = 5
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
