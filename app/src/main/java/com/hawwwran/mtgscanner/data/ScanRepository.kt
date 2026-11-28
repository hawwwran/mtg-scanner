package com.hawwwran.mtgscanner.data

import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import android.util.Log
import androidx.room.withTransaction
import com.hawwwran.mtgscanner.data.db.DeckEntity
import com.hawwwran.mtgscanner.data.db.PricePoint
import com.hawwwran.mtgscanner.data.db.ScanDatabase
import com.hawwwran.mtgscanner.data.db.ScanEntity
import com.hawwwran.mtgscanner.data.db.ScanPart
import com.hawwwran.mtgscanner.data.db.ScanPrices
import com.hawwwran.mtgscanner.data.db.TrashEntity
import com.hawwwran.mtgscanner.data.scryfall.ScryfallCard
import com.hawwwran.mtgscanner.recognition.FrameReading
import com.hawwwran.mtgscanner.recognition.Method
import com.hawwwran.mtgscanner.recognition.Resolution
import com.hawwwran.mtgscanner.recognition.StarLine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

enum class ScanSource { CAMERA, GALLERY, SEARCH, IMPORT }

enum class UpgradeResult { UPGRADED, KEPT_BY_HAND, GONE }

/**
 * Updates of scan rows go through here, under [updates]: upgrade and changePrinting write
 * whole rows back. [scope] outlives the screens: it saves the user's finish picks.
 * [freshCards] fetches today's copies of printings by id, a batch at a time; [separateFoils]
 * the foil prices Scryfall lacks ([TcgplayerFoils.prices]). Every price stored in a scan also
 * goes into the [history]. [tokenSets]: the token sets' codes, whose cards go to a deck's Tokens
 * part ([sortTokens]).
 */
