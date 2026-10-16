package com.hawwwran.mtgscanner.recognition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CardInViewTest {

    private var now = 1_000_000L
    private var saved: Pair<Long, Long>? = null
    private val store = object : CardInView.Store {
        override fun read() = saved
        override fun write(scanId: Long, seenAt: Long) {
            saved = scanId to seenAt
        }
        override fun clear() {
            saved = null
        }
    }

    private fun card() = CardInView(store, clock = { now })

    @Test
    fun `a card still in view at the last run is carried over`() {
        val run = card()
        run.added(7, epoch = 0)
        // Left under the box for 20 minutes, still seen.
        repeat(240) {
            now += 5_000
            run.frame(identified = true, epoch = 0)
        }
        now += 10 * 60_000
        assertEquals(7L, card().carried())
    }

    @Test
    fun `a card taken away is not`() {
        val run = card()
        run.added(7, epoch = 0)
        now += 3_000
        run.frame(identified = false, epoch = 1)
        assertNull(card().carried())
    }

    @Test
    fun `a card last seen long ago is not`() {
        val run = card()
        run.added(7, epoch = 2)
        now += 31 * 60_000
        assertNull(card().carried())
    }

    @Test
    fun `nothing added, nothing saved`() {
        val run = card()
        run.frame(identified = true, epoch = 0)
        assertNull(card().carried())
    }
}
