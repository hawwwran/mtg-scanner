package com.hawwwran.mtgscanner.recognition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NameSearchTest {

    private val search = NameSearch(
        listOf(
            "Forest", "Forest Bear", "Snow-Covered Forest", "Lightning Bolt", "Lightning Helix", "Fire // Ice",
            "Lim-Dûl's Vault", "Glamorous Outlaw", "Bolt Bend",
        ),
    )

    @Test
    fun `a name starting with the text comes first, the shortest first`() {
        assertEquals(listOf("Forest", "Forest Bear", "Snow-Covered Forest"), search.find("forest"))
    }

    @Test
    fun `typing more narrows it down`() {
        assertEquals(listOf("Lightning Bolt", "Lightning Helix"), search.find("light"))
        assertEquals(listOf("Lightning Bolt"), search.find("lightning b"))
    }

    @Test
    fun `words in any order, each starting a word`() {
        assertEquals(listOf("Lightning Bolt"), search.find("bolt light"))
        assertEquals(listOf("Fire // Ice"), search.find("ice"))
    }

    @Test
    fun `accents, case and punctuation don't matter`() {
        assertEquals(listOf("Lim-Dûl's Vault"), search.find("lim dul"))
        assertEquals(listOf("Glamorous Outlaw"), search.find("GLAMOROUS"))
    }

    @Test
    fun `text inside a word is found last`() {
        val found = search.find("olt")
        assertTrue(found.containsAll(listOf("Lightning Bolt", "Bolt Bend")))
        assertTrue(search.find("").isEmpty())
    }
}
