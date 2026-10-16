package com.hawwwran.mtgscanner.ui.decks

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hawwwran.mtgscanner.data.DeckSummary
import com.hawwwran.mtgscanner.data.UNSORTED_ID
import com.hawwwran.mtgscanner.ui.count
import com.hawwwran.mtgscanner.ui.formatEur
import com.hawwwran.mtgscanner.ui.formatOldestPrice
import com.hawwwran.mtgscanner.ui.inBackground
import com.hawwwran.mtgscanner.ui.rememberContainer
import com.hawwwran.mtgscanner.ui.rememberIsShown
import com.hawwwran.mtgscanner.ui.rememberNow
import kotlinx.coroutines.launch

/**
 * The app's first screen: the decks, with Unsorted (scans in no deck) first. [onOpenDeck] gets
 * null for Unsorted; [onScanInto] opens the scanner into a deck (null = Unsorted), [onScan] into
 * the one it scanned into last.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DecksScreen(onOpenDeck: (Long?) -> Unit, onScanInto: (Long?) -> Unit, onScan: () -> Unit) {
    val context = LocalContext.current
    val container = rememberContainer()
    val summariesFlow = remember { container.decks.observeSummaries() }
    // Null until the first read, so an empty state doesn't flash.
    val summaries by summariesFlow.collectAsStateWithLifecycle(initialValue = null)
    val now by rememberNow()
    val scope = rememberCoroutineScope()
    val isShown = rememberIsShown()
    var creating by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<DeckSummary?>(null) }
    var deleting by remember { mutableStateOf<DeckSummary?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Decks")
                        summaries?.takeIf { it.isNotEmpty() }?.let { rows ->
                            val unpriced = rows.sumOf { it.unpriced }
                            Text(
                                "All: ${count(rows.sumOf { it.cards }, "card")} · ${formatEur(rows.sumOf { it.priceEur })}" +
                                    if (unpriced > 0) " (+$unpriced without €)" else "",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onScan) { Icon(Icons.Default.CameraAlt, contentDescription = "Scan") }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { creating = true },
                icon = { Icon(Icons.Default.Add, contentDescription = null) },
                text = { Text("New deck") },
            )
        },
    ) { padding ->
        val rows = summaries ?: return@Scaffold
        // Room under the last row for the New deck button.
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = 88.dp)) {
            items(rows, key = { it.deck?.id ?: UNSORTED_ID }) { summary ->
                if (summary.deck == null) {
                    UnsortedRow(summary, now, onClick = { onOpenDeck(null) }, onScan = { onScanInto(null) })
                } else {
                    DeckRow(
                        summary,
                        now,
                        onClick = { onOpenDeck(summary.deck.id) },
                        onRename = { renaming = summary },
                        onDelete = { deleting = summary },
                    )
                }
                HorizontalDivider()
            }
        }
    }

    if (creating) {
        DeckNameDialog("New deck", "", "Create", onConfirm = { name ->
            creating = false
            val created = container.inBackground(context, "Couldn't create the deck") { container.decks.create(name) }
            scope.launch { created.await()?.let { if (isShown()) onOpenDeck(it) } }
        }, onDismiss = { creating = false })
    }
    renaming?.deck?.let { deck -> RenameDeckDialog(deck, onClose = { renaming = null }) }
    deleting?.let { summary ->
        val deck = summary.deck ?: return@let
        DeleteDeckDialog(deck, summary.cards, onClose = { deleting = null })
    }
}

@Composable
private fun DeckRow(summary: DeckSummary, now: Long, onClick: () -> Unit, onRename: () -> Unit, onDelete: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(deckName(summary.deck), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ColorPips(summary.colors, summary.colorless)
                Text(count(summary.cards, "card"), style = MaterialTheme.typography.bodySmall)
            }
        }
        DeckPrice(summary, now)
        DeckMenuButton(onRename = onRename, onDelete = onDelete)
    }
}

/**
 * Unsorted isn't a deck (it can't be renamed or deleted), so it looks like a tray: tinted, an
 * inbox icon, and a camera button to scan into it where a deck has its menu.
 */
@Composable
private fun UnsortedRow(summary: DeckSummary, now: Long, onClick: () -> Unit, onScan: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(Icons.Outlined.Inbox, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(deckName(null), style = MaterialTheme.typography.titleMedium, fontStyle = FontStyle.Italic)
            Text(
                "${count(summary.cards, "card")} in no deck",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (summary.cards > 0) DeckPrice(summary, now)
        IconButton(onClick = onScan) { Icon(Icons.Default.CameraAlt, contentDescription = "Scan into Unsorted") }
    }
}

@Composable
private fun DeckPrice(summary: DeckSummary, now: Long) {
    Column(horizontalAlignment = Alignment.End) {
        Text(formatEur(summary.priceEur), style = MaterialTheme.typography.titleSmall)
        if (summary.unpriced > 0) Text("+${summary.unpriced} without €", style = MaterialTheme.typography.labelSmall)
        summary.oldestPricesAt?.let {
            Text(formatOldestPrice(it, now), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
