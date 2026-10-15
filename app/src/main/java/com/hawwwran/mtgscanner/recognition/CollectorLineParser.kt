package com.hawwwran.mtgscanner.recognition

import kotlin.math.abs

/**
 * Collector info printed bottom-left on cards since Magic 2015. Set + collector number
 * (+ language) pins the exact printing without needing the card name.
 */
data class CollectorInfo(
    /** Lowercase Scryfall set code. */
    val setCode: String,
    /** Leading zeros stripped, as Scryfall stores it; null when only the set line was read. */
    val collectorNumber: String?,
    val rarity: Char?,
    /** Scryfall language code (`en`, `ja`, `zhs`, ...). */
    val lang: String?,
    /** The set/language separator read as a star (★): 2015-on frames print it on foils. */
    val starSeparator: Boolean,
    /** Where the set line was read; lets callers judge how far another line is from it. */
    val box: Box? = null,
) {
    /**
     * The Scryfall set of the printing: tokens (rarity T) and emblems (E) print their main set's
     * code, and Scryfall files them in that set's token set ("DSK" emblem 17 is tdsk/17).
     */
    val scryfallSet: String get() = if (rarity == 'T' || rarity == 'E') "t$setCode" else setCode

    /** The printing, as "set/number" in Scryfall's terms (an emblem's isn't its set's card #17). */
    val key: String? get() = collectorNumber?.let { "$scryfallSet/$it" }

    val starLine: StarLine? get() = collectorNumber?.takeIf { starSeparator }?.let { StarLine(scryfallSet, it) }
}

/**
 * Finds the two collector lines among OCR output:
 *
 *     R 0311          0123/0280 R
 *     WHO • EN        MH3 • EN
 *
 * The set code and language are matched case-sensitively: OCR keeps this line in capitals,
 * while rules and flavor text are mixed case, so words like "Token" can't pose as set codes.
 * Digits and letters that OCR swaps (O/0, I/1, S/5, B/8) are normalised in the number and
 * tried both ways for the set code, which [isKnownSet] then confirms.
 */
class CollectorLineParser(private val isKnownSet: (String) -> Boolean) {

    fun parse(lines: List<OcrLine>): CollectorInfo? {
        val sets = lines.flatMapIndexed { i, line -> setCandidates(i, line) }
        if (sets.isEmpty()) return null
        val numbers = lines.flatMapIndexed { i, line -> numberCandidates(i, line) }

        val paired = sets.flatMap { s -> numbers.mapNotNull { n -> pairScore(s, n)?.let { Triple(s, n, it) } } }
            .minByOrNull { it.third }
        if (paired != null) {
            val (s, n, _) = paired
            return CollectorInfo(s.code, n.number, n.rarity, s.lang, s.star, s.box)
        }
        val s = sets.first()
        return CollectorInfo(s.code, null, null, s.lang, s.star, s.box)
    }

    private data class SetCandidate(
        val index: Int, val box: Box?, val range: IntRange, val code: String, val lang: String, val star: Boolean,
    )
    private data class NumberCandidate(val index: Int, val box: Box?, val range: IntRange, val number: String, val rarity: Char)

    private fun setCandidates(index: Int, line: OcrLine): List<SetCandidate> =
        SET_LINE.findAll(line.text).mapNotNull { m ->
            val code = resolveSetCode(m.groupValues[1]) ?: return@mapNotNull null
            val lang = PRINTED_LANGUAGES.getValue(m.groupValues[3])
            // Only a real star: OCR renders both the plain bullet and the star as "*" (SNC*EN on a
            // foil, 2026-10-15).
            val star = m.groupValues[2].any { it == '★' }
            SetCandidate(index, line.box, m.range, code, lang, star)
        }.toList()

    private fun numberCandidates(index: Int, line: OcrLine): List<NumberCandidate> {
        val text = line.text
        // Set codes like M21, SOI or MB1 read as rarity + number themselves; nothing inside a
        // set-line match may count as a number.
        val setRanges = SET_LINE.findAll(text).map { it.range }.toList()
        val found = mutableListOf<NumberCandidate>()
        fun add(m: MatchResult, numberGroup: Int, rarityGroup: Int) {
            if (setRanges.any { it.first <= m.range.last && m.range.first <= it.last }) return
            val number = normaliseNumber(m.groupValues[numberGroup]) ?: return
            found += NumberCandidate(index, line.box, m.range, number, m.groupValues[rarityGroup][0])
        }
        RARITY_FIRST.findAll(text).forEach { add(it, numberGroup = 2, rarityGroup = 1) }
        EMBLEM_FIRST.findAll(text).forEach { add(it, numberGroup = 2, rarityGroup = 1) }
        NUMBER_SLASH_TOTAL.findAll(text).forEach { add(it, numberGroup = 1, rarityGroup = 3) }
        NUMBER_FIRST.findAll(text).forEach { add(it, numberGroup = 1, rarityGroup = 2) }
        return found
    }

