package com.hawwwran.mtgscanner.data

import java.text.Normalizer

/**
 * What the user typed into a list's search, matched against card and deck names: the text
 * anywhere in the name, or every typed word starting a word of it, in any order ("bolt light"
 * finds Lightning Bolt). Case, accents and punctuation don't matter, as in
 * [com.hawwwran.mtgscanner.recognition.NameSearch].
 */
class SearchQuery(text: String) {
    private val key = Folded(text).text
    private val words = key.split(' ').filter { it.isNotEmpty() }

    val isEmpty: Boolean get() = key.isEmpty()

    /**
     * Where [name] matches, as ranges of its characters to mark; null when it doesn't. An empty
     * query matches everything and marks nothing.
     */
    fun match(name: String): List<IntRange>? {
        if (isEmpty) return emptyList()
        val folded = Folded(name)
        val at = folded.text.indexOf(key)
        if (at >= 0) return listOf(folded.original(at, key.length))
        val starts = folded.text.indices.filter { it == 0 || folded.text[it - 1] == ' ' }
        return words.map { w ->
            val start = starts.firstOrNull { folded.text.startsWith(w, it) } ?: return null
            folded.original(start, w.length)
        }.sortedBy { it.first }
    }

    override fun equals(other: Any?) = other is SearchQuery && other.key == key

    override fun hashCode() = key.hashCode()

    /** The folded text: what a list's saved scroll position is keyed by. */
    override fun toString() = key
}

/** [text] as a search compares it: lowercased, without accents, punctuation runs as one space. */
fun foldName(text: String): String = Folded(text).text

/**
 * [original] lowercased without accents, every run of anything but letters and digits one space,
 * trimmed: [com.hawwwran.mtgscanner.recognition.NameMatcher.normalise], done a character at a
 * time to remember where each folded character came from, so a match can be marked in the name.
 */
private class Folded(original: String) {
    val text: String
    private val from: IntArray

    init {
        val folded = StringBuilder()
        val sources = ArrayList<Int>()
        original.forEachIndexed { i, c ->
            // Most names are plain ASCII: the normalizer only for the rest.
            val plain = if (c.code < 128) c.lowercaseChar().toString() else accentless(c)
            for (p in plain) {
                if (p in 'a'..'z' || p in '0'..'9') {
                    folded.append(p)
                    sources.add(i)
                } else if (folded.isNotEmpty() && folded.last() != ' ') {
                    folded.append(' ')
                    sources.add(i)
                }
            }
        }
        if (folded.endsWith(' ')) {
            folded.setLength(folded.length - 1)
            sources.removeAt(sources.lastIndex)
        }
        text = folded.toString()
        from = sources.toIntArray()
    }

    /** The original characters [length] folded ones from [start] came from. */
    fun original(start: Int, length: Int): IntRange = from[start]..from[start + length - 1]

    private companion object {
        val DIACRITICS = Regex("\\p{M}+")

        // Letters NFD doesn't take apart, which would otherwise fold to nothing.
        val LETTERS = mapOf('æ' to "ae", 'œ' to "oe", 'ø' to "o", 'ß' to "ss", 'ł' to "l", 'đ' to "d", 'ð' to "d", 'þ' to "th")

        fun accentless(c: Char): String =
            LETTERS[c.lowercaseChar()] ?: Normalizer.normalize(c.toString(), Normalizer.Form.NFD).replace(DIACRITICS, "").lowercase()
    }
}

/** A card a search found in a deck: its name, the copies of it there, and where the name matched. */
data class CardMatch(val name: String, val copies: Int, val marks: List<IntRange>)

/**
 * A decks list row a search kept: [nameMarks] where the deck's own name matched (null when it
 * didn't), [cards] the deck's cards that matched, by name.
 */
data class DeckMatch(val summary: DeckSummary, val nameMarks: List<IntRange>?, val cards: List<CardMatch>) {
    /** Shown only for its cards: opened, the deck should show those. */
    val byCardsOnly: Boolean get() = nameMarks == null && cards.isNotEmpty()
}

/**
 * The rows [query] keeps, in their order: a deck whose name or any card's name matches. Unsorted
 * has no name of its own to match. An empty query keeps every row and marks nothing.
 */
fun searchDecks(rows: List<DeckSummary>, query: SearchQuery): List<DeckMatch> {
    if (query.isEmpty) return rows.map { DeckMatch(it, null, emptyList()) }
    return rows.mapNotNull { row ->
        val nameMarks = row.deck?.let { query.match(it.name) }
        val cards = row.names.mapNotNull { (name, copies) -> query.match(name)?.let { CardMatch(name, copies, it) } }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        DeckMatch(row, nameMarks, cards).takeIf { nameMarks != null || cards.isNotEmpty() }
    }
}
