package com.hawwwran.mtgscanner.recognition

import java.text.Normalizer

data class NameMatch(val name: String, val score: Double, val line: OcrLine) {
    val exact: Boolean get() = score >= 1.0
}

/**
 * Matches OCR lines against the full list of English card names. Whole-line matching is
 * deliberate: rules text often mentions the card's own name ("Glacial Fortress enters..."),
 * but only the title line consists of the name alone.
 *
 * Exact hits are a hash lookup; fuzzy matching runs a bounded Levenshtein over names of
 * similar length only (tens of milliseconds per frame against ~35k names on the test phone).
 */
class NameMatcher(names: Collection<String>) {

    private val exact = HashMap<String, String>(names.size * 2)
    private val byLength = HashMap<Int, MutableList<Pair<String, String>>>()

    init {
        for (name in names) {
            // Split, adventure and double-faced cards are listed as "A // B"; each half is
            // printed as its own title.
            val faces = if (" // " in name) name.split(" // ") + name else listOf(name)
            for (face in faces) {
                val key = normalise(face)
                if (key.length < MIN_LENGTH) continue
                exact.putIfAbsent(key, name)
                byLength.getOrPut(key.length) { mutableListOf() } += key to name
            }
        }
    }

    val size: Int get() = exact.size

    /**
     * An exact title, else the best fuzzy one. The fuzzy pass only runs when no line is an exact
     * title, the common case for a clear frame. A lone word OCR split off running text is no
     * title ("who", ending a line of Squirrel Sovereign's flavor text, is a face of "Who // What
     * // When // Where // Why", and beat the title misread as "Bquirrel Bovereign").
     */
    fun bestMatch(lines: List<OcrLine>): NameMatch? {
        val candidates = candidates(lines)
        val exactHits = candidates.mapNotNull { (line, key) -> exact[key]?.let { NameMatch(it, 1.0, line) } }
        if (exactHits.isNotEmpty()) return exactHits.reduce { a, b -> if (better(b, a)) b else a }
        return candidates.mapNotNull { (line, key) -> fuzzyMatch(line, key) }.reduceOrNull { a, b -> if (better(b, a)) b else a }
    }

    /**
     * Every card name the lines read, exactly or fuzzily, one entry each. More than one means
     * another card can be in view (one behind or beside the scanned card). Runs the fuzzy pass on
     * every line, so it's for resolving an accepted card, not per frame.
     */
    fun names(lines: List<OcrLine>): Set<String> =
        candidates(lines).mapNotNullTo(LinkedHashSet()) { (line, key) -> exact[key] ?: fuzzyMatch(line, key)?.name }

    /** Lines that could be a title, with their normalised text. */
    private fun candidates(lines: List<OcrLine>): List<Pair<OcrLine, String>> {
        // Neighbours that count as running text have lowercase letters; mana costs ("1G"), title
        // icons read as a glyph ("O") and the all-caps collector line don't.
        val wordy = lines.filter { line -> line.box != null && line.text.any { it.isLowerCase() } }
        return lines.mapNotNull { line -> titleKey(line)?.let { line to it } }
            .filterNot { (line, key) -> ' ' !in key && isSplitOffWord(line, wordy) }
    }

    /**
     * Whether a single-word [line] has running text right above it (same type size, less than a
     * line height up, overlapping sideways: a paragraph) or right before it on the same row, less
     * than a line height away (a line OCR split in two; a neighbouring card in a binder is
     * further). A flavor-named card's real name, printed small under the big in-universe title,
     * is not part of a paragraph. Single words only: the box geometry is rough (axis-aligned
     * boxes of a tilted card are taller), so multi-word lines are never dismissed, at the price
     * of a multi-word card name OCR splits off rules text ("...a card named" | "Llanowar Elves")
     * passing as a title. Assumes upright text.
     */
    private fun isSplitOffWord(line: OcrLine, wordy: List<OcrLine>): Boolean {
        val b = line.box ?: return false
        val height = b.height
        return wordy.any { other ->
            val o = other.box!!
            if (other === line) return@any false
            val above = o.bottom <= b.top + height / 2 && b.top - o.bottom < height && o.left < b.right && b.left < o.right &&
                o.height * 2 <= height * 3
            val sameRow = minOf(o.bottom, b.bottom) - maxOf(o.top, b.top) >= height / 2
            val before = sameRow && o.right <= b.left + height / 2 && b.left - o.right < height
            above || before
        }
    }