    /** Lower is better; null when the two lines can't be the stacked collector pair. */
    private fun pairScore(s: SetCandidate, n: NumberCandidate): Double? {
        // OCR occasionally merges both lines into one; the number then precedes the set code.
        if (s.index == n.index) return if (n.range.last < s.range.first) 0.5 else null
        val sb = s.box
        val nb = n.box
        if (sb == null || nb == null) {
            return if (n.index == s.index - 1) 1.0 else null
        }
        val lineHeight = maxOf(sb.height, nb.height, 1)
        val gap = sb.centerY - nb.centerY
        if (gap <= 0 || gap > 3 * lineHeight) return null
        val dx = abs(sb.left - nb.left)
        if (dx > 4 * lineHeight) return null
        return gap.toDouble() / lineHeight + dx.toDouble() / lineHeight
    }

    private fun resolveSetCode(raw: String): String? =
        confusionVariants(raw).map { it.lowercase() }.firstOrNull(isKnownSet)

    private fun confusionVariants(raw: String): Sequence<String> = sequence {
        val options = raw.map { c -> listOf(c) + (CONFUSIONS[c] ?: emptyList()) }
        val total = options.fold(1) { acc, o -> acc * o.size }
        for (combo in 0 until total) {
            var rest = combo
            val sb = StringBuilder()
            for (o in options) {
                sb.append(o[rest % o.size])
                rest /= o.size
            }
            yield(sb.toString())
        }
    }

    private fun normaliseNumber(raw: String): String? {
        val digits = raw.map { DIGIT_FIXES[it] ?: it }.joinToString("")
        if (!digits.all { it.isDigit() }) return null
        return digits.trimStart('0').ifEmpty { "0" }
    }

    companion object {
        /** Language code as printed on the set line → Scryfall `lang`. Spanish prints as SP, Japanese as JP. */
        val PRINTED_LANGUAGES = mapOf(
            "EN" to "en", "DE" to "de", "FR" to "fr", "IT" to "it", "ES" to "es", "SP" to "es",
            "PT" to "pt", "JP" to "ja", "JA" to "ja", "KO" to "ko", "KR" to "ko", "RU" to "ru",
            "CS" to "zhs", "CT" to "zht", "PH" to "ph",
        )
        private val LANG_ALT = PRINTED_LANGUAGES.keys.joinToString("|")

        // The separator is a bullet (or a star on foils) that OCR renders as almost anything:
        // •, ·, *, ., -, a lone "o"/"e", or drops it.
        private val SET_LINE = Regex(
            """(?<![A-Za-z0-9])([A-Z0-9]{3,5})\s{0,2}([^\sA-Za-z0-9]{1,2}|\s[oeO]\s)?\s{0,2}($LANG_ALT)(?![A-Za-z])""",
        )
        private const val NUM = "[0-9OIlSB]{1,4}"
        // Rarity letters: common, uncommon, rare, mythic, special, land, token, promo.
        private val RARITY_FIRST = Regex("""(?<![A-Za-z0-9])([CURMSLTP])\s{0,2}($NUM)(?![A-Za-z0-9/])""")
        // Emblems ("E 0017"): digits only, three or four, so a word like the Spanish "El" isn't one.
        private val EMBLEM_FIRST = Regex("""(?<![A-Za-z0-9])(E)\s{0,2}([0-9]{3,4})(?![A-Za-z0-9/])""")
        private val NUMBER_SLASH_TOTAL = Regex("""(?<![A-Za-z0-9])($NUM)\s?/\s?($NUM)\s{0,2}([CURMSLTP])(?![A-Za-z0-9])""")
        private val NUMBER_FIRST = Regex("""(?<![A-Za-z0-9/])([0-9]{1,4})\s{1,2}([CURMSLTP])(?![A-Za-z0-9])""")

        private val DIGIT_FIXES = mapOf('O' to '0', 'I' to '1', 'l' to '1', 'S' to '5', 'B' to '8')
        private val CONFUSIONS = mapOf(
            '0' to listOf('O'), 'O' to listOf('0'),
            '1' to listOf('I'), 'I' to listOf('1'),
            '5' to listOf('S'), 'S' to listOf('5'),
            '8' to listOf('B'), 'B' to listOf('8'),
        )
    }
}
