package com.hawwwran.mtgscanner.data

/**
 * A scan as the validator sees it: its [copies] in its [board], the scan's [colorIdentity] (null:
 * not known yet) and the card's [rules] (null: not known, so not checked). [rarity] is the scanned
 * printing's, which stands in when the rules don't know the card's paper rarities.
 */
data class DeckEntry(
    val id: Long,
    val name: String,
    val board: Board,
    val copies: Int,
    val colorIdentity: String?,
    val rules: CardRules?,
    val rarity: String = "",
)

/** What is wrong with a deck as a whole; [text] says it on the screen. */
sealed interface DeckProblem {
    val text: String

    data class TooFewCards(val cards: Int, val needed: Int) : DeckProblem {
        override val text get() = "Main has $cards ${cards.cards()}, needs at least $needed"
    }

    /** [with]: what the count includes ("the commander"). */
    data class WrongSize(val cards: Int, val needed: Int, val with: String = "the commander") : DeckProblem {
        override val text get() = "$cards ${cards.cards()} with $with, needs $needed"
    }

    data class SideboardTooBig(val cards: Int, val max: Int) : DeckProblem {
        override val text get() = "Sideboard has $cards ${cards.cards()}, at most $max"
    }

    data object NoCommander : DeckProblem {
        override val text get() = "No commander"
    }

    data class TooManyCommanders(val commanders: Int, val noun: String = "commanders") : DeckProblem {
        override val text get() = "$commanders $noun, at most 2"
    }

    data object NoOathbreaker : DeckProblem {
        override val text get() = "No oathbreaker (a planeswalker in the Commander part)"
    }

    /** One instant or sorcery per oathbreaker. */
    data class SignatureSpells(val spells: Int, val needed: Int) : DeckProblem {
        override val text get() = "$spells signature ${if (spells == 1) "spell" else "spells"}, needs $needed"
    }

    data object CommandersDontPair : DeckProblem {
        override val text get() = "The two commanders can't be partners"
    }
}

/** Why one card breaks the format; [text] marks its row, [short] counts it in a summary ("2 banned"). */
sealed interface CardProblem {
    val text: String
    val short: String

    data object Banned : CardProblem {
        override val text get() = "Banned"
        override val short get() = "banned"
    }

    data class NotLegal(val format: Format) : CardProblem {
        override val text get() = "Not legal in ${format.title}"
        override val short get() = "not legal"
    }

    data class TooManyCopies(val copies: Int, val max: Int) : CardProblem {
        override val text get() = "$copies copies, at most $max"
        override val short get() = "over the copy limit"
    }

    data object OutsideColors : CardProblem {
        override val text get() = "Outside the commander's colors"
        override val short get() = "outside the colors"
    }

    data object CantBeCommander : CardProblem {
        override val text get() = "Can't be a commander"
        override val short get() = "can't be commander"
    }

    /** Duel Commander's "restricted": fine in the deck, not in the command zone. */
    data object BannedAsCommander : CardProblem {
        override val text get() = "Banned as a commander"
        override val short get() = "banned as commander"
    }

    data object NotOathbreakerOrSpell : CardProblem {
        override val text get() = "Neither a planeswalker nor an instant or sorcery"
        override val short get() = "not for the command zone"
    }

    /** A command zone format has no sideboard; counted by these marks alone, not as a deck problem too. */
    data class InSideboard(val format: Format) : CardProblem {
        override val text get() = "Sideboard in ${format.title}"
        override val short get() = "in the sideboard"
    }
}

/**
 * A deck checked against [format]: its own [problems] and each scan's [marks] by id. Maybe cards
 * are marked too (a candidate's legality shows) but never make the deck invalid: [invalid] are
 * the marked scans outside Maybe. [unknown] scans had no rules (not checked); [unchecked] counts
 * their cards outside Maybe.
 */
data class Validation(
    val format: Format,
    val problems: List<DeckProblem>,
    val marks: Map<Long, List<CardProblem>>,
    val invalid: Set<Long>,
    val unchecked: Int,
    val unknown: Set<Long> = emptySet(),
) {
    /** What the deck screen counts: its own problems and the cards breaking the format. */
    val problemCount: Int get() = problems.size + invalid.size

    val isValid: Boolean get() = problemCount == 0 && unchecked == 0

    /** Nothing found, but not every card could be checked. */
    val isUnknown: Boolean get() = problemCount == 0 && unchecked > 0

    /** The first thing to fix, for the format picker: a deck problem, else the commonest card one. */
    val summary: String?
        get() = problems.firstOrNull()?.text
            ?: invalid.flatMap { id -> marks.getValue(id).map(CardProblem::short).distinct() }
                .groupingBy { it }.eachCount().maxByOrNull { it.value }
                ?.let { (short, n) -> "$n $short" }
            ?: "$unchecked not checked yet".takeIf { unchecked > 0 }
}

