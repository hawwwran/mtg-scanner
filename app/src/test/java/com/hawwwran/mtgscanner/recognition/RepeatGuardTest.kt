package com.hawwwran.mtgscanner.recognition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
    fun `a deleted false match stays out while in view, in any printing`() {
        guard.recorded(7, "ltr-307", "Elrond, Lord of Rivendell", Method.TITLE_AND_IMAGE, 0)
        guard.deleted(7, "Elrond, Lord of Rivendell")
        assertEquals(RepeatGuard.Decision.Skip, guard.decide("ltr-307", "Elrond, Lord of Rivendell", Method.COLLECTOR_LINE, 0))
        assertEquals(RepeatGuard.Decision.Skip, guard.decide("ltr-799", "Elrond, Lord of Rivendell", Method.COLLECTOR_LINE, 0))
        // The camera covered: a new presence reads it afresh.
        assertEquals(RepeatGuard.Decision.Add, guard.decide("ltr-307", "Elrond, Lord of Rivendell", Method.COLLECTOR_LINE, 1))
        // Undone: the scan counts again, and a better read upgrades it.
        guard.restored(7)
        assertEquals(RepeatGuard.Decision.Upgrade(7), guard.decide("ltr-307", "Elrond, Lord of Rivendell", Method.COLLECTOR_LINE, 0))
    }

    @Test
    fun `a misread deleted, the card it misread is the card in view again`() {
        // The user's sequence: the right card, a misread of it, the misread deleted. Before,
        // the right card's next read was added a second time, and the misread after it again.
        guard.recorded(1, "who-311", "Sungrass Prairie", Method.COLLECTOR_LINE, 0)
        guard.recorded(2, "mom-12", "Glacial Fortress", Method.NAME_ONLY, 0)
        guard.deleted(2, "Glacial Fortress")
        assertEquals(1L to "Sungrass Prairie", guard.last(0))
        assertEquals(RepeatGuard.Decision.Skip, guard.decide("who-311", "Sungrass Prairie", Method.COLLECTOR_LINE, 0))
        assertEquals(RepeatGuard.Decision.Skip, guard.decide("mom-12", "Glacial Fortress", Method.NAME_ONLY, 0))
        assertEquals(RepeatGuard.Decision.Add, guard.decide("mh2-259", "Urza's Saga", Method.COLLECTOR_LINE, 0))
    }

    @Test
    fun `a deleted card is let back once the next card is added`() {
        // Cards put one over another without a text-free moment: a real copy can come later.
        guard.recorded(1, "who-311", "Sungrass Prairie", Method.COLLECTOR_LINE, 0)
        guard.recorded(2, "mom-12", "Glacial Fortress", Method.NAME_ONLY, 0)
        guard.deleted(2, "Glacial Fortress")
        assertEquals(RepeatGuard.Decision.Skip, guard.decide("mom-12", "Glacial Fortress", Method.NAME_ONLY, 0))
        guard.recorded(3, "mh2-259", "Urza's Saga", Method.COLLECTOR_LINE, 0)
        assertEquals(RepeatGuard.Decision.Add, guard.decide("mom-12", "Glacial Fortress", Method.NAME_ONLY, 0))
    }

    @Test
    fun `an upgrade is no next card`() {
        guard.recorded(1, "mh2-default", "Sungrass Prairie", Method.NAME_ONLY, 0)
        guard.recorded(2, "mom-12", "Glacial Fortress", Method.NAME_ONLY, 0)
        guard.deleted(2, "Glacial Fortress")
        guard.recorded(1, "who-311", "Sungrass Prairie", Method.COLLECTOR_LINE, 0)
        assertEquals(RepeatGuard.Decision.Skip, guard.decide("mom-12", "Glacial Fortress", Method.NAME_ONLY, 0))
    }

    @Test
    fun `a scan corrected by hand and then deleted keeps both cards out`() {
        // Re-reads still name the misread; the card it was corrected to was deleted too.
        guard.recorded(2, "mom-12", "Glacial Fortress", Method.NAME_ONLY, 0)
        guard.deleted(2, "Sungrass Prairie")
        assertEquals(RepeatGuard.Decision.Skip, guard.decide("mom-12", "Glacial Fortress", Method.NAME_ONLY, 0))
        assertEquals(RepeatGuard.Decision.Skip, guard.decide("who-311", "Sungrass Prairie", Method.COLLECTOR_LINE, 0))
    }

    @Test
    fun `a card put over another and then the first again are three cards`() {
        // One presence: no text-free moment between them. Only the last add is the card in view.
        guard.recorded(1, "who-311", "Sungrass Prairie", Method.COLLECTOR_LINE, 0)
        guard.recorded(2, "mh2-259", "Urza's Saga", Method.COLLECTOR_LINE, 0)
        assertEquals(RepeatGuard.Decision.Add, guard.decide("who-311", "Sungrass Prairie", Method.COLLECTOR_LINE, 0))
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

    @Test
    fun `a forest swapped in for another is another copy, not a correction`() {
        // Device, 2026-10-16: HOU 189 pinned by the zoomed bottom line, then DDU 31 read under the
        // same title; the upgrade overwrote the first forest. Its photo is 161 bits nearer HOU 189.
        assertTrue(RepeatGuard.isAnotherCopy(Method.ZOOMED_LINE, earlierPhotoGap = 161, frameGap = 150))
        assertTrue(RepeatGuard.isAnotherCopy(Method.TITLE_AND_IMAGE, earlierPhotoGap = 120, frameGap = 130))
        assertTrue(RepeatGuard.isAnotherCopy(Method.MANUAL, earlierPhotoGap = 120, frameGap = 130))
    }

    @Test
    fun `a misread printing is still corrected`() {
        // A digit misread by the copyright named a printing with other art: the earlier photo
        // shows the art of the printing the bottom line names now.
        assertFalse(RepeatGuard.isAnotherCopy(Method.TITLE_AND_NUMBER, earlierPhotoGap = -140, frameGap = 140))
        // The same art in a retro frame: neither photo tells the two apart.
        assertFalse(RepeatGuard.isAnotherCopy(Method.TITLE_AND_NUMBER, earlierPhotoGap = 30, frameGap = 35))
        // Same-art reprints of other sets look alike.
        assertFalse(RepeatGuard.isAnotherCopy(Method.TITLE_AND_IMAGE, earlierPhotoGap = 3, frameGap = 4))
    }

    @Test
    fun `without the picture's verdict it is a correction`() {
        assertFalse(RepeatGuard.isAnotherCopy(Method.ZOOMED_LINE, earlierPhotoGap = null, frameGap = 150))
        assertFalse(RepeatGuard.isAnotherCopy(Method.ZOOMED_LINE, earlierPhotoGap = 161, frameGap = null))
        // A hand pick of another card: its printing isn't among this card's, so no verdict.
        assertFalse(RepeatGuard.isAnotherCopy(Method.MANUAL, earlierPhotoGap = null, frameGap = null))
    }

    @Test
    fun `a guessed printing is corrected whatever the photos show`() {
        // Scryfall's default printing for a title has whatever art; the card in hand another.
        assertFalse(RepeatGuard.isAnotherCopy(Method.NAME_ONLY, earlierPhotoGap = 130, frameGap = 130))
        assertFalse(RepeatGuard.isAnotherCopy(Method.TITLE_AND_DETAILS, earlierPhotoGap = 130, frameGap = 130))
    }

    @Test
    fun `a scan from before a restart is the card in view, until it leaves`() {
        guard.recordedEarlier(5, "h1r-24", "Weather the Storm", Method.TITLE_AND_IMAGE)
        assertEquals(RepeatGuard.Decision.Skip, guard.decide("h1r-24", "Weather the Storm", Method.TITLE_AND_IMAGE, 0))
        assertEquals(RepeatGuard.Decision.Add, guard.decide("h1r-24", "Weather the Storm", Method.TITLE_AND_IMAGE, 1))
        // Something recorded in this run already stands.
        guard.recorded(6, "who-311", "Sungrass Prairie", Method.COLLECTOR_LINE, 0)
        guard.recordedEarlier(5, "h1r-24", "Weather the Storm", Method.TITLE_AND_IMAGE)
        assertEquals(RepeatGuard.Decision.Skip, guard.decide("who-311", "Sungrass Prairie", Method.COLLECTOR_LINE, 0))
    }
}
