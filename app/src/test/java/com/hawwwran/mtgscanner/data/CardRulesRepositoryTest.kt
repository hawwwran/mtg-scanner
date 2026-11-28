package com.hawwwran.mtgscanner.data

import com.hawwwran.mtgscanner.data.db.CardRulesEntity
import com.hawwwran.mtgscanner.data.db.ScanEntity
import com.hawwwran.mtgscanner.data.scryfall.CardFace
import com.hawwwran.mtgscanner.data.scryfall.ScryfallCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CardRulesRepositoryTest {

    private val formats = Format.entries.map { it.key }

    private fun bundled(builtAt: Long, vararg rules: CardRules) = BundledRules(builtAt, rules.associateBy { it.name })

    private fun legalIn(name: String, legality: Legality) = CardRules(name, formats.associateWith { legality }, "Instant", "")

    private fun row(name: String, legality: Legality, at: Long) =
        CardRulesEntity(name, formats.joinToString(",") { "$it:${legality.letter}" }, "Instant", "", at)

    @Test
    fun `a card saved after the build beats the bundle, one saved before doesn't`() {
        val bundle = bundled(1_000, legalIn("Bolt", Legality.LEGAL), legalIn("Shock", Legality.LEGAL))
        val known = newest(bundle, listOf(row("Bolt", Legality.BANNED, 2_000), row("Shock", Legality.BANNED, 500)))
        assertEquals(Legality.BANNED, known.getValue("Bolt").rules.legality(Format.MODERN))
        assertEquals(2_000, known.getValue("Bolt").asOf)
        assertEquals(Legality.LEGAL, known.getValue("Shock").rules.legality(Format.MODERN))
        assertEquals(1_000, known.getValue("Shock").asOf)
    }

    @Test
    fun `a newer saved row keeps the bundle's paper rarities`() {
        val bundle = bundled(1_000, CardRules("Bolt", formats.associateWith { Legality.LEGAL }, "Instant", "", printedCommon = true, printedUncommon = false))
        val rules = newest(bundle, listOf(row("Bolt", Legality.BANNED, 2_000))).getValue("Bolt").rules
        assertEquals(Legality.BANNED, rules.legality(Format.MODERN))
        assertEquals(true, rules.printedCommon)
        assertEquals(false, rules.printedUncommon)
    }

    @Test
    fun `a card the bundle doesn't know comes from what was saved, or nowhere`() {
        val known = newest(bundled(1_000), listOf(row("New Card", Legality.LEGAL, 10)))
        assertEquals(Legality.LEGAL, known.getValue("New Card").rules.legality(Format.LEGACY))
        assertNull(newest(null, emptyList())["New Card"])
    }

    @Test
    fun `scryfall's answer kept and read back as the card database would have it`() {
        val card = ScryfallCard(
            id = "x", name = "Esika, God of the Tree // The Prismatic Bridge", set = "khm", setName = "Kaldheim",
            collectorNumber = "168", lang = "en", rarity = "mythic",
            cardFaces = listOf(
                CardFace(typeLine = "Legendary Creature — God", oracleText = "Vigilance"),
                CardFace(typeLine = "Legendary Enchantment", oracleText = "At the beginning of your upkeep, reveal."),
            ),
            legalities = mapOf("commander" to "legal", "standard" to "not_legal", "vintage" to "restricted", "legacy" to "banned"),
            fetchedAt = 42,
        )
        val row = card.rulesRow()
        assertEquals("Legendary Creature — God // Legendary Enchantment", row.typeLine)
        assertEquals("Vigilance\n//\nAt the beginning of your upkeep, reveal.", row.oracleText)
        assertEquals(42, row.fetchedAt)
        val rules = row.toRules()
        assertTrue(rules.canBeCommander)
        assertEquals(Legality.LEGAL, rules.legality(Format.COMMANDER))
        assertEquals(Legality.NOT_LEGAL, rules.legality(Format.STANDARD))
        assertEquals(Legality.RESTRICTED, rules.legality(Format.VINTAGE))
        assertEquals(Legality.BANNED, rules.legality(Format.LEGACY))
        // A format Scryfall didn't list.
        assertEquals(Legality.NOT_LEGAL, rules.legality(Format.PAUPER))
    }

    private fun scan(id: Long, name: String, board: Board = Board.MAIN) =
        ScanEntity(id = id, createdAt = 0, source = "CAMERA", photoPath = "", ocrText = "", name = name, board = board.name, colorIdentity = "R")

    @Test
    fun `every format checked, as of the oldest rules outside maybe`() {
        val scans = (1L..60L).map { scan(it, "Card $it") } + scan(61, "Maybe Card", Board.MAYBE)
        val known = scans.associate { it.name to KnownRules(legalIn(it.name, Legality.LEGAL), if (it.board == Board.MAYBE.name) 5 else 100 + it.id) }
        val checks = checkDeck(scans, known)
        assertEquals(Format.entries.toSet(), checks.results.keys)
        assertTrue(checks.results.getValue(Format.MODERN).isValid)
        assertFalse(checks.results.getValue(Format.COMMANDER).isValid)
        assertEquals(101L, checks.asOf)
    }

    @Test
    fun `tokens are no deck card, whatever their rules say`() {
        val scans = (1L..60L).map { scan(it, "Card $it") } + scan(61, "Treasure", Board.TOKENS)
        // A token's rules say it is legal nowhere; its own legality isn't checked, nor its count.
        val known = scans.associate {
            val token = it.name == "Treasure"
            it.name to KnownRules(legalIn(it.name, if (token) Legality.NOT_LEGAL else Legality.LEGAL), if (token) 5 else 100 + it.id)
        }
        val modern = checkDeck(scans, known).results.getValue(Format.MODERN)
        assertTrue(modern.isValid)
        assertFalse(61L in modern.marks)
        // Nor does its rules' age date the deck's check.
        assertEquals(101L, checkDeck(scans, known).asOf)
    }
}
