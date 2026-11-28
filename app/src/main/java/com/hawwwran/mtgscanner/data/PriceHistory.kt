package com.hawwwran.mtgscanner.data

import android.database.Cursor
import androidx.room.withTransaction
import androidx.sqlite.db.SimpleSQLiteQuery
import com.hawwwran.mtgscanner.data.db.DeckCard
import com.hawwwran.mtgscanner.data.db.DeckEntity
import com.hawwwran.mtgscanner.data.db.PricePoint
import com.hawwwran.mtgscanner.data.db.ScanDatabase
import com.hawwwran.mtgscanner.data.db.ScanEntity
import com.hawwwran.mtgscanner.data.db.dayOf
import android.util.Log
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.withIndex
import kotlinx.coroutines.withContext

/**
 * Every price the app got for a printing, kept ([PricePoint], `docs/plans/price-history.md`):
 * what [ScanRepository] stored from Scryfall (adds, matches, refreshes, foils priced apart) and
 * what imports bring. Charts read it here: a card's prices, a deck's or the collection's value.
 */
@OptIn(FlowPreview::class) // debounce: a preview in name, unchanged since kotlinx.coroutines 1.2
class PriceHistory(private val db: ScanDatabase) {
    private val dao = db.priceHistory()

    /**
     * Each point into its printing's day ([merged]), best effort, a transaction per chunk (whose
     * write lock keeps two recordings of a day from reading the same row and one overwriting the
     * other): a failure stops it, keeping what is in, and loses the rest, never the cards or the
     * prices the caller stored. [onlyNew]: only
     * into a day that has no row yet (a card's stored prices, restored or imported: a foil price
     * filled in after its retrieval mustn't be dated back to it).
     */
    suspend fun recordQuietly(points: Sequence<PricePoint>, onlyNew: Boolean = false) {
        try {
            quietly(TAG, "Price history not kept") {
                // Points of one day merged first: "only new" is against the rows from before, not each other.
                val recorded = if (onlyNew) points.groupBy { it.scryfallId to it.day }.values.map { it.reduce(PricePoint::merged) }.asSequence() else points
                recorded.chunked(CHUNK).forEach { chunk -> db.withTransaction { recordChunks(chunk.asSequence(), onlyNew) } }
            }
        } catch (e: IOException) {
            // Points read from a file (a backup's history) as they are recorded.
            Log.w(TAG, "Price history not kept", e)
        }
    }

    /** A chunk at a time, not held in memory whole: its rows read in one query and written in one. */
    private suspend fun recordChunks(points: Sequence<PricePoint>, onlyNew: Boolean) {
        points.chunked(CHUNK).forEach { chunk ->
            // The chunk's printings on its days: its own rows and a few more, not their whole history.
            val rows = dao.onDays(chunk.map { it.scryfallId }.distinct(), chunk.map { it.day }.distinct())
                .associateByTo(HashMap()) { it.scryfallId to it.day }
            val changed = HashMap<Pair<String, Long>, PricePoint>()
            for (p in chunk) {
                val key = p.scryfallId to p.day
                val old = rows[key]
                if (onlyNew && old != null) continue
                val row = old?.merged(p) ?: p
                rows[key] = row
                changed[key] = row
            }
            dao.putAll(changed.values.toList())
        }
    }

    /** Best effort: a failure loses these points, never what the caller stored. */
    suspend fun recordQuietly(points: Collection<PricePoint>, onlyNew: Boolean = false) = recordQuietly(points.asSequence(), onlyNew)

    /**
     * Every printing's history as a full backup keeps it: built whole, compactly (about 50 bytes a
     * row, a few times that while it is read), then written streamed.
     */
    suspend fun backup(): List<BackupPrices> = withContext(Dispatchers.IO) {
        // Each printing's arrays let go once copied.
        val histories = read(null)
        histories.keys.toList().map { id ->
            val h = histories.remove(id)!!
            BackupPrices(
                id, h.times.copyOf(), h.prices(PriceColumn.EUR), h.prices(PriceColumn.EUR_FOIL), h.prices(PriceColumn.USD),
                h.prices(PriceColumn.USD_FOIL), h.prices(PriceColumn.USD_ETCHED),
            )
        }
    }

