package com.hawwwran.mtgscanner.ui.history

import org.junit.Assert.assertEquals
import org.junit.Test

class NiceTicksTest {

    @Test
    fun `ticks are round and span the values`() {
        assertEquals(listOf(0.0, 50.0, 100.0, 150.0), niceTicks(3.0, 140.0))
        assertEquals(listOf(1.2, 1.3, 1.4, 1.5, 1.6), niceTicks(1.23, 1.58))
        assertEquals(listOf(9000.0, 10000.0, 11000.0, 12000.0, 13000.0), niceTicks(9_400.0, 12_100.0))
        // Values on ticks start and end the axis.
        assertEquals(listOf(0.3, 0.4, 0.5, 0.6), niceTicks(0.3, 0.6))
    }

    @Test
    fun `axis labels have as many decimals as tell the ticks apart`() {
        assertEquals(0, tickDecimals(50.0))
        assertEquals(0, tickDecimals(1.0))
        assertEquals(2, tickDecimals(0.1))
        assertEquals(2, tickDecimals(0.01))
        assertEquals(3, tickDecimals(0.005))
        // A bulk common's ticks step by a cent at least.
        assertEquals(listOf(0.02, 0.03), niceTicks(0.02, 0.03))
        assertEquals(listOf(0.0, 0.01, 0.02), niceTicks(0.01, 0.01))
    }

    @Test
    fun `a flat line gets a span around it, never below zero`() {
        assertEquals(listOf(4.5, 5.0, 5.5), niceTicks(5.0, 5.0))
        assertEquals(listOf(0.0, 0.5, 1.0), niceTicks(0.0, 0.0))
        assertEquals(listOf(0.01, 0.02, 0.03, 0.04, 0.05), niceTicks(0.01, 0.05))
    }
}
