package com.hawwwran.mtgscanner.recognition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
        // RepeatGuard turns the second acceptance into an upgrade of the first scan.
        val v = ScanVoter()
        v.offer(prairieTitle, 0)
        v.offer(prairieTitle, 100)
        assertEquals(prairieTitle, v.offer(prairieTitle, 200))
        assertNull(v.offer(prairieBottom, 300))
        assertEquals(prairieBottom, v.offer(prairieBottom, 400))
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
        assertEquals(reprint, v.offer(reprint, 300))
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
    fun `swapping to a different card adds it without a removal gap`() {
        val v = ScanVoter()
        v.offer(prairie, 0)
        v.offer(prairie, 100)
        assertNull(v.offer(fortress, 200))
        assertEquals(fortress, v.offer(fortress, 300))
    }

    @Test
    fun `resolving a bottom-only card lets later title reads match it`() {
        val v = ScanVoter()
        v.offer(prairieBottom, 0)
        val accepted = v.offer(prairieBottom, 100)!!
        v.resolved(accepted, "Sungrass Prairie")
        for (t in 200L..500L step 100) assertNull(v.offer(prairieTitle, t))
    }
}
