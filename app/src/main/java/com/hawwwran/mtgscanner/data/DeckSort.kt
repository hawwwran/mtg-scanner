package com.hawwwran.mtgscanner.data

import com.hawwwran.mtgscanner.data.db.ScanEntity

enum class SortKey { ADDED, NAME, PRICE }

/** How a deck's cards are listed; the default is newest first. */
data class DeckSort(val key: SortKey = SortKey.ADDED, val ascending: Boolean = false) {

    /** Tapping the current key flips the direction; another key starts the usual way (names A-Z, the rest high to low). */
    fun tapped(tapped: SortKey): DeckSort =
        if (tapped == key) copy(ascending = !ascending) else DeckSort(tapped, ascending = tapped == SortKey.NAME)
}

/** Cards without a EUR price (etched) go last either way; ties keep the newest first. */
fun sortScans(scans: List<ScanEntity>, sort: DeckSort): List<ScanEntity> {
    val newestFirst = compareByDescending<ScanEntity> { it.createdAt }
    val order = when (sort.key) {
        SortKey.ADDED -> if (sort.ascending) compareBy { it.createdAt } else newestFirst
        SortKey.NAME -> {
            val byName = compareBy(String.CASE_INSENSITIVE_ORDER) { scan: ScanEntity -> scan.name }
            (if (sort.ascending) byName else byName.reversed()).then(newestFirst)
        }
        SortKey.PRICE -> {
            val byPrice = if (sort.ascending) compareBy<ScanEntity> { it.priceEurOwned } else compareByDescending { it.priceEurOwned }
            compareBy<ScanEntity> { it.priceEurOwned == null }.then(byPrice).then(newestFirst)
        }
    }
    return scans.sortedWith(order)
}
