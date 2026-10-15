package com.hawwwran.mtgscanner.recognition

import com.hawwwran.mtgscanner.data.scryfall.ScryfallCard

/**
 * Small print that tells printings of one title apart when there is no collector line.
 * [collectorNumber] is the bare number frames without a set line print after the copyright
 * (2003-2014 "Wizards of the Coast, Inc. 123/249", retro reprints "Wizards of the Coast 415").
 */
data class PrintedDetails(val artist: String?, val copyrightYear: Int?, val collectorNumber: String? = null) {
    val isEmpty: Boolean get() = artist == null && copyrightYear == null && collectorNumber == null

    fun orElse(other: PrintedDetails?): PrintedDetails = PrintedDetails(
        artist ?: other?.artist,
        copyrightYear ?: other?.copyrightYear,
        collectorNumber ?: other?.collectorNumber,
    )

    companion object {
        // "Illus. Tom Kyffin"; OCR turns the I into l or 1 and may drop the dot.
        private val ILLUS = Regex("""(?:^|\s)[Il1|]llus\.?\s+([A-Za-z][A-Za-z.'\- ]{2,40}?)(?:\s*[©@(]|\s{2,}|$)""")
        // "©1996 Wizards of the Coast", "TM & © 2023 Wizards"; the © itself is often lost.
        private val COPYRIGHT_YEAR = Regex("""\b(199[3-9]|20[0-4]\d)\s*Wizards""")
        // Anchored on "Coast": OCR mangles "Wizards" ("Was of the Coast 415") more often, turns
        // the I of "Inc." into l or 1, and drops spaces ("Coast415"). A number running into
        // letters ("4l5") is a misread, not number 4.
        private val NUMBER_AFTER_COPYRIGHT =
            Regex("""\bCoast[,.]?(\s*[Il1|]nc\.?)?[,.]?\s*(\d{1,4})(?:\s*/\s*(\d{1,4}))?(?!\w)""")
        // A lone number next ("Coast 2 2"); a following "2/2" is power/toughness after a real number.
        private val LONE_NUMBER_NEXT = Regex("""^\s*\d{1,2}(?!\d|\s*/)""")
        // The same number when OCR splits it onto a line of its own.
        private val NUMBER_LINE = Regex("""^\s*(\d{1,4})\s*/\s*(\d{1,4})\s*[A-Z]?\s*$""")

        fun from(lines: List<OcrLine>): PrintedDetails {
            val artist = lines.firstNotNullOfOrNull { ILLUS.find(it.text)?.groupValues?.get(1)?.trim() }
            val year = lines.firstNotNullOfOrNull { COPYRIGHT_YEAR.find(it.text)?.groupValues?.get(1)?.toInt() }
            return PrintedDetails(artist, year, collectorNumber(lines))
        }

        private fun collectorNumber(lines: List<OcrLine>): String? {
            val afterCopyright = lines.firstNotNullOfOrNull { line ->
                NUMBER_AFTER_COPYRIGHT.find(line.text)?.let { m ->
                    val (inc, number, total) = m.destructured
                    when {
                        total.isNotEmpty() -> ofTotal(number, total)
                        // 2003-2014 frames ("Inc.") always print the total, and a second number
                        // right after ("Coast 2 2") is power/toughness with the slash lost.
                        inc.isNotEmpty() || LONE_NUMBER_NEXT.containsMatchIn(line.text.substring(m.range.last + 1)) -> null
                        else -> number.trimStart('0').ifEmpty { null }
                    }
                }
            }
            return afterCopyright
                ?: lines.firstNotNullOfOrNull { line -> NUMBER_LINE.find(line.text)?.let { ofTotal(it.groupValues[1], it.groupValues[2]) } }
        }

        /**
         * "number/total". Totals under 20 are power/toughness ("2/2"), which OCR can join to
         * the copyright line or read on its own. The few tiny sets that print a total (From
         * the Vault) lose the hint.
         */
        private fun ofTotal(number: String, total: String): String? {
            val n = number.toInt()
            val t = total.toInt()
            return if (n in 1..t && t >= 20) n.toString() else null
        }
    }
}

/**
 * Small print seen in recent camera frames, per title. One frame rarely reads the tiny
 * credit and copyright lines, but a card held for a second yields several tries. Scoped to
 * one presence epoch (see [ScanVoter.presenceEpoch]), so a previous copy of the same title
 * can't lend its artist to the next one.
 */
class DetailsPool(private val capacity: Int = 30) {
    private val recent = ArrayDeque<Pair<String, PrintedDetails>>()
    private var epoch = 0

    @Synchronized
    fun add(reading: FrameReading, presenceEpoch: Int) {
        if (presenceEpoch < epoch) return
        sync(presenceEpoch)
        val title = reading.name?.name ?: return
        if (reading.details.isEmpty) return
        recent.addLast(title to reading.details)
        while (recent.size > capacity) recent.removeFirst()
    }

