package com.hawwwran.mtgscanner.ui.printing

import com.hawwwran.mtgscanner.data.scryfall.ScryfallCard
import org.junit.Assert.assertEquals
import org.junit.Test

class EditionsTest {

    private fun card(set: String, number: String, released: String) = ScryfallCard(
        id = "$set-$number", name = "Elrond", set = set, setName = set.uppercase(), collectorNumber = number,
        lang = "en", rarity = "uncommon", releasedAt = released,
    )

    @Test
    fun `editions newest first, printings in printed order`() {
        val editions = editionsOf(
            listOf(
                card("ltr", "799", "2023-06-23"), card("pltr", "49s", "2023-06-20"), card("ltr", "49", "2023-06-23"),
                card("ltr", "307", "2023-06-23"), card("ltc", "12", "2023-08-04"), card("old", "5", "2001-01-01"),
            ),
        )
        assertEquals(listOf("ltc", "ltr", "pltr", "old"), editions.map { it.code })
        assertEquals(listOf("49", "307", "799"), editions.first { it.code == "ltr" }.printings.map { it.collectorNumber })
        assertEquals("2001", editions.last().year)
    }
}