class ScanRepository(
    private val db: ScanDatabase,
    private val photoDir: File,
    private val scope: CoroutineScope,
    private val history: PriceHistory,
    private val tokenSets: () -> Set<String>,
    private val freshCards: (Collection<String>) -> Flow<List<ScryfallCard>>,
    private val separateFoils: suspend (Collection<ScryfallCard>) -> Map<String, Double?> = { emptyMap() },
) {
    private val dao = db.scans()
    private val trash = db.trash()

    /** Read-modify-write updates of one scan (upgrade, changePrinting) mustn't interleave. */
    private val updates = Mutex()

    /** Printing picks run in the order made (a slow lookup can't land after a later pick). */
    private val picks = Mutex()

    /** The scan, if the user picked its card or printing by hand. */
    suspend fun pickedByHand(id: Long): ScanEntity? = dao.get(id)?.takeIf { it.methodEnum == Method.MANUAL }

    suspend fun get(id: Long): ScanEntity? = dao.get(id)

    fun observeAll(): Flow<List<ScanEntity>> = dao.observeAll()

    fun observe(id: Long): Flow<ScanEntity?> = dao.observe(id)

    /**
     * [starLines]: bottom lines read with the foil star, in this frame or others of the card.
     * [note]: kept after the OCR text. [shown]: the card's language and picture when not
     * English ([found] then holds the English printing, see [Localized]).
     */
    suspend fun add(
        found: Resolution.Found,
        reading: FrameReading,
        photo: Bitmap,
        source: ScanSource,
        starLines: Set<StarLine> = setOfNotNull(found.starLine),
        deckId: Long? = null,
        note: String = "",
        board: Board = Board.MAIN,
        shown: Localized? = null,
    ): Long {
        val file = withContext(Dispatchers.IO) { savePhoto(photo) }
        val scan = ScanEntity(
            createdAt = System.currentTimeMillis(),
            source = source.name,
            photoPath = file.absolutePath,
            ocrText = reading.ocrText + found.zoomNote + note,
        ).withMatch(found).shownIn(shown).copy(starLines = StarLine.joinAll(starLines), deckId = deckId)
        val id = try {
            insertInto(scan, deckId, board)
        } catch (e: SQLiteException) {
            withContext(Dispatchers.IO) { file.delete() }
            throw e
        }
        stored(listOf(found.card))
        return id
    }

    /**
     * A card added by name: no photo ([ScanEntity.photoPath] empty). [printingPicked]: the user
     * picked [card]'s printing, rather than taking Scryfall's default for the name.
     */
    suspend fun addByName(card: ScryfallCard, printingPicked: Boolean, deckId: Long?, board: Board): Long {
        val method = if (printingPicked) Method.SEARCH else Method.SEARCH_DEFAULT
        val scan = ScanEntity(createdAt = System.currentTimeMillis(), source = ScanSource.SEARCH.name, photoPath = "", ocrText = "")
            .withMatch(Resolution.Found(card, method, nameAgrees = null))
            .copy(deckId = deckId)
        return insertInto(scan, deckId, board).also { stored(listOf(card)) }
    }

    /**
     * The cards of an imported deck file, all or none, without photos: into [deckId] (null =
     * Unsorted, as is a deck deleted meanwhile), or into [newDeck], made in the same transaction.
     * A deck gets a row per card, as scanned; a binder one per printing and finish, holding
     * the copies (as many rows as [MAX_COPIES] needs). Returns the deck's id, null for Unsorted.
     */
    suspend fun addImported(cards: List<ImportedCard>, deckId: Long?, newDeck: DeckEntity? = null): Long? = withContext(NonCancellable) {
        val into = updates.withLock {
            db.withTransaction {
                val deck = if (newDeck != null) newDeck.copy(id = db.decks().insert(newDeck)) else deckId?.let { db.decks().get(it) }
                val now = System.currentTimeMillis()
                val binder = deck?.deckKind == DeckKind.BINDER
                val rows = if (!binder) cards else cards.groupBy { it.card.id to it.finish }.values.map { same ->
                    ImportedCard(same[0].card, same.any { it.exact }, same.sumOf { it.count }, Board.MAIN, same[0].finish)
                }
                for (c in rows) {
                    val method = if (c.exact) Method.SEARCH else Method.SEARCH_DEFAULT
                    val scan = ScanEntity(createdAt = now, source = ScanSource.IMPORT.name, photoPath = "", ocrText = "")
                        .withMatch(Resolution.Found(c.card, method, nameAgrees = null))
                        .copy(deckId = deck?.id, board = (if (deck?.hasParts == true) c.board else Board.MAIN).name, finishByHand = c.finish?.name)
                    if (binder) {
                        (c.count downTo 1 step MAX_COPIES).forEach { left -> dao.insert(scan.copy(copies = minOf(left, MAX_COPIES))) }
                    } else {
                        repeat(c.count) { dao.insert(scan) }
                    }
                }
                deck?.id
            }
        }
        stored(cards.map { it.card }.distinctBy { it.id })
        into
    }

    /** What follows putting Scryfall's [cards] into scans, by an add or a new match. */
    private suspend fun stored(cards: List<ScryfallCard>) {
        rememberRules(cards)
        scope.launch { pricedApartAndRecorded(cards) }
    }

    /**
     * Best effort: the card rules in a Scryfall answer that just went into a scan, newer than the
     * bundled card database's (CardRulesRepository). A failure only leaves the older ones.
     */
    private suspend fun rememberRules(cards: List<ScryfallCard>) {
        try {
            db.cardRules().put(cards.map { it.rulesRow() })
        } catch (e: SQLiteException) {
            Log.w(TAG, "Card rules not kept", e)
        }
    }

    /**
     * In the background, best effort, as [refreshPrices] does it: the foil price Scryfall lacks for
     * a printing whose foil TCGplayer sells apart, onto the scans of [cards] just stored (their rows
     * have Scryfall's prices, without it), then their prices into the history with it. A foil
     * whose TCGplayer product couldn't be read takes the price the printing's other scans hold
     * (the new one too), as a refresh keeps it. Then every copy of the printing holds its newest
     * retrieval's prices, as after a refresh, whose point the history has: the totals and the value
     * charts' last point agree with it.
     */
    private suspend fun pricedApartAndRecorded(cards: List<ScryfallCard>) {
        // A download: before the lock. Each step on its own, a failure in one not taking the next with it.
        val separate = if (cards.any(::lacksFoilPrice)) quietly(TAG, "Separate foil prices not read") { separateFoils(cards) }.orEmpty() else emptyMap()
        val printings = cards.map { it.id }
        val usdFoils = quietly(TAG, "Separate foil prices or newest prices not kept") {
            // Most adds have nothing to change: no lock, no write then.
            if (cards.none(::lacksFoilPrice) && behind(printings).isEmpty()) {
                return@quietly cards.associate { it.id to PriceColumns(it).usdFoil }
            }
            updates.withLock {
                db.withTransaction {
                    // A foil TCGplayer sells apart, not read now: the copies' price stands, as on a
                    // refresh. Taken before the spread, which gives every copy the newest's prices.
                    val kept = cards.filter { lacksFoilPrice(it) && it.id !in separate }.associate { it.id to dao.usdFoilOf(it.id) }
                    spreadNewestLocked(printings)
                    cards.associate { card ->
                        val usdFoil = when {
                            !lacksFoilPrice(card) -> PriceColumns(card).usdFoil
                            card.id in separate -> separate[card.id]
                            else -> kept[card.id]
                        }
                        // Read now (or kept): every copy of the printing holds it, as on a refresh.
                        if (lacksFoilPrice(card)) usdFoil?.let { dao.setUsdFoil(card.id, it) }
                        card.id to usdFoil
                    }
                }
            }
        }
        // The foil price goes with its card's retrieval, as the scans hold it. Known limit: for a
        // copy the client cached on an earlier day, today's TCGplayer price is filed under that day.
        // A write that failed left the new scan as stored, with Scryfall's prices: so the point.
        history.recordQuietly(cards.mapNotNull { card -> PriceColumns(card).let { it.point(card, if (usdFoils == null) it.usdFoil else usdFoils[card.id]) } })
        // A card matched anew may be a token now, or no longer one.
        sortTokens()
    }

    /**
     * Under the lock, so a deck made a binder meanwhile ([setDeckKind]) can't get a card in a
     * part. A deck deleted while the card resolved: the card is kept, in Unsorted.
     */
    private suspend fun insertInto(scan: ScanEntity, deckId: Long?, board: Board): Long = updates.withLock {
        try {
            dao.insert(scan.copy(board = partIn(deckId, board).name))
        } catch (e: SQLiteConstraintException) {
            if (deckId == null) throw e
            dao.insert(scan.copy(deckId = null, board = Board.MAIN.name))
        }
    }

    /**
     * Replaces an earlier, less precise match of the same physical card (e.g. title-only) with
     * [found]. The original photo stays; it usually shows the whole card. [UpgradeResult.GONE]
     * if the scan was deleted meanwhile; a printing the user picked stays (star lines are still noted).
     */
    suspend fun upgrade(
        id: Long,
        found: Resolution.Found,
        reading: FrameReading,
        starLines: Set<StarLine>,
        shown: Localized? = null,
    ): UpgradeResult = updates.withLock {
        val scan = dao.get(id) ?: return@withLock UpgradeResult.GONE
        if (scan.methodEnum == Method.MANUAL) {
            addStarLinesLocked(scan, starLines)
            return@withLock UpgradeResult.KEPT_BY_HAND
        }
        val upgraded = scan.withMatch(found).shownIn(shown).copy(
            nameAgrees = found.nameAgrees ?: scan.nameAgrees,
            ocrText = scan.ocrText + "\n--- upgraded from a later frame ---\n" + reading.ocrText + found.zoomNote,
            starLines = StarLine.merged(scan.starLines, starLines),
        )
        dao.update(upgraded)
        stored(listOf(found.card))
        UpgradeResult.UPGRADED
    }

    /**
     * The user picked another printing of the scanned card, or another card; photo stays, and
     * the OCR text notes what the recognizer had chosen (to measure it later). [printing] is
     * looked up for the scan as it is then (its language). Finishes even if the screen that
     * asked is closed meanwhile.
     */
    suspend fun changePrinting(id: Long, printing: suspend (ScanEntity) -> Localized) = withContext(NonCancellable) {
        picks.withLock {
            val scan = dao.get(id) ?: return@withLock
            changePrinting(id, printing(scan))
        }
    }

    /**
     * The user set the physical card's language: the scan keeps its printing's English data
     * ([printing], looked up for the scan as it is then; null when the lookup failed: only the
     * language changes) and shows the card in [lang]. In order with printing picks.
     */
    suspend fun changeLanguage(id: Long, lang: String, printing: suspend (ScanEntity) -> Localized?) = withContext(NonCancellable) {
        picks.withLock {
            val looked = dao.get(id)?.let { printing(it) }
            updates.withLock {
                val scan = dao.get(id) ?: return@withLock
                val note = "\n--- language set by hand; was ${scan.lang.uppercase()} ---"
                // Looked up for this printing: an upgrade landing meanwhile made it another.
                val match = looked?.takeIf { it.card.set == scan.setCode && it.card.collectorNumber == scan.collectorNumber }
                val updated = match
                    ?.let { scan.withMatch(Resolution.Found(it.card, Method.MANUAL, null)).copy(method = scan.method, nameAgrees = scan.nameAgrees) }
                    ?: scan
                dao.update(updated.copy(lang = lang, imageUrl = match?.imageUrl ?: updated.imageUrl, ocrText = scan.ocrText + note))
                match?.let { stored(listOf(it.card)) }
            }
        }
    }

    private suspend fun changePrinting(id: Long, printing: Localized) {
        val card = printing.card
        updates.withLock {
            val scan = dao.get(id) ?: return@withLock
            val otherCard = card.name != scan.name
            val was = (if (otherCard) "card chosen by hand; was ${scan.name} " else "printing chosen by hand; was ") +
                "${scan.setCode.uppercase()} #${scan.collectorNumber} via ${scan.method}"
            val note = "\n--- $was ---"
            // A title that agreed with the old card names another one than the pick; whether one
            // that disagreed names the pick isn't known.
            val nameAgrees = if (!otherCard) scan.nameAgrees else if (scan.nameAgrees == true) false else null
            val updated = scan.withMatch(Resolution.Found(card, Method.MANUAL, nameAgrees)).shownIn(printing)
            dao.update(updated.copy(ocrText = scan.ocrText + note))
            stored(listOf(card))
        }
    }

    /** [finish] picks that finish; null steps to the printing's next one, from what is stored. */
    private class FinishPick(val id: Long, val finish: Finish?, val onFailure: (SQLiteException) -> Unit)

    /** One consumer saves picks in the order made: quick taps end on the last one, steps add up. */
    private val finishPicks = Channel<FinishPick>(Channel.UNLIMITED)

    init {
        scope.launch {
            for (pick in finishPicks) {
                try {
                    updates.withLock {
                        val finish = pick.finish ?: dao.get(pick.id)?.let { scan ->
                            val options = scan.finishOptions
                            options[(options.indexOf(scan.finish) + 1) % options.size]
                        }
                        finish?.let { dao.setFinishByHand(pick.id, it.name) }
                    }
                } catch (e: SQLiteException) {
                    pick.onFailure(e)
                }
            }
        }
    }

    /** The finish the user picked; saved in the background, [onFailure] runs off the main thread. */
    fun pickFinish(id: Long, finish: Finish, onFailure: (SQLiteException) -> Unit) {
        finishPicks.trySend(FinishPick(id, finish, onFailure))
    }

    /** The toolbar's finish chip: the printing's next finish after the stored one. */
    fun stepFinish(id: Long, onFailure: (SQLiteException) -> Unit) {
        finishPicks.trySend(FinishPick(id, null, onFailure))
    }

    /** More or fewer copies ([delta]), kept within 1 to [MAX_COPIES]; under the lock, as whole-row writes are. */
    suspend fun addCopies(id: Long, delta: Int) = updates.withLock { dao.addCopies(id, delta, MAX_COPIES) }

    /** The card's price in the sums (deck, part, all decks) or out of them, the other way than now. */
    suspend fun flipInTotal(id: Long) = updates.withLock { dao.flipInTotal(id) }

    /** A card moved into a binder meanwhile stays main. */
    suspend fun setBoard(id: Long, board: Board) = updates.withLock {
        dao.get(id)?.let { dao.setBoard(id, partIn(it.deckId, board).name) }
    }

    /**
     * A better photo of the scan's card, taken once it settled or by the user (a hand was on the
     * first; a card added by name has none): replaces the stored one, whose files (photo and
     * card crop) go. Nothing changes when the scan is gone meanwhile.
     */
    suspend fun replacePhoto(id: Long, photo: Bitmap) {
        val file = withContext(Dispatchers.IO) { savePhoto(photo) }
        val old = updates.withLock { dao.get(id)?.photoPath?.also { dao.setPhoto(id, file.absolutePath) } }
        withContext(Dispatchers.IO) {
            if (old == null) file.delete() else scanFiles(old).forEach { it.delete() }
        }
    }

    /** Every card in Unsorted, photos included, gone for good as a deleted deck's are (not to Recently deleted). */
    suspend fun emptyUnsorted() = withContext(NonCancellable) {
        val photos = updates.withLock { db.withTransaction { dao.photosInDeck(null).also { dao.deleteUnsorted() } } }
        withContext(Dispatchers.IO) { photos.flatMap(::scanFiles).forEach { it.delete() } }
    }

    /** [board] in a deck; main in Unsorted and in a binder, which have no parts. Called under the lock. */
    private suspend fun partIn(deckId: Long?, board: Board): Board =
        if (deckId == null || db.decks().get(deckId)?.hasParts == false) Board.MAIN else board

    /**
     * A deck made a binder or back. A binder has no parts, so its cards all go main (the user
     * was asked); here rather than in [DeckRepository], since it changes scan rows.
     */
    suspend fun setDeckKind(deckId: Long, kind: DeckKind) {
        updates.withLock {
            db.withTransaction {
                db.decks().setKind(deckId, kind.name)
                if (kind == DeckKind.BINDER) dao.allToMain(deckId)
            }
        }
        sortTokens()
    }

    /**
     * Every card of a token set ([tokenSets]) in a deck goes to its Tokens part, and a card no
     * longer one (another printing picked) leaves it for the main deck; binders and Unsorted have
     * no parts. Best effort, after whatever put cards in a deck: adds, moves, imports, restores, and
     * once the token sets are read at launch.
     */
    suspend fun sortTokens() {
        val tokens = tokenSets().takeIf { it.isNotEmpty() } ?: return
        quietly(TAG, "Tokens not sorted") {
            updates.withLock { db.withTransaction { tokenMoves(dao.partsInDecks(), tokens).forEach { (id, board) -> dao.setBoard(id, board.name) } } }
        }
    }

    /** [deckId] null = Unsorted. False when that deck was deleted meanwhile (the scan stays). */
    suspend fun moveToDeck(id: Long, deckId: Long?): Boolean = updates.withLock {
        try {
            dao.moveToDeck(id, deckId)
            true
        } catch (e: SQLiteConstraintException) {
            false
        }
    }.also { if (it) sortTokens() }

    /**
     * Today's prices for these printings, on every scan of them, and the cards' rules (legality)
     * as Scryfall gives them today; a batch is kept even if a later one fails (that throws).
     * A foil TCGplayer sells apart gets its price from there; when that can't be read, the
     * stored one stays. Returns how many printings got prices.
     */
    suspend fun refreshPrices(scryfallIds: Collection<String>): Int {
        var refreshed = 0
        freshCards(scryfallIds).collect { cards ->
            // Before the lock: a set's TCGplayer products are a download.
            val separate = separateFoils(cards)
            val points = updates.withLock {
                db.withTransaction {
                    cards.mapNotNull { card ->
                        val p = PriceColumns(card)
                        val keepUsdFoil = lacksFoilPrice(card) && card.id !in separate
                        val usdFoil = p.usdFoil ?: separate[card.id]
                        dao.setPrices(card.id, p.eur, p.eurFoil, p.usd, usdFoil, keepUsdFoil, p.usdEtched, card.fetchedAt)
                        // A kept foil price stands today as the scans show it: the point says so too.
                        p.point(card, if (keepUsdFoil) dao.usdFoilOf(card.id) else usdFoil)
                    }
                }
            }
            // Apart from the prices: a failure here mustn't take the batch's prices with it.
            rememberRules(cards)
            history.recordQuietly(points)
            refreshed += cards.size
        }
        return refreshed
    }

    /**
     * Scans from before color identity was stored get it from Scryfall, a batch per request.
     * Best effort: offline, rate-limited or on a database error it stops, keeping the batches
     * done, and the next launch goes on; a printing Scryfall no longer has stays unknown.
     */
    suspend fun backfillColorIdentity() {
        try {
            val ids = dao.scryfallIdsWithoutColorIdentity()
            if (ids.isEmpty()) return
            freshCards(ids).collect { cards ->
                updates.withLock {
                    db.withTransaction { cards.forEach { dao.setColorIdentity(it.id, wubrg(it.colorIdentity)) } }
                    rememberRules(cards)
                }
            }
        } catch (e: IOException) {
            Log.w(TAG, "Color identity backfill stopped", e)
        } catch (e: SerializationException) {
            Log.w(TAG, "Color identity backfill stopped", e)
        } catch (e: SQLiteException) {
            Log.w(TAG, "Color identity backfill stopped", e)
        }
    }

    /** Star lines read after the add, while the card was still in view. */
    suspend fun addStarLines(id: Long, lines: Set<StarLine>) {
        if (lines.isEmpty()) return
        updates.withLock { dao.get(id)?.let { addStarLinesLocked(it, lines) } }
    }

    private suspend fun addStarLinesLocked(scan: ScanEntity, lines: Set<StarLine>) {
        val known = StarLine.parseAll(scan.starLines)
        if (!known.containsAll(lines)) dao.setStarLines(scan.id, StarLine.joinAll(known + lines))
    }

    /**
     * Moves the scan to Recently deleted: its row goes, its files stay until it is restored
     * ([restore]), the bin is emptied or the entry is [TRASH_DAYS] days old ([purgeTrash]).
     * Returns the scan as it was.
     */
    suspend fun remove(id: Long): ScanEntity? = updates.withLock {
        db.withTransaction {
            dao.get(id)?.also { scan ->
                trash.insert(TrashEntity(scan.id, System.currentTimeMillis(), scan.deckId, scan.photoPath, trashJson.encodeToString(BackupScan.serializer(), scan.toBackup(null, ""))))
                dao.delete(id)
            }
        }
    }

    /** A deleted card as the bin lists it; its [scan] has its own id, deck and photo again. */
    class Trashed(val scan: ScanEntity, val deletedAt: Long)

    /** Decoded off the main thread; an entry that won't decode is left out (and logged), not a crash. */
    fun observeTrash(): Flow<List<Trashed>> = trash.observeAll().map { entries -> entries.mapNotNull(::trashed) }.flowOn(Dispatchers.Default)

    private fun trashed(entry: TrashEntity): Trashed? = try {
        Trashed(
            trashJson.decodeFromString(BackupScan.serializer(), entry.data).toEntity(entry.deckId, entry.photoPath).copy(id = entry.scanId),
            entry.deletedAt,
        )
    } catch (e: SerializationException) {
        Log.w(TAG, "Recently deleted entry ${entry.scanId} unreadable", e)
        null
    } catch (e: IllegalArgumentException) {
        Log.w(TAG, "Recently deleted entry ${entry.scanId} unreadable", e)
        null
    }

    /**
     * Back from the bin; returns the deck it went into ([Unsorted] for none, also when its deck is
     * gone), null when it is no longer there (restored or emptied meanwhile).
     */
    suspend fun restoreFromTrash(scanId: Long): Restored? {
        val (scan, into) = updates.withLock {
            // Read and restored under one lock: a second tap finds it gone instead of failing the insert.
            val scan = trash.get(scanId)?.let(::trashed)?.scan ?: return@withLock null
            scan to restoreLocked(scan)
        } ?: return null
        scope.launch { afterRestore(scan) }
        return into
    }

    /** Where a restored card went: its deck's name, or null for Unsorted. */
    class Restored(val deckName: String?)

    /** Entries older than [TRASH_DAYS] days go for good with their files; at launch, best effort. */
    suspend fun purgeOldTrash() {
        try {
            purge(System.currentTimeMillis() - TRASH_DAYS * 86_400_000L)
        } catch (e: SQLiteException) {
            Log.w(TAG, "Recently deleted not purged", e)
        }
    }

    /** Every entry goes for good with its files (the user emptied the bin); failures propagate. */
    suspend fun emptyTrash() = purge(Long.MAX_VALUE)

    private suspend fun purge(before: Long) {
        val gone = updates.withLock { db.withTransaction { trash.olderThan(before).onEach { trash.delete(it.scanId) } } }
        withContext(Dispatchers.IO) { gone.flatMap { scanFiles(it.photoPath) }.forEach { it.delete() } }
    }

    /** Copies of these printings behind their newest retrieval take its prices; under the lock, in a transaction. */
    private suspend fun spreadNewestLocked(printings: Collection<String>) {
        behind(printings).forEach {
            dao.setPricesOf(it.id, it.priceEur, it.priceEurFoil, it.priceUsd, it.priceUsdFoil, it.priceUsdEtched, it.pricesAt)
        }
    }

    /** [behindNewest] over these printings' copies, a query per batch (SQLite's argument limit). */
    private suspend fun behind(printings: Collection<String>): List<ScanPrices> {
        val now = System.currentTimeMillis()
        return printings.distinct().chunked(SPREAD_BATCH).flatMap { behindNewest(dao.pricesOf(it), now) }
    }

    /**
     * [block] in one transaction under the update lock: an import's deletes and inserts don't
     * interleave with an upgrade or a printing change writing a whole row back.
     */
    suspend fun <T> inTransaction(block: suspend () -> T): T = updates.withLock { db.withTransaction { block() } }

    /** Puts a removed scan back as it was, same id, out of the bin; in Unsorted if its deck went meanwhile. */
    suspend fun restore(scan: ScanEntity) {
        updates.withLock { restoreLocked(scan) }
        // In the background: the scanner's Undo waits for this under its own lock.
        scope.launch { afterRestore(scan) }
    }

    /**
     * A card deleted before the history began has none: its stored prices start it, so the value
     * charts count it as the deck's total does. After the restore's transaction: a failure here
     * mustn't roll it back.
     */
    // Its prices stay those it was stored with until its printing's next refresh or add, as an
    // import's do: nothing new is learned by restoring it.
    private suspend fun afterRestore(scan: ScanEntity) {
        history.recordQuietly(listOfNotNull(scan.pricePoint()), onlyNew = true)
        sortTokens()
    }

    private suspend fun restoreLocked(scan: ScanEntity): Restored = db.withTransaction {
        // The deck looked up first, not a failed insert caught: inside a transaction that failure
        // would roll the whole restore back without a word.
        val deck = scan.deckId?.let { db.decks().get(it) }
        dao.insert(
            when {
                deck == null -> scan.copy(deckId = null, board = Board.MAIN.name)
                // Its deck became a binder meanwhile.
                !deck.hasParts -> scan.copy(board = Board.MAIN.name)
                else -> scan
            },
        )
        trash.delete(scan.id)
        Restored(deck?.name)
    }

    /**
     * Deletes files no scan, Recently deleted entry or deck cover points to: a photo saved for a
     * scan whose insert then failed, one an import staged and never used, the covers of decks a
     * full import replaced. Only old ones: a photo is saved just before its row is inserted.
     */
    suspend fun sweepOrphanFiles() {
        val kept = try {
            // The bin's photos are kept too, for a restore.
            ((dao.photoPaths() + trash.photoPaths()).flatMap(::scanFiles).map { it.absolutePath } + db.decks().coverPaths()).toHashSet()
        } catch (e: SQLiteException) {
            Log.w(TAG, "Orphan sweep skipped", e)
            return
        }
        withContext(Dispatchers.IO) {
            val before = System.currentTimeMillis() - ORPHAN_MIN_AGE_MS
            photoDir.listFiles().orEmpty()
                .filter { it.absolutePath !in kept && it.lastModified() < before }
                .forEach { it.delete() }
        }
    }

    private fun savePhoto(photo: Bitmap): File = saveJpeg(photo, photoDir, MAX_PHOTO_SIDE)

    private companion object {
        const val TAG = "ScanRepository"
        const val MAX_PHOTO_SIDE = 2000
        const val ORPHAN_MIN_AGE_MS = 10 * 60_000L

        /** Printings per query: SQLite takes a limited number of arguments (999 on older versions). */
        const val SPREAD_BATCH = 500
        val trashJson = Json { ignoreUnknownKeys = true }
    }
}

