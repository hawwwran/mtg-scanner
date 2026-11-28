package com.hawwwran.mtgscanner.data

/**
 * The part of a deck a card is in. Unsorted (no deck) and binders have no parts: their cards are
 * main. [label] names it on the toggle, [title] over its cards, [header] in the decklist text
 * Arena and Moxfield take. A deck lists its parts in this order.
 */
enum class Board(val label: String, val title: String, val header: String) {
    /**
     * Several cards may be (partners, a background): marked on the card's screen, never scanned
     * into. "Commander" didn't fit a quarter of the vivo's width.
     */
    COMMANDER("Cmdr", "Commander", "Commander"),
    MAIN("Main", "Main deck", "Deck"),
    SIDE("Side", "Sideboard", "Sideboard"),
    MAYBE("Maybe", "Maybe", "Maybeboard"),

    /**
     * A deck's tokens, emblems and helper cards (the Monarch, a dungeon): every card of Scryfall's
     * token sets goes here by itself (`ScanRepository.sortTokens`), and only those. No deck card:
     * left out of the legality check, the card count and the decklist.
     */
    TOKENS("Tokens", "Tokens", "Tokens"),
    ;

    companion object {
        fun of(name: String?): Board = entries.firstOrNull { it.name == name } ?: MAIN

        /** The parts the scanner and add by name put cards into. */
        val addable = listOf(MAIN, SIDE, MAYBE)

        /** The parts a card can be moved to by hand (its screen); tokens are sorted by themselves. */
        val choosable = listOf(COMMANDER, MAIN, SIDE, MAYBE)
    }
}

/**
 * What a [com.hawwwran.mtgscanner.data.db.DeckEntity] is: a deck, with its parts, or a binder, one
 * list of cards (`docs/plans/binders.md`). [noun] and [plural] name it in texts.
 */
enum class DeckKind(val noun: String, val plural: String) {
    DECK("deck", "Decks"),
    BINDER("binder", "Binders"),
    ;

    companion object {
        fun of(name: String?): DeckKind = entries.firstOrNull { it.name == name } ?: DECK
    }
}
