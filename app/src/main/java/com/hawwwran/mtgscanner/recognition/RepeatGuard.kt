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

    /** [deleted]: the user deleted that scan (a false match) while the card was still in view. */
    private data class Entry(val scanId: Long, val cardId: String, val name: String, val epoch: Int, val rank: Int, val deleted: Boolean = false)

    /** The scan last added in this presence epoch, and the card name it was added as. */
    fun last(epoch: Int): Pair<Long, String>? = last?.takeIf { it.epoch == epoch }?.let { it.scanId to it.name }

    /**
     * A more direct read of the printing ([Method.printingRank]) corrects the last add. Only a
     * second set + number read of another printing means a second card: a lone number can be a
     * misread.
     */
    fun decide(cardId: String, name: String, method: Method, epoch: Int): Decision {
        val prev = last
        if (prev == null || prev.epoch != epoch || prev.name != name) return Decision.Add
        // Deleted as a false match: the same printing read again while the card stays in view
        // isn't re-added; another printing of it (the right one, read better) is.
        if (prev.deleted) return if (cardId == prev.cardId) Decision.Skip else Decision.Add
        val rank = method.printingRank
        return when {
            rank == MAX_RANK && prev.rank == MAX_RANK -> if (cardId == prev.cardId) Decision.Skip else Decision.Add
            rank > prev.rank -> Decision.Upgrade(prev.scanId)
            else -> Decision.Skip
        }
    }

    /** [cardId]: the printing the scan held when deleted (the user may have picked another by hand). */
    fun deleted(scanId: Long, cardId: String) {
        last = last?.takeIf { it.scanId == scanId }?.copy(cardId = cardId, deleted = true) ?: last
    }

    /** The delete was undone: the scan counts again. */
    fun restored(scanId: Long) {
        last = last?.takeIf { it.scanId == scanId }?.copy(deleted = false) ?: last
    }

    fun recorded(scanId: Long, cardId: String, name: String, method: Method, epoch: Int) {
        last = Entry(scanId, cardId, name, epoch, method.printingRank)
    }

    /** A scan from before this run, taken as the card in view at the start (first presence); ignored once anything was recorded. */
    fun recordedEarlier(scanId: Long, cardId: String, name: String, method: Method) {
        if (last == null) recorded(scanId, cardId, name, method, epoch = 0)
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
