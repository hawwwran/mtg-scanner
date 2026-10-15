package com.hawwwran.mtgscanner.recognition

import org.junit.Assert.assertEquals
import org.junit.Test

class RepeatGuardTest {

    private val guard = RepeatGuard()

    @Test
    fun `first card is added`() {
        assertEquals(RepeatGuard.Decision.Add, guard.decide("who-311", "Sungrass Prairie", Method.COLLECTOR_LINE, 0))
    }

    @Test
    fun `same card in the same presence is skipped`() {
        guard.recorded(1, "who-311", "Sungrass Prairie", Method.COLLECTOR_LINE, 0)
        assertEquals(RepeatGuard.Decision.Skip, guard.decide("who-311", "Sungrass Prairie", Method.NAME_ONLY, 0))
        assertEquals(RepeatGuard.Decision.Skip, guard.decide("who-311", "Sungrass Prairie", Method.COLLECTOR_LINE, 0))
    }

    @Test
    fun `a deleted false match isn't re-added while in view, another printing of it is`() {
        guard.recorded(7, "ltr-307", "Elrond, Lord of Rivendell", Method.TITLE_AND_IMAGE, 0)
        guard.deleted(7, "ltr-307")
        assertEquals(RepeatGuard.Decision.Skip, guard.decide("ltr-307", "Elrond, Lord of Rivendell", Method.COLLECTOR_LINE, 0))
        assertEquals(RepeatGuard.Decision.Add, guard.decide("ltr-799", "Elrond, Lord of Rivendell", Method.COLLECTOR_LINE, 0))
        // Undone: the scan counts again, and a better read upgrades it.
        guard.restored(7)
        assertEquals(RepeatGuard.Decision.Upgrade(7), guard.decide("ltr-307", "Elrond, Lord of Rivendell", Method.COLLECTOR_LINE, 0))
    }

    @Test
    fun `an exact read upgrades an earlier title-only add`() {
        guard.recorded(7, "mh2-default", "Sungrass Prairie", Method.NAME_ONLY, 0)
        assertEquals(RepeatGuard.Decision.Upgrade(7), guard.decide("who-311", "Sungrass Prairie", Method.COLLECTOR_LINE, 0))
    }

    @Test
    fun `the bottom line corrects a printing chosen by the number by the copyright`() {
        guard.recorded(7, "mh2-175", "Squirrel Sovereign", Method.TITLE_AND_NUMBER, 0)
        assertEquals(RepeatGuard.Decision.Upgrade(7), guard.decide("mh2-415", "Squirrel Sovereign", Method.COLLECTOR_LINE, 0))
    }

    @Test
    fun `a planeswalker and its emblem are two cards`() {
        guard.recorded(7, "dsk-220", "Kaito, Bane of Nightmares", Method.COLLECTOR_LINE, 0)
        assertEquals(RepeatGuard.Decision.Add, guard.decide("tdsk-17", "Kaito, Bane of Nightmares Emblem", Method.COLLECTOR_LINE, 0))
    }

    @Test
    fun `two different numbers by the copyright are one card read twice`() {
        guard.recorded(7, "mh2-413", "Squirrel Sovereign", Method.TITLE_AND_NUMBER, 0)
        assertEquals(RepeatGuard.Decision.Skip, guard.decide("mh2-415", "Squirrel Sovereign", Method.TITLE_AND_NUMBER, 0))
    }

    @Test
    fun `a number read by the copyright is exact too`() {
        guard.recorded(7, "mh2-175", "Squirrel Sovereign", Method.TITLE_AND_DETAILS, 0)
        assertEquals(RepeatGuard.Decision.Upgrade(7), guard.decide("mh2-415", "Squirrel Sovereign", Method.TITLE_AND_NUMBER, 0))
        guard.recorded(7, "mh2-415", "Squirrel Sovereign", Method.TITLE_AND_NUMBER, 0)
        assertEquals(RepeatGuard.Decision.Skip, guard.decide("mh2-415", "Squirrel Sovereign", Method.TITLE_AND_NUMBER, 0))
    }

    @Test
    fun `the same card after removal is a new copy`() {
        guard.recorded(1, "who-311", "Sungrass Prairie", Method.COLLECTOR_LINE, 0)
        assertEquals(RepeatGuard.Decision.Add, guard.decide("who-311", "Sungrass Prairie", Method.COLLECTOR_LINE, 1))
    }

    @Test
    fun `a different card is added`() {
        guard.recorded(1, "who-311", "Sungrass Prairie", Method.COLLECTOR_LINE, 0)
        assertEquals(RepeatGuard.Decision.Add, guard.decide("who-285", "Glacial Fortress", Method.COLLECTOR_LINE, 0))
    }

    @Test
    fun `two exact reads of different printings with one title are two cards`() {
        guard.recorded(1, "dom-250", "Forest", Method.COLLECTOR_LINE, 0)
        assertEquals(RepeatGuard.Decision.Add, guard.decide("m19-280", "Forest", Method.COLLECTOR_LINE, 0))
        assertEquals(RepeatGuard.Decision.Skip, guard.decide("dom-250", "Forest", Method.COLLECTOR_LINE, 0))
    }
}
