package com.hawwwran.mtgscanner.recognition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CardInViewTest {

    private var now = 1_000_000L
    private var saved: Pair<CardInView.Scan, Long>? = null
    private val store = object : CardInView.Store {
        override fun read() = saved
        override fun write(scan: CardInView.Scan, seenAt: Long) {
            saved = scan to seenAt
        }
        override fun clear() {
            saved = null
        }
    }

    private val storm = CardInView.Scan(7, "h1r-24", "Weather the Storm", "TITLE_AND_IMAGE")

    private fun card() = CardInView(store, clock = { now })

    @Test
    fun `a card still in view at the last run is carried over`() {
        val run = card()
        run.added(storm, epoch = 0)
        // Left under the box for 20 minutes, still seen.
        repeat(240) {
            now += 5_000
            run.frame(identified = true, epoch = 0)
        }
        now += 10 * 60_000
        assertEquals(storm, card().carried())
    }

    @Test
    fun `a card taken away is not`() {
        val run = card()
        run.added(storm, epoch = 0)
        now += 3_000
        run.frame(identified = false, epoch = 1)
        assertNull(card().carried())
    }

    @Test
    fun `a card last seen long ago is not`() {
        val run = card()
        run.added(storm, epoch = 2)
        now += 31 * 60_000
        assertNull(card().carried())
    }

    @Test
    fun `a scan deleted as a false match stays deleted after a restart`() {
        val run = card()
        run.added(storm, epoch = 0)
        // Picked by hand as another printing before it was deleted: that one stays out.
        run.deleted(7, "sta-58", "Weather the Storm")
        assertEquals(storm.copy(cardId = "sta-58", deleted = true), card().carried())
        run.restored(7)
        assertEquals(storm.copy(cardId = "sta-58"), card().carried())
        // Another scan's delete leaves the card in view alone.
        run.deleted(8, "x", "Other")
        assertEquals(storm.copy(cardId = "sta-58"), card().carried())
    }

    @Test
    fun `nothing added, nothing saved`() {
        val run = card()
        run.frame(identified = true, epoch = 0)
        assertNull(card().carried())
    }
}
