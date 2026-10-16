package com.hawwwran.mtgscanner.data

import java.text.NumberFormat
import java.util.Locale

/**
 * The currencies prices show in. Scryfall quotes two markets, TCGplayer in USD and Cardmarket in
 * EUR; GBP and CZK are converted from Cardmarket, the European market.
 */
enum class Money(val code: String) {
    EUR("EUR"),
    USD("USD"),
    GBP("GBP"),
    CZK("CZK"),
    ;

    companion object {
        /** The system's currency when it is one of these, else USD. */
        fun systemDefault(locale: Locale = Locale.getDefault()): Money {
            val code = try {
                // Null for a region without a currency (Antarctica).
                java.util.Currency.getInstance(locale)?.currencyCode
            } catch (e: IllegalArgumentException) {
                null // a locale without a country has no currency
            }
            return entries.firstOrNull { it.code == code } ?: USD
        }
    }
}

/** Units of each currency per euro (the ECB's reference rates) on [date]. */
data class Rates(val perEuro: Map<Money, Double>, val date: String) {
    fun perEuro(money: Money): Double? = if (money == Money.EUR) 1.0 else perEuro[money]
}

/**
 * Prices in [money]: the market that quotes it (Cardmarket for EUR, TCGplayer for USD), else the
 * other one converted; GBP and CZK from Cardmarket, else TCGplayer, converted. Without [rates]
 * (offline before the first download) only the markets' own currencies have prices.
 */
class Pricing(val money: Money, val rates: Rates?, private val locale: Locale = Locale.getDefault()) {

    fun of(copy: PricedCopy): Double? {
        val finish = copy.finish // worked out from the star lines: once
        val eur = copy.pricesEur[finish]
        val usd = copy.pricesUsd[finish]
        return when (money) {
            Money.EUR -> eur ?: convert(usd, Money.USD)
            Money.USD -> usd ?: convert(eur, Money.EUR)
            Money.GBP, Money.CZK -> convert(eur, Money.EUR) ?: convert(usd, Money.USD)
        }
    }

    fun convert(amount: Double?, from: Money): Double? {
        if (amount == null) return null
        if (from == money) return amount
        val r = rates ?: return null
        val fromRate = r.perEuro(from) ?: return null
        val toRate = r.perEuro(money) ?: return null
        return amount / fromRate * toRate
    }

    fun format(amount: Double): String = formatter.format(amount)

    private val formatter: NumberFormat by lazy {
        NumberFormat.getCurrencyInstance(locale).apply {
            currency = java.util.Currency.getInstance(money.code)
            minimumFractionDigits = 2
            maximumFractionDigits = 2
        }
    }
}
