package com.hawwwran.mtgscanner.ui

import java.text.DateFormat
import java.util.Date

/** How old a price is, short: "now", "12 min ago", "3 h ago", "2 d ago", then the date. */
fun formatPriceAge(at: Long, now: Long = System.currentTimeMillis()): String =
    age(at, now)?.let { if (it == NOW) it else "$it ago" } ?: formatDate(at)

/** The oldest of several prices: "prices now", "prices up to 3 h old", "prices since <date>". */
fun formatOldestPrice(at: Long, now: Long = System.currentTimeMillis()): String =
    age(at, now)?.let { if (it == NOW) "prices now" else "prices up to $it old" } ?: "prices since ${formatDate(at)}"

/** How old a deck's card rules are: "legality as of now", "... as of 3 d ago", "... as of <date>". */
fun formatLegalityAge(at: Long, now: Long = System.currentTimeMillis()): String =
    "legality as of " + (age(at, now)?.let { if (it == NOW) it else "$it ago" } ?: formatDate(at))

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

/** "Forest", or "3× Forest" for a scan standing for several copies. */
fun withCopies(name: String, copies: Int): String = if (copies > 1) "$copies× $name" else name

/** "1 card", "3 cards". */
fun count(n: Int, noun: String): String = "$n ${if (n == 1) noun else noun + "s"}"
