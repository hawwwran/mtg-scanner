package com.hawwwran.mtgscanner.ui.decks

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.AddAPhoto
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.hawwwran.mtgscanner.data.CardMatch
import com.hawwwran.mtgscanner.data.DeckKind
import com.hawwwran.mtgscanner.data.DeckMatch
import com.hawwwran.mtgscanner.data.DeckSummary
import com.hawwwran.mtgscanner.data.Pricing
import com.hawwwran.mtgscanner.data.UNSORTED_ID
import com.hawwwran.mtgscanner.data.countsInTotal
import com.hawwwran.mtgscanner.data.db.DeckEntity
import com.hawwwran.mtgscanner.data.searchDecks
import com.hawwwran.mtgscanner.data.sortDecks
import com.hawwwran.mtgscanner.ui.count
import com.hawwwran.mtgscanner.ui.formatOldestPrice
import com.hawwwran.mtgscanner.ui.inBackground
import com.hawwwran.mtgscanner.ui.rememberContainer
import com.hawwwran.mtgscanner.ui.rememberIsShown
import com.hawwwran.mtgscanner.ui.rememberNow
import com.hawwwran.mtgscanner.ui.update.UpdateBar
import java.io.File
import kotlinx.coroutines.launch

/**
 * The app's first screen: the decks or the binders (the title switches), with Unsorted (scans in
 * no deck or binder) first in both. The search keeps the rows whose name or cards match, marked
 * which. [onOpenDeck] gets null for Unsorted, and the search when the row was kept for its cards
 * alone; [onScanInto] opens the scanner into a deck (null = Unsorted), [onScan] into the one it
 * scanned into last; [onTakeCover] the camera for a deck's cover. [onValueHistory] shows a deck's
 * value over time, [onCollectionValue] the whole collection's.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DecksScreen(
    onOpenDeck: (deckId: Long?, search: String?) -> Unit,
    onScanInto: (Long?) -> Unit,
    onScan: () -> Unit,
    onSettings: () -> Unit,
    onTakeCover: (Long) -> Unit,
    onValueHistory: (Long) -> Unit,
    onCollectionValue: () -> Unit,
) {
    val context = LocalContext.current
    val container = rememberContainer()
    val summariesFlow = remember { container.decks.observeSummaries(container.pricing) }
    // Null until the first read, so an empty state doesn't flash.
    val priced by summariesFlow.collectAsStateWithLifecycle(initialValue = null)
    val listSort by container.decks.listSort.collectAsStateWithLifecycle()
    val kind by container.decks.listKind.collectAsStateWithLifecycle()
    val summaries = remember(priced, listSort, kind) {
        priced?.second?.filter { it.deck == null || it.deck.deckKind == kind }?.let { sortDecks(it, listSort) }
    }
    // Kept across the switch between decks and binders: a card is looked for in both.
    val search = rememberListSearch()
    val query = search.query
    val matches = remember(summaries, query) { summaries?.let { searchDecks(it, query) } }
    // The sums' own: the chosen currency can be newer than the sums still being worked out.
    val pricing = priced?.first ?: container.pricing.value
    val now by rememberNow()
    val scope = rememberCoroutineScope()
    val isShown = rememberIsShown()
    var creating by remember { mutableStateOf(false) }
    val files = rememberDeckFiles()
    var renaming by remember { mutableStateOf<DeckSummary?>(null) }
    var deleting by remember { mutableStateOf<DeckSummary?>(null) }
    var changingKind by remember { mutableStateOf<DeckSummary?>(null) }
    var viewingCover by rememberSaveable { mutableStateOf<Long?>(null) }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Column {
                            KindSwitch(kind, onPick = container.decks::setListKind)
                            // The list shown: Unsorted and the decks, or Unsorted and the binders (the user's pick).
                            summaries?.takeIf { it.isNotEmpty() }?.let { rows ->
                                // Decks of proxies are left out of the price (the user's pick), not the count.
                                val counted = rows.filter { it.deck.countsInTotal }
                                val unpriced = counted.sumOf { it.unpriced }
                                Text(
                                    "All: ${count(rows.sumOf { it.cards }, "card")} · ${pricing.format(counted.sumOf { it.price })}" +
                                        if (unpriced > 0) " (+$unpriced without a price)" else "",
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = onCollectionValue) {
                            Icon(Icons.AutoMirrored.Filled.ShowChart, contentDescription = "Collection value")
                        }
                        IconButton(onClick = onScan) { Icon(Icons.Default.CameraAlt, contentDescription = "Scan") }
                        IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, contentDescription = "Settings") }
                    },
                )
                UpdateBar()
                // Unsorted and a deck or binder: something to look for; at least two: something to order.
                val rowCount = summaries?.size ?: 0
                if (rowCount > 1 || search.open) {
                    ListBar(
                        listSort,
                        onSort = { container.decks.setListSort(listSort.tapped(it)) },
                        sortable = rowCount > 2,
                        search = search,
                        hint = "Card or ${kind.noun} name",
                    )
                }
            }
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { creating = true },
                icon = { Icon(Icons.Default.Add, contentDescription = null) },
                text = { Text("New ${kind.noun}") },
            )
        },
    ) { padding ->
        val rows = summaries ?: return@Scaffold
        val shown = matches ?: return@Scaffold
        // A new search starts at the top, as a new order does.
        val listState = rememberOrderListState(listSort, of = kind to query)
        // Room under the last row for the New deck button; the search's keyboard mustn't hide the last rows.
        LazyColumn(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(), state = listState, contentPadding = PaddingValues(bottom = 88.dp)) {
            items(shown, key = { it.summary.deck?.id ?: UNSORTED_ID }) { match ->
                val summary = match.summary
                val open = { onOpenDeck(summary.deck?.id, search.text.takeIf { match.byCardsOnly }) }
                if (summary.deck == null) {
                    UnsortedRow(summary, match.cards, now, pricing, onClick = open, onScan = { onScanInto(null) })
                } else {
                    DeckRow(
                        match,
                        now,
                        pricing,
                        files,
                        onClick = open,
                        onTakeCover = { onTakeCover(summary.deck.id) },
                        onViewCover = { viewingCover = summary.deck.id },
                        onRename = { renaming = summary },
                        onDelete = { deleting = summary },
                        onChangeKind = { changingKind = summary },
                        onValueHistory = { onValueHistory(summary.deck.id) },
                    )
                }
                HorizontalDivider()
            }
            val empty = when {
                !query.isEmpty -> "No card or ${kind.noun} matches “${search.text.trim()}”".takeIf { shown.isEmpty() }
                rows.size == 1 -> "No ${kind.plural.lowercase()} yet"
                else -> null
            }
            if (empty != null) {
                item {
                    Text(
                        empty,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        }
    }

    if (creating) {
        val newKind = kind
        DeckNameDialog("New ${newKind.noun}", "", "Create", onConfirm = { name ->
            creating = false
            val created = container.inBackground(context, "Couldn't create the ${newKind.noun}") { container.decks.create(name, newKind) }
            scope.launch { created.await()?.let { if (isShown()) onOpenDeck(it, null) } }
        }, onDismiss = { creating = false })
    }
    renaming?.deck?.let { deck -> RenameDeckDialog(deck, onClose = { renaming = null }) }
    deleting?.let { summary ->
        val deck = summary.deck ?: return@let
        // Its tokens go with it too: counted in what the dialog says is deleted.
        DeleteDeckDialog(deck, summary.cards + summary.tokens, onClose = { deleting = null })
    }
    changingKind?.let { summary ->
        val deck = summary.deck ?: return@let
        ChangeKindDialog(deck, onClose = { changingKind = null })
    }
    // Looked up in the list: a cover removed, a deck deleted or moved to the other list meanwhile
    // closes it for good (it came back when the deck did).
    val viewed = viewingCover?.let { id -> summaries?.firstOrNull { it.deck?.id == id }?.deck }
    val cover = viewed?.coverPath
    LaunchedEffect(viewingCover, summaries, cover) {
        if (viewingCover != null && summaries != null && cover == null) viewingCover = null
    }
    if (viewed != null && cover != null) {
        CoverDialog(
            viewed,
            cover,
            onOpen = { viewingCover = null; onOpenDeck(viewed.id, null) },
            onRetake = { viewingCover = null; onTakeCover(viewed.id) },
            onDismiss = { viewingCover = null },
        )
    }
}

@Composable
private fun CoverDialog(deck: DeckEntity, cover: String, onOpen: () -> Unit, onRetake: () -> Unit, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(
                Modifier.padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(deck.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                // The camera's 3:4 reserved before the picture loads: a dialog growing under the
                // finger moved its buttons, and a double tap's second tap fell outside and closed it.
                AsyncImage(
                    model = File(cover),
                    contentDescription = "Cover of ${deck.name}",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth()
                        .aspectRatio(3f / 4f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FilledTonalIconButton(onClick = onRetake) { Icon(Icons.Default.CameraAlt, contentDescription = "Retake cover photo") }
                    Button(onClick = onOpen) { Text("Open ${deck.deckKind.noun}") }
                }
            }
        }
    }
}

/** The title: the list shown, "Decks ▾" or "Binders ▾"; its menu shows the other. */
@Composable
private fun KindSwitch(kind: DeckKind, onPick: (DeckKind) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.clickable { menu = true }, verticalAlignment = Alignment.CenterVertically) {
            Text(kind.plural)
            Icon(Icons.Default.ArrowDropDown, contentDescription = "Switch between decks and binders")
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DeckKind.entries.forEach { k ->
                DropdownMenuItem(
                    text = { Text(k.plural) },
                    onClick = { menu = false; onPick(k) },
                    trailingIcon = if (k == kind) {
                        { Icon(Icons.Default.Check, contentDescription = "shown") }
                    } else {
                        null
                    },
                )
            }
        }
    }
}

