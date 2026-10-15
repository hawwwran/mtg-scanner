package com.hawwwran.mtgscanner.data

import com.hawwwran.mtgscanner.recognition.StarLine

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

/**
 * What a copy's finish and price are worked out from: the evidence a scan stores rather than
 * the result, so a corrected printing re-decides the finish.
 */
interface PricedCopy {
    val setCode: String
    val collectorNumber: String
    val priceEur: Double?
    val priceEurFoil: Double?
    val priceUsd: Double?
    val priceUsdFoil: Double?
    /** Scryfall has no Cardmarket price for etched foils. */
    val priceUsdEtched: Double?
    /** The matched printing's finishes as Scryfall lists them, comma-separated ("nonfoil,foil"). */
    val finishes: String
    /** Bottom lines read with the foil star ([StarLine.joinAll]); one counts while it is the printing's. */
    val starLines: String
    /** The [Finish] the user picked; null until they pick one. */
    val finishByHand: String?

    /** The printing's finishes; non-foil and foil when not known (scans from before they were stored). */
    val finishOptions: List<Finish>
        get() = finishes.split(',').mapNotNull { f -> Finish.entries.firstOrNull { it.scryfall == f } }
            .ifEmpty { listOf(Finish.NONFOIL, Finish.FOIL) }

    val starRead: Boolean get() = StarLine.parseAll(starLines).any { it.isOf(setCode, collectorNumber) }

    val finish: Finish get() = finishOf(finishOptions, Finish.entries.firstOrNull { it.name == finishByHand }, starRead)

    val pricesEur: Map<Finish, Double?> get() = mapOf(Finish.NONFOIL to priceEur, Finish.FOIL to priceEurFoil)
    val pricesUsd: Map<Finish, Double?> get() = mapOf(Finish.NONFOIL to priceUsd, Finish.FOIL to priceUsdFoil, Finish.ETCHED to priceUsdEtched)

    val priceEurOwned: Double? get() = pricesEur[finish]
    val priceUsdOwned: Double? get() = pricesUsd[finish]
}
