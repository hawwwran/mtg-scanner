package com.hawwwran.mtgscanner.recognition

/**
 * Which scan's card is under the camera, kept across restarts: a fresh start knows nothing of the
 * card left in the scanning box and added it again. While the scanner keeps seeing the card it
 * last added ([frame] with it identified) that scan is saved every few seconds; the card leaving
 * (a new presence) clears it. [carried] gives it back at the next start if the scanner last saw
 * it within [maxAgeMs]. The printing is saved with it, not looked up: a scan the user deleted
 * as a false match ([deleted]) must keep its card out after a restart too, and its row is gone.
 * Synchronized: frames come on the analyzer thread, adds and deletes on main.
 */
class CardInView(
    private val store: Store,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxAgeMs: Long = 30 * 60_000L,
    private val saveEveryMs: Long = 5_000L,
) {
    /** The scan and its printing, as [RepeatGuard] records them; [method] is a [Method] name. */
    data class Scan(val id: Long, val cardId: String, val name: String, val method: String, val deleted: Boolean = false)

    interface Store {
        /** The saved scan and when its card was last seen; null when none is saved. */
        fun read(): Pair<Scan, Long>?
        fun write(scan: Scan, seenAt: Long)
        fun clear()
    }

    private var scan: Scan? = null
    private var epoch = 0
    private var savedAt = Long.MIN_VALUE

    /** The scan whose card was in view when the scanner last ran, if that was recent. */
    @Synchronized
    fun carried(): Scan? {
        val (saved, seenAt) = store.read() ?: return null
        return saved.takeIf { clock() - seenAt <= maxAgeMs }
    }

    /** [scan] was added (or taken over at the start) for the card in presence [epoch]. */
    @Synchronized
    fun added(scan: Scan, epoch: Int) {
        this.scan = scan
        this.epoch = epoch
        save(scan)
    }

    /**
     * The user deleted the scan (a false match) holding [cardId] (its printing then: they may
     * have picked another by hand since the add): that card stays out while in view.
     */
    @Synchronized
    fun deleted(scanId: Long, cardId: String, name: String) {
        val current = scan?.takeIf { it.id == scanId } ?: return
        scan = current.copy(cardId = cardId, name = name, deleted = true)
        save(scan!!)
    }

    /** The delete was undone. */
    @Synchronized
    fun restored(scanId: Long) {
        val current = scan?.takeIf { it.id == scanId } ?: return
        scan = current.copy(deleted = false)
        save(scan!!)
    }

    /** A frame was read; [identified]: it showed the accepted card. */
    @Synchronized
    fun frame(identified: Boolean, epoch: Int) {
        val current = scan ?: return
        if (epoch != this.epoch) {
            scan = null
            store.clear()
            return
        }
        if (identified && clock() - savedAt >= saveEveryMs) save(current)
    }

    private fun save(scan: Scan) {
        savedAt = clock()
        store.write(scan, savedAt)
    }
}