@Composable
private fun DeckRow(
    match: DeckMatch,
    now: Long,
    pricing: Pricing,
    files: DeckFiles,
    onClick: () -> Unit,
    onTakeCover: () -> Unit,
    onViewCover: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onChangeKind: () -> Unit,
    onValueHistory: () -> Unit,
) {
    val summary = match.summary
    val cover = summary.deck?.coverPath
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DeckCover(cover, onTakeCover, onViewCover)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                marked(deckName(summary.deck), match.nameMarks.orEmpty()),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ColorPips(summary.colors, summary.colorless)
                Text(
                    listOfNotNull(
                        count(summary.cards, "card"),
                        "${summary.side} side".takeIf { summary.side > 0 },
                        "${summary.maybe} maybe".takeIf { summary.maybe > 0 },
                        count(summary.tokens, "token").takeIf { summary.tokens > 0 },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                )
                summary.deck?.let { deck -> FormatNote(deck, Modifier.weight(1f, fill = false)) }
            }
            MatchingCards(match.cards)
        }
        DeckPrice(summary, now, pricing)
        DeckMenuButton(
            summary.deck?.id,
            deckName(summary.deck),
            files,
            summary.deck?.inTotal,
            onRename = onRename,
            onDelete = onDelete,
            hasCover = cover != null,
            onTakeCover = onTakeCover,
            kind = summary.deck?.deckKind,
            onChangeKind = onChangeKind,
            onValueHistory = onValueHistory,
        )
    }
}

