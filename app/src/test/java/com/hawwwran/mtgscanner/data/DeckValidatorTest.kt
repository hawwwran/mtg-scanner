package com.hawwwran.mtgscanner.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rules texts as the card database has them (2026-10-19). */
class DeckValidatorTest {

    private fun rules(name: String, type: String, text: String = "", vararg legal: Pair<Format, Legality>) =
        CardRules(name, Format.entries.associate { it.key to Legality.LEGAL } + legal.associate { it.first.key to it.second }, type, text)

    private val bolt = rules("Lightning Bolt", "Instant", "Lightning Bolt deals 3 damage to any target.", Format.STANDARD to Legality.NOT_LEGAL)
    private val forest = rules("Snow-Covered Forest", "Basic Snow Land — Forest", "({T}: Add {G}.)")
    private val rats = rules("Relentless Rats", "Creature — Rat", "A deck can have any number of cards named Relentless Rats.")
    private val dwarves = rules("Seven Dwarves", "Creature — Dwarf", "A deck can have up to seven cards named Seven Dwarves.")
    private val feeling = rules(
        "Once More with Feeling", "Sorcery", "Exile all permanents.\nDCI ruling — A deck can have only one card named Once More with Feeling.",
    )
    private val lotus = rules("Black Lotus", "Artifact", "", Format.VINTAGE to Legality.RESTRICTED, Format.LEGACY to Legality.BANNED)
    private val akiri = rules("Akiri, Line-Slinger", "Legendary Creature — Kor Soldier Ally", "First strike\nPartner (You can have two commanders if both have partner.)")
    private val kodama = rules("Kodama of the East Tree", "Legendary Creature — Spirit", "Reach\nPartner (You can have two commanders if both have partner.)")
    private val alisaie = rules("Alisaie Leveilleur", "Legendary Creature — Elf Wizard", "Partner with Alphinaud Leveilleur (When this creature enters, ...)\nFirst strike")
    private val alphinaud = rules("Alphinaud Leveilleur", "Legendary Creature — Elf Wizard", "Partner with Alisaie Leveilleur (When this creature enters, ...)\nVigilance")
    private val bjorna = rules("Bjorna, Nightfall Alchemist", "Legendary Creature — Human", "Goad.\nPartner—Friends forever (You can have two commanders if both have this ability.)")
    private val cecily = rules("Cecily, Haunted Mage", "Legendary Creature — Human Wizard", "Partner—Friends forever (You can have two commanders if both have this ability.)")
    private val abdel = rules("Abdel Adrian, Gorion's Ward", "Legendary Creature — Human Warrior", "Exile.\nChoose a Background (You can have a Background as a second commander.)")
    private val giants = rules("Raised by Giants", "Legendary Enchantment — Background", "Commander creatures you own have base power and toughness 10/10.")
    private val ace = rules("Ace, Fearless Rebel", "Legendary Creature — Human Rebel", "Doctor's companion (You can have two commanders if the other is the Doctor.)")
    private val tenth = rules("The Tenth Doctor", "Legendary Creature — Time Lord Doctor", "Allons-y!")
    private val jenny = rules("Jenny, Generated Anomaly", "Legendary Creature — Time Lord Soldier", "Double strike")
    private val grist = rules("Grist, the Hunger Tide", "Legendary Planeswalker — Grist", "+1: Create a token.\nGrist, the Hunger Tide can be your commander.")
    private val esika = rules("Esika, God of the Tree // The Prismatic Bridge", "Legendary Creature — God // Legendary Enchantment", "Vigilance\n//\nAt the beginning of your upkeep, reveal.")
    private val prismatic = rules("The Prismatic Bridge // Esika", "Legendary Enchantment // Legendary Creature — God", "")

    @Test
    fun `facts read from the rules text and type line`() {
        assertTrue(forest.isBasic)
        assertTrue(rules("Wastes", "Basic Land", "{T}: Add {C}.").isBasic)
        assertFalse(bolt.isBasic)
        assertEquals(Int.MAX_VALUE, rats.deckLimit)
        assertEquals(7, dwarves.deckLimit)
        assertEquals(1, feeling.deckLimit)
        assertNull(bolt.deckLimit)
        assertTrue(akiri.canBeCommander)
        assertTrue(grist.canBeCommander)
        assertTrue(esika.canBeCommander)
        assertFalse(prismatic.canBeCommander)
        assertFalse(giants.canBeCommander)
        assertTrue(giants.isBackground)
        assertTrue(tenth.isTheDoctor)
        assertFalse(jenny.isTheDoctor)
    }

