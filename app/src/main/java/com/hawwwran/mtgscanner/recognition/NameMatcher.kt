package com.hawwwran.mtgscanner.recognition

import java.text.Normalizer

data class NameMatch(val name: String, val score: Double, val line: OcrLine) {
    val exact: Boolean get() = score >= 1.0
}

/**
 * Matches OCR lines against the full list of English card names. Whole-line matching is
 * deliberate: rules text often mentions the card's own name ("Glacial Fortress enters..."),
 * but only the title line consists of the name alone (or the name and the mana cost OCR ran
 * into it, see [withoutCost]).
 *
 * Exact hits are a hash lookup; fuzzy matching runs a bounded Levenshtein over names of
 * similar length only (tens of milliseconds per frame against ~35k names on the test phone).
 */
class NameMatcher(names: Collection<String>) {

    /** A card [name] and the [face] of it a title prints (the name itself, or one half of "A // B"). */
    private class Title(val name: String, val face: String)

    private val exact = HashMap<String, Title>(names.size * 2)
    private val byLength = HashMap<Int, MutableList<Pair<String, Title>>>()

    init {
        for (name in names) {
            // Split, adventure and double-faced cards are listed as "A // B"; each half is
            // printed as its own title.
            val faces = if (" // " in name) name.split(" // ") + name else listOf(name)
            for (face in faces) {
                val key = normalise(face)
                if (key.length < MIN_LENGTH) continue
                // A card's own name wins over a face of another card: "Lightning Bolt" is also the
                // back of "Emeritus of Conflict // Lightning Bolt", which sorts first.
                if (face == name) exact[key] = Title(name, face) else exact.putIfAbsent(key, Title(name, face))
            }
        }
        for ((key, title) in exact) byLength.getOrPut(key.length) { mutableListOf() } += key to title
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
        val exactHits = candidates.mapNotNull { (line, keys) -> exactMatch(line, keys) }
        if (exactHits.isNotEmpty()) return exactHits.reduce { a, b -> if (better(b, a)) b else a }
        return candidates.mapNotNull { (line, keys) -> bestFuzzy(line, keys) }.reduceOrNull { a, b -> if (better(b, a)) b else a }
    }

    /**
     * Every card name the lines read, exactly or fuzzily, one entry each. More than one means
     * another card can be in view (one behind or beside the scanned card). Runs the fuzzy pass on
     * every line, so it's for resolving an accepted card, not per frame.
     */
    fun names(lines: List<OcrLine>): Set<String> = matches(lines).mapTo(LinkedHashSet()) { it.name }

    /** Each line's card name, exact or else the best fuzzy one, with its score; like [names], for resolving, not per frame. */
    fun matches(lines: List<OcrLine>): List<NameMatch> =
        candidates(lines).mapNotNull { (line, keys) -> exactMatch(line, keys) ?: bestFuzzy(line, keys) }

    private fun exactMatch(line: OcrLine, keys: List<String>): NameMatch? =
        keys.firstNotNullOfOrNull { key -> exact[key]?.takeIf { printedAs(line.text, it.face) } }?.let { NameMatch(it.name, 1.0, line) }

    private fun bestFuzzy(line: OcrLine, keys: List<String>): NameMatch? = keys.mapNotNull { fuzzyMatch(line, it) }.maxByOrNull { it.score }

    /**
     * Whether [text] is cased as a title printing [face]: fewer than two words the name
     * capitalises are read with that letter in lowercase. Flavor text and attributions that
     * spell a card name are running text ("out of the way." under Skirk Fire Marshal, "jaya
     * Ballard, task mage"). OCR drops a title's capital now and then ("hypnotic Specter",
     * "Diabolic edict": 12 of 788 title lines in the user's scans), never two. Words are compared
     * only when the counts match (fuzzy reads can split or join words).
     */
    private fun printedAs(text: String, face: String): Boolean {
        val read = WORD.findAll(text).map { it.value }.toList()
        val printed = WORD.findAll(face).map { it.value }.toList()
        if (read.size != printed.size) return true
        return read.zip(printed).count { (r, p) -> p[0].isUpperCase() && r[0].isLowerCase() && r[0] == p[0].lowercaseChar() } < 2
    }

