package com.hawwwran.mtgscanner.data

import com.hawwwran.mtgscanner.data.scryfall.CardIdentifier
import com.hawwwran.mtgscanner.data.scryfall.ScryfallCard

/**
 * A deck file of Forge (the MTG rules engine, github.com/Card-Forge/forge), `.dck`: a
 * `[metadata]` section of `Key=Value` lines, then sections of card lines: `[Main]`,
 * `[Sideboard]`, `[Commander]`, and the variants' (`[Planes]`, `[Schemes]`, ...), which have no
 * part here (their cards' [ForgeCard.board] is null). Forge's own reader: CardPool.processCardList
 * and CardDb.CardRequest.fromString. [deckType] is Forge's format name ("Constructed",
 * "Commander", ...).
 */
data class ForgeDeck(val name: String?, val deckType: String?, val cards: List<ForgeCard>) {
    /** What the deck is called here: its name in the file, else a stand-in. */
    val title: String get() = name?.trim()?.ifEmpty { null } ?: "Imported deck"

    /**
     * The format the app checks such a deck against. Forge's others don't match one of the app's:
     * its Brawl may be either kind, its Pauper is a 60-card singleton.
     */
    val format: Format?
        get() = when (deckType?.trim()?.lowercase()) {
            "commander" -> Format.COMMANDER
            "oathbreaker" -> Format.OATHBREAKER
            else -> null
        }
}

data class ForgeCard(val count: Int, val printing: ForgePrinting, val foil: Boolean, val board: Board?)

/**
 * What a card line names: [set] as Forge writes it (its codes are Scryfall's, upper case), then
 * either the [collectorNumber] (what Forge writes) or the [artIndex] of older files: the
 * printing's place, from 1, among the name's printings in the set, in collector number order.
 */
data class ForgePrinting(val name: String, val set: String?, val artIndex: Int?, val collectorNumber: String?)

/**
 * The deck in [text]; null when it has no section Forge writes (not a Forge deck at all). Card
 * lines are `4 Lightning Bolt|M10|[146]`: the count (1 when left out), the name ("+" at its end
 * for a foil), then optionally the set, an art index, the collector number in brackets and
 * flags after "#" (ignored).
 */
fun parseForgeDeck(text: String): ForgeDeck? {
    var name: String? = null
    var deckType: String? = null
    val cards = mutableListOf<ForgeCard>()
    var section: String? = null
    var known = false
    for (raw in text.removePrefix("﻿").lineSequence()) {
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith(";") || line.startsWith("#")) continue
        if (line.startsWith("[") && line.endsWith("]")) {
            section = line.substring(1, line.length - 1).trim().lowercase()
            known = known || section in METADATA || section in BOARDS || section in OTHER_SECTIONS
            continue
        }
        when (section) {
            null -> Unit
            in METADATA -> {
                val key = line.substringBefore('=', "").trim()
                val value = line.substringAfter('=').trim()
                when {
                    key.equals("Name", ignoreCase = true) -> name = value.ifEmpty { null }
                    key.equals("Deck Type", ignoreCase = true) -> deckType = value.ifEmpty { null }
                }
            }
            else -> cardLine(line, BOARDS[section])?.let(cards::add)
        }
    }
    return if (known) ForgeDeck(name, deckType, cards) else null
}

private fun cardLine(line: String, board: Board?): ForgeCard? {
    val counted = COUNTED.matchEntire(line)
    val count = if (counted == null) 1 else counted.groupValues[1].toIntOrNull() ?: return null
    if (count !in 1..MAX_COUNT) return null
    val fields = (counted?.groupValues?.get(2) ?: line).split('|').map { it.trim() }
    var name = fields[0]
    val foil = name.endsWith("+")
    if (foil) name = name.dropLast(1).trim()
    if (name.isEmpty()) return null
    // Each field is optional, in this order; Forge takes any non-number for a set.
    var i = 1
    val set = fields.getOrNull(i)?.takeIf { it.isNotEmpty() && !it.all(Char::isDigit) }?.also { i++ }
    val artIndex = fields.getOrNull(i)?.takeIf { it.length in 1..2 && it.all(Char::isDigit) }?.also { i++ }?.toInt()
    val number = fields.getOrNull(i)?.takeIf { it.startsWith("[") && it.endsWith("]") }?.let { it.substring(1, it.length - 1).trim() }
    return ForgeCard(
        count,
        ForgePrinting(name, set?.takeUnless { it.equals("UNKNOWN", ignoreCase = true) }, artIndex, number?.ifEmpty { null }),
        foil,
        board,
    )
}

private val COUNTED = Regex("""(\d+)\s+(.*)""")

