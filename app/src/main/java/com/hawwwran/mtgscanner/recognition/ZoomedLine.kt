package com.hawwwran.mtgscanner.recognition

import com.hawwwran.mtgscanner.data.scryfall.ScryfallCard

/**
 * Reads the bottom line OCR got off the enlarged strip (CardDetector.bottomLeftStrip) against
 * the printings of the card text and picture already found, instead of parsing it blind: the
 * strip's OCR garbles the small font in consistent ways (device runs, 2026-10-15: "U 0307 /
 * LTR • EN" came out "V0397 / LTR EN"; "C 0037 / WOE ★ EN" as "S9937 / WOEAEN"), but only has to
 * be closer to one printing than to any other.
 */
object ZoomedLine {

    /**
     * [set]: the candidate set whose line the strip shows; [printing] when its number pins one;
     * [star]: the foil star between set and language; [lang]: Scryfall's code of the language read.
     */
    data class Read(val set: String, val printing: ScryfallCard?, val star: Boolean, val lang: String)

    /** Cheap check before fetching printings: some line looks like a set line (code, language). */
    fun mayHoldSetLine(lines: List<OcrLine>): Boolean = lines.any { SET_SHAPE.containsMatchIn(it.text) }

    /**
     * What [lines] say about which of [printings] the card is. Null when no candidate's set line
     * is there; the closest set code wins (fewest look-alikes). The number is the one on the set
     * line (merged) or on the line right above it; it counts only when one printing of that set
     * is uniquely closest, at most [maxOff] characters off after the look-alikes (0 when
     * [printings] is the one printing to confirm: any close number would do then).
     */
    fun read(lines: List<OcrLine>, printings: List<ScryfallCard>, maxOff: Int = 1): Read? {
        val sets = printings.map { it.set }.distinct()
        val (setOcr, line) = lines.flatMap { ocr -> sets.mapNotNull { set -> setLine(ocr.text, set)?.let { ocr to it } } }
            .minByOrNull { it.second.cost } ?: return null
        val printing = numberFor(setOcr, lines)?.let { n -> closest(n, printings.filter { it.set == line.set }, maxOff) }
        return Read(line.set, printing, line.separator.any { it in STAR_GLYPHS }, CollectorLineParser.PRINTED_LANGUAGES.getValue(line.language))
    }

    /**
     * The one of [printings] whose number is closest to [read], at most [maxOff] characters off
     * after the look-alikes; null when two are as close. Whole frames misread the padding zero
     * too ("L 0280" as "L9280", LTR's Forest, 2026-10-18).
     */
    fun closest(read: String, printings: List<ScryfallCard>, maxOff: Int): ScryfallCard? {
        val scored = printings.map { it to numberDistance(read, it.collectorNumber) }
        val best = scored.minOfOrNull { it.second } ?: return null
        return scored.filter { it.second == best }.singleOrNull()?.takeIf { best <= maxOff }?.first
    }

    /**
     * The number on [setLine] itself (OCR merged the two) or on the nearest line above it: what
     * else the strip holds (a copyright year, flavor text) can start with digits too.
     */
    private fun numberFor(setLine: OcrLine, lines: List<OcrLine>): String? {
        numberToken(setLine.text.uppercase())?.let { return it }
        val box = setLine.box
        val above = if (box == null) {
            lines.getOrNull(lines.indexOf(setLine) - 1)
        } else {
            lines.filter { it.box != null && it.box.bottom <= box.centerY && it !== setLine }.maxByOrNull { it.box!!.bottom }
        }
        return above?.let { numberToken(it.text.uppercase()) }
    }

    private class SetLine(val set: String, val cost: Int, val separator: String, val language: String)

    /**
     * [line] as [set]'s set line: the code as printed (look-alikes allowed, each costing 1) at the
     * start of a word (a stray border character or a merged number line may come first), then at
     * most two separator characters, then a language code in capitals. Rules text is mixed case,
     * so the code may have at most one small letter (OCR writes "wOE").
     */
    private fun setLine(line: String, set: String): SetLine? {
        // Token sets are printed with their parent's code ("tdsk" cards say DSK).
        val code = (if (set.length == 4 && set.startsWith("t")) set.drop(1) else set).uppercase()
        for (start in 0..line.length - code.length) {
            if (start > 0 && line[start - 1].isLetterOrDigit()) continue
            val word = line.substring(start, start + code.length)
            if (word.count { it.isLowerCase() } > 1) continue
            if (!code.indices.all { same(word[it].uppercaseChar(), code[it]) }) continue
            val cost = code.indices.count { word[it].uppercaseChar() != code[it] }
            val rest = line.substring(start + code.length)
            for (sepLength in 0..MAX_SEPARATOR) {
                val separator = rest.trimStart().take(sepLength)
                val language = rest.trimStart().drop(sepLength).trimStart().take(2)
                if (language in CollectorLineParser.PRINTED_LANGUAGES) {
                    return SetLine(set, cost, separator.trim(), language)
                }
            }
        }
        return null
    }

    /** The collector number at the start of a line ("V0397", "S9937", "U 0188 WOE…", "194/244 C"); null if none. */
    private fun numberToken(line: String): String? =
        NUMBER.find(line)?.groupValues?.get(1)?.takeIf { token -> token.count { it.isDigit() } >= 2 }

    /** Characters apart after the look-alikes, the printed number padded with zeros as cards print it. */
    private fun numberDistance(read: String, scryfall: String): Int {
        val digits = scryfall.takeWhile { it.isDigit() }
        if (digits.isEmpty()) return Int.MAX_VALUE
        val printed = digits.padStart(read.length, '0')
        if (printed.length != read.length) return Int.MAX_VALUE
        return read.indices.count { !same(read[it], printed[it]) }
    }

    private fun same(read: Char, printed: Char): Boolean = read == printed || LOOK_ALIKES[printed]?.contains(read) == true

    // What the strip's OCR made of the printed character (device runs, 2026-10-15).
    private val LOOK_ALIKES = mapOf(
        '0' to "9OQD",
        '1' to "IL|",
        '2' to "Z",
        '5' to "S",
        '8' to "B",
        'O' to "09Q",
        'T' to "IJ1",
        'I' to "1LJT",
    )

    /**
     * How the ★ between set and language came out of the strip ("A", two foils); the plain bullet
     * as a space, "I" or nothing (device runs, 2026-10-15). Not "*": a foil's star came out that
     * way once, but OCR also makes "*" of plain bullets in whole frames, so one sighting proves
     * nothing.
     */
    private const val STAR_GLYPHS = "A★"

    private const val MAX_SEPARATOR = 2

    // An optional rarity letter, then 3-4 number characters (look-alikes included), then a
    // separator or "/total".
    private val NUMBER = Regex("""^[A-Z]?\s?([0-9OQDILSBZ]{3,4})(?=[\s/]|$)""")

    // As permissive as setLine: a code, then up to two separator characters, spaces anywhere, then a language.
    private val SET_SHAPE = Regex("""[A-Za-z0-9]{3,4}\s*\S{0,2}\s*(${CollectorLineParser.PRINTED_LANGUAGES.keys.joinToString("|")})""")
}
