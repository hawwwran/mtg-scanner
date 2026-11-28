package com.hawwwran.mtgscanner.data

import com.hawwwran.mtgscanner.data.db.DeckCard
import com.hawwwran.mtgscanner.data.db.DeckEntity
import com.hawwwran.mtgscanner.data.db.PricePoint
import com.hawwwran.mtgscanner.data.db.ScanEntity
import com.hawwwran.mtgscanner.data.db.ScanPart
import com.hawwwran.mtgscanner.data.db.ScanPrices
import com.hawwwran.mtgscanner.data.db.dayOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class PriceHistoryTest {

    private val prague = ZoneId.of("Europe/Prague")

    private fun at(text: String): Long = LocalDateTime.parse(text).atZone(prague).toInstant().toEpochMilli()

    private val t0 = at("2026-11-01T10:00")

    private fun point(id: String, at: Long, eur: Double? = null, eurFoil: Double? = null, usd: Double? = null, usdFoil: Double? = null) =
        pricePoint(id, at, eur = eur, eurFoil = eurFoil, usd = usd, usdFoil = usdFoil, zone = prague)!!

    /** Cardmarket's euros, as Pricing gives them for EUR when every point has one. */
    private val eur = Pricing(Money.EUR, null)

    /** As the charts read the history: compact, in any order. */
    private fun lookup(vararg points: PricePoint) = PriceLookup(
        HistoryBuilder().apply {
            points.forEach { p ->
                add(p.scryfallId, p.at) { column ->
                    when (column) {
                        PriceColumn.EUR -> p.eur
                        PriceColumn.EUR_FOIL -> p.eurFoil
                        PriceColumn.USD -> p.usd
                        PriceColumn.USD_FOIL -> p.usdFoil
                        PriceColumn.USD_ETCHED -> p.usdEtched
                    }
                }
            }
        }.build(),
        eur,
    )

    @Test
    fun `a newer retrieval is the day's prices, the same one again only fills gaps`() {
        val morning = point("bolt", at("2026-11-20T09:00"), eur = 1.0, usd = 1.2, usdFoil = 3.0)
        val evening = point("bolt", at("2026-11-20T20:00"), eur = 1.1, usd = 1.3)
        // The evening's has no foil price: the market dropped it.
        assertEquals(evening, morning.merged(evening))
        // A copy fetched in the morning arriving after the evening's: the evening's stays.
        assertEquals(evening, evening.merged(morning))
        // The same retrieval again (a restored card's prices): fills what the row lacks, changes nothing else.
        val again = point("bolt", evening.at, eur = 9.9, usdFoil = 3.5)
        assertEquals(evening.copy(usdFoil = 3.5), evening.merged(again))
        assertEquals(evening.copy(usdFoil = 3.5), evening.copy(usdFoil = 3.5).merged(evening))
    }

    @Test
    fun `a day is the local date, so a retrieval after midnight starts the next one`() {
        val late = point("bolt", at("2026-11-20T23:30"), eur = 1.0)
        val early = point("bolt", at("2026-11-21T00:30"), eur = 2.0)
        // In UTC both are on the 20th: merged, the 20th would end with the 21st's price.
        assertEquals(java.time.LocalDate.parse("2026-11-20").toEpochDay(), late.day)
        assertEquals(late.day + 1, early.day)
    }

    @Test
    fun `nothing is learned from a retrieval without a price or a printing`() {
        assertNull(pricePoint("bolt", at("2026-11-20T10:00")))
        assertNull(pricePoint("", at("2026-11-20T10:00"), eur = 1.0))
        // A phone clock that said 1970.
        assertNull(pricePoint("bolt", 5, eur = 1.0))
        val scan = ScanEntity(createdAt = 1, source = "CAMERA", photoPath = "", ocrText = "", scryfallId = "bolt", priceEur = 2.0, pricesAt = 0)
        assertNull(scan.pricePoint())
        val at = at("2026-11-20T10:00")
        assertEquals(PricePoint("bolt", dayOf(at), at, 2.0, null, null, null, null), scan.copy(pricesAt = at).pricePoint())
    }

    @Test
    fun `a price stands until the next one, and the first one stands in before it`() {
        // Read in any order.
        val line = lookup(point("bolt", t0 + 300, usd = 5.0), point("bolt", t0 + 100, eur = 1.0), point("bolt", t0 + 200, eur = 2.0)).line("bolt", Finish.NONFOIL)
        assertEquals(1.0, line.at(t0 + 50)!!, 1e-9)
        assertEquals(1.0, line.at(t0 + 100)!!, 1e-9)
        assertEquals(1.0, line.at(t0 + 199)!!, 1e-9)
        assertEquals(2.0, line.at(t0 + 250)!!, 1e-9)
        // No EUR at 300 and no rates to convert the dollars: that retrieval isn't a EUR price.
        assertEquals(2.0, line.at(t0 + 400)!!, 1e-9)
        assertNull(lookup().line("bolt", Finish.NONFOIL).at(t0 + 100))
        // A finish is its own line: no foil price was ever known.
        assertNull(lookup(point("bolt", t0 + 100, eur = 1.0)).line("bolt", Finish.FOIL).at(t0 + 100))
    }

    @Test
    fun `a card counts from the day it was added, its copies at its price then`() {
        // The last is now.
        val days = listOf(at("2026-11-01T23:59"), at("2026-11-02T23:59"), at("2026-11-03T23:59"), at("2026-11-04T12:00"))
        val prices = lookup(point("bolt", at("2026-11-02T10:00"), eur = 1.0), point("bolt", at("2026-11-04T08:00"), eur = 2.0), point("fow", at("2026-11-01T08:00"), eur = 50.0))
        val cards = listOf(
            // Added on the 1st, priced first on the 2nd: that price stands in for the 1st.
            ValuedCard("bolt", Finish.NONFOIL, copies = 4, since = at("2026-11-01T12:00"), current = 2.0),
            ValuedCard("fow", Finish.NONFOIL, copies = 1, since = at("2026-11-03T12:00"), current = 50.0),
            // Never priced: nothing.
            ValuedCard("proxy", Finish.NONFOIL, copies = 1, since = at("2026-11-01T12:00"), current = null),
        )
        assertEquals(listOf(4.0, 4.0, 54.0, 58.0), valueOver(cards, prices, days))
        assertEquals(listOf(0.0, 0.0, 0.0, 0.0), valueOver(cards.take(0), prices, days))
        // Added "after" now (a clock that was ahead): it is in the deck now.
        val ahead = ValuedCard("bolt", Finish.NONFOIL, copies = 1, since = days.last() + 7_200_000L, current = 2.0)
        assertEquals(listOf(0.0, 0.0, 0.0, 2.0), valueOver(listOf(ahead), prices, days))
        assertEquals(emptyList<Double>(), valueOver(listOf(ahead), prices, emptyList()))
    }

    @Test
    fun `now a card counts at its own row's price, as the totals do`() {
        val days = listOf(at("2026-11-01T23:59"), at("2026-11-02T12:00"))
        // A second copy added today got today's price; this one's row still holds the 1st's.
        val prices = lookup(point("bolt", at("2026-11-01T10:00"), eur = 1.0), point("bolt", at("2026-11-02T10:00"), eur = 2.0))
        val stale = ValuedCard("bolt", Finish.NONFOIL, copies = 1, since = at("2026-11-01T10:00"), current = 1.0)
        assertEquals(listOf(1.0, 1.0), valueOver(listOf(stale), prices, days))
        // Priced on its row but never recorded (the history failed): there now.
        val unrecorded = ValuedCard("fow", Finish.NONFOIL, copies = 2, since = at("2026-11-01T10:00"), current = 50.0)
        assertEquals(listOf(0.0, 100.0), valueOver(listOf(unrecorded), prices, days))
    }

    @Test
    fun `the collection sums its decks, its binders and Unsorted, without what is out of the total`() {
        val now = at("2026-11-02T12:00")
        val decks = listOf(
            DeckEntity(id = 1, name = "Goblins", createdAt = 0),
            DeckEntity(id = 2, name = "Rares", createdAt = 0, kind = DeckKind.BINDER.name),
            DeckEntity(id = 3, name = "Proxies", createdAt = 0, inTotal = false),
        )
        val added = at("2026-11-01T10:00")
        // Cards left out, however long ago added, don't start the chart earlier.
        val long = at("2025-01-01T10:00")
        val cards = listOf(
            card(1, "bolt", added, 1.0, copies = 2),
            card(1, "bolt", long, 1.0, inTotal = false),
            card(2, "fow", added, 50.0),
            card(3, "fow", long, 50.0),
            card(null, "bolt", added, 1.0),
        )
        val prices = lookup(point("bolt", added, eur = 1.0), point("fow", added, eur = 50.0))
        val chart = collectionChart(decks, cards, prices, eur, now, prague)
        assertEquals(listOf(at("2026-11-02T00:00") - 1, now), chart.days)
        assertEquals(listOf(ValueGroup.DECKS, ValueGroup.BINDERS, ValueGroup.UNSORTED, ValueGroup.ALL), chart.series.map { it.group })
        assertEquals(listOf(listOf(2.0, 2.0), listOf(50.0, 50.0), listOf(1.0, 1.0), listOf(53.0, 53.0)), chart.series.map { it.values })
        // An empty Unsorted has no line.
        val sorted = collectionChart(decks, cards.filter { it.deckId != null }, prices, eur, now, prague)
        assertEquals(listOf(ValueGroup.DECKS, ValueGroup.BINDERS, ValueGroup.ALL), sorted.series.map { it.group })
        // A deck's own chart: its cards counted in its total, from the first of them.
        val goblins = deckChart(cards.filter { it.deckId == 1L }, prices, eur, now, prague)
        assertEquals(listOf(at("2026-11-02T00:00") - 1, now), goblins.days)
        assertEquals(listOf(listOf(2.0, 2.0)), goblins.series.map { it.values })
        assertEquals(emptyList<Long>(), deckChart(emptyList(), prices, eur, now, prague).days)
        // A deck out of the total still has its own value.
        assertEquals(listOf(listOf(50.0, 50.0)), deckChart(cards.filter { it.deckId == 3L }, prices, eur, now, prague).series.map { it.values })
        // All its cards out of the total: no line, and the screen says why.
        val outOnly = deckChart(listOf(card(1, "bolt", added, 1.0, copies = 3, inTotal = false)), prices, eur, now, prague)
        assertEquals(3, outOnly.leftOut)
        assertEquals(emptyList<Long>(), outOnly.days)
        // The collection: the proxy deck's card and the one left out by hand.
        assertEquals(2, chart.leftOut)
    }

    @Test
    fun `a chart starts no earlier than the first price known`() {
        val now = at("2026-11-02T12:00")
        val known = at("2026-11-01T10:00")
        // A clock that said 1970 when the card was added.
        val cards = listOf(card(1, "bolt", 0, 1.0), card(1, "bolt", known, 1.0))
        val chart = deckChart(cards, lookup(point("bolt", known, eur = 1.0)), eur, now, prague)
        assertEquals(listOf(at("2026-11-02T00:00") - 1, now), chart.days)
        assertEquals(listOf(2.0, 2.0), chart.series.single().values)
        // Nothing known of them: today, at the cards' own prices.
        val unknown = deckChart(cards, lookup(), eur, now, prague)
        assertEquals(listOf(now), unknown.days)
        assertEquals(listOf(2.0), unknown.series.single().values)
    }

    @Test
    fun `a chart reads the end of each local day, the last one now`() {
        val now = at("2026-11-03T15:30")
        assertEquals(
            listOf(at("2026-11-02T00:00") - 1, at("2026-11-03T00:00") - 1, now),
            dayEnds(at("2026-11-01T22:00"), now, prague),
        )
        assertEquals(listOf(now), dayEnds(at("2026-11-03T01:00"), now, prague))
        // A card added "later" than now (a clock set back): today alone.
        assertEquals(listOf(now), dayEnds(now + 86_400_000L * 5, now, prague))
        assertEquals(emptyList<Long>(), dayEnds(null, now, prague))
        // Across the change to winter time a day is 25 hours long; the end is still the day's.
        assertEquals(listOf(at("2026-10-26T00:00") - 1, at("2026-10-26T09:00")), dayEnds(at("2026-10-25T01:00"), at("2026-10-26T09:00"), prague))
    }

    @Test
    fun `a card's own prices are the retrievals that priced its finish`() {
        val prices = lookup(point("bolt", t0 + 300, eur = 2.0, eurFoil = 9.0), point("bolt", t0 + 100, eur = 1.0), point("bolt", t0 + 200, usd = 1.5))
        val plain = prices.line("bolt", Finish.NONFOIL)
        assertEquals(listOf(t0 + 100, t0 + 300), plain.times.toList())
        assertEquals(listOf(1.0, 2.0), plain.values.toList())
        assertEquals(listOf(9.0), prices.line("bolt", Finish.FOIL).values.toList())
    }

    @Test
    fun `copies of a printing take its newest retrieval, never one a clock dated ahead`() {
        val now = at("2026-11-28T12:00")
        val old = ScanPrices(1, "bolt", at("2026-11-01T10:00"), 1.0, null, 1.2, null, null)
        val newer = ScanPrices(2, "bolt", at("2026-11-20T10:00"), 1.5, 3.0, 1.6, null, null)
        val ahead = ScanPrices(3, "bolt", now + 86_400_000L, 9.9, null, 9.9, null, null)
        val other = ScanPrices(4, "fow", at("2026-11-02T10:00"), 50.0, null, 60.0, null, null)
        assertEquals(listOf(newer.copy(id = 1)), behindNewest(listOf(old, newer, ahead, other), now))
        assertEquals(emptyList<ScanPrices>(), behindNewest(listOf(newer), now))
        // The newest has no TCGplayer foil price: the market's, as a refresh says.
        assertEquals(listOf(newer.copy(id = 1, priceUsdFoil = null)), behindNewest(listOf(old.copy(priceUsdFoil = 3.56), newer.copy(priceUsdFoil = null)), now))
    }

    @Test
    fun `a card's line ends on its own price when that is newer`() {
        val line = lookup(point("bolt", t0, eur = 1.0)).line("bolt", Finish.NONFOIL)
        assertEquals(listOf(t0, t0 + 5), line.endingOn(t0 + 5, 2.0).times.toList())
        assertEquals(listOf(1.0, 2.0), line.endingOn(t0 + 5, 2.0).values.toList())
        assertEquals(listOf(t0), line.endingOn(t0, 2.0).times.toList())
        assertEquals(listOf(t0), line.endingOn(t0 + 5, null).times.toList())
        assertEquals(listOf(t0 + 5), lookup().line("bolt", Finish.NONFOIL).endingOn(t0 + 5, 2.0).times.toList())
    }

    @Test
    fun `cards of a token set go to the Tokens part, others leave it`() {
        val tokens = setOf("ttrk", "tbfz")
        val rows = listOf(
            ScanPart(1, "ttrk", "SIDE"),
            ScanPart(2, "ttrk", "TOKENS"),
            ScanPart(3, "trc", "TOKENS"),
            ScanPart(4, "trc", "MAIN"),
            ScanPart(5, "tbfz", "MAIN"),
        )
        assertEquals(listOf(1L to Board.TOKENS, 3L to Board.MAIN, 5L to Board.TOKENS), tokenMoves(rows, tokens))
    }

    private fun card(deck: Long?, id: String, added: Long, eur: Double, copies: Int = 1, inTotal: Boolean = true) = DeckCard(
        deckId = deck, name = id, board = "MAIN", copies = copies, colorIdentity = "", pricesAt = added, setCode = "x", collectorNumber = "1",
        priceEur = eur, priceEurFoil = null, priceUsd = null, priceUsdFoil = null, priceUsdEtched = null,
        finishes = "nonfoil", starLines = "", finishByHand = null, inTotal = inTotal, scryfallId = id, createdAt = added,
    )
}
