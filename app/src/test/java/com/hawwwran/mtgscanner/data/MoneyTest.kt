package com.hawwwran.mtgscanner.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class MoneyTest {

    private val rates = Rates(mapOf(Money.USD to 1.125, Money.GBP to 0.84, Money.CZK to 24.3), "2026-10-16")

    private fun copy(eur: Double?, usd: Double?, finishes: String = "nonfoil") = object : PricedCopy {
        override val setCode = "dsk"
        override val collectorNumber = "1"
        override val priceEur = eur
        override val priceEurFoil: Double? = null
        override val priceUsd = usd
        override val priceUsdFoil: Double? = null
        override val priceUsdEtched: Double? = null
        override val finishes = finishes
        override val starLines = ""
        override val finishByHand: String? = null
        override val pricesAt = 0L
    }

    @Test
    fun `each market's own currency comes first, the other converted`() {
        val both = copy(eur = 2.0, usd = 3.0)
        assertEquals(2.0, Pricing(Money.EUR, rates).of(both)!!, 1e-9)
        assertEquals(3.0, Pricing(Money.USD, rates).of(both)!!, 1e-9)
        val usdOnly = copy(eur = null, usd = 2.25)
        assertEquals(2.0, Pricing(Money.EUR, rates).of(usdOnly)!!, 1e-9)
    }

    @Test
    fun `pounds and crowns come from Cardmarket, else TCGplayer`() {
        assertEquals(1.68, Pricing(Money.GBP, rates).of(copy(eur = 2.0, usd = 3.0))!!, 1e-9)
        assertEquals(48.6, Pricing(Money.CZK, rates).of(copy(eur = 2.0, usd = 3.0))!!, 1e-9)
        assertEquals(24.3, Pricing(Money.CZK, rates).of(copy(eur = null, usd = 1.125))!!, 1e-9)
    }

    @Test
    fun `without rates only the markets' own currencies have prices`() {
        assertEquals(2.0, Pricing(Money.EUR, null).of(copy(eur = 2.0, usd = null))!!, 1e-9)
        assertNull(Pricing(Money.EUR, null).of(copy(eur = null, usd = 3.0)))
        assertNull(Pricing(Money.CZK, null).of(copy(eur = 2.0, usd = 3.0)))
    }

    @Test
    fun `the system's currency when it is offered, else dollars`() {
        assertEquals(Money.CZK, Money.systemDefault(Locale.forLanguageTag("cs-CZ")))
        assertEquals(Money.GBP, Money.systemDefault(Locale.UK))
        assertEquals(Money.EUR, Money.systemDefault(Locale.GERMANY))
        assertEquals(Money.USD, Money.systemDefault(Locale.JAPAN))
        assertEquals(Money.USD, Money.systemDefault(Locale.ENGLISH))
    }

    @Test
    fun `amounts read the locale's way`() {
        assertEquals("€1.50", Pricing(Money.EUR, null, Locale.UK).format(1.5))
        assertEquals("£0.07", Pricing(Money.GBP, null, Locale.UK).format(0.07))
        assertEquals("$12.00", Pricing(Money.USD, null, Locale.US).format(12.0))
    }
}
