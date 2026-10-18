package com.hawwwran.mtgscanner.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FormatTest {

    private val now = 1_800_000_000_000L
    private val minute = 60_000L

    @Test
    fun `price age reads short`() {
        assertEquals("now", formatPriceAge(now - 30_000, now))
        assertEquals("12 min ago", formatPriceAge(now - 12 * minute, now))
        assertEquals("3 h ago", formatPriceAge(now - 200 * minute, now))
        assertEquals("2 d ago", formatPriceAge(now - 2 * 24 * 60 * minute - 5, now))
        // A week on, the date (its wording depends on the locale).
        assertFalse(formatPriceAge(now - 8 * 24 * 60 * minute, now).endsWith("ago"))
    }

    @Test
    fun `a deck's oldest price says how old at most`() {
        assertEquals("prices now", formatOldestPrice(now - 10_000, now))
        assertEquals("prices up to 5 h old", formatOldestPrice(now - 5 * 60 * minute, now))
        assertTrue(formatOldestPrice(now - 9 * 24 * 60 * minute, now).startsWith("prices since "))
    }

    @Test
    fun `counts read as words`() {
        assertEquals("1 card", count(1, "card"))
        assertEquals("0 cards", count(0, "card"))
        assertEquals("75 printings", count(75, "printing"))
    }

    @Test
    fun `a scan of several copies says how many before its name`() {
        assertEquals("Forest", withCopies("Forest", 1))
        assertEquals("3× Forest", withCopies("Forest", 3))
    }
}
