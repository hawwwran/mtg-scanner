package com.hawwwran.mtgscanner.ui.printing

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.hawwwran.mtgscanner.data.db.ScanEntity
import com.hawwwran.mtgscanner.data.methodEnum
import com.hawwwran.mtgscanner.data.scryfall.ScryfallCard
import com.hawwwran.mtgscanner.ui.count
import com.hawwwran.mtgscanner.ui.rememberContainer

/** One set the card was printed in, with its printings of it. */
internal class Edition(val code: String, val name: String, val year: String?, val printings: List<ScryfallCard>)

private sealed interface View {
    /** The printings of one edition; [fromList] when reached from the editions (Back returns there). */
    data class Printings(val code: String, val fromList: Boolean) : View
    data object Editions : View
}

/**
 * Picks another printing of [scan]'s card edition first, as the user designed it: the printings
 * of the scan's edition, with "Other edition…" below them leading to every edition the card was
 * printed in, newest first, and from one of those to its printings. An edition with one printing
 * is picked directly, and the sheet opens on the editions when the scan's own has only one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditionSheet(scan: ScanEntity, onPick: (ScryfallCard) -> Unit, onDismiss: () -> Unit) {
    val container = rememberContainer()
    val list by produceState<PrintingList>(PrintingList.Loading, scan.scryfallId) { value = loadPrintings(container.scryfall, scan) }
    val editions = remember(list) { (list as? PrintingList.Loaded)?.cards?.let(::editionsOf) }
    var view by remember { mutableStateOf<View?>(null) }
    val shown = view ?: editions?.let { all ->
        if ((all.firstOrNull { it.code == scan.setCode }?.printings?.size ?: 0) > 1) View.Printings(scan.setCode, fromList = false) else View.Editions
    }
    val isCurrent = { card: ScryfallCard -> card.set == scan.setCode && card.collectorNumber == scan.collectorNumber }
    // Tapping a guessed current printing confirms it; one read off the card needs no confirming.
    val pick = { card: ScryfallCard -> if (isCurrent(card) && scan.methodEnum?.exactPrinting == true) onDismiss() else onPick(card) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        // Back goes up a level first (an edition's printings → the editions), then closes.
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = false),
    ) {
        BackHandler {
            val v = shown
            if (v is View.Printings && v.fromList) view = View.Editions else onDismiss()
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            when (val l = list) {
                PrintingList.Loading -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                is PrintingList.Failed -> Text("Couldn't load printings: ${l.message}")
                is PrintingList.Loaded -> if (l.cards.isEmpty()) {
                    Text("No paper printings found.")
                } else {
                    if (!l.complete) Text("Not every printing could be listed.", style = MaterialTheme.typography.bodySmall)
                    val all = editions.orEmpty()
                    when (val v = shown) {
                        is View.Printings -> {
                            val edition = all.firstOrNull { it.code == v.code }
                            Header(edition?.name ?: v.code.uppercase(), v.code, onBack = if (v.fromList) ({ view = View.Editions }) else null)
                            val printings = edition?.printings.orEmpty()
                            val state = rememberLazyListState(printings.indexOfFirst(isCurrent).coerceAtLeast(0))
                            LazyColumn(Modifier.heightIn(max = 520.dp), state = state) {
                                items(printings, key = { it.id }) { card -> PrintingRow(card, isCurrent(card)) { pick(card) } }
                                item {
                                    HorizontalDivider()
                                    Text(
                                        "Other edition…",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.fillMaxWidth().clickable { view = View.Editions }.padding(vertical = 14.dp, horizontal = 4.dp),
                                    )
                                }
                            }
                        }
                        View.Editions -> {
                            Header("Editions of ${scan.name}", null, onBack = null)
                            LazyColumn(Modifier.heightIn(max = 560.dp)) {
                                items(all, key = { it.code }) { edition ->
                                    EditionRow(edition, current = edition.code == scan.setCode) {
                                        val only = edition.printings.singleOrNull()
                                        if (only != null) pick(only) else view = View.Printings(edition.code, fromList = true)
                                    }
                                }
                            }
                        }
                        null -> Unit
                    }
                }
            }
        }
    }
}

/** Newest edition first; within one, by collector number as printed (numbers before letters). */
internal fun editionsOf(cards: List<ScryfallCard>): List<Edition> =
    cards.groupBy { it.set }.map { (code, printings) ->
        val first = printings.first()
        Edition(
            code = code,
            name = first.setName,
            year = printings.mapNotNull { it.releasedAt }.minOrNull()?.take(4),
            printings = printings.sortedWith(compareBy({ it.collectorNumber.takeWhile(Char::isDigit).toIntOrNull() ?: Int.MAX_VALUE }, { it.collectorNumber })),
        )
    }.sortedByDescending { e -> e.printings.mapNotNull { it.releasedAt }.minOrNull().orEmpty() }

@Composable
private fun Header(title: String, setCode: String?, onBack: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (onBack != null) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "All editions") }
        }
        if (setCode != null) SetIcon(setCode, rarity = null, size = 22.dp)
        Text(title, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun EditionRow(edition: Edition, current: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick)
            .background(if (current) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .padding(vertical = 10.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SetIcon(edition.code, rarity = null, size = 24.dp)
        Column(Modifier.weight(1f)) {
            Text(edition.name, style = MaterialTheme.typography.bodyMedium)
            Text(
                listOfNotNull(edition.code.uppercase(), edition.year, count(edition.printings.size, "printing")).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
