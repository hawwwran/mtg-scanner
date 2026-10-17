package com.hawwwran.mtgscanner.recognition

/** What one camera frame said about the card in view. Both null = no card text read. */
data class Observation(val collectorKey: String?, val name: String?) {
    val isEmpty: Boolean get() = collectorKey == null && name == null

    /**
     * Same card if the collector keys match, or if either lacks one and the names match. Two
     * different numbers under one title are different printings (or a misread, which then has
     * to win its own vote).
     */
    fun agreesWith(other: Observation): Boolean {
        if (collectorKey != null && other.collectorKey != null) return collectorKey == other.collectorKey
        return name != null && name == other.name
    }

    /** Can't be one card, by the same rule; a title-only and a bottom-only read just share nothing. */
    fun conflictsWith(other: Observation): Boolean {
        if (collectorKey != null && other.collectorKey != null) return collectorKey != other.collectorKey
        return name != null && other.name != null && name != other.name
    }
}

/**
 * Turns a stream of per-frame observations into "add this card" decisions for continuous
 * scanning.
 *
 * - A card is accepted after [required] agreeing frames ([requiredNameOnly] when no
 *   collector line was read, since a name alone is the weaker signal). One stray frame
 *   resets the count, so a single misread never adds a card.
 * - Once a card was accepted in the presence, another is accepted only when [settleMs] have
 *   passed since text contradicting it was last read (the accepted card, a misread, two cards
 *   read as one while one is put over the other). A card that stayed in view was misread as
 *   another for a few frames in a row, and a card being put down was read as a third card on
 *   its way; both were added next to the right one. Nobody swaps cards that fast on purpose.
 *   The first card of a presence goes by its frames alone, as before: a line misread now and
 *   then would otherwise hold it back for good.
 * - The accepted card is not added again while it stays in view. Once no card text has
 *   been seen for [goneAfterMs], the card counts as removed and [presenceEpoch] advances,
 *   so the same card shown again (a second copy) is added again. The accepted card's set
 *   line read alone counts as its text: OCR can miss a title for over a second (a showcase
 *   font, the mana cost run into it), and a card under a scanning box was added again and
 *   again. Only frames that read nothing end a presence, and the time scanning was held
 *   ([resumed]) doesn't count. A card the user named ([adopt]) reads as nothing, so any text
 *   in view counts as it.
 * - After a title-only acceptance, frames that read the collector line vote again;
 *   [RepeatGuard] turns that second acceptance into an upgrade of the first add.
 *
 * Synchronized: the analyzer thread feeds frames while resolution callbacks arrive on main.
 */
