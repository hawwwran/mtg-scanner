package com.hawwwran.mtgscanner.data

import com.hawwwran.mtgscanner.recognition.StarLine

/** A printing's prices as Scryfall gives them and scans, the history and backups keep them. */
enum class PriceColumn { EUR, EUR_FOIL, USD, USD_FOIL, USD_ETCHED }

/** [scryfall]: the name in a card's `finishes`. */
enum class Finish(val scryfall: String, val label: String) {
    NONFOIL("nonfoil", "non-foil"),
    FOIL("foil", "foil"),
    ETCHED("etched", "etched");

    /** How a list marks the copy; a plain one isn't marked. */
    val tag: String? get() = label.takeIf { this != NONFOIL }

    /** Where its Cardmarket price is; Scryfall has none for etched foils. */
    val eurColumn: PriceColumn?
        get() = when (this) {
            NONFOIL -> PriceColumn.EUR
            FOIL -> PriceColumn.EUR_FOIL
            ETCHED -> null
        }

    val usdColumn: PriceColumn
        get() = when (this) {
            NONFOIL -> PriceColumn.USD
            FOIL -> PriceColumn.USD_FOIL
            ETCHED -> PriceColumn.USD_ETCHED
        }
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
    /** When the prices came from Scryfall (epoch ms). */
    val pricesAt: Long

    /** How many of the card the row stands for: a binder pocket can hold several. */
    val copies: Int get() = 1

    /** Its price counts in the sums; the user leaves out a card whose price isn't the collection's (a proxy). */
    val inTotal: Boolean get() = true

    /** The printing's finishes; non-foil and foil when not known (scans from before they were stored). */
    val finishOptions: List<Finish>
        get() = finishes.split(',').mapNotNull { f -> Finish.entries.firstOrNull { it.scryfall == f } }
            .ifEmpty { listOf(Finish.NONFOIL, Finish.FOIL) }

    val starRead: Boolean get() = StarLine.parseAll(starLines).any { it.isOf(setCode, collectorNumber) }

    val finish: Finish get() = finishOf(finishOptions, Finish.entries.firstOrNull { it.name == finishByHand }, starRead)

    fun price(column: PriceColumn): Double? = when (column) {
        PriceColumn.EUR -> priceEur
        PriceColumn.EUR_FOIL -> priceEurFoil
        PriceColumn.USD -> priceUsd
        PriceColumn.USD_FOIL -> priceUsdFoil
        PriceColumn.USD_ETCHED -> priceUsdEtched
    }

    val pricesEur: Map<Finish, Double?> get() = Finish.entries.mapNotNull { f -> f.eurColumn?.let { f to price(it) } }.toMap()
    val pricesUsd: Map<Finish, Double?> get() = Finish.entries.associateWith { price(it.usdColumn) }

    val priceEurOwned: Double? get() = finish.eurColumn?.let(::price)
    val priceUsdOwned: Double? get() = price(finish.usdColumn)
}

/**
 * What a list of rows adds up to, each row [PricedCopy.copies] times: [cards] counted so,
 * [total] sums the owned finishes' prices as [price] gives them ([prices]: one copy's, per row)
 * of the rows [PricedCopy.inTotal], [outOfTotal] copies are left out, [unpriced] copies counted
 * have no price, [oldestPricesAt] is the oldest fetch (null when empty).
 */
class PriceTotals(private val rows: List<PricedCopy>, price: (PricedCopy) -> Double?) {
    val owned: List<Finish> = rows.map { it.finish }
    val prices: List<Double?> = rows.map(price)
    val cards: Int = rows.sumOf { it.copies }
    val total: Double = totalOf(rows.indices)
    val outOfTotal: Int = rows.sumOf { if (it.inTotal) 0 else it.copies }
    val unpriced: Int = rows.indices.sumOf { if (rows[it].inTotal && prices[it] == null) rows[it].copies else 0 }
    val oldestPricesAt: Long? = rows.minOfOrNull { it.pricesAt }

    /** The sum over some of the rows (a deck part), by index, left-out rows left out. */
    fun totalOf(indices: Iterable<Int>): Double = indices.sumOf { if (rows[it].inTotal) (prices[it] ?: 0.0) * rows[it].copies else 0.0 }
}
