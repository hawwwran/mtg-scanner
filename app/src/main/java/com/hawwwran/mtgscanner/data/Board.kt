package com.hawwwran.mtgscanner.data

/**
 * The part of a deck a card is in. Unsorted (no deck) has no parts: its cards are main. [label]
 * names it on the toggle, [title] over its cards, [header] in the decklist text Arena and
 * Moxfield take.
 */
enum class Board(val label: String, val title: String, val header: String) {
    MAIN("Main", "Main deck", "Deck"),
    SIDE("Side", "Sideboard", "Sideboard"),
    MAYBE("Maybe", "Maybe", "Maybeboard"),
    ;

    companion object {
        fun of(name: String?): Board = entries.firstOrNull { it.name == name } ?: MAIN
    }
}
