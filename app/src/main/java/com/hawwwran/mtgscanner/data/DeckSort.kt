package com.hawwwran.mtgscanner.data

import com.hawwwran.mtgscanner.data.db.ScanEntity

enum class SortKey { ADDED, NAME, PRICE }

/** How a deck's cards are listed; the default is newest first. */
data class DeckSort(val key: SortKey = SortKey.ADDED, val ascending: Boolean = false) {

    /** Tapping the current key flips the direction; another key starts the usual way (names A-Z, the rest high to low). */
    fun tapped(tapped: SortKey): DeckSort =
        if (tapped == key) copy(ascending = !ascending) else DeckSort(tapped, ascending = tapped == SortKey.NAME)
}

/** Cards without a [price] go last either way; ties keep the newest first. */
fun sortScans(scans: List<ScanEntity>, sort: DeckSort, price: (ScanEntity) -> Double?): List<ScanEntity> {
    val newestFirst = compareByDescending<ScanEntity> { it.createdAt }
    return when (sort.key) {
        SortKey.ADDED -> scans.sortedWith(if (sort.ascending) compareBy { it.createdAt } else newestFirst)
        SortKey.NAME -> {
            val byName = compareBy(String.CASE_INSENSITIVE_ORDER) { scan: ScanEntity -> scan.name }
            scans.sortedWith((if (sort.ascending) byName else byName.reversed()).then(newestFirst))
        }
        SortKey.PRICE -> {
            // Each price once: working one out parses the scan's star lines.
            val priced = scans.map { it to price(it) }
            val byPrice = if (sort.ascending) compareBy<Pair<ScanEntity, Double?>> { it.second } else compareByDescending { it.second }
            priced.sortedWith(
                compareBy<Pair<ScanEntity, Double?>> { it.second == null }.then(byPrice).then(compareByDescending { it.first.createdAt }),
            ).map { it.first }
        }
    }
}
