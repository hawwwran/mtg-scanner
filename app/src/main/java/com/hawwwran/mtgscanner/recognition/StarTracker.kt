package com.hawwwran.mtgscanner.recognition

/**
 * A bottom line read with the foil star (★): its set in Scryfall's terms (a token's or emblem's
 * is the token set, see [CollectorInfo.scryfallSet]) and its number. Only lines with the number
 * count: [isOf] then rules out another card's line in view, which a set alone can't (a binder
 * page of one set). A foil whose number isn't read is left to the finish picker.
 */
data class StarLine(val set: String, val number: String) {

    /**
     * Whether this is the line of Scryfall printing [set]/[number]. Exact set: a token and a
     * card of its set can share a number (a misread rarity letter costs the star instead).
     */
    fun isOf(set: String, number: String): Boolean = set == this.set && sameCollectorNumber(this.number, number)

    override fun toString() = "$set/$number"

    companion object {
        /** Lines as [joinAll] stored them ("dsk/75,woe/188"). */
        fun parseAll(stored: String): Set<StarLine> = stored.split(',').mapNotNullTo(LinkedHashSet()) { s ->
            val slash = s.indexOf('/')
            if (slash <= 0 || slash == s.lastIndex) null else StarLine(s.substring(0, slash), s.substring(slash + 1))
        }

        fun joinAll(lines: Collection<StarLine>): String = lines.joinToString(",")

        fun merged(stored: String, more: Collection<StarLine>): String = joinAll(parseAll(stored) + more)
    }
}

/**
 * Star lines read while one card is in view ([ScanVoter.presenceEpoch]), handed to the scans
 * added meanwhile: the voter stops passing frames on once it has accepted a card, and a star can
 * be read only later. A line of another card in view lands on the scan too, but never counts
 * ([StarLine.isOf] against its printing). The previous presence is kept as well: its card's
 * lookup can still be running when the next card shows. Synchronized: frames arrive on the
 * analyzer thread, adds finish on main.
 */
class StarTracker(private val capacity: Int = 30) {
    private class Presence {
        val lines = LinkedHashSet<StarLine>()
        val scans = ArrayDeque<Long>()
    }

    private val presences = LinkedHashMap<Int, Presence>()

    /** The presence's record; null for one older than the two kept. */
    private fun presence(epoch: Int): Presence? {
        presences[epoch]?.let { return it }
        val newest = presences.keys.maxOrNull()
        if (newest != null && epoch < newest) return null
        presences[epoch] = Presence()
        presences.keys.toList().dropLast(KEPT).forEach { presences.remove(it) }
        return presences[epoch]
    }

    /** Notes a line read in this presence; returns the scans to add it to when it is new. */
    @Synchronized
    fun read(line: StarLine, presenceEpoch: Int): List<Long> {
        val p = presence(presenceEpoch) ?: return emptyList()
        if (!p.lines.add(line)) return emptyList()
        if (p.lines.size > capacity) p.lines.remove(p.lines.first())
        return p.scans.toList()
    }

    @Synchronized
    fun linesOf(presenceEpoch: Int): Set<StarLine> = presences[presenceEpoch]?.lines?.toSet().orEmpty()

    /**
     * Hands this presence's later lines to [scanId], saved with [saved]; returns the lines read
     * meanwhile that it lacks. Only the last few scans of a presence follow (panning a binder
     * page keeps one presence going).
     */
    @Synchronized
    fun follow(scanId: Long, saved: Set<StarLine>, presenceEpoch: Int): Set<StarLine> {
        val p = presence(presenceEpoch) ?: return emptySet()
        p.scans.remove(scanId)
        p.scans.addLast(scanId)
        while (p.scans.size > FOLLOWING) p.scans.removeFirst()
        return p.lines - saved
    }

    private companion object {
        const val KEPT = 2
        const val FOLLOWING = 4
    }
}
