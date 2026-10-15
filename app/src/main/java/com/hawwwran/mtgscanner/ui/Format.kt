package com.hawwwran.mtgscanner.ui

import java.text.DateFormat
import java.util.Date
import java.util.Locale

fun formatEur(value: Double): String = "€" + String.format(Locale.ROOT, "%.2f", value)

fun formatUsd(value: Double): String = "$" + String.format(Locale.ROOT, "%.2f", value)

/** How old a price is, short: "now", "12 min ago", "3 h ago", "2 d ago", then the date. */
fun formatPriceAge(at: Long, now: Long = System.currentTimeMillis()): String {
    val minutes = (now - at) / 60_000
    return when {
        minutes < 1 -> "now"
        minutes < 60 -> "$minutes min ago"
        minutes < 24 * 60 -> "${minutes / 60} h ago"
        minutes < 7 * 24 * 60 -> "${minutes / (24 * 60)} d ago"
        else -> DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(at))
    }
}