/** [count] copies of [card] in a deck file's [board]; [exact] when the file named the printing; [finish] when it said foil. */
class ImportedCard(val card: ScryfallCard, val exact: Boolean, val count: Int, val board: Board, val finish: Finish?)

/**
 * The copies of each printing in [rows] whose prices are older than the printing's newest
 * retrieval, with that retrieval's prices: what a refresh would leave them with. A time after
 * [now] (a clock that was ahead) is no retrieval to take them from.
 */
fun behindNewest(rows: List<ScanPrices>, now: Long): List<ScanPrices> = rows.groupBy { it.scryfallId }.values.flatMap { copies ->
    val newest = copies.filter { it.pricesAt <= now }.maxWithOrNull(compareBy({ it.pricesAt }, { it.id })) ?: return@flatMap emptyList()
    copies.filter { it.pricesAt < newest.pricesAt }.map { newest.copy(id = it.id) }
}

/**
 * The cards in decks ([rows]) whose part is wrong for what they are: a card of a token set
 * ([tokenSets]) outside the Tokens part goes there, any other in it goes to the main deck.
 */
fun tokenMoves(rows: List<ScanPart>, tokenSets: Set<String>): List<Pair<Long, Board>> = rows.mapNotNull { row ->
    val token = row.setCode in tokenSets
    val inTokens = Board.of(row.board) == Board.TOKENS
    when {
        token && !inTokens -> row.id to Board.TOKENS
        !token && inTokens -> row.id to Board.MAIN
        else -> null
    }
}

