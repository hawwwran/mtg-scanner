package com.hawwwran.mtgscanner.data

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
}
