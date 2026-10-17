package com.hawwwran.mtgscanner.recognition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanVoterTest {

    private val prairie = Observation("who/311", "Sungrass Prairie")
    private val prairieBottom = Observation("who/311", null)
    private val prairieTitle = Observation(null, "Sungrass Prairie")
    private val fortress = Observation("who/285", "Glacial Fortress")
    private val none = Observation(null, null)

    @Test
    fun `two agreeing collector reads add the card`() {
        val v = ScanVoter()
        assertNull(v.offer(prairie, 0))
        assertEquals(prairie, v.offer(prairie, 100))
    }

    @Test
    fun `a title-only card needs three reads`() {
        val v = ScanVoter()
        assertNull(v.offer(prairieTitle, 0))
        assertNull(v.offer(prairieTitle, 100))
        assertEquals(prairieTitle, v.offer(prairieTitle, 200))
    }

    @Test
    fun `a title-only frame and a full frame of the same card support each other`() {
        val v = ScanVoter()
        assertNull(v.offer(prairieTitle, 0))
        assertEquals(prairie, v.offer(prairie, 100))
    }

    @Test
    fun `title-only then bottom-only frames share nothing and vote separately`() {
        // RepeatGuard turns the second acceptance into an upgrade of the first scan. Nothing in
        // the title read contradicts the bottom line, so it needn't wait.
        val v = ScanVoter()
        v.offer(prairieTitle, 0)
        v.offer(prairieTitle, 100)
        assertEquals(prairieTitle, v.offer(prairieTitle, 200))
        assertNull(v.offer(prairieBottom, 300))
        assertEquals(prairieBottom, v.offer(prairieBottom, 400))
    }

    @Test
    fun `a title read before the card's bottom line doesn't hold it back`() {
        val v = ScanVoter()
        assertNull(v.offer(prairieTitle, 0))
        assertNull(v.offer(prairieBottom, 100))
        assertEquals(prairieBottom, v.offer(prairieBottom, 200))
    }

    @Test
    fun `full frames after a title-only acceptance vote again to pin the printing`() {
        val v = ScanVoter()
        v.offer(prairieTitle, 0)
        v.offer(prairieTitle, 100)
        v.offer(prairieTitle, 200)
        assertNull(v.offer(prairie, 300))
        assertEquals(prairie, v.offer(prairie, 400))
        assertNull(v.offer(prairie, 500))
        assertNull(v.offer(prairieTitle, 600))
    }

    @Test
    fun `another printing of the same title is a new card`() {
        val v = ScanVoter()
        v.offer(prairie, 0)
        v.offer(prairie, 100)
        val reprint = Observation("abc/12", "Sungrass Prairie")
        assertNull(v.offer(reprint, 200))
        assertNull(v.offer(reprint, 300))
        assertEquals(reprint, v.offer(reprint, 1400))
    }

    @Test
    fun `a card in view is added once`() {
        val v = ScanVoter()
        v.offer(prairie, 0)
        assertNotNull(v.offer(prairie, 100))
        for (t in 200L..2000L step 100) assertNull(v.offer(prairie, t))
        assertNull(v.offer(prairieTitle, 2100))
    }

    @Test
    fun `a single misread does not add anything`() {
        val v = ScanVoter()
        assertNull(v.offer(prairie, 0))
        assertNull(v.offer(fortress, 100))
        assertNull(v.offer(prairie, 200))
    }

    @Test
    fun `brief dropouts do not count as removal`() {
        val v = ScanVoter()
        v.offer(prairie, 0)
        v.offer(prairie, 100)
        assertNull(v.offer(none, 500))
        assertNull(v.offer(prairie, 900))
        assertEquals(0, v.presenceEpoch)
    }

    @Test
    fun `the same card shown again after removal is added again`() {
        val v = ScanVoter()
        v.offer(prairie, 0)
        v.offer(prairie, 100)
        assertNull(v.offer(none, 1500))
        assertEquals(1, v.presenceEpoch)
        assertNull(v.offer(prairie, 1600))
        assertEquals(prairie, v.offer(prairie, 1700))
    }

    @Test
    fun `the card's set line read alone keeps it in view`() {
        // Scanning box: OCR missed the showcase title for over a second while the set line read.
        val v = ScanVoter()
        v.offer(prairieTitle, 0)
        v.offer(prairieTitle, 100)
        v.resolved(v.offer(prairieTitle, 200)!!, "Sungrass Prairie", "who")
        for (t in 600L..3000L step 600) assertNull(v.offer(none, t, setCode = "who"))
        assertEquals(0, v.presenceEpoch)
        for (t in 3100L..3300L step 100) assertNull(v.offer(prairieTitle, t))
    }

    @Test
    fun `another set's line doesn't keep the card in view`() {
        // A neighbouring card's bottom line.
        val v = ScanVoter()
        v.offer(prairie, 0)
        v.offer(prairie, 100)
        assertNull(v.offer(none, 1500, setCode = "mh3"))
        assertEquals(1, v.presenceEpoch)
    }

    @Test
    fun `a token's set line keeps it in view`() {
        // Scryfall files a DSK token under tdsk; its line prints DSK.
        val v = ScanVoter()
        v.offer(prairieTitle, 0)
        v.offer(prairieTitle, 100)
        v.resolved(v.offer(prairieTitle, 200)!!, "Sungrass Prairie", "tdsk")
        assertNull(v.offer(none, 1000, setCode = "dsk"))
        assertNull(v.offer(none, 2000, setCode = "dsk"))
        assertEquals(0, v.presenceEpoch)
    }

    @Test
    fun `time scanning was held does not count as the card gone`() {
        val v = ScanVoter()
        v.offer(prairie, 0)
        v.offer(prairie, 100)
        v.resumed(5000)
        assertNull(v.offer(none, 5500))
        assertNull(v.offer(prairie, 5600))
        assertEquals(0, v.presenceEpoch)
    }

    @Test
    fun `a set line read alone adds nothing`() {
        val v = ScanVoter()
        for (t in 0L..500L step 100) assertNull(v.offer(none, t, setCode = "who"))
    }

    @Test
    fun `a card swapped in without a removal gap is added once it held`() {
        val v = ScanVoter()
        v.offer(prairie, 0)
        v.offer(prairie, 100)
        assertNull(v.offer(fortress, 200))
        assertNull(v.offer(fortress, 300))
        assertNull(v.offer(fortress, 1000))
        assertEquals(fortress, v.offer(fortress, 1400))
    }

    @Test
    fun `a card in view misread as another for a few frames adds nothing`() {
        // The vivo reads ~4 frames a second: three in a row is under a second.
        val v = ScanVoter()
        v.offer(prairie, 0)
        assertNotNull(v.offer(prairie, 275))
        for (t in listOf(550L, 825L, 1100L)) assertNull(v.offer(fortress, t))
        for (t in 1375L..4000L step 275) assertNull(v.offer(prairie, t))
        for (t in listOf(4300L, 4600L, 4900L)) assertNull(v.offer(fortress, t))
        assertNull(v.offer(prairie, 5200))
        assertEquals(0, v.presenceEpoch)
    }

    @Test
    fun `a card put over another is added, not what the two read as on the way`() {
        val urza = Observation("mh2/259", "Urza's Saga")
        val v = ScanVoter()
        v.offer(prairie, 0)
        assertNotNull(v.offer(prairie, 275))
        // The hand over both: the prairie's bottom line under the new card's title reads as a third card.
        assertNull(v.offer(fortress, 550))
        assertNull(v.offer(fortress, 825))
        assertNull(v.offer(none, 1100))
        // 1.2 s after the third card was last read.
        for (t in 1375L..1925L step 275) assertNull(v.offer(urza, t))
        assertEquals(urza, v.offer(urza, 2200))
    }

    @Test
    fun `frames reading nothing don't break a card holding`() {
        val v = ScanVoter()
        v.offer(prairie, 0)
        v.offer(prairie, 100)
        assertNull(v.offer(fortress, 200))
        assertNull(v.offer(none, 500))
        assertNull(v.offer(fortress, 800))
        assertNull(v.offer(none, 1100))
        assertEquals(fortress, v.offer(fortress, 1400))
    }

    @Test
    fun `the first card of a presence goes by its frames alone`() {
        // Its line misread now and then must not hold it back for good.
        val v = ScanVoter()
        assertNull(v.offer(fortress, 0))
        assertNull(v.offer(prairie, 275))
        assertEquals(prairie, v.offer(prairie, 550))
    }

    @Test
    fun `time scanning was held doesn't count as a card holding`() {
        val v = ScanVoter()
        v.offer(prairie, 0)
        v.offer(prairie, 100)
        assertNull(v.offer(fortress, 200))
        v.resumed(5000)
        assertNull(v.offer(fortress, 5100))
        assertNull(v.offer(fortress, 5200))
        assertEquals(fortress, v.offer(fortress, 6300))
    }

    @Test
    fun `resolving a bottom-only card lets later title reads match it`() {
        val v = ScanVoter()
        v.offer(prairieBottom, 0)
        val accepted = v.offer(prairieBottom, 100)!!
        v.resolved(accepted, "Sungrass Prairie", "who")
        for (t in 200L..500L step 100) assertNull(v.offer(prairieTitle, t))
    }

    @Test
    fun `a card the user named counts as accepted until it leaves`() {
        val v = ScanVoter()
        assertNull(v.offer(none, 0))
        v.adopt("Sungrass Prairie", "who", 100)
        assertTrue(v.identified(100))
        for (t in 200L..500L step 100) assertNull(v.offer(prairieTitle, t))
        // Its title covered: frames read text but no card, and that text is all there is of it.
        for (t in 600L..6000L step 300) assertNull(v.offer(none, t, readsText = true))
        assertTrue(v.identified(6000))
        assertEquals(0, v.presenceEpoch)
        assertNull(v.offer(none, 6500))
        assertNull(v.offer(none, 7300))
        assertFalse(v.identified(7300))
        assertEquals(1, v.presenceEpoch)
    }

    @Test
    fun `a named card stays identified through misreads of its title`() {
        val v = ScanVoter()
        v.adopt("Glamorous Outlaw", "snc", 0)
        // The stall was OCR naming a different card each frame; it goes on after the pick.
        listOf("Glacial Fortress", "Glamorous Outlay", "Gloomy Outlaw", "Urza's Saga").forEachIndexed { i, name ->
            assertNull(v.offer(Observation(null, name), 600L + 600 * i, readsText = true))
        }
        assertTrue(v.identified(2400))
    }

    @Test
    fun `another card's misreads keep the presence but aren't the accepted card`() {
        val v = ScanVoter()
        v.offer(prairie, 0)
        assertNotNull(v.offer(prairie, 100))
        assertTrue(v.identified(100))
        // Swapped for a card whose title reads as a different fuzzy name each frame.
        listOf("Glacial Fortress", "Glamorous Outlaw", "Glacial Floodplain", "Urza's Saga").forEachIndexed { i, name ->
            assertNull(v.offer(Observation(null, name), 400L + 400 * i))
        }
        assertFalse(v.identified(1700))
        assertEquals(0, v.presenceEpoch)
    }

    @Test
    fun `naming a card is ignored once one was accepted`() {
        val v = ScanVoter()
        v.offer(fortress, 0)
        assertNotNull(v.offer(fortress, 100))
        v.adopt("Sungrass Prairie", "who", 200)
        // Still the fortress in view: its frames are no new card, the prairie's title is.
        assertNull(v.offer(fortress, 300))
        assertNull(v.offer(prairieTitle, 400))
        assertNull(v.offer(prairieTitle, 500))
        assertNull(v.offer(prairieTitle, 600))
        assertEquals(prairieTitle, v.offer(prairieTitle, 1600))
    }
}
