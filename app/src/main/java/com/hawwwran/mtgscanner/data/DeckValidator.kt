package com.hawwwran.mtgscanner.data

/**
 * A scan as the validator sees it: its [copies] in its [board], the scan's [colorIdentity] (null:
 * not known yet) and the card's [rules] (null: not known, so not checked).
 */
data class DeckEntry(val id: Long, val name: String, val board: Board, val copies: Int, val colorIdentity: String?, val rules: CardRules?)

/** What is wrong with a deck as a whole; [text] says it on the screen. */
sealed interface DeckProblem {
    val text: String

    data class TooFewCards(val cards: Int, val needed: Int) : DeckProblem {
        override val text get() = "Main has $cards ${cards.cards()}, needs at least $needed"
    }

    data class WrongSize(val cards: Int, val needed: Int) : DeckProblem {
        override val text get() = "$cards ${cards.cards()} with the commander, needs $needed"
    }

    data class SideboardTooBig(val cards: Int, val max: Int) : DeckProblem {
        override val text get() = "Sideboard has $cards ${cards.cards()}, at most $max"
    }

    data object NoCommander : DeckProblem {
        override val text get() = "No commander"
    }

    data class TooManyCommanders(val commanders: Int) : DeckProblem {
        override val text get() = "$commanders commanders, at most 2"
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

    /** Commander has no sideboard; counted by these marks alone, not as a deck problem too. */
    data object InSideboard : CardProblem {
        override val text get() = "Sideboard in Commander"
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
        when (card.rules?.legality(format)) {
            Legality.BANNED -> mark(card, CardProblem.Banned)
            Legality.NOT_LEGAL -> mark(card, CardProblem.NotLegal(format))
            else -> Unit
        }
    }
    val side = cards.filter { it.board == Board.SIDE }
    // The cards a copy limit counts: a Commander deck's sideboard is a problem of its own.
    val limited = if (format.commander) {
        checkCommander(cards, problems, ::mark)
        side.forEach { mark(it, CardProblem.InSideboard) }
        cards.filter { it.board == Board.COMMANDER || it.board == Board.MAIN }
    } else {
        val main = cards.filter { it.board == Board.MAIN || it.board == Board.COMMANDER }.sumOf { it.copies }
        val sideCount = side.sumOf { it.copies }
        if (main < MIN_CONSTRUCTED) problems += DeckProblem.TooFewCards(main, MIN_CONSTRUCTED)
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

private fun checkCommander(cards: List<DeckEntry>, problems: MutableList<DeckProblem>, mark: (DeckEntry, CardProblem) -> Unit) {
    val commanders = cards.filter { it.board == Board.COMMANDER }
    val count = commanders.sumOf { it.copies }
    when {
        count == 0 -> problems += DeckProblem.NoCommander
        count > 2 -> problems += DeckProblem.TooManyCommanders(count)
        count == 2 -> {
            // One scan of two copies is the same card twice.
            val (a, b) = if (commanders.size == 2) commanders[0] to commanders[1] else commanders[0] to commanders[0]
            if (a.rules != null && b.rules != null && !a.rules.pairsWith(b.rules)) problems += DeckProblem.CommandersDontPair
        }
    }
    for (commander in commanders) {
        val rules = commander.rules ?: continue
        // A Background is a commander only next to one that chooses it.
        val chosen = rules.isBackground && commanders.any { it !== commander && it.rules?.pairing == Pairing.ChoosesBackground }
        if (!rules.canBeCommander && !chosen) mark(commander, CardProblem.CantBeCommander)
    }
    val size = count + cards.filter { it.board == Board.MAIN }.sumOf { it.copies }
    if (size != COMMANDER_DECK) problems += DeckProblem.WrongSize(size, COMMANDER_DECK)

    // The colors are checked once every commander's are known.
    if (count == 0 || commanders.any { it.colorIdentity == null }) return
    val colors = commanders.flatMap { it.colorIdentity!!.toList() }.toSet()
    cards.filter { it.board != Board.COMMANDER && it.colorIdentity != null && !colors.containsAll(it.colorIdentity.toList()) }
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

private const val MIN_CONSTRUCTED = 60
private const val MAX_SIDEBOARD = 15
private const val MAX_COPIES_CONSTRUCTED = 4
private const val COMMANDER_DECK = 100