class ScanVoter(
    private val required: Int = 2,
    private val requiredNameOnly: Int = 3,
    private val goneAfterMs: Long = 1200,
    private val settleMs: Long = 1200,
) {
    private var candidate: Observation? = null
    private var count = 0

    /** This presence's card text of the last [settleMs], oldest first: what a new card has to outlast. */
    private val recentText = ArrayDeque<Pair<Long, Observation>>()

    private var accepted: Observation? = null
    /** The accepted card's set, once known (its collector line, or the resolved card). */
    private var acceptedSet: String? = null
    private var lastSeenAt = Long.MIN_VALUE

    /** When a frame last showed the accepted card itself, not just some card's text. */
    private var acceptedSeenAt = Long.MIN_VALUE

    /** The accepted card is one the user named ([adopt]). */
    private var adopted = false

    @Volatile
    var presenceEpoch = 0
        private set

    /**
     * The card in view is the accepted one. Another card's text keeps the presence going (a
     * misread title is card text too) but isn't the accepted card.
     */
    @Synchronized
    fun identified(nowMs: Long): Boolean = accepted != null && nowMs - acceptedSeenAt <= goneAfterMs

    /**
     * Returns the observation to add when this frame completes a vote, else null. [setCode]: a
     * set line the frame read; [readsText]: the frame reads text at all ([FrameReading.readsText]).
     */
    @Synchronized
    fun offer(obs: Observation, nowMs: Long, setCode: String? = null, readsText: Boolean = false): Observation? {
        // A card the user named reads as nothing, or as other cards' names: text in view is all there is of it.
        if (adopted && readsText) acceptedSeenAt = nowMs
        if (obs.isEmpty) {
            // Tokens and emblems are filed under "t" + their set ("tdsk"); the line prints the set.
            val ownSetLine = setCode != null && (setCode == acceptedSet || "t$setCode" == acceptedSet)
            if (ownSetLine || (adopted && readsText)) {
                lastSeenAt = nowMs
                acceptedSeenAt = nowMs
                return null
            }
            if (lastSeenAt != Long.MIN_VALUE && nowMs - lastSeenAt > goneAfterMs) {
                if (accepted != null) presenceEpoch++
                accepted = null
                acceptedSet = null
                adopted = false
                candidate = null
                count = 0
                recentText.clear()
                lastSeenAt = Long.MIN_VALUE
            }
            return null
        }
        lastSeenAt = nowMs
        recentText.addLast(nowMs to obs)
        while (recentText.isNotEmpty() && nowMs - recentText.first().first >= settleMs) recentText.removeFirst()

        accepted?.let {
            if (obs.agreesWith(it)) {
                acceptedSeenAt = nowMs
                // A collector read of a card accepted by title alone still gets voted on, so the
                // add can be upgraded to the exact printing (see RepeatGuard).
                val pinsPrinting = it.collectorKey == null && obs.collectorKey != null
                if (!pinsPrinting) {
                    candidate = null
                    count = 0
                    return null
                }
            }
        }

        val current = candidate
        if (current != null && obs.agreesWith(current)) {
            count++
            candidate = Observation(current.collectorKey ?: obs.collectorKey, current.name ?: obs.name)
        } else {
            candidate = obs
            count = 1
        }

        val winner = candidate!!
        val needed = if (winner.collectorKey != null) required else requiredNameOnly
        if (count < needed) return null
        // The card as voted, title and collector line together (maybe read in different frames).
        if (accepted != null && recentText.any { (_, seen) -> seen.conflictsWith(winner) }) return null
        accepted = winner
        acceptedSet = winner.collectorKey?.substringBefore('/')
        acceptedSeenAt = nowMs
        adopted = false
        candidate = null
        count = 0
        return winner
    }

    /** The scanner was away long enough that the card in view may be another: the next one is a new card. */
    @Synchronized
    fun forget() {
        if (accepted != null) presenceEpoch++
        accepted = null
        acceptedSet = null
        adopted = false
        candidate = null
        count = 0
        recentText.clear()
        lastSeenAt = Long.MIN_VALUE
    }

    /**
     * Frames come again after scanning was held (a picker open over the card): the time without
     * frames isn't the card gone, nor a card outlasting the text read before it, so a vote under
     * way starts over and that text counts as just read.
     */
    @Synchronized
    fun resumed(nowMs: Long) {
        if (lastSeenAt != Long.MIN_VALUE) lastSeenAt = nowMs
        if (accepted != null) acceptedSeenAt = nowMs
        candidate = null
        count = 0
        val texts = recentText.map { it.second }
        recentText.clear()
        texts.forEach { recentText.addLast(nowMs to it) }
    }

    /**
     * The user named the card in view (scanning couldn't identify it): it counts as accepted, so
     * its own frames are no new card. Ignored when a card was accepted meanwhile.
     */
    @Synchronized
    fun adopt(name: String, set: String, nowMs: Long) {
        if (accepted != null) return
        accepted = Observation(null, name)
        acceptedSet = set
        adopted = true
        candidate = null
        count = 0
        // The presence then ends as any other does, when no text is read for a while.
        lastSeenAt = nowMs
        acceptedSeenAt = nowMs
    }

    /**
     * Fills in the name once a collector-only acceptance is resolved, so later title reads
     * of the same card match, and the set of a title-only one. Ignored if another card has been
     * accepted meanwhile.
     */
    @Synchronized
    fun resolved(obs: Observation, name: String, set: String) {
        val current = accepted ?: return
        if (current != obs) return
        if (current.name == null) accepted = current.copy(name = name)
        acceptedSet = set
    }
}