    /** Normalised text if the line could be a title at all. */
    private fun titleKey(line: OcrLine): String? {
        // Flavor text attributions ("—Bill Potts") are often character names that are also
        // card names; a real title never starts with a dash.
        if (line.text.trimStart().firstOrNull() in DASHES) return null
        val key = normalise(line.text)
        return key.takeIf { it.length in MIN_LENGTH..MAX_LENGTH }
    }

    /** Higher score wins; on a tie the line nearer the top of the card (the title) wins. */
    private fun better(a: NameMatch, b: NameMatch): Boolean {
        if (a.score != b.score) return a.score > b.score
        val at = a.line.box?.top ?: Int.MAX_VALUE
        val bt = b.line.box?.top ?: Int.MAX_VALUE
        return at < bt
    }

    private fun fuzzyMatch(line: OcrLine, key: String): NameMatch? {
        if (key.length < MIN_FUZZY_LENGTH) return null

        val maxDistance = (key.length * 0.15).toInt().coerceIn(1, 3)
        var best: Pair<String, String>? = null
        var bestDistance = maxDistance + 1
        for (len in key.length - maxDistance..key.length + maxDistance) {
            for (entry in byLength[len] ?: continue) {
                val d = boundedLevenshtein(key, entry.first, bestDistance - 1)
                if (d < bestDistance) {
                    bestDistance = d
                    best = entry
                }
            }
        }
        val (faceKey, name) = best ?: return null
        // Score against the matched face, not the full "A // B" name, or a face of a long
        // split-card name would pass with a high error rate.
        val score = 1.0 - bestDistance.toDouble() / maxOf(key.length, faceKey.length)
        return if (score >= MIN_FUZZY_SCORE) NameMatch(name, score, line) else null
    }

    companion object {
        private const val MIN_LENGTH = 3
        private const val MAX_LENGTH = 45
        // Below 7 characters one edit already drops the score under MIN_FUZZY_SCORE, so the
        // scan would be wasted work on every frame.
        private const val MIN_FUZZY_LENGTH = 7
        private const val MIN_FUZZY_SCORE = 0.85
        private val DASHES = setOf('—', '–', '―', '-', '~')

        private val DIACRITICS = Regex("\\p{M}+")
        private val NON_ALNUM = Regex("[^a-z0-9]+")

        fun normalise(text: String): String =
            Normalizer.normalize(text, Normalizer.Form.NFD)
                .replace(DIACRITICS, "")
                .lowercase()
                .replace(NON_ALNUM, " ")
                .trim()

        /** Levenshtein distance, or `max + 1` as soon as it must exceed [max]. */
        fun boundedLevenshtein(a: String, b: String, max: Int): Int {
            if (max < 0 || kotlin.math.abs(a.length - b.length) > max) return max + 1
            var prev = IntArray(b.length + 1) { it }
            var curr = IntArray(b.length + 1)
            for (i in 1..a.length) {
                curr[0] = i
                var rowMin = curr[0]
                for (j in 1..b.length) {
                    val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                    curr[j] = minOf(prev[j] + 1, curr[j - 1] + 1, prev[j - 1] + cost)
                    if (curr[j] < rowMin) rowMin = curr[j]
                }
                if (rowMin > max) return max + 1
                val t = prev
                prev = curr
                curr = t
            }
            return prev[b.length]
        }
    }
}