    /** The most frequent artist, year and number read alongside [title] in this presence epoch. */
    @Synchronized
    fun hintsFor(title: String, presenceEpoch: Int): PrintedDetails {
        // A resolution that started before the card left asks for its old epoch: nothing pooled
        // now is about that card, and the current card's pool must survive the question.
        if (presenceEpoch < epoch) return PrintedDetails(null, null)
        sync(presenceEpoch)
        val seen = recent.filter { it.first == title }.map { it.second }
        return PrintedDetails(
            seen.mapNotNull { it.artist }.mostFrequent(),
            seen.mapNotNull { it.copyrightYear }.mostFrequent(),
            seen.mapNotNull { it.collectorNumber }.mostFrequent(),
        )
    }

    private fun sync(presenceEpoch: Int) {
        if (presenceEpoch > epoch) {
            recent.clear()
            epoch = presenceEpoch
        }
    }

    private fun <T> List<T>.mostFrequent(): T? = groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
}

/**
 * Picks the most likely printing of a title from its paper printings, for cards read by
 * title alone (pre-2014 frames have no set code). A collector number read from the copyright
 * line decides when one printing carries it and nothing read contradicts that ([byNumber]).
 * Otherwise [choose] weighs the small print: the artist credit is the strong signal (reprints
 * often get new art), then the number (it can match one printing per set, or be a misread),
 * then the copyright year (a set's cards carry the year before or of its release); regular
 * set cards beat promos, then the oldest wins.
 */
object PrintingChooser {

    /**
     * The one printing carrying the number read, unless the artist or year read contradicts it:
     * a misread digit (or power/toughness OCR joined to the copyright line) can name another
     * real printing. Only an artist some other printing has contradicts; a garbled credit
     * matches none. [printings] must be the complete list, or "the one" proves nothing.
     */
    fun byNumber(printings: List<ScryfallCard>, details: PrintedDetails): ScryfallCard? {
        val number = details.collectorNumber ?: return null
        val card = printings.singleOrNull { it.hasNumber(number) } ?: return null
        return card.takeUnless { contradicted(it, printings, details) }
    }

    /**
     * Whether the small print read says [card] isn't the printing in hand: an artist credit that
     * another of [printings] has, or a copyright year that doesn't fit. A garbled credit matches
     * none and says nothing.
     */
    fun contradicted(card: ScryfallCard, printings: List<ScryfallCard>, details: PrintedDetails): Boolean {
        val artist = details.artist
        if (artist != null && card.artist != null && !sameArtist(artist, card.artist) &&
            printings.any { it.artist != null && sameArtist(artist, it.artist) }
        ) {
            return true
        }
        val year = details.copyrightYear
        return year != null && yearFits(card, year) == false
    }

    /** Whether [details] can tell these printings apart at all: a credit, or a number one of them carries. */
    fun informative(printings: List<ScryfallCard>, details: PrintedDetails): Boolean =
        details.artist != null || details.copyrightYear != null ||
            details.collectorNumber?.let { n -> printings.any { it.hasNumber(n) } } == true

    /**
     * [printings] are paper printings (ScryfallClient never returns others). Null when an
     * artist was read but no printing has that artist: the right printing is then missing from
     * the list (or the credit was misread), and picking one anyway would present a guess as a
     * match.
     */
    fun choose(printings: List<ScryfallCard>, details: PrintedDetails): ScryfallCard? {
        val artist = details.artist
        if (artist != null && printings.none { it.artist != null && sameArtist(artist, it.artist) }) return null
        return printings.maxWithOrNull(compareBy<ScryfallCard> { score(it, details) }.thenByDescending { it.releasedAt.orEmpty() })
    }

    private fun score(card: ScryfallCard, details: PrintedDetails): Int {
        var score = 0
        val number = details.collectorNumber
        if (number != null && card.hasNumber(number)) score += 3
        val artist = details.artist
        if (artist != null && card.artist != null) {
            score += if (sameArtist(artist, card.artist)) 4 else -4
        }
        val year = details.copyrightYear
        if (year != null) {
            when (yearFits(card, year)) {
                true -> score += 2
                false -> score -= 2
                null -> Unit
            }
        }
        if (!card.promo) score += 1
        return score
    }

    /** Null when the release date is unknown. */
    private fun yearFits(card: ScryfallCard, year: Int): Boolean? {
        val released = card.releasedAt?.take(4)?.toIntOrNull() ?: return null
        return released - year in 0..1
    }

    private fun ScryfallCard.hasNumber(number: String) = sameCollectorNumber(number, collectorNumber)

    private fun sameArtist(ocr: String, actual: String): Boolean {
        val a = NameMatcher.normalise(ocr)
        val b = NameMatcher.normalise(actual)
        return NameMatcher.boundedLevenshtein(a, b, 2) <= 2
    }
}

/** A number read off a card (leading zeros dropped) against Scryfall's. */
fun sameCollectorNumber(read: String, scryfall: String): Boolean =
    read.trimStart('0').equals(scryfall.trimStart('0'), ignoreCase = true)
