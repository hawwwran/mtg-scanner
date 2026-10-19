package com.hawwwran.mtgscanner.data

import com.hawwwran.mtgscanner.data.db.DeckEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTest {

    private fun marked(name: String, query: String): List<String>? =
        SearchQuery(query).match(name)?.map { name.substring(it) }

    @Test
    fun `the text anywhere in the name, ignoring case`() {
        assertEquals(listOf("Bolt"), marked("Lightning Bolt", "bolt"))
        assertEquals(listOf("ning B"), marked("Lightning Bolt", "NING b"))
        assertNull(marked("Lightning Bolt", "helix"))
    }

    @Test
    fun `typed words start words of the name in any order`() {
        assertEquals(listOf("Light", "Bolt"), marked("Lightning Bolt", "bolt light"))
        // A word only inside another doesn't count when the whole text isn't in the name.
        assertNull(marked("Lightning Bolt", "bolt ning"))
    }

    @Test
    fun `accents and punctuation don't matter, the marks cover the original characters`() {
        assertEquals(listOf("Lórien"), marked("Lórien Revealed", "lorien"))
        assertEquals(listOf("Jötun"), marked("Jötun Grunt", "JOTUN"))
        assertEquals(listOf("Fire // Ice"), marked("Fire // Ice", "fire ice"))
        assertEquals(listOf("Urza's"), marked("Urza's Saga", "urza s"))
        assertEquals(listOf("Ice"), marked("Fire // Ice", "ice"))
        assertEquals(listOf("Æther"), marked("Æther Vial", "aether"))
        assertEquals(listOf("Æ"), marked("Æther Vial", "æ"))
    }

    @Test
    fun `an empty query matches everything and marks nothing`() {
        assertTrue(SearchQuery("  ").isEmpty)
        assertEquals(emptyList<IntRange>(), SearchQuery(" - ").match("Forest"))
    }

    private val goblins = DeckEntity(id = 1, name = "Goblins", createdAt = 2)
    private val burn = DeckEntity(id = 2, name = "Burn", createdAt = 1)

    private fun row(deck: DeckEntity?, vararg names: Pair<String, Int>) =
        DeckSummary(deck, names.sumOf { it.second }, 0.0, 0, "", false, 0, 0, null, names.toMap())

    @Test
    fun `decks stay for their name or their cards, marked which`() {
        val rows = listOf(
            row(null, "Goblin Guide" to 1),
            row(goblins, "Goblin King" to 1, "Mountain" to 10),
            row(burn, "Lightning Bolt" to 4),
        )
        val found = searchDecks(rows, SearchQuery("goblin"))
        assertEquals(listOf(null, goblins), found.map { it.summary.deck })
        assertNull(found[0].nameMarks)
        assertTrue(found[0].byCardsOnly)
        assertEquals(listOf(0..5), found[1].nameMarks)
        assertEquals(listOf("Goblin King"), found[1].cards.map { it.name })
        assertFalse(found[1].byCardsOnly)
    }

    @Test
    fun `a deck kept for its name alone lists no cards, matching cards come by name with copies`() {
        val rows = listOf(row(burn, "Lightning Helix" to 1, "Lightning Bolt" to 4, "Shock" to 2))
        assertEquals(emptyList<CardMatch>(), searchDecks(rows, SearchQuery("burn")).single().cards)
        val cards = searchDecks(rows, SearchQuery("lightning")).single().cards
        assertEquals(listOf("Lightning Bolt" to 4, "Lightning Helix" to 1), cards.map { it.name to it.copies })
    }

    @Test
    fun `unsorted has no name to match, and no query keeps every row`() {
        val rows = listOf(row(null), row(burn))
        assertEquals(emptyList<DeckMatch>(), searchDecks(rows, SearchQuery("unsorted")))
        val all = searchDecks(rows, SearchQuery(""))
        assertEquals(listOf(null, burn), all.map { it.summary.deck })
        assertTrue(all.all { it.nameMarks == null && it.cards.isEmpty() && !it.byCardsOnly })
    }
}