    /** Lines that could be a title, each with its normalised texts in the order to try them; one name per line. */
    private fun candidates(lines: List<OcrLine>): List<Pair<OcrLine, List<String>>> {
        // Neighbours that count as running text have lowercase letters; mana costs ("1G"), title
        // icons read as a glyph ("O") and the all-caps collector line don't.
        val wordy = lines.filter { line -> line.box != null && line.text.any { it.isLowerCase() } }
        return lines.mapNotNull { line ->
            if (isSubtypes(line, lines) || isAttribution(line, lines)) return@mapNotNull null
            val keys = titleKeys(line, lines)
            val kept = if (keys.any { ' ' !in it } && isSplitOffWord(line, wordy)) keys.filter { ' ' in it } else keys
            kept.takeIf { it.isNotEmpty() }?.let { line to it }
        }
    }

    /**
     * Whether [line] is the subtypes half of a type line: a card type ends the text before it on
     * the same row, across the dash ("Creature — Goblin Wizard" read as two lines; Goblin
     * Wizard and "_____ Goblin" are cards too). The gap allows for the dash.
     */
    private fun isSubtypes(line: OcrLine, lines: List<OcrLine>): Boolean {
        val b = line.box ?: return false
        return lines.any { other ->
            val o = other.box ?: return@any false
            other !== line && minOf(o.bottom, b.bottom) - maxOf(o.top, b.top) >= b.height / 2 &&
                o.right <= b.left + b.height / 2 && b.left - o.right < SUBTYPE_GAP_IN_LINES * b.height &&
                normalise(other.text).substringAfterLast(' ') in CARD_TYPES
        }
    }

    /**
     * Whether [line] sits right under a line ending in a closing quote: a flavor quote's speaker,
     * the dash OCR dropped ("Anybody want some... toast?"" over "Jaya Balard, Task Mage" on
     * Pyrokinesis). A title has the art or nothing under it, and no quote above.
     */
    private fun isAttribution(line: OcrLine, lines: List<OcrLine>): Boolean {
        val b = line.box ?: return false
        return lines.any { other ->
            val o = other.box ?: return@any false
            other !== line && o.bottom <= b.top + b.height / 2 && b.top - o.bottom < b.height && o.overlapsSideways(b) &&
                other.text.trimEnd().lastOrNull() in CLOSING_QUOTES
        }
    }

    /**
     * Whether a single-word [line] has running text right above or below it (same type size, less
     * than a line height away, overlapping sideways: a paragraph; "Sacrifice" starting "Sacrifice
     * a Goblin: ..." over "gets +1/+1") or right before or after it on the same
     * row, less than a line height away (a line OCR split in two, "When" | "Glamorous Outlaw
     * enters the"; a neighbouring card in a binder is further, and what follows a title is its
     * mana cost, never a lowercase word). A flavor-named card's real name, printed small under the big in-universe title,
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
            val sameSize = o.height * 2 <= height * 3 && height * 2 <= o.height * 3
            val above = o.bottom <= b.top + height / 2 && b.top - o.bottom < height && o.overlapsSideways(b) &&
                o.height * 2 <= height * 3
            val below = o.top >= b.bottom - height / 2 && o.top - b.bottom < height && o.overlapsSideways(b) && sameSize
            val sameRow = minOf(o.bottom, b.bottom) - maxOf(o.top, b.top) >= height / 2
            val before = sameRow && o.right <= b.left + height / 2 && b.left - o.right < height
            val after = sameRow && o.left >= b.right - height / 2 && o.left - b.right < height && LOWERCASE_WORD.containsMatchIn(other.text)
            above || below || before || after
        }
    }

    /**
     * Normalised texts [line] could be a title as: the whole line, then the line without a mana
     * cost run into it. Only a top line of several words loses a cost: a title is the first text
     * of its card and a name long enough to run into its cost has more than one word, while
     * keyword lines ("Dredge 3", or "Vanishing 3" at the top of a close-up) would otherwise pass
     * as those keywords' cards.
     */
    private fun titleKeys(line: OcrLine, lines: List<OcrLine>): List<String> {
        // Flavor text attributions ("—Bill Potts") are often character names that are also
        // card names; a real title never starts with a dash.
        if (line.text.trimStart().firstOrNull() in DASHES) return emptyList()
        // Every card's copyright: OCR splits "Coast" off ("AWizarda of the"), which then passes
        // for Unfinity's "Wizards of the _____" (its set line or picture still finds that card).
        if (COPYRIGHT.containsMatchIn(line.text)) return emptyList()
        val title = withoutCost(line.text)?.let(::normalise)?.takeIf { ' ' in it && isTopLine(line, lines) }
        return listOfNotNull(normalise(line.text), title)
            .filter { it.length in MIN_LENGTH..MAX_LENGTH }
            .distinct()
    }

