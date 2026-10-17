package com.hawwwran.mtgscanner.data

/**
 * The part of a deck a card is in. Unsorted (no deck) has no parts: its cards are main. [label]
 * names it on the toggle, [title] over its cards, [header] in the decklist text Arena and
 * Moxfield take. A deck lists its parts in this order.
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
