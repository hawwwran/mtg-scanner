package com.hawwwran.mtgscanner.data

import android.content.SharedPreferences
import android.graphics.Bitmap
import androidx.core.content.edit
import androidx.room.withTransaction
import com.hawwwran.mtgscanner.data.db.DeckCard
import com.hawwwran.mtgscanner.data.db.DeckEntity
import com.hawwwran.mtgscanner.data.db.FORMAT_UNKNOWN
import com.hawwwran.mtgscanner.data.db.ScanDatabase
import com.hawwwran.mtgscanner.data.db.ScanEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File

/**
 * One row of the deck list. [deck] null = Unsorted (scans in no deck). [cards] counts each scan's
 * copies, its [tokens] apart (no deck card). [price] sums the owned finishes' prices in the chosen
 * currency, the tokens' included; [unpriced] cards have none. [colors] is the union of the cards' color identities in WUBRG order; [colorless] when
 * every card is known colorless.
 */
data class DeckSummary(
    val deck: DeckEntity?,
    val cards: Int,
    val price: Double,
    val unpriced: Int,
    val colors: String,
    val colorless: Boolean,
    /** Of [cards], those in the sideboard and the maybe part. */
    val side: Int,
    val maybe: Int,
    /** When the oldest of the cards' prices was fetched; null for an empty deck. */
    val oldestPricesAt: Long?,
    /** The cards' names with the copies of each, for the search. */
    val names: Map<String, Int> = emptyMap(),
    /** Of [cards], those left out of [price] by hand (`ScanEntity.inTotal`). */
    val outOfTotal: Int = 0,
    /** Copies in the Tokens part, not among [cards]. */
    val tokens: Int = 0,
)

/**
 * Unsorted first, also when empty (its row opens the scanner into it), then the decks newest
 * first, empty ones included.
 */
fun summarize(decks: List<DeckEntity>, scans: List<DeckCard>, price: (PricedCopy) -> Double?): List<DeckSummary> {
    val byDeck = scans.groupBy { it.deckId }
    return listOf(summary(null, byDeck[null].orEmpty(), price)) + decks.map { summary(it, byDeck[it.id].orEmpty(), price) }
}

private fun summary(deck: DeckEntity?, scans: List<DeckCard>, price: (PricedCopy) -> Double?): DeckSummary {
    val totals = PriceTotals(scans, price)
    val tokens = scans.filter { it.board == Board.TOKENS.name }.sumOf { it.copies }
    return DeckSummary(
        deck = deck,
        cards = totals.cards - tokens,
        price = totals.total,
        unpriced = totals.unpriced,
        colors = wubrg(scans.flatMap { s -> s.colorIdentity.orEmpty().map { it.toString() } }),
        colorless = scans.isNotEmpty() && scans.all { it.colorIdentity == "" },
        side = scans.filter { it.board == Board.SIDE.name }.sumOf { it.copies },
        maybe = scans.filter { it.board == Board.MAYBE.name }.sumOf { it.copies },
        oldestPricesAt = totals.oldestPricesAt,
        names = scans.groupingBy { it.name }.fold(0) { n, scan -> n + scan.copies },
        outOfTotal = totals.outOfTotal,
        tokens = tokens,
    )
}

/** Whether a sum over decks counts this one's price: Unsorted (null) does, a deck left out by hand (proxies) doesn't. */
val DeckEntity?.countsInTotal: Boolean get() = this?.inTotal != false

/** Color letters in the usual WUBRG order, each once; anything else dropped. */
fun wubrg(colors: Iterable<String>): String = "WUBRG".filter { c -> colors.any { it.equals(c.toString(), ignoreCase = true) } }

/**
 * [prefs] keeps the scanner's target deck, the cards' sort order, the decks list's and which
 * list it shows across restarts. Covers are saved in [photoDir] with the scans' photos, so backups carry them alike.
 */
class DeckRepository(private val db: ScanDatabase, private val prefs: SharedPreferences, private val photoDir: File) {
    private val decks = db.decks()
    private val scans = db.scans()