/** How long Recently deleted keeps a card. */
const val TRASH_DAYS = 30L

/** The most copies one scan stands for. */
const val MAX_COPIES = 99

/**
 * A printing as a scan keeps it: [card] is the English printing (Scryfall prices no other
 * language; the user: "use EN prices"), [lang] the physical card's language, and [imageUrl] its
 * picture in that language when Scryfall has one.
 */
class Localized(val card: ScryfallCard, val lang: String, val imageUrl: String?)

/** The language and picture of [shown] over the English printing's data; null changes nothing. */
private fun ScanEntity.shownIn(shown: Localized?): ScanEntity =
    shown?.let { copy(lang = it.lang, imageUrl = it.imageUrl ?: imageUrl) } ?: this

/** "EN price" when the price is another printing's than the card's language (Scryfall prices English ones); else null. */
val ScanEntity.priceNote: String? get() = "${printingLang.uppercase()} price".takeIf { printingLang != lang }

/** How the stored match was made, if the name still exists. */
val ScanEntity.methodEnum: Method? get() = Method.entries.firstOrNull { it.name == method }

/** Scryfall's price strings as the stored columns. */
private class PriceColumns(card: ScryfallCard) {
    val eur = card.prices.eur?.toDoubleOrNull()
    val eurFoil = card.prices.eurFoil?.toDoubleOrNull()
    val usd = card.prices.usd?.toDoubleOrNull()
    val usdFoil = card.prices.usdFoil?.toDoubleOrNull()
    val usdEtched = card.prices.usdEtched?.toDoubleOrNull()