    /** No text right above [line] (a few line heights; the card above in a binder may be further) overlapping it sideways. */
    private fun isTopLine(line: OcrLine, lines: List<OcrLine>): Boolean {
        val b = line.box ?: return false
        return lines.none { other ->
            val o = other.box ?: return@none false
            other !== line && o.bottom <= b.top + b.height / 2 && b.top - o.bottom < 3 * b.height && o.overlapsSideways(b) &&
                other.text.count { it.isLetterOrDigit() } >= 2
        }
    }

    /**
     * [text] before a mana cost OCR joined to it: a name that fills the title bar leaves too
     * small a gap ("Glamorous OutlawA0G0)", "Glamorous Outlaw 309"). The cost's symbols read as
     * capitals, digits and brackets, never lowercase, so the cost is the tail after the last
     * lowercase letter; a sentence's tail has punctuation ("...you scry 2,").
     */
    private fun withoutCost(text: String): String? {
        val end = text.indexOfLast { it.isLowerCase() } + 1
        if (end == 0 || end == text.length) return null
        val cost = text.substring(end)
        val costLike = cost.all { it.isUpperCase() || it.isDigit() || it.isWhitespace() || it in COST_SYMBOLS }
        return text.substring(0, end).takeIf { costLike && cost.count { !it.isWhitespace() } <= MAX_COST_CHARS }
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
        var best: Pair<String, Title>? = null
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
        val (faceKey, title) = best ?: return null
        // Score against the matched face, not the full "A // B" name, or a face of a long
        // split-card name would pass with a high error rate.
        val score = 1.0 - bestDistance.toDouble() / maxOf(key.length, faceKey.length)
        return if (score >= MIN_FUZZY_SCORE && printedAs(line.text, title.face)) NameMatch(title.name, score, line) else null
    }

    companion object {
        private const val MIN_LENGTH = 3
        private const val MAX_LENGTH = 45
        // Below 7 characters one edit already drops the score under MIN_FUZZY_SCORE, so the
        // scan would be wasted work on every frame.
        private const val MIN_FUZZY_LENGTH = 7
        private const val MIN_FUZZY_SCORE = 0.85
        private val DASHES = setOf('—', '–', '―', '-', '~')
        private val COPYRIGHT = Regex("""(?i)[vw][il1]zar\w*\s+of\s+the""")
        private val COST_SYMBOLS = setOf('/', '(', ')', '{', '}', '[', ']', '@', '©', '®', '*', '-')
        private const val MAX_COST_CHARS = 10
        private val LOWERCASE_WORD = Regex("\\p{Ll}{3}")
        private val WORD = Regex("[\\p{L}\\p{N}]+")
        private val CLOSING_QUOTES = setOf('"', '”', '»')
        private val CARD_TYPES = setOf(
            "artifact", "battle", "conspiracy", "creature", "dungeon", "enchantment", "instant", "kindred", "land",
            "phenomenon", "plane", "planeswalker", "scheme", "sorcery", "tribal", "vanguard",
        )
        private const val SUBTYPE_GAP_IN_LINES = 4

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