// A damaged line, not a deck: each copy becomes a row.
private const val MAX_COUNT = 999
private val METADATA = setOf("metadata", "general")
private val BOARDS = mapOf("main" to Board.MAIN, "sideboard" to Board.SIDE, "commander" to Board.COMMANDER)
private val OTHER_SECTIONS = setOf("avatar", "planes", "schemes", "conspiracy", "dungeon", "attractions", "contraptions", "stickers")

/** The card found for a [ForgePrinting]; [exact] when the file's set (and number or art index) chose it, not Scryfall's default. */
data class ForgeMatch(val card: ScryfallCard, val exact: Boolean)

/**
 * The paper printing each of [wanted] names, looked up in rounds, each one request per 75 cards
 * ([lookup]: Scryfall's collection, online-only printings left out): by set and number, then
 * by name in the set, then by name alone, and what is still missing one by one ([byName]: a
 * name whose default printing is online-only gets a paper one). A number naming another card
 * than the line's name counts for nothing. Printings no round finds are left out.
 *
 * In the set, art index 1 is Scryfall's printing there, which is normally the lowest number,
 * unless the deck also asks for a later one of the name in that set: then all of them count
 * through the set's printings of the name ([printingsInSet]), so two indexes never land on one
 * printing.
 */
suspend fun resolveForge(
    wanted: Collection<ForgePrinting>,
    lookup: suspend (List<CardIdentifier>) -> List<ScryfallCard>,
    printingsInSet: suspend (ScryfallCard) -> List<ScryfallCard>,
    byName: suspend (String) -> ScryfallCard?,
): Map<ForgePrinting, ForgeMatch> {
    val found = HashMap<ForgePrinting, ForgeMatch>()

    val numbered = wanted.filter { it.set != null && it.collectorNumber != null }
    if (numbered.isNotEmpty()) {
        val cards = lookup(numbered.map { CardIdentifier(set = it.set!!.lowercase(), collectorNumber = it.collectorNumber) })
        for (p in numbered) {
            val folded = foldName(p.name)
            cards.firstOrNull { it.isIn(p.set!!) && it.collectorNumber.equals(p.collectorNumber, ignoreCase = true) && it.answersTo(folded) }
                ?.let { found[p] = ForgeMatch(it, exact = true) }
        }
    }

    val inSet = wanted.filter { it !in found && it.set != null }
    if (inSet.isNotEmpty()) {
        val cards = lookup(inSet.map { CardIdentifier(name = it.lookupName, set = it.set!!.lowercase()) })
        // Names with a later art index in a set: their index 1 counts in the list too.
        val severalArts = inSet.filter { (it.artIndex ?: 0) >= 2 }.map { foldName(it.name) to it.set!!.lowercase() }.toSet()
        for (p in inSet) {
            val folded = foldName(p.name)
            val set = p.set!!.lowercase()
            val card = cards.firstOrNull { it.isIn(set) && it.answersTo(folded) } ?: continue
            val listed = p.artIndex != null && (p.artIndex >= 2 || (folded to set) in severalArts)
            found[p] = ForgeMatch(if (listed) nthArt(card, p.artIndex!!, printingsInSet) else card, exact = true)
        }
    }

    val rest = wanted.filter { it !in found }
    if (rest.isNotEmpty()) {
        val cards = lookup(rest.map { CardIdentifier(name = it.lookupName) })
        for (p in rest) {
            val folded = foldName(p.name)
            val card = cards.firstOrNull { it.answersTo(folded) } ?: byName(p.name) ?: continue
            found[p] = ForgeMatch(card, exact = false)
        }
    }
    return found
}

/** The collection finds a split card by its first half ("Fire"), not by both ("Fire // Ice"). */
private val ForgePrinting.lookupName: String get() = name.substringBefore(" // ")

private fun ScryfallCard.isIn(set: String) = this.set.equals(set, ignoreCase = true)

/** The set's printing of [card]'s name at [artIndex], counted in collector number order; [card] when there are fewer. */
private suspend fun nthArt(card: ScryfallCard, artIndex: Int, printingsInSet: suspend (ScryfallCard) -> List<ScryfallCard>): ScryfallCard {
    val inOrder = printingsInSet(card)
        .filter { it.name == card.name && it.set == card.set }
        .sortedWith(compareBy({ it.collectorNumber.takeWhile(Char::isDigit).toIntOrNull() ?: Int.MAX_VALUE }, { it.collectorNumber }))
    return inOrder.getOrNull(artIndex - 1) ?: card
}

/**
 * Forge names a double-faced or adventure card by its front ("Delver of Secrets"), Scryfall by
 * both faces; case, accents and punctuation aside.
 */
internal fun namesMatch(name: String, card: ScryfallCard): Boolean = card.answersTo(foldName(name))

/** [folded]: a name as [foldName] gives it. */
private fun ScryfallCard.answersTo(folded: String): Boolean =
    foldName(name) == folded || name.split(" // ").any { foldName(it) == folded }
