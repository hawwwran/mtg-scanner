package com.hawwwran.mtgscanner.recognition

/**
 * Card names matching what the user types, best first: the whole name starting with it, then
 * every typed word starting a word of the name (in any order: "bolt light" finds Lightning Bolt,
 * "ice" finds Fire // Ice), then the text anywhere in it. Shorter names first within each, so
 * "forest" puts Forest before Forest Bear. Accents and case don't matter ([NameMatcher.normalise]).
 */
class NameSearch(names: List<String>) {
    /** Each name with its normalised key and the key's words, worked out once, not per keystroke. */
    private class Entry(val name: String, val key: String, val words: List<String>)

    private val entries = names.map { name -> NameMatcher.normalise(name).let { Entry(name, it, it.split(' ')) } }

    fun find(query: String, limit: Int = 40): List<String> {
        val q = NameMatcher.normalise(query)
        if (q.isEmpty()) return emptyList()
        val words = q.split(' ')
        return entries.mapNotNull { e -> rank(e, q, words)?.let { Triple(it, e.key.length, e.name) } }
            .sortedWith(compareBy({ it.first }, { it.second }, { it.third }))
            .take(limit)
            .map { it.third }
    }

    private fun rank(e: Entry, q: String, words: List<String>): Int? {
        if (e.key.startsWith(q)) return 0
        if (words.all { w -> e.words.any { it.startsWith(w) } }) return 1
        return if (q in e.key) 2 else null
    }
}