    /** The printing's history, read again on each change: empty without one yet, null when it can't be read. */
    fun observe(scryfallId: String): Flow<Map<String, PrintingHistory>?> =
        changes().conflate().map { readSafely { read(listOf(scryfallId)) } }.flowOn(Dispatchers.IO)

    /**
     * The value of the cards in [deckId] (null = Unsorted) over time ([deckChart]), in [pricing]'s
     * currency; [cards] are every card ([DeckRepository.observeCards]).
     */
    fun observeDeckValue(deckId: Long?, cards: Flow<List<DeckCard>>, pricing: Flow<Pricing>, zone: ZoneId = ZoneId.systemDefault()): Flow<ValueChart> =
        // Settled before the work: a refresh's batches come faster than a chart is made.
        combine(cards.distinctUntilChanged(), changes(), pricing, midnights(zone)) { all, _, p, _ -> all to p }.settled().map { (all, p) ->
            val inDeck = all.filter { it.deckId == deckId }
            val histories = readSafely { read(inDeck.map { it.scryfallId }) } ?: return@map unreadable(p)
            deckChart(inDeck, PriceLookup(histories, p), p, System.currentTimeMillis(), zone)
        }.flowOn(Dispatchers.IO)

    /** The collection's value over time ([collectionChart]) from its [decks] and [cards], in [pricing]'s currency. */
    fun observeCollectionValue(
        decks: Flow<List<DeckEntity>>,
        cards: Flow<List<DeckCard>>,
        pricing: Flow<Pricing>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Flow<ValueChart> =
        // Distinct: a photo or OCR text written doesn't change what the charts read.
        combine(decks, cards.distinctUntilChanged(), changes(), pricing, midnights(zone)) { d, all, _, p, _ -> Triple(d, all, p) }.settled().map { (d, all, p) ->
            val histories = readSafely { read(all.map { it.scryfallId }) } ?: return@map unreadable(p)
            collectionChart(d, all, PriceLookup(histories, p), p, System.currentTimeMillis(), zone)
        }.flowOn(Dispatchers.IO)

    private fun unreadable(pricing: Pricing) = ValueChart(pricing, emptyList(), emptyList(), unreadable = true)

    /** [block], or null when reading the history failed: the screen says so instead of crashing. */
    private inline fun <T> readSafely(block: () -> T): T? = quietly(TAG, "Price history not read", block)

    /** The first at once, then each once nothing came after it for [SETTLE_MS]: a refresh's batches. */
    private fun <T> Flow<T>.settled(): Flow<T> = withIndex().debounce { if (it.index == 0) 0L else SETTLE_MS }.map { it.value }

    /** Fires at once and at each local midnight: a chart left open gets the new day. */
    private fun midnights(zone: ZoneId): Flow<Unit> = flow {
        while (true) {
            emit(Unit)
            val next = LocalDate.now(zone).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            delay((next - System.currentTimeMillis()).coerceAtLeast(1_000L))
        }
    }

    private fun changes(): Flow<Set<String>> = db.invalidationTracker.createFlow(TABLE, emitInitialState = true)

    /**
     * The history of [printings] (null: every one), kept compact ([PrintingHistory]): not an object
     * per row. Blocking. SQL of its own, past Room: the columns are read by name, so a renamed one
     * fails loudly (not one of the failures [quietly] takes).
     */
    private fun read(printings: Collection<String>?): MutableMap<String, PrintingHistory> {
        val rows = HistoryBuilder()
        val batches: List<List<String>?> = printings?.distinct()?.chunked(QUERY_BATCH) ?: listOf(null)
        batches.forEach { readPages(it, rows) }
        return rows.build()
    }

    /**
     * The rows of [printings] (null: all) a page at a time, by key. A page fits one cursor window:
     * a cursor re-runs its query for each window, and a refresh writing meanwhile (a row replaced
     * moves to the end) would make a window skip a row. Paged by key, nothing moves; and no
     * transaction holds the writers back meanwhile.
     */
    private fun readPages(printings: List<String>?, rows: HistoryBuilder) {
        var afterId = ""
        var afterDay = Long.MIN_VALUE
        while (true) {
            val only = printings?.let { ids -> " AND scryfallId IN (${ids.joinToString { "?" }})" }.orEmpty()
            val args = (listOf<Any?>(afterId, afterDay) + printings.orEmpty()).toTypedArray()
            val query = "SELECT * FROM $TABLE WHERE (scryfallId, day) > (?, ?)$only ORDER BY scryfallId, day LIMIT $PAGE"
            var read = 0
            db.query(SimpleSQLiteQuery(query, args)).use { c ->
                val id = c.getColumnIndexOrThrow("scryfallId")
                val day = c.getColumnIndexOrThrow("day")
                val at = c.getColumnIndexOrThrow("at")
                val prices = PriceColumn.entries.map { c.getColumnIndexOrThrow(it.sqlName) }
                while (c.moveToNext()) {
                    afterId = c.getString(id)
                    afterDay = c.getLong(day)
                    rows.add(afterId, c.getLong(at)) { column -> c.price(prices[column.ordinal]) }
                    read++
                }
            }
            if (read < PAGE) return
        }
    }

    private fun Cursor.price(column: Int): Double? = if (isNull(column)) null else getDouble(column)

    private companion object {
        const val TAG = "PriceHistory"
        const val TABLE = "price_history"

        /** Printings per query: SQLite takes a limited number of arguments (999 on older versions). */
        const val QUERY_BATCH = 500

        /** Rows per page: well inside a cursor window (2 MB; a row is about 100 bytes). */
        const val PAGE = 4000

        /**
         * Points merged per query and write when recording; their printings and days are a query's
         * arguments, at most 999 (SQLite's limit on older versions).
         */
        const val CHUNK = 400

        /** How long the inputs of a value chart stay still before it is made again: longer than a refresh's batches take. */
        const val SETTLE_MS = 1500L
    }
}

private val PriceColumn.sqlName: String
    get() = when (this) {
        PriceColumn.EUR -> "eur"
        PriceColumn.EUR_FOIL -> "eurFoil"
        PriceColumn.USD -> "usd"
        PriceColumn.USD_FOIL -> "usdFoil"
        PriceColumn.USD_ETCHED -> "usdEtched"
    }

/**
 * A retrieval at [at] of a printing's prices as a point; null when it had none (nothing learned),
 * no printing, or a time a clock got wrong: before [HISTORY_BEGINS] (one that said 1970) or later
 * than now (one that was ahead, whose point would outrank the day's real ones).
 */
fun pricePoint(
    scryfallId: String,
    at: Long,
    eur: Double? = null,
    eurFoil: Double? = null,
    usd: Double? = null,
    usdFoil: Double? = null,
    usdEtched: Double? = null,
    zone: ZoneId = ZoneId.systemDefault(),
): PricePoint? {
    if (scryfallId.isEmpty() || at < HISTORY_BEGINS || at > System.currentTimeMillis() + FUTURE_MARGIN_MS) return null
    if (listOfNotNull(eur, eurFoil, usd, usdFoil, usdEtched).isEmpty()) return null
    return PricePoint(scryfallId, dayOf(at, zone), at, eur, eurFoil, usd, usdFoil, usdEtched)
}

/** The prices a scan holds, as fetched at its `pricesAt` (an imported scan's are known prices too). */
fun ScanEntity.pricePoint(): PricePoint? =
    pricesAt.takeIf { it > 0 }?.let { pricePoint(scryfallId, it, priceEur, priceEurFoil, priceUsd, priceUsdFoil, priceUsdEtched) }

/**
 * This day's row with [other] taken in. A newer retrieval is the day's prices, whole: a price it
 * lacks is one the market dropped. The same retrieval again (a restored or imported card's prices,
 * a cached copy stored once more) only fills what the row lacks, and an older one changes nothing.
 */
fun PricePoint.merged(other: PricePoint): PricePoint = when {
    other.at > at -> other
    other.at == at -> PricePoint(
        scryfallId, day, at,
        eur ?: other.eur, eurFoil ?: other.eurFoil, usd ?: other.usd, usdFoil ?: other.usdFoil, usdEtched ?: other.usdEtched,
    )
    else -> this
}

/** No price is older than the app: its first scans were made in October 2026. */
const val HISTORY_BEGINS = 1_790_812_800_000L // 2026-10-01T00:00Z

/** A retrieval later than now by more than this is a clock that was ahead. */
private const val FUTURE_MARGIN_MS = 3_600_000L