    private val _target = MutableStateFlow(prefs.getLong(TARGET_KEY, UNSORTED_ID).takeIf { it != UNSORTED_ID })

    /** The deck the scanner adds to; null = Unsorted. */
    val target: StateFlow<Long?> = _target

    private val _sort = MutableStateFlow(loadSort(SORT_KEY, SORT_ASCENDING))

    /** How every deck's cards are listed. */
    val sort: StateFlow<DeckSort> = _sort

    fun setSort(sort: DeckSort) {
        _sort.value = sort
        saveSort(sort, SORT_KEY, SORT_ASCENDING)
    }

    private val _listKind = MutableStateFlow(DeckKind.of(prefs.getString(LIST_KIND_KEY, null)))

    /** Whether the decks list shows the decks or the binders. */
    val listKind: StateFlow<DeckKind> = _listKind

    fun setListKind(kind: DeckKind) {
        _listKind.value = kind
        prefs.edit { putString(LIST_KIND_KEY, kind.name) }
    }

    private val _listSort = MutableStateFlow(loadSort(LIST_SORT_KEY, LIST_SORT_ASCENDING))

    /** How the decks list orders the decks (and the binders). */
    val listSort: StateFlow<DeckSort> = _listSort

    fun setListSort(sort: DeckSort) {
        _listSort.value = sort
        saveSort(sort, LIST_SORT_KEY, LIST_SORT_ASCENDING)
    }

    private fun loadSort(key: String, ascending: String) =
        DeckSort(SortKey.entries.firstOrNull { it.name == prefs.getString(key, null) } ?: SortKey.ADDED, prefs.getBoolean(ascending, false))

    private fun saveSort(sort: DeckSort, key: String, ascending: String) = prefs.edit {
        putString(key, sort.key.name)
        putBoolean(ascending, sort.ascending)
    }

    private val _targetBoard = MutableStateFlow(Board.of(prefs.getString(BOARD_KEY, null)))

    /** The part of the target deck the scanner adds to (main for Unsorted, whatever this says). */
    val targetBoard: StateFlow<Board> = _targetBoard

    fun setTargetBoard(board: Board) {
        _targetBoard.value = board
        prefs.edit { putString(BOARD_KEY, board.name) }
    }

    /**
     * The part a card added to [deckId] now goes into: Unsorted has no parts. Nor has a binder,
     * which [ScanRepository] makes main on insert.
     */
    fun boardFor(deckId: Long?): Board = if (deckId == null) Board.MAIN else targetBoard.value

    /** Where the scanner adds a card now: taken when a card is accepted, not when it is resolved. */
    fun destination(): Destination = target.value.let { Destination(it, boardFor(it)) }

    /** The flow and the stored value change together: the UI and background checks both set it. */
    @Synchronized
    fun setTarget(deckId: Long?) {
        // Another deck starts with its main part: a sideboard pick mustn't carry over to it.
        if (deckId != _target.value) setTargetBoard(Board.MAIN)
        _target.value = deckId
        prefs.edit { if (deckId == null) remove(TARGET_KEY) else putLong(TARGET_KEY, deckId) }
    }

    /** Back to Unsorted, unless the target changed meanwhile (the user picked another). */
    @Synchronized
    fun clearTargetIf(deckId: Long) {
        if (_target.value == deckId) setTarget(null)
    }

    /** A target deck that no longer exists (deleted, or wiped with the DB) goes back to Unsorted. */
    suspend fun validateTarget() {
        val id = target.value ?: return
        if (decks.get(id) == null) clearTargetIf(id)
    }

    /**
     * Summed off the main thread: every scan change re-reads them all. Each list comes with the
     * [Pricing] its sums are in, to format them with: a newer one may arrive first.
     */
    fun observeSummaries(pricing: Flow<Pricing>): Flow<Pair<Pricing, List<DeckSummary>>> =
        combine(decks.observeAll(), scans.observeDeckCards(), pricing) { d, s, p -> p to summarize(d, s, p::of) }
            .flowOn(Dispatchers.Default)

