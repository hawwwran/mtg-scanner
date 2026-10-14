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

    /** The fuzzy pass only runs when no line is an exact title, the common case for a clear frame. */
    fun bestMatch(lines: List<OcrLine>): NameMatch? {
        val candidates = lines.mapNotNull { line -> titleKey(line)?.let { line to it } }
        val exactHits = candidates.mapNotNull { (line, key) -> exact[key]?.let { NameMatch(it, 1.0, line) } }
        if (exactHits.isNotEmpty()) return exactHits.reduce { a, b -> if (better(b, a)) b else a }
        return candidates.mapNotNull { (line, key) -> fuzzyMatch(line, key) }.reduceOrNull { a, b -> if (better(b, a)) b else a }
    }

    /** Normalised text if the line could be a title at all. */
    private fun titleKey(line: OcrLine): String? {
        // Flavor text attributions ("—Bill Potts") are often character names that are also
        // card names; a real title never starts with a dash.
        if (line.text.trimStart().firstOrNull() in DASHES) return null
        val key = normalise(line.text)
        return key.takeIf { it.length in MIN_LENGTH..MAX_LENGTH }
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

    /** Higher score wins; on a tie the line nearer the top of the card (the title) wins. */
    private fun better(a: NameMatch, b: NameMatch): Boolean {
        if (a.score != b.score) return a.score > b.score
        val at = a.line.box?.top ?: Int.MAX_VALUE
        val bt = b.line.box?.top ?: Int.MAX_VALUE
        return at < bt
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
