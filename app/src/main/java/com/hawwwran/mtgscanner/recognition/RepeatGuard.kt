package com.hawwwran.mtgscanner.recognition

/**
 * Last line of defence against adding one physical card twice in continuous mode. Votes for
 * the same card can win more than once while it stays in view (title-only first, then a
 * close-up of the collector line), and each resolves to a Scryfall card. Within one presence
 * epoch a result with the same card name is taken as that same card: it is skipped, or
 * replaces the earlier match when it pins the printing more precisely. Only two exact reads
 * can tell same-name printings apart, so those compare the Scryfall id instead.
 */
class RepeatGuard {

    sealed interface Decision {
        data object Add : Decision
        data object Skip : Decision
        data class Upgrade(val scanId: Long) : Decision
    }

    private var last: Entry? = null

    private data class Entry(val scanId: Long, val cardId: String, val name: String, val epoch: Int, val exact: Boolean)

    fun decide(cardId: String, name: String, method: Method, epoch: Int): Decision {
        val prev = last
        if (prev == null || prev.epoch != epoch || prev.name != name) return Decision.Add
        val exact = method == Method.COLLECTOR_LINE
        return when {
            exact && prev.exact -> if (cardId == prev.cardId) Decision.Skip else Decision.Add
            exact -> Decision.Upgrade(prev.scanId)
            else -> Decision.Skip
        }
    }

    fun recorded(scanId: Long, cardId: String, name: String, method: Method, epoch: Int) {
        last = Entry(scanId, cardId, name, epoch, exact = method == Method.COLLECTOR_LINE)
    }
}
