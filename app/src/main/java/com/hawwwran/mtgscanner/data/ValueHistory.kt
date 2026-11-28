package com.hawwwran.mtgscanner.data

import com.hawwwran.mtgscanner.data.db.DeckCard
import com.hawwwran.mtgscanner.data.db.DeckEntity
import java.time.Instant
import java.time.ZoneId

/**
 * [copies] of a printing in [finish], in the collection [since] it was added (epoch ms); [current]
 * one copy's price as the card's own row holds it, which the totals sum (null for none).
 */
class ValuedCard(val scryfallId: String, val finish: Finish, val copies: Int, val since: Long, val current: Double?)

/**
 * A printing's history in arrays, a row per retrieval: [times] ascending, each [PriceColumn]'s
 * prices at the same index (NaN where that retrieval had none). A collection's chart and a full
 * backup read every printing's history: this holds it in a fraction of an object per row.
 */
class PrintingHistory internal constructor(val times: LongArray, private val columns: Array<DoubleArray>) {
    fun price(column: PriceColumn, row: Int): Double? = columns[column.ordinal][row].takeUnless { it.isNaN() }

    /** The column's prices by row, NaN where none; a copy. */
    fun prices(column: PriceColumn): DoubleArray = columns[column.ordinal].copyOf()
}

/** History rows, in any order, by printing. */
class HistoryBuilder {
    private class Rows {
        var size = 0
        var times = LongArray(4)
        var columns = Array(PriceColumn.entries.size) { DoubleArray(4) }
    }

    private val rows = HashMap<String, Rows>()

    fun add(scryfallId: String, at: Long, prices: (PriceColumn) -> Double?) {
        val r = rows.getOrPut(scryfallId) { Rows() }
        if (r.size == r.times.size) {
            r.times = r.times.copyOf(r.size * 2)
            r.columns = Array(r.columns.size) { r.columns[it].copyOf(r.size * 2) }
        }
        r.times[r.size] = at
        PriceColumn.entries.forEach { c -> r.columns[c.ordinal][r.size] = prices(c) ?: Double.NaN }
        r.size++
    }

    fun build(): MutableMap<String, PrintingHistory> = rows.mapValuesTo(HashMap()) { (_, r) ->
        val order = (0 until r.size).sortedBy { r.times[it] }
        PrintingHistory(LongArray(r.size) { r.times[order[it]] }, Array(r.columns.size) { c -> DoubleArray(r.size) { r.columns[c][order[it]] } })
    }
}

/**
 * The prices known of a printing in a finish over time, from the printings' [histories] in
 * [pricing]'s currency, each line worked out once.
 */
class PriceLookup(private val histories: Map<String, PrintingHistory>, private val pricing: Pricing) {
    private val lines = HashMap<Pair<String, Finish>, PriceLine>()

    fun line(scryfallId: String, finish: Finish): PriceLine = lines.getOrPut(scryfallId to finish) {
        val h = histories[scryfallId] ?: return@getOrPut PriceLine(LongArray(0), DoubleArray(0))
        val known = h.times.indices.mapNotNull { row -> pricing.of(finish) { h.price(it, row) }?.let { h.times[row] to it } }
        PriceLine(known.map { it.first }.toLongArray(), known.map { it.second }.toDoubleArray())
    }
}

/** A printing's known prices in one finish, [times] ascending. */
class PriceLine(val times: LongArray, val values: DoubleArray) {
    /**
     * This line ending on a card's own price ([at], [price]: its row's, as the screens show it)
     * when that is newer than the history's last (just added and recorded in the background, or a
     * recording that failed), as a value chart's line ends on the totals ([valueOver]).
     */
    fun endingOn(at: Long?, price: Double?): PriceLine =
        if (at == null || price == null || at <= (times.lastOrNull() ?: Long.MIN_VALUE)) this else PriceLine(times + at, values + price)

    /**
     * The price known at [at]: the latest by then, else the first one known after it (it stands
     * in for the time before the app knew one); null when none is known.
     */
    fun at(at: Long): Double? {
        if (times.isEmpty()) return null
        val i = times.binarySearch(at)
        // Not found: -(insertion point) - 1, the insertion point being the first later time.
        val latest = if (i >= 0) lastOf(i) else -i - 2
        return values[latest.coerceAtLeast(0)]
    }

    /** Of equal times, the last: the newest retrieval. */
    private fun lastOf(i: Int): Int {
        var j = i
        while (j + 1 < times.size && times[j + 1] == times[i]) j++
        return j
    }
}

/**
 * What [cards] were worth at each of [days] (times, ascending; the last is now): each card from
 * the day it was added on, at its price known then ([PriceLine.at]; a card never priced adds
 * nothing), and now at the price its row holds, so the line ends on what the totals say (copies
 * of one printing added on different days can hold different prices). The line rises with the
 * cards added and moves with their prices, the cards in the deck now counted back to when they
 * were added (wherever they were). A card added "after" now (a clock that was ahead) counts now.
 */
