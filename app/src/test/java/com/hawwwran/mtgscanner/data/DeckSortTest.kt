package com.hawwwran.mtgscanner.data

import com.hawwwran.mtgscanner.data.db.DeckEntity
import com.hawwwran.mtgscanner.data.db.ScanEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class DeckSortTest {

    private fun scan(name: String, eur: Double?, createdAt: Long) = ScanEntity(
        createdAt = createdAt, source = "CAMERA", photoPath = "", ocrText = "", name = name,
        priceEur = eur, finishes = "nonfoil",
    )

    private val forest = scan("Forest", 0.1, createdAt = 1)
    private val lotus = scan("Black Lotus", 20000.0, createdAt = 2)
    private val etched = scan("ancestral Recall", null, createdAt = 3)
    private val cheapForest = scan("Forest", 0.1, createdAt = 4)
    private val all = listOf(forest, lotus, etched, cheapForest)

    private fun sorted(key: SortKey, ascending: Boolean) = sortScans(all, DeckSort(key, ascending)) { it.priceEurOwned }

    @Test
    fun `added sorts newest first by default`() {
        assertEquals(listOf(cheapForest, etched, lotus, forest), sorted(SortKey.ADDED, ascending = false))
        assertEquals(listOf(forest, lotus, etched, cheapForest), sorted(SortKey.ADDED, ascending = true))
    }

    @Test
    fun `names sort ignoring case, the same name newest first`() {
        assertEquals(listOf(etched, lotus, cheapForest, forest), sorted(SortKey.NAME, ascending = true))
        assertEquals(listOf(cheapForest, forest, lotus, etched), sorted(SortKey.NAME, ascending = false))
    }

    @Test
    fun `cards without a price go last either way`() {
        assertEquals(listOf(lotus, cheapForest, forest, etched), sorted(SortKey.PRICE, ascending = false))
        assertEquals(listOf(cheapForest, forest, lotus, etched), sorted(SortKey.PRICE, ascending = true))
    }

    @Test
    fun `tapping the current key flips it, another starts its usual way`() {
        val byAdded = DeckSort()
        assertEquals(DeckSort(SortKey.ADDED, ascending = true), byAdded.tapped(SortKey.ADDED))
        assertEquals(DeckSort(SortKey.NAME, ascending = true), byAdded.tapped(SortKey.NAME))
        assertEquals(DeckSort(SortKey.PRICE, ascending = false), byAdded.tapped(SortKey.NAME).tapped(SortKey.PRICE))
    }

    private fun deck(id: Long, name: String, createdAt: Long, price: Double) = DeckSummary(
        deck = DeckEntity(id = id, name = name, createdAt = createdAt), cards = 1, price = price, unpriced = 0,
        colors = "", colorless = false, side = 0, maybe = 0, oldestPricesAt = null,
    )

    private val unsorted = DeckSummary(null, 3, 1.0, 0, "", false, 0, 0, null)
    private val goblins = deck(1, "Goblin commander", createdAt = 1, price = 50.0)
    private val squirrels = deck(2, "veverky", createdAt = 2, price = 200.0)
    private val dragons = deck(3, "Draci (printed)", createdAt = 3, price = 50.0)
    private val decks = listOf(unsorted, goblins, squirrels, dragons)

    @Test
    fun `unsorted stays first, the decks newest first by default`() {
        assertEquals(listOf(unsorted, dragons, squirrels, goblins), sortDecks(decks, DeckSort()))
        assertEquals(listOf(unsorted, goblins, squirrels, dragons), sortDecks(decks, DeckSort(SortKey.ADDED, ascending = true)))
    }

    @Test
    fun `decks sort by name ignoring case, by price with ties newest first`() {
        assertEquals(listOf(unsorted, dragons, goblins, squirrels), sortDecks(decks, DeckSort(SortKey.NAME, ascending = true)))
        assertEquals(listOf(unsorted, squirrels, dragons, goblins), sortDecks(decks, DeckSort(SortKey.PRICE, ascending = false)))
        assertEquals(listOf(unsorted, dragons, goblins, squirrels), sortDecks(decks, DeckSort(SortKey.PRICE, ascending = true)))
    }
}