    @Test
    fun `commanders pair as their texts allow`() {
        assertTrue(akiri.pairsWith(kodama))
        assertTrue(alisaie.pairsWith(alphinaud))
        assertFalse(alisaie.pairsWith(akiri))
        assertTrue(bjorna.pairsWith(cecily))
        assertFalse(bjorna.pairsWith(akiri))
        assertTrue(abdel.pairsWith(giants))
        assertTrue(giants.pairsWith(abdel))
        assertTrue(ace.pairsWith(tenth))
        assertFalse(ace.pairsWith(jenny))
        assertFalse(akiri.pairsWith(tenth))
    }

    private var nextId = 1L

    private fun card(rules: CardRules?, board: Board = Board.MAIN, copies: Int = 1, colors: String? = "R", name: String = rules?.name ?: "Unknown") =
        DeckEntry(nextId++, name, board, copies, colors, rules)

    private fun filler(n: Int, board: Board = Board.MAIN, colors: String = "R") =
        (1..n).map { card(rules("Filler $it $board", "Creature — Goblin"), board, colors = colors) }

    @Test
    fun `a 60-card deck within the limits is valid`() {
        val deck = filler(52) + card(bolt, copies = 4) + card(forest, copies = 4) + filler(15, Board.SIDE) + filler(30, Board.MAYBE)
        val v = validate(deck, Format.MODERN)
        assertTrue(v.isValid)
        assertNull(v.summary)
    }

    @Test
    fun `too few cards, too big a sideboard`() {
        val v = validate(filler(59) + filler(16, Board.SIDE), Format.MODERN)
        assertEquals(listOf(DeckProblem.TooFewCards(59, 60), DeckProblem.SideboardTooBig(16, 15)), v.problems)
        assertEquals("Main has 59 cards, needs at least 60", v.summary)
    }

    @Test
    fun `copies count across main and sideboard, every copy is marked`() {
        val main = card(bolt, copies = 3)
        val side = card(bolt, Board.SIDE, copies = 2)
        val v = validate(filler(57) + main + side, Format.MODERN)
        assertEquals(listOf(CardProblem.TooManyCopies(5, 4)), v.marks[main.id])
        assertEquals(listOf(CardProblem.TooManyCopies(5, 4)), v.marks[side.id])
        assertEquals(2, v.problemCount)
    }

    @Test
    fun `basics and cards with their own limit`() {
        val deck = filler(30) + card(forest, copies = 12) + card(rats, copies = 10) + card(dwarves, copies = 7) + card(feeling, copies = 1)
        assertTrue(validate(deck, Format.LEGACY).isValid)
        val eightDwarves = card(dwarves, copies = 8)
        assertEquals(listOf(CardProblem.TooManyCopies(8, 7)), validate(filler(52) + eightDwarves, Format.LEGACY).marks[eightDwarves.id])
    }

    @Test
    fun `banned, not legal and restricted`() {
        val lotusCard = card(lotus, copies = 2)
        val boltCard = card(bolt)
        assertEquals(listOf(CardProblem.Banned), validate(filler(60) + lotusCard, Format.LEGACY).marks[lotusCard.id])
        assertEquals(listOf(CardProblem.TooManyCopies(2, 1)), validate(filler(60) + lotusCard, Format.VINTAGE).marks[lotusCard.id])
        val standard = validate(filler(60) + boltCard, Format.STANDARD)
        assertEquals(listOf(CardProblem.NotLegal(Format.STANDARD)), standard.marks[boltCard.id])
        assertEquals("1 not legal", standard.summary)
    }

    @Test
    fun `maybe is marked but never makes the deck invalid`() {
        val maybe = card(lotus, Board.MAYBE, copies = 4)
        val v = validate(filler(60) + maybe, Format.LEGACY)
        assertEquals(listOf(CardProblem.Banned), v.marks[maybe.id])
        assertTrue(v.isValid)
        assertNull(v.summary)
    }

    @Test
    fun `a commander part counts as main in a 60-card format`() {
        assertTrue(validate(filler(59) + card(akiri, Board.COMMANDER), Format.MODERN).isValid)
    }

    @Test
    fun `unknown cards leave the result open, not invalid`() {
        val unknown = card(null)
        val v = validate(filler(59) + unknown, Format.MODERN)
        assertEquals(setOf(unknown.id), v.unknown)
        assertTrue(v.isUnknown)
        assertFalse(v.isValid)
        assertEquals("1 not checked yet", v.summary)
    }