    /** These prices of [card], as fetched, for the price history; [usdFoil] when priced apart or kept. */
    fun point(card: ScryfallCard, usdFoil: Double? = this.usdFoil): PricePoint? =
        pricePoint(card.id, card.fetchedAt, eur, eurFoil, usd, usdFoil, usdEtched)
}

private fun ScanEntity.withMatch(found: Resolution.Found): ScanEntity {
    val card = found.card
    val prices = PriceColumns(card)
    return copy(
        scryfallId = card.id,
        name = card.name,
        setCode = card.set,
        setName = card.setName,
        collectorNumber = card.collectorNumber,
        lang = card.lang,
        printingLang = card.lang,
        rarity = card.rarity,
        imageUrl = card.normalImageUrl,
        priceEur = prices.eur,
        priceEurFoil = prices.eurFoil,
        priceUsd = prices.usd,
        priceUsdFoil = prices.usdFoil,
        priceUsdEtched = prices.usdEtched,
        pricesAt = card.fetchedAt,
        finishes = card.finishes.joinToString(","),
        colorIdentity = wubrg(card.colorIdentity),
        method = found.method.name,
        nameAgrees = found.nameAgrees,
    )
}

/** The straightened card cut out of a scan's photo (made on demand, see vision.CardCrops). */
fun cardCropFile(photoPath: String): File = File(photoPath.removeSuffix(".jpg") + "-card.jpg")

/** Every file a scan keeps: its photo and the card crop; none for a card added by name. */
fun scanFiles(photoPath: String): List<File> = if (photoPath.isEmpty()) emptyList() else listOf(File(photoPath), cardCropFile(photoPath))

/** What the bottom line zoom read, to keep beside the frame's OCR text (to diagnose its reads). */
private val Resolution.Found.zoomNote: String get() = zoomText?.let { "\n--- bottom line zoom ---\n$it" }.orEmpty()
