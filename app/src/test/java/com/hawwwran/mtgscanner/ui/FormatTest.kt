package com.hawwwran.mtgscanner.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
