package com.hawwwran.mtgscanner.data

/** [scryfall]: the name in a card's `finishes`. */
enum class Finish(val scryfall: String, val label: String) {
    NONFOIL("nonfoil", "non-foil"),
    FOIL("foil", "foil"),
    ETCHED("etched", "etched");

    /** How a list marks the copy; a plain one isn't marked. */
    val tag: String? get() = label.takeIf { this != NONFOIL }
}

/**
 * The copy's finish among the printing's [options]: the user's pick, else the only one, else
 * what the bottom line says (the star marks foil, or etched where the printing has no foil).
 */
fun finishOf(options: List<Finish>, byHand: Finish?, starRead: Boolean): Finish {
    byHand?.takeIf { it in options }?.let { return it }
    options.singleOrNull()?.let { return it }
    val shiny = options.filter { it != Finish.NONFOIL }
    val pick = if (starRead) shiny.firstOrNull { it == Finish.FOIL } ?: shiny.firstOrNull() else options.firstOrNull { it == Finish.NONFOIL }
    return pick ?: options.firstOrNull() ?: Finish.NONFOIL
}
