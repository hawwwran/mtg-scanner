package com.hawwwran.mtgscanner.recognition

import com.hawwwran.mtgscanner.vision.VisualHit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlternativesTest {

    private fun hit(name: String, id: String, distance: Int) = VisualHit(id, name, "set", "1", distance, null)

    private fun title(name: String, score: Double = 1.0) = NameMatch(name, score, OcrLine(name, null))

    /** The picture's view: per name, its printings' distances, nearest first. */
    private fun picture(vararg cards: Pair<String, List<Int>>): Pair<List<VisualHit>, Map<String, List<VisualHit>>> {
        val printings = cards.associate { (name, ds) -> name to ds.mapIndexed { i, d -> hit(name, "$name#$i", d) } }
        val nearest = printings.values.map { it.first() }.sortedBy { it.distance }
        return nearest to printings
    }

    private fun of(
        chosen: CardRef? = null,
        setLine: CardRef? = null,
        titles: List<NameMatch> = emptyList(),
        picture: Pair<List<VisualHit>, Map<String, List<VisualHit>>> = emptyList<VisualHit>() to emptyMap(),
    ) = Alternatives.of(chosen, setLine, titles, picture.first, picture.second)

    @Test
    fun `the scan's card comes first, its printing before the picture's`() {
        val list = of(
            chosen = CardRef("Gloomy Outlaw", "go-1"),
            picture = picture("Glamorous Outlaw" to listOf(80), "Gloomy Outlaw" to listOf(170, 175)),
        )
        assertEquals(listOf("Gloomy Outlaw", "Glamorous Outlaw"), list.map { it.name })
        assertEquals(listOf("go-1", "Gloomy Outlaw#0", "Gloomy Outlaw#1"), list[0].printingIds)
        assertTrue(list[0].support.chosen)
    }

    @Test
    fun `text the picture agrees with beats the picture alone`() {
        // A fuzzy title, but the picture puts it nearest too: likelier than a confident picture of another card.
        val list = of(
            titles = listOf(title("Squirrel Sovereign", 0.88)),
            picture = picture("Squirrel Sovereign" to listOf(120), "Black Lotus" to listOf(70), "Island" to listOf(190)),
        )
        assertEquals(listOf("Squirrel Sovereign", "Black Lotus", "Island"), list.map { it.name })
        assertTrue(list[1].support.pictureLeads)
    }

    @Test
    fun `without the picture's support the set line beats titles, an exact title a fuzzy one`() {
        val list = of(
            setLine = CardRef("Sungrass Prairie", "who-311"),
            titles = listOf(title("Glacial Fortress", 0.9), title("Urza's Saga")),
            picture = picture("Plains" to listOf(150), "Island" to listOf(155)),
        )
        // Plains is nearest but leads Island by too little to identify the card alone.
        assertEquals(listOf("Sungrass Prairie", "Urza's Saga", "Glacial Fortress", "Plains", "Island"), list.map { it.name })
        assertEquals(listOf("who-311"), list[0].printingIds)
    }

    @Test
    fun `picture-only names past the cap are left out, read ones kept`() {
        val list = of(
            titles = listOf(title("Well Done")),
            picture = picture("Black Lotus" to listOf(190), "Island" to listOf(230), "Well Done" to listOf(240)),
        )
        assertEquals(listOf("Well Done", "Black Lotus"), list.map { it.name })
    }

    @Test
    fun `close printings are offered, other art isn't`() {
        val list = of(picture = picture("Elrond, Lord of Rivendell" to listOf(90, 95, 135, 141, 210)))
        assertEquals(listOf(0, 1, 2), list.single().printingIds.map { it.substringAfter('#').toInt() })
    }

    @Test
    fun `a card the picture can't place still gets its printings near the nearest`() {
        // Squirrel Sovereign's picture failed (255 bits, chance level); its three printings all count.
        val list = of(titles = listOf(title("Squirrel Sovereign")), picture = picture("Squirrel Sovereign" to listOf(255, 262, 270)))
        assertEquals(3, list.single().printingIds.size)
    }

    @Test
    fun `at most a few printings and cards`() {
        val many = picture(*Array(12) { i -> "Card $i" to List(10) { 100 + i + it } })
        val list = of(picture = many)
        assertEquals(Alternatives.MAX_CARDS, list.size)
        assertEquals(Alternatives.MAX_PRINTINGS, list[0].printingIds.size)
        assertEquals("Card 0", list[0].name)
    }

    @Test
    fun `a name the picture can't place has no printings to offer`() {
        val list = of(titles = listOf(title("Brand New Card")))
        assertEquals(emptyList<String>(), list.single().printingIds)
    }
}
