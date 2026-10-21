package com.hawwwran.mtgscanner.data

import com.hawwwran.mtgscanner.data.scryfall.CardIdentifier
import com.hawwwran.mtgscanner.data.scryfall.ScryfallCard
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ForgeDeckTest {

    @Test
    fun `a deck as Forge writes it`() {
        val text = "[metadata]\r\nName=Bello Squirrels\r\nDeck Type=Commander\r\n[Commander]\r\n1 Bello, Bard of the Brambles|BLC|[1]\r\n" +
            "[Main]\r\n1 Sol Ring+|BLC|[129]\r\n7 Plains|M10|[230]\r\n[Sideboard]\r\n2 Duress|M10|[96]\r\n"
        val deck = parseForgeDeck(text)!!
        assertEquals("Bello Squirrels", deck.name)
        assertEquals(Format.COMMANDER, deck.format)
        assertEquals(
            listOf(
                ForgeCard(1, ForgePrinting("Bello, Bard of the Brambles", "BLC", null, "1"), foil = false, Board.COMMANDER),
                ForgeCard(1, ForgePrinting("Sol Ring", "BLC", null, "129"), foil = true, Board.MAIN),
                ForgeCard(7, ForgePrinting("Plains", "M10", null, "230"), foil = false, Board.MAIN),
                ForgeCard(2, ForgePrinting("Duress", "M10", null, "96"), foil = false, Board.SIDE),
            ),
            deck.cards,
        )
    }

    @Test
    fun `older lines, with an art index, no set or no count`() {
        val deck = parseForgeDeck("[main]\n4 Forest|M10|3\nLightning Bolt\n1 Island|UNKNOWN\n")!!
        assertEquals(
            listOf(
                ForgePrinting("Forest", "M10", 3, null),
                ForgePrinting("Lightning Bolt", null, null, null),
                ForgePrinting("Island", null, null, null),
            ),
            deck.cards.map { it.printing },
        )
        assertEquals(listOf(4, 1, 1), deck.cards.map { it.count })
        assertNull(deck.name)
        assertNull(deck.format)
    }

    @Test
    fun `flags, comments and empty brackets are skipped`() {
        val deck = parseForgeDeck("﻿[Main]\n; a comment\n# another\n1 Sol Ring|BLC|[129]|#{marked=true\tfoo}\n2 Mox Opal|SOM|[]\n")!!
        assertEquals(listOf(ForgePrinting("Sol Ring", "BLC", null, "129"), ForgePrinting("Mox Opal", "SOM", null, null)), deck.cards.map { it.printing })
    }

    @Test
    fun `sections without a part here keep their cards, marked`() {
        val deck = parseForgeDeck("[Main]\n1 Forest\n[Planes]\n1 Tazeem\n")!!
        assertEquals(listOf(Board.MAIN, null), deck.cards.map { it.board })
    }

    @Test
    fun `a count no deck has drops the line`() {
        val deck = parseForgeDeck("[Main]\n40000 Forest\n0 Island\n999 Relentless Rats\n")!!
        assertEquals(listOf(999), deck.cards.map { it.count })
    }

    @Test
    fun `Forge's formats the app has carry over`() {
        assertEquals(Format.OATHBREAKER, parseForgeDeck("[metadata]\nDeck Type=Oathbreaker\n[Main]\n")!!.format)
        assertNull(parseForgeDeck("[metadata]\nDeck Type=Pauper\n[Main]\n")!!.format)
        assertNull(parseForgeDeck("[metadata]\nDeck Type=Constructed\n[Main]\n")!!.format)
    }

    @Test
    fun `text without Forge's sections is not a deck`() {
        assertNull(parseForgeDeck("4 Lightning Bolt (M10) 146\n2 Forest"))
        assertNull(parseForgeDeck(""))
    }

    private fun card(name: String, set: String, number: String, id: String = "$set-$number") =
        ScryfallCard(id = id, name = name, set = set, setName = set, collectorNumber = number, lang = "en", rarity = "common", oracleId = name, fetchedAt = 0)

    /** Answers like Scryfall's collection: what the identifiers name, out of [cards]. */
    private class FakeScryfall(private val cards: List<ScryfallCard>, private val named: Map<String, ScryfallCard> = emptyMap()) {
        val asked = mutableListOf<List<CardIdentifier>>()
        val byName = mutableListOf<String>()

        suspend fun lookup(ids: List<CardIdentifier>): List<ScryfallCard> {
            asked += ids
            return ids.mapNotNull { id ->
                cards.firstOrNull { c ->
                    (id.set == null || c.set == id.set) && (id.collectorNumber == null || c.collectorNumber == id.collectorNumber) &&
                        (id.name == null || c.name.split(" // ").contains(id.name))
                }
            }
        }

        suspend fun inSet(card: ScryfallCard) = cards.filter { it.set == card.set && it.name == card.name }

        suspend fun name(name: String): ScryfallCard? = named[name].also { byName += name }

        suspend fun resolve(vararg wanted: ForgePrinting) = resolveForge(wanted.toList(), ::lookup, ::inSet, ::name)
    }

    @Test
    fun `set and number name the exact printing`() = runBlocking {
        val scryfall = FakeScryfall(listOf(card("Lightning Bolt", "m10", "146"), card("Lightning Bolt", "lea", "161")))
        val wanted = ForgePrinting("Lightning Bolt", "M10", null, "146")
        assertEquals(ForgeMatch(card("Lightning Bolt", "m10", "146"), exact = true), scryfall.resolve(wanted)[wanted])
        assertEquals(1, scryfall.asked.size)
    }

    @Test
    fun `a number naming another card falls back to the name in the set`() = runBlocking {
        val scryfall = FakeScryfall(listOf(card("Shock", "m10", "146"), card("Lightning Bolt", "m10", "147")))
        val wanted = ForgePrinting("Lightning Bolt", "M10", null, "146")
        assertEquals("147", scryfall.resolve(wanted)[wanted]?.card?.collectorNumber)
    }

    @Test
    fun `art indexes count the set's printings of the name in number order`() = runBlocking {
        // Scryfall's printing in the set (listed first) isn't the lowest number here.
        val plains = listOf("233", "230", "232", "231").map { card("Plains", "m10", it) }
        val scryfall = FakeScryfall(plains)
        val third = ForgePrinting("Plains", "M10", 3, null)
        val first = ForgePrinting("Plains", "M10", 1, null)
        val fourth = ForgePrinting("Plains", "M10", 4, null)
        val found = scryfall.resolve(third, first, fourth)
        assertEquals(listOf("232", "230", "233"), listOf(third, first, fourth).map { found[it]?.card?.collectorNumber })
        assertTrue(found.values.all { it.exact })
    }

    @Test
    fun `a lone art index 1 takes Scryfall's printing in the set without asking further`() = runBlocking {
        val bolt = card("Lightning Bolt", "m10", "146")
        val scryfall = object {
            val inner = FakeScryfall(listOf(bolt))
            var listed = 0
        }
        val wanted = ForgePrinting("Lightning Bolt", "M10", 1, null)
        val found = resolveForge(listOf(wanted), scryfall.inner::lookup, { scryfall.listed++; listOf(it) }, scryfall.inner::name)
        assertEquals(bolt, found[wanted]?.card)
        assertEquals(0, scryfall.listed)
    }

    @Test
    fun `a set Scryfall doesn't have leaves the name, not exact`() = runBlocking {
        val scryfall = FakeScryfall(listOf(card("Lightning Bolt", "m10", "146")))
        val wanted = ForgePrinting("Lightning Bolt", "XYZ", null, "9")
        assertEquals(ForgeMatch(card("Lightning Bolt", "m10", "146"), exact = false), scryfall.resolve(wanted)[wanted])
    }

    @Test
    fun `a double-faced card is matched by its front`() = runBlocking {
        val delver = card("Delver of Secrets // Insectile Aberration", "isd", "51")
        val scryfall = FakeScryfall(listOf(delver))
        val wanted = ForgePrinting("Delver of Secrets", "ISD", null, "51")
        assertEquals(delver, scryfall.resolve(wanted)[wanted]?.card)
    }

    @Test
    fun `a split card is asked for by its first half`() = runBlocking {
        val fireIce = card("Fire // Ice", "apc", "128")
        val scryfall = FakeScryfall(listOf(fireIce))
        val wanted = ForgePrinting("Fire // Ice", "APC", 5, null)
        assertEquals(fireIce, scryfall.resolve(wanted)[wanted]?.card)
        assertEquals(CardIdentifier(name = "Fire", set = "apc"), scryfall.asked.single().single())
    }

    @Test
    fun `what the collection doesn't find is asked by name, then left out`() = runBlocking {
        val lotus = card("Black Lotus", "lea", "232")
        val scryfall = FakeScryfall(emptyList(), named = mapOf("Black Lotus" to lotus))
        val known = ForgePrinting("Black Lotus", "VMA", null, "4")
        val unknown = ForgePrinting("A-Lightning Bolt", "YDFT", null, "1")
        val found = scryfall.resolve(known, unknown)
        assertEquals(ForgeMatch(lotus, exact = false), found[known])
        assertFalse(unknown in found)
        assertEquals(listOf("Black Lotus", "A-Lightning Bolt"), scryfall.byName)
    }

    @Test
    fun `names match whatever the case, accents and punctuation`() {
        assertTrue(namesMatch("Lim-Dul's Vault", card("Lim-Dûl's Vault", "all", "1")))
        assertTrue(namesMatch("fire // ice", card("Fire // Ice", "apc", "128")))
        assertFalse(namesMatch("Fire", card("Firebolt", "ody", "193")))
    }
}
