package com.hawwwran.mtgscanner.recognition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StarTrackerTest {

    private val dsk75 = StarLine("dsk", "75")
    private val woe188 = StarLine("woe", "188")

    @Test
    fun `a star line is its printing's`() {
        assertTrue(dsk75.isOf("dsk", "75"))
        assertTrue(StarLine("dsk", "075").isOf("dsk", "75"))
        // A token shares numbers with its set's cards.
        assertFalse(dsk75.isOf("tdsk", "75"))
        assertFalse(StarLine("tdsk", "75").isOf("dsk", "75"))
        assertFalse(dsk75.isOf("dsk", "76"))
        assertFalse(dsk75.isOf("woe", "75"))
    }

    @Test
    fun `star lines survive storing`() {
        val lines = setOf(dsk75, woe188)
        assertEquals(lines, StarLine.parseAll(StarLine.joinAll(lines)))
        assertTrue(StarLine.parseAll("").isEmpty())
        assertEquals("dsk/75,woe/188", StarLine.merged("dsk/75", setOf(woe188, dsk75)))
    }

    @Test
    fun `lines read before the add are the presence's`() {
        val stars = StarTracker()
        stars.read(dsk75, 0)
        assertEquals(setOf(dsk75), stars.linesOf(0))
        stars.read(woe188, 1)
        assertEquals(setOf(woe188), stars.linesOf(1))
    }

    @Test
    fun `a slow lookup still finds its card's lines after the next card shows`() {
        val stars = StarTracker()
        stars.read(dsk75, 0)
        stars.read(woe188, 1)
        assertEquals(setOf(dsk75), stars.follow(7, saved = emptySet(), presenceEpoch = 0))
        // Two presences are kept, not more.
        stars.read(woe188, 2)
        assertTrue(stars.linesOf(0).isEmpty())
        assertTrue(stars.follow(7, saved = emptySet(), presenceEpoch = 0).isEmpty())
    }

    @Test
    fun `a line read after the add reaches the presence's scans once`() {
        val stars = StarTracker()
        assertTrue(stars.follow(7, saved = emptySet(), presenceEpoch = 0).isEmpty())
        assertEquals(listOf(7L), stars.read(woe188, 0))
        assertTrue(stars.read(woe188, 0).isEmpty())
        // Gone and back: another presence, its own scans.
        assertTrue(stars.read(dsk75, 1).isEmpty())
    }

    @Test
    fun `lines read while the scan was saved are handed over by follow`() {
        val stars = StarTracker()
        stars.read(woe188, 0)
        assertEquals(setOf(woe188), stars.follow(7, saved = emptySet(), presenceEpoch = 0))
        assertTrue(stars.follow(8, saved = setOf(woe188), presenceEpoch = 0).isEmpty())
        assertEquals(listOf(7L, 8L), stars.read(dsk75, 0))
    }

    @Test
    fun `a full presence drops its oldest line, not the new one`() {
        val stars = StarTracker(capacity = 3)
        stars.follow(7, saved = emptySet(), presenceEpoch = 0)
        (1..3).forEach { stars.read(StarLine("dsk", "$it"), 0) }
        assertEquals(listOf(7L), stars.read(woe188, 0))
        assertEquals(setOf(StarLine("dsk", "2"), StarLine("dsk", "3"), woe188), stars.linesOf(0))
    }

    @Test
    fun `only the last few scans of a long presence follow`() {
        val stars = StarTracker()
        (1L..6L).forEach { stars.follow(it, saved = emptySet(), presenceEpoch = 0) }
        assertEquals(listOf(3L, 4L, 5L, 6L), stars.read(woe188, 0))
    }
}