/**
 * Checks a deck's cards against [format] (`docs/plans/legality.md`, Rules). Maybe never counts;
 * in a 60-card format the Commander part counts as Main.
 */
fun validate(cards: List<DeckEntry>, format: Format): Validation {
    val marks = mutableMapOf<Long, MutableList<CardProblem>>()
    fun mark(card: DeckEntry, problem: CardProblem) = marks.getOrPut(card.id) { mutableListOf() }.add(problem)
    val problems = mutableListOf<DeckProblem>()

    for (card in cards) {
        when (legalityIn(card, format)) {
            Legality.BANNED -> mark(card, CardProblem.Banned)
            Legality.NOT_LEGAL -> mark(card, CardProblem.NotLegal(format))
            else -> Unit
        }
    }
    val side = cards.filter { it.board == Board.SIDE }
    // The cards a copy limit counts: a Commander deck's sideboard is a problem of its own.
    val limited = if (format.commander) {
        if (format.style == Style.OATHBREAKER) checkOathbreaker(cards, format, problems, ::mark) else checkCommander(cards, format, problems, ::mark)
        side.forEach { mark(it, CardProblem.InSideboard(format)) }
        cards.filter { it.board == Board.COMMANDER || it.board == Board.MAIN }
    } else {
        val main = cards.filter { it.board == Board.MAIN || it.board == Board.COMMANDER }.sumOf { it.copies }
        val sideCount = side.sumOf { it.copies }
        if (main < format.deckSize) problems += DeckProblem.TooFewCards(main, format.deckSize)
        if (sideCount > MAX_SIDEBOARD) problems += DeckProblem.SideboardTooBig(sideCount, MAX_SIDEBOARD)
        cards.filter { it.board != Board.MAYBE }
    }
    for (copiesOfName in limited.groupBy { it.name }.values) {
        val rules = copiesOfName.firstNotNullOfOrNull { it.rules } ?: continue
        val max = copyLimit(rules, format)
        val copies = copiesOfName.sumOf { it.copies }
        // Every copy is marked: there is no telling which one is the extra.
        if (copies > max) copiesOfName.forEach { mark(it, CardProblem.TooManyCopies(copies, max)) }
    }
    val counted = cards.filter { it.board != Board.MAYBE }
    return Validation(
        format,
        problems,
        marks,
        invalid = counted.filter { it.id in marks }.mapTo(mutableSetOf()) { it.id },
        unchecked = counted.filter { it.rules == null }.sumOf { it.copies },
        unknown = cards.filter { it.rules == null }.mapTo(mutableSetOf()) { it.id },
    )
}

/**
 * Scryfall's legality, but in Pauper Commander: a commander is checked as one (an uncommon
 * creature, which Scryfall calls not legal there), and the 99 need a paper common printing (the
 * user counts no MTGO printings; Scryfall does) and nothing only a commander may be.
 */
private fun legalityIn(card: DeckEntry, format: Format): Legality? {
    val rules = card.rules ?: return null
    val legality = rules.legality(format)
    if (format.style != Style.PAUPER_COMMANDER || legality == Legality.BANNED) return legality
    return when {
        card.board == Board.COMMANDER -> Legality.LEGAL
        rules.printedCommon == false || legality == Legality.RESTRICTED -> Legality.NOT_LEGAL
        else -> legality
    }
}

private fun checkCommander(cards: List<DeckEntry>, format: Format, problems: MutableList<DeckProblem>, mark: (DeckEntry, CardProblem) -> Unit) {
    val commanders = cards.filter { it.board == Board.COMMANDER }
    val count = commanders.sumOf { it.copies }
    when {
        count == 0 -> problems += DeckProblem.NoCommander
        count > 2 -> problems += DeckProblem.TooManyCommanders(count)
        count == 2 -> checkPair(commanders, problems)
    }
    for (commander in commanders) {
        val rules = commander.rules ?: continue
        // A Background is a commander only next to one that chooses it.
        val chosen = rules.isBackground && commanders.any { it !== commander && it.rules?.pairing == Pairing.ChoosesBackground } &&
            (format.style != Style.PAUPER_COMMANDER || commander.printedUncommon())
        when {
            !canLead(commander, rules, format) && !chosen -> mark(commander, CardProblem.CantBeCommander)
            // What "restricted" means in Duel Commander only.
            format == Format.DUEL && rules.legality(format) == Legality.RESTRICTED -> mark(commander, CardProblem.BannedAsCommander)
        }
    }
    val size = count + cards.filter { it.board == Board.MAIN }.sumOf { it.copies }
    if (size != format.deckSize) problems += DeckProblem.WrongSize(size, format.deckSize)
    markColors(cards, commanders, mark)
}