    @Test
    fun `a commander deck of 100 singleton cards in its colors is valid`() {
        val deck = listOf(card(akiri, Board.COMMANDER, colors = "W"), card(kodama, Board.COMMANDER, colors = "G")) +
            filler(90, colors = "WG") + card(forest, copies = 8, colors = "G") + filler(5, Board.MAYBE, colors = "B")
        val v = validate(deck, Format.COMMANDER)
        assertTrue(v.problems.toString(), v.isValid)
    }

    @Test
    fun `commander size, singleton, colors, sideboard`() {
        val twoBolts = card(bolt, copies = 2)
        val blue = card(rules("Counterspell", "Instant"), colors = "U")
        val side = card(rules("Shock", "Instant"), Board.SIDE)
        val v = validate(listOf(card(rules("Krenko", "Legendary Creature — Goblin"), Board.COMMANDER)) + filler(97) + twoBolts + blue + side, Format.COMMANDER)
        assertEquals(listOf(DeckProblem.WrongSize(101, 100)), v.problems)
        assertEquals(listOf(CardProblem.TooManyCopies(2, 1)), v.marks[twoBolts.id])
        assertEquals(listOf(CardProblem.OutsideColors), v.marks[blue.id])
        assertEquals(listOf(CardProblem.InSideboard(Format.COMMANDER)), v.marks[side.id])
        // The size, and the three marked cards (the sideboard isn't counted again as a deck problem).
        assertEquals(1 + 3, v.problemCount)
    }

    @Test
    fun `commanders that can't be, or can't pair`() {
        assertEquals(listOf(DeckProblem.NoCommander), validate(filler(100), Format.COMMANDER).problems)
        val bolts = card(bolt, Board.COMMANDER)
        assertEquals(listOf(CardProblem.CantBeCommander), validate(listOf(bolts) + filler(99), Format.COMMANDER).marks[bolts.id])
        val unpaired = validate(listOf(card(akiri, Board.COMMANDER), card(abdel, Board.COMMANDER)) + filler(98), Format.COMMANDER)
        assertEquals(listOf(DeckProblem.CommandersDontPair), unpaired.problems)
        val background = card(giants, Board.COMMANDER)
        val chosen = validate(listOf(card(abdel, Board.COMMANDER), background) + filler(98), Format.COMMANDER)
        assertTrue(chosen.problems.isEmpty())
        assertNull(chosen.marks[background.id])
        val alone = validate(listOf(background) + filler(99), Format.COMMANDER)
        assertEquals(listOf(CardProblem.CantBeCommander), alone.marks[background.id])
        assertEquals(
            listOf(DeckProblem.TooManyCommanders(3)),
            validate(listOf(card(akiri, Board.COMMANDER), card(kodama, Board.COMMANDER), card(ace, Board.COMMANDER)) + filler(97), Format.COMMANDER).problems,
        )
    }

    @Test
    fun `colors aren't checked while a commander's are unknown`() {
        val blue = card(rules("Counterspell", "Instant"), colors = "U")
        val v = validate(listOf(card(akiri, Board.COMMANDER, colors = null)) + filler(98) + blue, Format.COMMANDER)
        assertNull(v.marks[blue.id])
    }

    @Test
    fun `duel commander, a card banned as commander is fine in the 99`() {
        val derevi = rules("Derevi, Empyrial Tactician", "Legendary Creature — Bird Wizard", "Flying", Format.DUEL to Legality.RESTRICTED)
        val asCommander = card(derevi, Board.COMMANDER, colors = "WUG")
        assertEquals(listOf(CardProblem.BannedAsCommander), validate(listOf(asCommander) + filler(99, colors = "G"), Format.DUEL).marks[asCommander.id])
        val inDeck = validate(listOf(card(akiri, Board.COMMANDER, colors = "WUG")) + filler(98, colors = "G") + card(derevi, colors = "WUG"), Format.DUEL)
        assertTrue(inDeck.problems.toString() + inDeck.marks, inDeck.isValid)
    }

    @Test
    fun `standard brawl, 60 cards, a planeswalker may lead`() {
        val walker = rules("Jace, the Mind Sculptor", "Legendary Planeswalker — Jace", "+2: Look at the top card.")
        val deck = listOf(card(walker, Board.COMMANDER, colors = "U")) + filler(59, colors = "U")
        assertTrue(validate(deck, Format.STANDARD_BRAWL).isValid)
        val commander = validate(deck, Format.COMMANDER)
        assertEquals(listOf(DeckProblem.WrongSize(60, 100)), commander.problems)
        assertEquals(listOf(CardProblem.CantBeCommander), commander.marks[deck.first().id])
    }

