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
}

/**
 * Turns a stream of per-frame observations into "add this card" decisions for continuous
 * scanning.
 *
 * - A card is accepted after [required] agreeing frames ([requiredNameOnly] when no
 *   collector line was read, since a name alone is the weaker signal). One stray frame
 *   resets the count, so a single misread never adds a card.
 * - The accepted card is not added again while it stays in view. Once no card text has
 *   been seen for [goneAfterMs], the card counts as removed and [presenceEpoch] advances,
 *   so the same card shown again (a second copy) is added again. The accepted card's set
 *   line read alone counts as its text: OCR can miss a title for over a second (a showcase
 *   font, the mana cost run into it), and a card under a scanning box was added again and
 *   again. Only frames that read nothing end a presence, and the time scanning was held
 *   ([resumed]) doesn't count.
 * - After a title-only acceptance, frames that read the collector line vote again;
 *   [RepeatGuard] turns that second acceptance into an upgrade of the first add.
 *
 * Synchronized: the analyzer thread feeds frames while resolution callbacks arrive on main.
 */
class ScanVoter(
    private val required: Int = 2,
    private val requiredNameOnly: Int = 3,
    private val goneAfterMs: Long = 1200,
) {
    private var candidate: Observation? = null
    private var count = 0
    private var accepted: Observation? = null
    /** The accepted card's set, once known (its collector line, or the resolved card). */
    private var acceptedSet: String? = null
    private var lastSeenAt = Long.MIN_VALUE

    @Volatile
    var presenceEpoch = 0
        private set

    /** Returns the observation to add when this frame completes a vote, else null. [setCode]: a set line the frame read. */
    @Synchronized
    fun offer(obs: Observation, nowMs: Long, setCode: String? = null): Observation? {
        if (obs.isEmpty) {
            // Tokens and emblems are filed under "t" + their set ("tdsk"); the line prints the set.
            if (setCode != null && (setCode == acceptedSet || "t$setCode" == acceptedSet)) {
                lastSeenAt = nowMs
                return null
            }
            if (lastSeenAt != Long.MIN_VALUE && nowMs - lastSeenAt > goneAfterMs) {
                if (accepted != null) presenceEpoch++
                accepted = null
                acceptedSet = null
                candidate = null
                count = 0
                lastSeenAt = Long.MIN_VALUE
            }
            return null
        }
        lastSeenAt = nowMs

        accepted?.let {
            // A collector read of a card accepted by title alone still gets voted on, so the
            // add can be upgraded to the exact printing (see RepeatGuard).
            val pinsPrinting = it.collectorKey == null && obs.collectorKey != null
            if (obs.agreesWith(it) && !pinsPrinting) {
                candidate = null
                count = 0
                return null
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
        accepted = winner
        acceptedSet = winner.collectorKey?.substringBefore('/')
        candidate = null
        count = 0
        return winner
    }

    /** Frames come again after scanning was held (a picker open over the card): the time without frames isn't the card gone. */
    @Synchronized
    fun resumed(nowMs: Long) {
        if (lastSeenAt != Long.MIN_VALUE) lastSeenAt = nowMs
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
