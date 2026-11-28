package com.hawwwran.mtgscanner.data

import com.hawwwran.mtgscanner.data.db.DeckCard
import com.hawwwran.mtgscanner.data.db.DeckEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeckSummaryTest {

    private val elves = DeckEntity(id = 1, name = "Elves", createdAt = 2)

    /** In Cardmarket's euros, as Pricing gives them for EUR when every card has one. */
    private fun summarize(decks: List<DeckEntity>, scans: List<DeckCard>) =
        com.hawwwran.mtgscanner.data.summarize(decks, scans) { it.priceEurOwned }
    private val artifacts = DeckEntity(id = 2, name = "Artifacts", createdAt = 1)

    private fun scan(
        deck: Long?,
        identity: String?,
        eur: Double? = 1.0,
        finishes: String = "nonfoil,foil",
        pricesAt: Long = 0,
        board: String = "MAIN",
        copies: Int = 1,
        name: String = "Card",
        inTotal: Boolean = true,
    ) = DeckCard(
        deckId = deck, name = name, board = board, copies = copies, colorIdentity = identity, pricesAt = pricesAt, setCode = "dsk", collectorNumber = "1",
        priceEur = eur, priceEurFoil = null, priceUsd = null, priceUsdFoil = null, priceUsdEtched = null,
        finishes = finishes, starLines = "", finishByHand = null, inTotal = inTotal, scryfallId = "id", createdAt = 0,
    )

    @Test
    fun `tokens are counted apart, their prices in the total`() {
        val treasure = scan(1, "", eur = 0.5, board = "TOKENS", copies = 2)
        val s = summarize(listOf(elves), listOf(scan(1, "G", eur = 1.0), treasure)).last()
        assertEquals(1, s.cards)
        assertEquals(2, s.tokens)
        assertEquals(2.0, s.price, 1e-9)
    }

    @Test
    fun `colors are the union of identities in WUBRG order`() {
        val summary = summarize(listOf(elves), listOf(scan(1, "G"), scan(1, "WG"), scan(1, "BG"), scan(1, "")))
        assertEquals("WBG", summary.last().colors)
        assertFalse(summary.last().colorless)
    }

    @Test
    fun `a deck of colorless cards is colorless, one still unknown is not yet`() {
        assertTrue(summarize(listOf(artifacts), listOf(scan(2, ""), scan(2, ""))).last().colorless)
        assertFalse(summarize(listOf(artifacts), listOf(scan(2, ""), scan(2, null))).last().colorless)
    }

    @Test
    fun `price sums owned finishes and counts cards without a EUR price`() {
        val etched = scan(1, "G", eur = null, finishes = "etched")
        val s = summarize(listOf(elves), listOf(scan(1, "G", eur = 2.5), scan(1, "G", eur = 0.5), etched)).last()
        assertEquals(3, s.cards)
        assertEquals(3.0, s.price, 1e-9)
        assertEquals(1, s.unpriced)
    }

    @Test
    fun `a card left out of the total still counts as a card, priced or not`() {
        val proxy = scan(1, "G", eur = 40.0, inTotal = false)
        val unpricedProxy = scan(1, "G", eur = null, inTotal = false, copies = 2)
        val s = summarize(listOf(elves), listOf(scan(1, "G", eur = 2.5), proxy, unpricedProxy)).last()
        assertEquals(4, s.cards)
        assertEquals(2.5, s.price, 1e-9)
        assertEquals(0, s.unpriced)
        assertEquals(3, s.outOfTotal)
    }

    @Test
    fun `a part's total leaves out what the deck's does`() {
        val rows = listOf(scan(1, "G", eur = 2.0, copies = 3), scan(1, "G", eur = 40.0, inTotal = false), scan(1, "G", eur = 1.0, board = "SIDE"))
        val totals = PriceTotals(rows) { it.priceEurOwned }
        assertEquals(6.0, totals.totalOf(listOf(0, 1)), 1e-9)
        assertEquals(7.0, totals.total, 1e-9)
        assertEquals(1, totals.outOfTotal)
        assertEquals(listOf(2.0, 40.0, 1.0), totals.prices)
    }

    @Test
    fun `unsorted comes first, also empty, and empty decks still list`() {
        val rows = summarize(listOf(elves, artifacts), listOf(scan(null, "R"), scan(1, "G")))
        assertEquals(listOf(null, elves, artifacts), rows.map { it.deck })
        assertEquals(0, rows[2].cards)
        val noneUnsorted = summarize(listOf(elves, artifacts), listOf(scan(1, "G")))
        assertEquals(listOf(null, elves, artifacts), noneUnsorted.map { it.deck })
        assertEquals(0, noneUnsorted[0].cards)
        assertNull(noneUnsorted[0].oldestPricesAt)
    }

    @Test
    fun `a deck counts its sideboard and maybe cards apart too`() {
        val s = summarize(listOf(elves), listOf(scan(1, "G"), scan(1, "G", board = "SIDE"), scan(1, "G", board = "SIDE"), scan(1, "G", board = "MAYBE"))).last()
        assertEquals(4, s.cards)
        assertEquals(2, s.side)
        assertEquals(1, s.maybe)
    }

    @Test
    fun `a scan of several copies counts and prices each`() {
        val s = summarize(
            listOf(elves),
            listOf(scan(1, "G", eur = 2.0, copies = 3), scan(1, "G", eur = null, copies = 2), scan(1, "G", board = "SIDE", copies = 4)),
        ).last()
        assertEquals(9, s.cards)
        assertEquals(10.0, s.price, 1e-9)
        assertEquals(2, s.unpriced)
        assertEquals(4, s.side)
    }

    @Test
    fun `a deck's prices are as old as its oldest`() {
        assertEquals(100L, summarize(listOf(elves), listOf(scan(1, "G", pricesAt = 300), scan(1, "G", pricesAt = 100))).last().oldestPricesAt)
        assertNull(summarize(listOf(elves), emptyList()).last().oldestPricesAt)
    }

    @Test
    fun `wubrg keeps the order and drops the rest`() {
        assertEquals("WUBRG", wubrg(listOf("G", "R", "B", "U", "W", "C")))
        assertEquals("", wubrg(emptyList()))
    }
}
