package com.hawwwran.mtgscanner.recognition

/**
 * Last line of defence against adding one physical card twice in continuous mode. Votes for
 * the same card can win more than once while it stays in view (title-only first, then a
 * close-up of the collector line), and each resolves to a Scryfall card. Within one presence
 * epoch a result with the same card name as the last add is taken as that same card: it is
 * skipped, or replaces the earlier match when it pins the printing more precisely. Only two
 * exact reads can tell same-name printings apart, so those compare the Scryfall id instead.
 * One presence can hold several cards (one put over another without a text-free moment), so
 * it is the last add that counts, not any earlier one. Synchronized: Undo restores off the main
 * thread, while a resolution may decide outside the scanner's add lock.
 */
class RepeatGuard {

    sealed interface Decision {
        data object Add : Decision
        data object Skip : Decision
        data class Upgrade(val scanId: Long) : Decision
    }

    /** The adds of the latest presence epoch, oldest first. */
    private val entries = mutableListOf<Entry>()

    /** Counts the scans recorded: a delete holds its card back until the next one. */
    private var adds = 0

    /**
     * [deletedAs]: the user deleted that scan (a false match) while the card was still in view,
     * holding that card then (they may have corrected it first); null while it is kept.
     * [deletedAtAdd]: [adds] at the delete.
     */
    private data class Entry(
        val scanId: Long,
        val cardId: String,
        val name: String,
        val epoch: Int,
        val rank: Int,
        val deletedAs: String? = null,
        val deletedAtAdd: Int = 0,
    ) {
        val deleted: Boolean get() = deletedAs != null
    }

    private fun lastKept(epoch: Int): Entry? = entries.lastOrNull { it.epoch == epoch && !it.deleted }

    /** The scan last added in this presence epoch and not deleted, and the card name it was added as. */
    @Synchronized
    fun last(epoch: Int): Pair<Long, String>? = lastKept(epoch)?.let { it.scanId to it.name }

    /**
     * A more direct read of the printing ([Method.printingRank]) corrects the last add. Only a
     * second set + number read of another printing means a second card: a lone number can be a
     * misread.
     */
    @Synchronized
    fun decide(cardId: String, name: String, method: Method, epoch: Int): Decision {
        // Deleted as a false match: that card stays out, however it is read, until the next card
        // is added or the presence ends (the user covers the camera to have it read again). The
        // card it was a misread of is still the last add then, and its re-reads are skipped as
        // before. Not longer: cards put one over another without a text-free moment are one
        // presence, and a real copy of the deleted card can come later in the stack.
        val held = entries.any { it.epoch == epoch && it.deleted && it.deletedAtAdd == adds && (it.name == name || it.deletedAs == name) }
        if (held) return Decision.Skip
        val prev = lastKept(epoch)
        if (prev == null || prev.name != name) return Decision.Add
        val rank = method.printingRank
        return when {
            rank == MAX_RANK && prev.rank == MAX_RANK -> if (cardId == prev.cardId) Decision.Skip else Decision.Add
            rank > prev.rank -> Decision.Upgrade(prev.scanId)
            else -> Decision.Skip
        }
    }

    /** [name]: the card the scan held when deleted. */
    @Synchronized
    fun deleted(scanId: Long, name: String) = mark(scanId, deletedAs = name)

    /** The delete was undone: the scan counts again. */
    @Synchronized
    fun restored(scanId: Long) = mark(scanId, deletedAs = null)

    private fun mark(scanId: Long, deletedAs: String?) {
        val i = entries.indexOfFirst { it.scanId == scanId }
        if (i >= 0) entries[i] = entries[i].copy(deletedAs = deletedAs, deletedAtAdd = adds)
    }

    /** An upgrade records its scan again, with the new printing. */
    @Synchronized
    fun recorded(scanId: Long, cardId: String, name: String, method: Method, epoch: Int) {
        if (entries.none { it.scanId == scanId }) adds++
        entries.removeAll { it.epoch != epoch || it.scanId == scanId }
        entries += Entry(scanId, cardId, name, epoch, method.printingRank)
    }

    /** A scan from before this run, taken as the card in view at the start (first presence); ignored once anything was recorded. */
    @Synchronized
    fun recordedEarlier(scanId: Long, cardId: String, name: String, method: Method) {
        if (entries.isEmpty()) recorded(scanId, cardId, name, method, epoch = 0)
    }

    companion object {
        private val MAX_RANK = Method.COLLECTOR_LINE.printingRank

        /**
         * Whether a read that [decide] makes an [Decision.Upgrade] of an [earlier] add, naming
         * another printing, is another copy of the card instead: two Forests swapped under the
         * camera without a gap stay one presence, and the second one overwrote the first. Only
         * when both photos tell: the earlier add's photo is nearer its own printing than the new
         * one by [earlierPhotoGap] bits, and the new frame nearer the new printing by
         * [frameGap] (null: the picture can't tell). A misread corrected by the new read fails
         * that, its photo shows the new printing's art. A printing the earlier add only guessed
         * says nothing about its photo, so it is corrected.
         */
        fun isAnotherCopy(earlier: Method, earlierPhotoGap: Int?, frameGap: Int?): Boolean =
            (earlier.exactPrinting || earlier.byPicture) &&
                earlierPhotoGap != null && earlierPhotoGap > OTHER_ART_BITS &&
                frameGap != null && frameGap > OTHER_ART_BITS

        /**
         * Same-art reprints are 0-9 bits apart, the same art in another frame (a retro or
         * showcase reprint) 30+, new art 100+ (VisualIndex.TIE_SLACK's measurements).
         */
        const val OTHER_ART_BITS = 60
    }
}
