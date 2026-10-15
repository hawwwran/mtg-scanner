package com.hawwwran.mtgscanner.ui

import java.text.DateFormat
import java.util.Date
import java.util.Locale

fun formatEur(value: Double): String = "€" + String.format(Locale.ROOT, "%.2f", value)

fun formatUsd(value: Double): String = "$" + String.format(Locale.ROOT, "%.2f", value)

/** How old a price is, short: "now", "12 min ago", "3 h ago", "2 d ago", then the date. */
fun formatPriceAge(at: Long, now: Long = System.currentTimeMillis()): String =
    age(at, now)?.let { if (it == NOW) it else "$it ago" } ?: formatDate(at)

/** The oldest of several prices: "prices now", "prices up to 3 h old", "prices since <date>". */
fun formatOldestPrice(at: Long, now: Long = System.currentTimeMillis()): String =
    age(at, now)?.let { if (it == NOW) "prices now" else "prices up to $it old" } ?: "prices since ${formatDate(at)}"

/** "12 min", "3 h", "2 d"; [NOW] under a minute, null from a week on. */
private fun age(at: Long, now: Long): String? {
    val minutes = (now - at) / 60_000
    return when {
        minutes < 1 -> NOW
        minutes < 60 -> "$minutes min"
        minutes < 24 * 60 -> "${minutes / 60} h"
        minutes < 7 * 24 * 60 -> "${minutes / (24 * 60)} d"
        else -> null
    }
}

private const val NOW = "now"

private fun formatDate(at: Long): String = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(at))

/** "1 card", "3 cards". */
fun count(n: Int, noun: String): String = "$n ${if (n == 1) noun else noun + "s"}"