    fun observeAll(): Flow<List<DeckEntity>> = decks.observeAll()

    /** Every card as the decks list and the value charts read it ([DeckCard]). */
    fun observeCards(): Flow<List<DeckCard>> = scans.observeDeckCards()

    fun observe(id: Long): Flow<DeckEntity?> = decks.observe(id)

    /** [deckId] null = Unsorted. */
    fun observeScans(deckId: Long?): Flow<List<ScanEntity>> = scans.observeInDeck(deckId)

    fun observeCount(deckId: Long?): Flow<Int> = scans.observeCountInDeck(deckId)

    /** The deck's [limit] newest scans, oldest of them first. */
    fun observeNewest(deckId: Long?, limit: Int): Flow<List<ScanEntity>> =
        scans.observeNewestInDeck(deckId, limit).map { it.asReversed() }

    suspend fun create(name: String, kind: DeckKind = DeckKind.DECK): Long =
        decks.insert(DeckEntity(name = name.trim(), createdAt = System.currentTimeMillis(), kind = kind.name))

    suspend fun rename(id: Long, name: String) = decks.rename(id, name.trim())

    suspend fun setInTotal(id: Long, inTotal: Boolean) = decks.setInTotal(id, inTotal)

    /** The format the deck is checked against; null for none. */
    suspend fun setFormat(id: Long, format: Format?) = decks.setFormat(id, format?.key)

    /** What the deck screen found for the deck in its format, for the decks list to show. */
    suspend fun setFormatCheck(id: Long, check: Validation) = decks.setFormatCheck(id, check.format.key, check.stored, System.currentTimeMillis())

    /** Cards outside the main deck: the commander, sideboard and maybe parts. */
    suspend fun cardsInParts(id: Long): Int = scans.countInParts(id)

    /**
     * The deck's cover ([photo] null removes it); the one it replaces is deleted. Nothing changes
     * when the deck is gone meanwhile.
     */
    suspend fun setCover(id: Long, photo: Bitmap?) {
        val file = photo?.let { withContext(Dispatchers.IO) { saveJpeg(it, photoDir, MAX_COVER_SIDE) } }
        val old = db.withTransaction { decks.get(id)?.also { decks.setCover(id, file?.absolutePath) } }
        withContext(Dispatchers.IO) {
            if (old == null) file?.delete() else old.coverPath?.let { File(it).delete() }
        }
    }

    /**
     * The deck and every card in it, photos included (the user's choice: no keeping them).
     * Finishes even if the screen that asked closes meanwhile; the photos to delete are read in
     * the same transaction as the delete, so a card moved out meanwhile keeps its photo.
     */
    suspend fun delete(id: Long) = withContext(NonCancellable) {
        val (photos, cover) = db.withTransaction {
            (scans.photosInDeck(id) to decks.get(id)?.coverPath).also { decks.delete(id) } // cascades to the scans
        }
        clearTargetIf(id)
        withContext(Dispatchers.IO) { (photos.flatMap(::scanFiles) + listOfNotNull(cover?.let(::File))).forEach { it.delete() } }
    }

    private companion object {
        const val TARGET_KEY = "target_deck"
        const val SORT_KEY = "sort_key"
        const val SORT_ASCENDING = "sort_ascending"
        const val LIST_SORT_KEY = "list_sort_key"
        const val LIST_SORT_ASCENDING = "list_sort_ascending"
        const val LIST_KIND_KEY = "list_kind"
        const val BOARD_KEY = "target_board"
    }
}

/** A check as [DeckEntity.formatProblems] keeps it. */
val Validation.stored: Int get() = if (isUnknown) FORMAT_UNKNOWN else problemCount

/** A cover's long side: seen as a thumbnail; a scan's photo is bigger for OCR's sake. */
const val MAX_COVER_SIDE = 1200

/** A deck ([deckId] null = Unsorted) and its part. */
data class Destination(val deckId: Long?, val board: Board)

/** Stands for Unsorted (scans in no deck) where a deck id can't be null: routes, keys, prefs. */
const val UNSORTED_ID = -1L
