package com.hawwwran.mtgscanner.data

import androidx.room.withTransaction
import com.hawwwran.mtgscanner.data.db.DeckCard
import com.hawwwran.mtgscanner.data.db.DeckEntity
import com.hawwwran.mtgscanner.data.db.ScanDatabase
import com.hawwwran.mtgscanner.data.db.ScanEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.File

/**
 * One row of the deck list. [deck] null = Unsorted (scans in no deck). [priceEur] sums the
 * owned finishes' prices; [unpriced] cards have none in EUR (etched). [colors] is the union of
 * the cards' color identities in WUBRG order; [colorless] when every card is known colorless.
 */
data class DeckSummary(
    val deck: DeckEntity?,
    val cards: Int,
    val priceEur: Double,
    val unpriced: Int,
    val colors: String,
    val colorless: Boolean,
    /** When the oldest of the cards' prices was fetched; null for an empty deck. */
    val oldestPricesAt: Long?,
)

/** Unsorted first when it holds cards, then the decks newest first, empty ones included. */
fun summarize(decks: List<DeckEntity>, scans: List<DeckCard>): List<DeckSummary> {
    val byDeck = scans.groupBy { it.deckId }
    val unsorted = byDeck[null]?.let { summary(null, it) }
    return listOfNotNull(unsorted) + decks.map { summary(it, byDeck[it.id].orEmpty()) }
}

private fun summary(deck: DeckEntity?, scans: List<DeckCard>): DeckSummary {
    val prices = scans.map { it.priceEurOwned }
    return DeckSummary(
        deck = deck,
        cards = scans.size,
        priceEur = prices.sumOf { it ?: 0.0 },
        unpriced = prices.count { it == null },
        colors = wubrg(scans.flatMap { s -> s.colorIdentity.orEmpty().map { it.toString() } }),
        colorless = scans.isNotEmpty() && scans.all { it.colorIdentity == "" },
        oldestPricesAt = scans.minOfOrNull { it.pricesAt },
    )
}

/** Color letters in the usual WUBRG order, each once; anything else dropped. */
fun wubrg(colors: Iterable<String>): String = "WUBRG".filter { c -> colors.any { it.equals(c.toString(), ignoreCase = true) } }

class DeckRepository(private val db: ScanDatabase) {
    private val decks = db.decks()
    private val scans = db.scans()

    /** Summed off the main thread: every scan change re-reads them all. */
    fun observeSummaries(): Flow<List<DeckSummary>> =
        combine(decks.observeAll(), scans.observeDeckCards(), ::summarize).flowOn(Dispatchers.Default)

    fun observeAll(): Flow<List<DeckEntity>> = decks.observeAll()

    fun observe(id: Long): Flow<DeckEntity?> = decks.observe(id)

    /** [deckId] null = Unsorted. */
    fun observeScans(deckId: Long?): Flow<List<ScanEntity>> = scans.observeInDeck(deckId)

    suspend fun create(name: String): Long = decks.insert(DeckEntity(name = name.trim(), createdAt = System.currentTimeMillis()))

    suspend fun rename(id: Long, name: String) = decks.rename(id, name.trim())

    /**
     * The deck and every card in it, photos included (the user's choice: no keeping them).
     * Finishes even if the screen that asked closes meanwhile; the photos to delete are read in
     * the same transaction as the delete, so a card moved out meanwhile keeps its photo.
     */
    suspend fun delete(id: Long) = withContext(NonCancellable) {
        val photos = db.withTransaction {
            scans.photosInDeck(id).also { decks.delete(id) } // cascades to the scans
        }
        withContext(Dispatchers.IO) { photos.forEach { File(it).delete() } }
    }

}
