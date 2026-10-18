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
    ;

    companion object {
        fun of(name: String?): Board = entries.firstOrNull { it.name == name } ?: MAIN

        /** The parts the scanner and add by name put cards into. */
        val addable = listOf(MAIN, SIDE, MAYBE)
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