    private fun pauper(name: String, type: String, common: Boolean?, uncommon: Boolean?, scryfall: Legality = Legality.LEGAL) =
        CardRules(name, Format.entries.associate { it.key to scryfall }, type, "", common, uncommon)

    @Test
    fun `pauper commander, an uncommon creature leads, the 99 were printed at common on paper`() {
        val leader = card(pauper("Ghost of Ramirez DePietro", "Creature — Human Pirate Spirit", common = false, uncommon = true, Legality.NOT_LEGAL), Board.COMMANDER)
        val commons = (1..99).map { card(pauper("Common $it", "Creature — Goblin", common = true, uncommon = false)) }
        assertTrue(validate(listOf(leader) + commons, Format.PAUPER_COMMANDER).isValid)

        val rare = card(pauper("Krenko, Mob Boss", "Legendary Creature — Goblin Warrior", common = false, uncommon = false, Legality.NOT_LEGAL), Board.COMMANDER)
        assertEquals(listOf(CardProblem.CantBeCommander), validate(listOf(rare) + commons, Format.PAUPER_COMMANDER).marks[rare.id])

        // Scryfall calls it legal there: an MTGO common. On paper it was only ever uncommon.
        val edict = card(pauper("Chainer's Edict", "Sorcery", common = false, uncommon = true))
        val v = validate(listOf(leader) + commons.drop(1) + edict, Format.PAUPER_COMMANDER)
        assertEquals(listOf(CardProblem.NotLegal(Format.PAUPER_COMMANDER)), v.marks[edict.id])
    }

    @Test
    fun `pauper commander, a card the database lacks goes by the scanned printing's rarity`() {
        val newCard = pauper("Brand New Uncommon", "Creature — Elf", common = null, uncommon = null, Legality.NOT_LEGAL)
        val commons = (1..99).map { card(pauper("Common $it", "Creature — Goblin", common = true, uncommon = false)) }
        val scannedUncommon = DeckEntry(nextId++, newCard.name, Board.COMMANDER, 1, "R", newCard, "uncommon")
        assertTrue(validate(listOf(scannedUncommon) + commons, Format.PAUPER_COMMANDER).isValid)
        val scannedRare = scannedUncommon.copy(id = nextId++, rarity = "rare")
        assertEquals(listOf(CardProblem.CantBeCommander), validate(listOf(scannedRare) + commons, Format.PAUPER_COMMANDER).marks[scannedRare.id])
    }

    @Test
    fun `oathbreaker, a planeswalker and its signature spell, 60 cards in its colors`() {
        val walker = card(rules("Chandra, Torch of Defiance", "Legendary Planeswalker — Chandra", "+1: Exile."), Board.COMMANDER)
        val spell = card(bolt, Board.COMMANDER)
        assertTrue(validate(listOf(walker, spell) + filler(58), Format.OATHBREAKER).isValid)

        val noSpell = validate(listOf(walker) + filler(59), Format.OATHBREAKER)
        assertEquals(listOf(DeckProblem.SignatureSpells(0, 1)), noSpell.problems)

        val creature = card(akiri, Board.COMMANDER, colors = "W")
        val wrong = validate(listOf(creature, spell) + filler(58), Format.OATHBREAKER)
        assertEquals(listOf(DeckProblem.NoOathbreaker), wrong.problems)
        assertEquals(listOf(CardProblem.NotOathbreakerOrSpell), wrong.marks[creature.id])

        val blueSpell = card(rules("Counterspell", "Instant"), Board.COMMANDER, colors = "U")
        assertEquals(listOf(CardProblem.OutsideColors), validate(listOf(walker, blueSpell) + filler(58), Format.OATHBREAKER).marks[blueSpell.id])
    }

    @Test
    fun `restricted means banned as commander in duel commander only`() {
        val restricted = card(rules("Odd Leader", "Legendary Creature — Elf", "", Format.COMMANDER to Legality.RESTRICTED, Format.DUEL to Legality.RESTRICTED), Board.COMMANDER)
        assertNull(validate(listOf(restricted) + filler(99), Format.COMMANDER).marks[restricted.id])
        assertEquals(listOf(CardProblem.BannedAsCommander), validate(listOf(restricted) + filler(99), Format.DUEL).marks[restricted.id])
    }

    @Test
    fun `oathbreaker, a command zone card not known yet leaves the count open`() {
        val unknown = card(null, Board.COMMANDER, name = "Brand New Planeswalker")
        val v = validate(listOf(unknown) + filler(59), Format.OATHBREAKER)
        assertTrue(v.problems.toString(), v.problems.isEmpty())
        assertTrue(v.isUnknown)
    }
}
