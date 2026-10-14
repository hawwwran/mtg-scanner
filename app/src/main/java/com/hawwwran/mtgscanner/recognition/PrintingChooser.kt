package com.hawwwran.mtgscanner.recognition

import com.hawwwran.mtgscanner.data.scryfall.ScryfallCard

/** Small print that tells printings of one title apart when there is no collector line. */
data class PrintedDetails(val artist: String?, val copyrightYear: Int?) {
    val isEmpty: Boolean get() = artist == null && copyrightYear == null

    fun orElse(other: PrintedDetails?): PrintedDetails =
        PrintedDetails(artist ?: other?.artist, copyrightYear ?: other?.copyrightYear)

    companion object {
        // "Illus. Tom Kyffin"; OCR turns the I into l or 1 and may drop the dot.
        private val ILLUS = Regex("""(?:^|\s)[Il1|]llus\.?\s+([A-Za-z][A-Za-z.'\- ]{2,40}?)(?:\s*[©@(]|\s{2,}|$)""")
        // "©1996 Wizards of the Coast", "TM & © 2023 Wizards"; the © itself is often lost.
        private val COPYRIGHT_YEAR = Regex("""\b(199[3-9]|20[0-4]\d)\s*Wizards""")

        fun from(lines: List<OcrLine>): PrintedDetails {
            val artist = lines.firstNotNullOfOrNull { ILLUS.find(it.text)?.groupValues?.get(1)?.trim() }
            val year = lines.firstNotNullOfOrNull { COPYRIGHT_YEAR.find(it.text)?.groupValues?.get(1)?.toInt() }
            return PrintedDetails(artist, year)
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
        sync(presenceEpoch)
        val title = reading.name?.name ?: return
        if (reading.details.isEmpty) return
        recent.addLast(title to reading.details)
        while (recent.size > capacity) recent.removeFirst()
    }

    /** The most frequent artist and year read alongside [title] in this presence epoch. */
    @Synchronized
    fun hintsFor(title: String, presenceEpoch: Int): PrintedDetails {
        sync(presenceEpoch)
        val seen = recent.filter { it.first == title }.map { it.second }
        return PrintedDetails(seen.mapNotNull { it.artist }.mostFrequent(), seen.mapNotNull { it.copyrightYear }.mostFrequent())
    }

    private fun sync(presenceEpoch: Int) {
        if (presenceEpoch != epoch) {
            recent.clear()
            epoch = presenceEpoch
        }
    }

    private fun <T> List<T>.mostFrequent(): T? = groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
}

/**
 * Picks the most likely printing of a title from its paper printings, for cards read by
 * title alone (pre-2014 frames have no set code). The artist credit is the strong signal:
 * reprints often get new art. The copyright year (a set's cards carry the year before or of
 * its release) breaks ties, then regular set cards beat promos, then the oldest wins.
 */
object PrintingChooser {

    /**
     * Null when an artist was read but no printing has that artist: the right printing is
     * then missing from the list (or the credit was misread), and picking one anyway would
     * present a guess as a match.
     */
    fun choose(printings: List<ScryfallCard>, details: PrintedDetails): ScryfallCard? {
        val paper = printings.filterNot { it.digital }
        val artist = details.artist
        if (artist != null && paper.none { it.artist != null && sameArtist(artist, it.artist) }) return null
        return paper.maxWithOrNull(compareBy<ScryfallCard> { score(it, details) }.thenByDescending { it.releasedAt.orEmpty() })
    }

    private fun score(card: ScryfallCard, details: PrintedDetails): Int {
        var score = 0
        val artist = details.artist
        if (artist != null && card.artist != null) {
            score += if (sameArtist(artist, card.artist)) 4 else -4
        }
        val year = details.copyrightYear
        val released = card.releasedAt?.take(4)?.toIntOrNull()
        if (year != null && released != null && released - year in 0..1) score += 2
        if (!card.promo) score += 1
        return score
    }

    private fun sameArtist(ocr: String, actual: String): Boolean {
        val a = NameMatcher.normalise(ocr)
        val b = NameMatcher.normalise(actual)
        return NameMatcher.boundedLevenshtein(a, b, 2) <= 2
    }
}
