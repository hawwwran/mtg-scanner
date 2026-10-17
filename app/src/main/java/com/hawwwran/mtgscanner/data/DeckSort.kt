package com.hawwwran.mtgscanner.data

import com.hawwwran.mtgscanner.data.db.ScanEntity

enum class SortKey { ADDED, NAME, PRICE }

/** How a deck's cards, or the decks, are listed; the default is newest first. */
data class DeckSort(val key: SortKey = SortKey.ADDED, val ascending: Boolean = false) {

    /** Tapping the current key flips the direction; another key starts the usual way (names A-Z, the rest high to low). */
    fun tapped(tapped: SortKey): DeckSort =
        if (tapped == key) copy(ascending = !ascending) else DeckSort(tapped, ascending = tapped == SortKey.NAME)
}

/** Cards without a [price] go last either way; ties keep the newest first. */
fun sortScans(scans: List<ScanEntity>, sort: DeckSort, price: (ScanEntity) -> Double?): List<ScanEntity> =
    // Each price once: working one out parses the scan's star lines.
    scans.map { it to price(it) }
        .sortedWith(order(sort, createdAt = { it.first.createdAt }, name = { it.first.name }, price = { it.second }))
        .map { it.first }

/** The decks list: Unsorted stays first (a tray, not a deck), the decks as [sort] says, ties newest first. */
fun sortDecks(rows: List<DeckSummary>, sort: DeckSort): List<DeckSummary> {
    val (unsorted, decks) = rows.partition { it.deck == null }
    return unsorted + decks.sortedWith(order(sort, createdAt = { it.deck?.createdAt ?: 0 }, name = { it.deck?.name.orEmpty() }, price = { it.price }))
}

/** [sort]'s order of cards or decks: names ignoring case, no price last either way, ties newest first. */
private fun <T> order(sort: DeckSort, createdAt: (T) -> Long, name: (T) -> String, price: (T) -> Double?): Comparator<T> {
    val newestFirst = compareByDescending(createdAt)
    return when (sort.key) {
        SortKey.ADDED -> if (sort.ascending) compareBy(createdAt) else newestFirst
        SortKey.NAME -> {
            val byName = compareBy(String.CASE_INSENSITIVE_ORDER, name)
            (if (sort.ascending) byName else byName.reversed()).then(newestFirst)
        }
        SortKey.PRICE -> {
            val byPrice = if (sort.ascending) compareBy(price) else compareByDescending(price)
            compareBy<T> { price(it) == null }.then(byPrice).then(newestFirst)
        }
    }
}
