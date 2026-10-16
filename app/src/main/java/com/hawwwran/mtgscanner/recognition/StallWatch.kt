package com.hawwwran.mtgscanner.recognition

/**
 * Notices a card that stays in view without being identified: frames keep reading text but the
 * voter accepts no card (a foreign-language card, a title OCR misreads differently each time).
 * After [stallAfterMs] of that, [offer] says so, once per presence, and the user is offered the
 * likeliest cards to pick from. A presence ends when no text is read for [goneAfterMs] or a
 * card is accepted. Synchronized: frames arrive on the analyzer thread, picks on main.
 */
class StallWatch(
    private val stallAfterMs: Long = 5000,
    private val goneAfterMs: Long = 1200,
) {
    private var since = NONE
    private var lastTextAt = NONE
    private var fired = false

    /** Titles read during the presence, the best read of each: OCR may name a different card each frame. */
    private val titles = LinkedHashMap<String, NameMatch>()

    /** Counts presences, so a pick made after its card left can tell. */
    var presence = 0
        private set

    /** True when this frame completes [stallAfterMs] of the card in view going unidentified. [identified]: it is the voter's accepted card. */
    @Synchronized
    fun offer(reading: FrameReading, identified: Boolean, nowMs: Long): Boolean {
        if (identified) {
            end()
            return false
        }
        if (!reading.readsText) {
            if (since != NONE && nowMs - lastTextAt > goneAfterMs) end()
            return false
        }
        if (since == NONE) {
            since = nowMs
            presence++
        }
        lastTextAt = nowMs
        reading.name?.let { t -> if (t.score > (titles[t.name]?.score ?: -1.0)) titles[t.name] = t }
        if (fired || nowMs - since < stallAfterMs) return false
        fired = true
        return true
    }

    @Synchronized
    fun titles(): List<NameMatch> = titles.values.toList()

    /** Whether [presence] is the one going on now. */
    @Synchronized
    fun isCurrent(presence: Int): Boolean = since != NONE && presence == this.presence

    /**
     * Frames come again after scanning was held: the time without frames isn't the card gone, and
     * the stall clock starts again (the user was busy with a picker, not waiting on the card).
     */
    @Synchronized
    fun resumed(nowMs: Long) {
        if (since == NONE) return
        since = nowMs
        lastTextAt = nowMs
    }

    /** Scanning was paused: the card in view may be another one by now. */
    @Synchronized
    fun reset() = end()

    private fun end() {
        since = NONE
        lastTextAt = NONE
        fired = false
        titles.clear()
    }

    private companion object {
        const val NONE = Long.MIN_VALUE
    }
}
