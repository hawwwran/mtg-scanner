package com.hawwwran.mtgscanner.recognition

/**
 * Which scan's card is under the camera, kept across restarts: a fresh start knows nothing of the
 * card left in the scanning box and added it again. While the scanner keeps seeing the card it
 * last added ([frame] with it identified) that scan is saved every few seconds; the card leaving
 * (a new presence) clears it. [carried] gives it back at the next start if the scanner last saw
 * it within [maxAgeMs]. Synchronized: frames come on the analyzer thread, adds on main.
 */
class CardInView(
    private val store: Store,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxAgeMs: Long = 30 * 60_000L,
    private val saveEveryMs: Long = 5_000L,
) {
    interface Store {
        /** The saved scan id and when its card was last seen; null when none is saved. */
        fun read(): Pair<Long, Long>?
        fun write(scanId: Long, seenAt: Long)
        fun clear()
    }

    private var scanId: Long? = null
    private var epoch = 0
    private var savedAt = Long.MIN_VALUE

    /** The scan whose card was in view when the scanner last ran, if that was recent. */
    @Synchronized
    fun carried(): Long? {
        val (id, seenAt) = store.read() ?: return null
        return id.takeIf { clock() - seenAt <= maxAgeMs }
    }

    /** [scanId] was added (or taken over at the start) for the card in presence [epoch]. */
    @Synchronized
    fun added(scanId: Long, epoch: Int) {
        this.scanId = scanId
        this.epoch = epoch
        save(scanId)
    }

    /** A frame was read; [identified]: it showed the accepted card. */
    @Synchronized
    fun frame(identified: Boolean, epoch: Int) {
        val id = scanId ?: return
        if (epoch != this.epoch) {
            scanId = null
            store.clear()
            return
        }
        if (identified && clock() - savedAt >= saveEveryMs) save(id)
    }

    private fun save(id: Long) {
        savedAt = clock()
        store.write(id, savedAt)
    }
}