/**
 * The deck's cover photo (the user's shot of its box), 3:4 as taken; a tap shows it big. A deck
 * without one has an empty slot that takes it, which also keeps the names in line.
 */
@Composable
private fun DeckCover(coverPath: String?, onTakeCover: () -> Unit, onViewCover: () -> Unit) {
    // The slot's own color stays behind a cover whose file can't be read.
    val slot = Modifier.size(COVER_WIDTH, COVER_WIDTH * 4 / 3)
        .clip(RoundedCornerShape(6.dp))
        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
    if (coverPath != null) {
        AsyncImage(
            model = File(coverPath),
            contentDescription = "Cover",
            contentScale = ContentScale.Crop,
            modifier = slot.clickable(onClickLabel = "View cover", onClick = onViewCover),
        )
    } else {
        Box(
            slot.clickable(onClick = onTakeCover),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Outlined.AddAPhoto,
                contentDescription = "Take cover photo",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

private val COVER_WIDTH = 42.dp

/**
 * Unsorted isn't a deck (it can't be renamed or deleted), so it looks like a tray: tinted, an
 * inbox icon, and a camera button to scan into it where a deck has its menu.
 */
@Composable
private fun UnsortedRow(summary: DeckSummary, cards: List<CardMatch>, now: Long, pricing: Pricing, onClick: () -> Unit, onScan: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.width(COVER_WIDTH), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.Inbox, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(deckName(null), style = MaterialTheme.typography.titleMedium, fontStyle = FontStyle.Italic)
            Text(
                "${count(summary.cards, "card")} in no deck or binder",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            MatchingCards(cards)
        }
        if (summary.cards > 0) DeckPrice(summary, now, pricing)
        IconButton(onClick = onScan) { Icon(Icons.Default.CameraAlt, contentDescription = "Scan into Unsorted") }
    }
}

/**
 * The cards a search found in a deck, their names marked where they matched ("4× Lightning Bolt ·
 * Lightning Helix"), led by a search icon: a row shown for its cards says so, one shown for its
 * name has its name marked instead.
 */
@Composable
private fun MatchingCards(cards: List<CardMatch>) {
    if (cards.isEmpty()) return
    val total = cards.sumOf { it.copies }
    val text = buildAnnotatedString {
        if (cards.size > 1) append("${count(total, "card")}: ")
        cards.forEachIndexed { i, card ->
            if (i > 0) append(" · ")
            if (card.copies > 1) append("${card.copies}× ")
            append(marked(card.name, card.marks))
        }
    }
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(
            Icons.Default.Search,
            contentDescription = "Matching cards",
            tint = MaterialTheme.colorScheme.tertiary,
            modifier = Modifier.padding(top = 1.dp).size(14.dp),
        )
        Text(text, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun DeckPrice(summary: DeckSummary, now: Long, pricing: Pricing) {
    val inTotal = summary.deck.countsInTotal
    Column(horizontalAlignment = Alignment.End) {
        Text(
            pricing.format(summary.price),
            style = MaterialTheme.typography.titleSmall,
            color = if (inTotal) Color.Unspecified else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!inTotal) Text("not in total", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        // Cards the user left out of the deck's price, which is lower by theirs.
        if (inTotal && summary.outOfTotal > 0) {
            Text("${summary.outOfTotal} not in total", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (summary.unpriced > 0) Text("+${summary.unpriced} without a price", style = MaterialTheme.typography.labelSmall)
        summary.oldestPricesAt?.let {
            Text(formatOldestPrice(it, now), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