/** Whether the card can be a commander in [format] by itself. */
private fun canLead(card: DeckEntry, rules: CardRules, format: Format): Boolean = when (format.style) {
    Style.BRAWL -> rules.canBeCommander || (rules.legendary && rules.isPlaneswalker)
    // Any creature printed at uncommon, legendary or not.
    Style.PAUPER_COMMANDER -> rules.isCreature && card.printedUncommon()
    else -> rules.canBeCommander
}

/** On paper, by the card database; for a card it doesn't have, the scanned printing says. */
private fun DeckEntry.printedUncommon(): Boolean = rules?.printedUncommon ?: (rarity == "uncommon")

private fun checkPair(pair: List<DeckEntry>, problems: MutableList<DeckProblem>) {
    // One scan of two copies is the same card twice.
    val (a, b) = if (pair.size == 2) pair[0] to pair[1] else pair[0] to pair[0]
    if (a.rules != null && b.rules != null && !a.rules.pairsWith(b.rules)) problems += DeckProblem.CommandersDontPair
}

/**
 * Oathbreaker: the Commander part holds a planeswalker (two that pair) and one instant or sorcery
 * per planeswalker, its signature spell; with the main deck, 60 cards in the leaders' colors.
 */
private fun checkOathbreaker(cards: List<DeckEntry>, format: Format, problems: MutableList<DeckProblem>, mark: (DeckEntry, CardProblem) -> Unit) {
    val zone = cards.filter { it.board == Board.COMMANDER }
    val walkers = zone.filter { it.rules?.isPlaneswalker == true }
    val spells = zone.filter { it.rules?.isSpell == true }
    zone.filter { it.rules != null && it !in walkers && it !in spells }.forEach { mark(it, CardProblem.NotOathbreakerOrSpell) }
    val count = walkers.sumOf { it.copies }
    if (count > 2) problems += DeckProblem.TooManyCommanders(count, "oathbreakers")
    if (count == 2) checkPair(walkers, problems)
    // Which is which needs every card of the zone known: an unknown one may be the missing one.
    if (zone.none { it.rules == null }) {
        if (count == 0) problems += DeckProblem.NoOathbreaker
        val needed = count.coerceIn(1, 2)
        val spellCount = spells.sumOf { it.copies }
        if (spellCount != needed) problems += DeckProblem.SignatureSpells(spellCount, needed)
    }
    val size = zone.sumOf { it.copies } + cards.filter { it.board == Board.MAIN }.sumOf { it.copies }
    if (size != format.deckSize) problems += DeckProblem.WrongSize(size, format.deckSize, "the oathbreaker and its spell")
    markColors(cards, walkers, mark)
}

/** Every card but the leaders within their combined colors, checked once all of theirs are known. */
private fun markColors(cards: List<DeckEntry>, leaders: List<DeckEntry>, mark: (DeckEntry, CardProblem) -> Unit) {
    if (leaders.isEmpty() || leaders.any { it.colorIdentity == null }) return
    val colors = leaders.flatMap { it.colorIdentity!!.toList() }.toSet()
    cards.filter { it !in leaders && it.colorIdentity != null && !colors.containsAll(it.colorIdentity.toList()) }
        .forEach { mark(it, CardProblem.OutsideColors) }
}

/** How many of the card a deck in [format] may hold. */
private fun copyLimit(rules: CardRules, format: Format): Int = when {
    rules.isBasic -> Int.MAX_VALUE
    rules.deckLimit != null -> rules.deckLimit
    rules.legality(format) == Legality.RESTRICTED -> 1
    format.commander -> 1
    else -> MAX_COPIES_CONSTRUCTED
}

private fun Int.cards() = if (this == 1) "card" else "cards"

private const val MAX_SIDEBOARD = 15
private const val MAX_COPIES_CONSTRUCTED = 4
