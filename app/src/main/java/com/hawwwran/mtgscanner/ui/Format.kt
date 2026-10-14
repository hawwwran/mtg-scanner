package com.hawwwran.mtgscanner.ui

import java.util.Locale

fun formatEur(value: Double): String = "€" + String.format(Locale.ROOT, "%.2f", value)

fun formatUsd(value: Double): String = "$" + String.format(Locale.ROOT, "%.2f", value)