fun valueOver(cards: List<ValuedCard>, lookup: PriceLookup, days: List<Long>): List<Double> {
    if (days.isEmpty()) return emptyList()
    val values = DoubleArray(days.size)
    val now = days.lastIndex
    for (card in cards) {
        val line = lookup.line(card.scryfallId, card.finish)
        var i = days.binarySearch(card.since).let { if (it >= 0) it else -it - 1 }
        while (i < now) {
            values[i] += (line.at(days[i]) ?: 0.0) * card.copies
            i++
        }
        values[now] += (card.current ?: 0.0) * card.copies
    }
    return values.toList()
}

/**
 * The last moment of each day in [zone] from [from]'s day to [now]'s, which ends at [now]
 * itself: where a value chart reads its lines. Empty for no [from] (nothing in it).
 */
fun dayEnds(from: Long?, now: Long, zone: ZoneId): List<Long> {
    if (from == null) return emptyList()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    var day = Instant.ofEpochMilli(minOf(from, now)).atZone(zone).toLocalDate()
    val ends = ArrayList<Long>()
    while (day < today) {
        day = day.plusDays(1)
        ends += day.atStartOfDay(zone).toInstant().toEpochMilli() - 1
    }
    ends += now
    return ends
}

/**
 * The lines a value chart draws; [days] are the times every line has a value at. [leftOut]: cards
 * in it the sums leave out (a deck or a card out of the total). [unreadable]: the history couldn't
 * be read, there are no lines.
 */
class ValueChart(val pricing: Pricing, val days: List<Long>, val series: List<ValueSeries>, val leftOut: Int = 0, val unreadable: Boolean = false)

/** What a line sums: a deck's (or binder's, or Unsorted's) cards, or a part of the collection. */
enum class ValueGroup(val label: String) {
    DECK("Value"),
    DECKS("Decks"),
    BINDERS("Binders"),
    UNSORTED("Unsorted"),
    ALL("All"),
}

class ValueSeries(val group: ValueGroup, val values: List<Double>)

/**
 * A deck's (or binder's, or Unsorted's) one line from its [cards], from the first one counted:
 * cards left out of its total by hand are left out, as in the deck's own total.
 */
fun deckChart(cards: List<DeckCard>, lookup: PriceLookup, pricing: Pricing, now: Long, zone: ZoneId): ValueChart {
    val counted = cards.valued(pricing)
    val days = dayEnds(start(counted, lookup, now), now, zone)
    return ValueChart(pricing, days, listOf(ValueSeries(ValueGroup.DECK, valueOver(counted, lookup, days))), leftOut(cards, counted))
}

/**
 * The collection's lines, each over the same [ValueChart.days] (from the first card counted): the
 * decks and the binders counted in the total (as the decks list's sums count them), Unsorted
 * when it has cards, and the sum of them.
 */
fun collectionChart(decks: List<DeckEntity>, cards: List<DeckCard>, lookup: PriceLookup, pricing: Pricing, now: Long, zone: ZoneId): ValueChart {
    val byId = decks.associateBy { it.id }
    val groups = cards.groupBy { card ->
        val deck = card.deckId?.let(byId::get)
        when {
            card.deckId == null -> ValueGroup.UNSORTED
            // A card whose deck isn't in the list read with it: the next list has it.
            deck == null || !deck.countsInTotal -> null
            deck.deckKind == DeckKind.BINDER -> ValueGroup.BINDERS
            else -> ValueGroup.DECKS
        }
    }
    val counted = listOf(ValueGroup.DECKS, ValueGroup.BINDERS, ValueGroup.UNSORTED).associateWith { groups[it].orEmpty().valued(pricing) }
    val all = counted.values.flatten()
    val days = dayEnds(start(all, lookup, now), now, zone)
    val lines = counted.mapNotNull { (group, inGroup) ->
        if (group == ValueGroup.UNSORTED && inGroup.isEmpty()) null else ValueSeries(group, valueOver(inGroup, lookup, days))
    }
    val sum = days.indices.map { i -> lines.sumOf { it.values[i] } }
    return ValueChart(pricing, days, lines + ValueSeries(ValueGroup.ALL, sum), leftOut(cards, all))
}

/**
 * Where a chart of [cards] starts: the first one added, but not before the first price known of
 * them in their finishes, nor before [HISTORY_BEGINS] (a card whose clock said 1970 would stretch
 * it over decades of nothing known); [now] when none is known: the cards' own prices are all
 * there is.
 */
private fun start(cards: List<ValuedCard>, lookup: PriceLookup, now: Long): Long? {
    val first = cards.minOfOrNull { it.since } ?: return null
    val known = cards.mapNotNull { lookup.line(it.scryfallId, it.finish).times.firstOrNull() }.minOrNull()
    return known?.let { maxOf(first, it, HISTORY_BEGINS) } ?: now
}

private fun leftOut(cards: List<DeckCard>, counted: List<ValuedCard>): Int = cards.sumOf { it.copies } - counted.sumOf { it.copies }

/** The rows counted in sums, as their value is worked out. */
private fun List<DeckCard>.valued(pricing: Pricing): List<ValuedCard> = filter { it.inTotal }.map { card ->
    val finish = card.finish // worked out from the star lines: once
    ValuedCard(card.scryfallId, finish, card.copies, card.createdAt, pricing.of(finish, card::price))
}
