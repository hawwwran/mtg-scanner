package com.hawwwran.mtgscanner.ui.decks

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.hawwwran.mtgscanner.data.Board
import com.hawwwran.mtgscanner.data.DeckSort
import com.hawwwran.mtgscanner.data.SortKey
import com.hawwwran.mtgscanner.data.db.DeckEntity
import com.hawwwran.mtgscanner.ui.count
import com.hawwwran.mtgscanner.ui.inBackground
import com.hawwwran.mtgscanner.ui.rememberContainer
import com.hawwwran.mtgscanner.ui.rememberIsShown
import kotlinx.coroutines.launch

/**
 * The colors as their mana symbols, in WUBRG order; the colorless symbol for a colorless deck.
 * Scryfall's symbol SVGs, bundled (assets/symbols), so they show offline; a dot of the color
 * stands in while one loads.
 */
@Composable
fun ColorPips(colors: String, colorless: Boolean, size: Dp = 18.dp) {
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        val shown = if (colors.isEmpty() && colorless) "C" else colors
        shown.forEach { c ->
            val dot = ColorPainter(PIP_COLORS[c] ?: Color.Gray)
            AsyncImage(
                model = "file:///android_asset/symbols/$c.svg",
                contentDescription = COLOR_NAMES[c],
                placeholder = dot,
                error = dot,
                modifier = Modifier.size(size).clip(CircleShape),
            )
        }
    }
}

private val COLOR_NAMES = mapOf('W' to "white", 'U' to "blue", 'B' to "black", 'R' to "red", 'G' to "green", 'C' to "colorless")

// Close to the colors of the printed mana symbols.
private val PIP_COLORS = mapOf(
    'W' to Color(0xFFF8F6D8),
    'U' to Color(0xFF0E68AB),
    'B' to Color(0xFF2B2421),
    'R' to Color(0xFFD3202A),
    'G' to Color(0xFF00733E),
    'C' to Color(0xFFCBC2BF),
)

/** Asks for a deck name; confirm is off while it is blank. */
@Composable
fun DeckNameDialog(title: String, initial: String, confirmLabel: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, label = { Text("Name") }) },
        confirmButton = { TextButton(onClick = { onConfirm(name) }, enabled = name.isNotBlank()) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/**
 * ⋮ with a deck's actions: Rename and Delete when given (Unsorted has neither, but Empty), whether
 * it counts in the sum over all decks ([inTotal], a deck's), its cover photo (taken or retaken by
 * [onTakeCover], removed here), then its files: export, decklist (to a file or the clipboard),
 * import cards into it. [deckId] null = Unsorted.
 */
@Composable
fun DeckMenuButton(
    deckId: Long?,
    name: String,
    files: DeckFiles,
    inTotal: Boolean? = null,
    onRename: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    onEmpty: (() -> Unit)? = null,
    hasCover: Boolean = false,
    onTakeCover: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val container = rememberContainer()
    var menu by remember { mutableStateOf(false) }
    val item = @Composable { label: String, action: () -> Unit ->
        DropdownMenuItem(text = { Text(label) }, onClick = { menu = false; action() })
    }
    Box {
        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = "Deck actions") }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            onRename?.let { item("Rename", it) }
            onDelete?.let { item("Delete", it) }
            onEmpty?.let { item("Empty", it) }
            if (deckId != null && inTotal != null) {
                DropdownMenuItem(
                    text = { Text("Count in the total") },
                    trailingIcon = { Checkbox(checked = inTotal, onCheckedChange = null) },
                    onClick = {
                        menu = false
                        container.inBackground(context, "Couldn't change the deck") { container.decks.setInTotal(deckId, !inTotal) }
                    },
                )
            }
            onTakeCover?.let { item(if (hasCover) "Retake cover photo" else "Take cover photo", it) }
            if (deckId != null && hasCover) {
                item("Remove cover photo") {
                    container.inBackground(context, "Couldn't remove the cover") { container.decks.setCover(deckId, null) }
                }
            }
            if (onRename != null || onDelete != null || onEmpty != null || inTotal != null || onTakeCover != null) HorizontalDivider()
            item("Export deck…") { files.export(deckId, name) }
            item("Export decklist…") { files.exportList(deckId, name) }
            item("Copy decklist") { files.copyList(deckId, name) }
            item("Import cards…") { files.importCards(deckId, name) }
        }
    }
}

/** Renames [deck] in the background; [onClose] closes the dialog. */
@Composable
fun RenameDeckDialog(deck: DeckEntity, onClose: () -> Unit) {
    val context = LocalContext.current
    val container = rememberContainer()
    DeckNameDialog("Rename deck", deck.name, "Rename", onConfirm = { name ->
        onClose()
        container.inBackground(context, "Couldn't rename the deck") { container.decks.rename(deck.id, name) }
    }, onDismiss = onClose)
}

/**
 * Deleting a deck takes its cards with it (the user's choice), so it is confirmed. Done in the
 * background; [onDeleted] runs once it succeeded, if the screen is still shown.
 */
@Composable
fun DeleteDeckDialog(deck: DeckEntity, cards: Int, onClose: () -> Unit, onDeleted: () -> Unit = {}) {
    val container = rememberContainer()
    CardsGoneDialog(
        title = "Delete ${deck.name}?",
        text = if (cards == 0) "The deck is empty." else "Its ${count(cards, "card")} are deleted with it.",
        confirm = "Delete",
        failure = "Couldn't delete the deck",
        onClose = onClose,
        onDone = onDeleted,
    ) { container.decks.delete(deck.id) }
}

/** Emptying Unsorted deletes its cards for good, as deleting a deck does. */
@Composable
fun EmptyUnsortedDialog(cards: Int, onClose: () -> Unit) {
    val container = rememberContainer()
    CardsGoneDialog(
        title = "Empty Unsorted?",
        text = "Its ${count(cards, "card")} are deleted, with their photos.",
        confirm = "Empty",
        failure = "Couldn't empty Unsorted",
        onClose = onClose,
    ) { container.scans.emptyUnsorted() }
}

/** Confirms deleting cards for good, then does it in the background; [onDone] once it succeeded, if the screen is still shown. */
@Composable
private fun CardsGoneDialog(
    title: String,
    text: String,
    confirm: String,
    failure: String,
    onClose: () -> Unit,
    onDone: () -> Unit = {},
    delete: suspend () -> Unit,
) {
    val context = LocalContext.current
    val container = rememberContainer()
    val scope = rememberCoroutineScope()
    val isShown = rememberIsShown()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = {
                onClose()
                val done = container.inBackground(context, failure) { delete() }
                scope.launch { if (done.await() != null && isShown()) onDone() }
            }) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
}

/**
 * Picks a deck: Unsorted, one of the decks, or a new one named here ([onNewDeck] gets the
 * name). [anchor] draws what opens it, given the current deck's name (null while the decks
 * load) and the opener. [onOpenChange] tells when the menu or the name dialog is up;
 * [onDecksLoaded] gets each list read (a caller can drop a deck id that is gone).
 */
@Composable
fun DeckPicker(
    current: Long?,
    onPick: (Long?) -> Unit,
    onNewDeck: (String) -> Unit,
    onOpenChange: (Boolean) -> Unit = {},
    onDecksLoaded: (List<DeckEntity>) -> Unit = {},
    anchor: @Composable (name: String?, open: () -> Unit) -> Unit,
) {
    val container = rememberContainer()
    val decksFlow = remember { container.decks.observeAll() }
    val decks by decksFlow.collectAsStateWithLifecycle(initialValue = null)
    var menu by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    val open = menu || naming
    LaunchedEffect(open) { onOpenChange(open) }
    LaunchedEffect(decks) { decks?.let(onDecksLoaded) }
    DisposableEffect(Unit) { onDispose { onOpenChange(false) } }
    val name = decks?.let { list -> deckName(list.firstOrNull { it.id == current }) }
    Box {
        anchor(name) { menu = true }
        DeckMenu(
            expanded = menu,
            decks = decks.orEmpty(),
            current = current,
            onPick = { menu = false; onPick(it) },
            onNewDeck = { menu = false; naming = true },
            onDismiss = { menu = false },
        )
    }
    if (naming) {
        DeckNameDialog("New deck", "", "Create", onConfirm = { naming = false; onNewDeck(it) }, onDismiss = { naming = false })
    }
}

/** Unsorted, the decks, and "New deck…"; [onPick] gets null for Unsorted. */
@Composable
private fun DeckMenu(expanded: Boolean, decks: List<DeckEntity>, current: Long?, onPick: (Long?) -> Unit, onNewDeck: () -> Unit, onDismiss: () -> Unit) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(text = { Text(mark("Unsorted", current == null)) }, onClick = { onPick(null) })
        decks.forEach { deck ->
            DropdownMenuItem(text = { Text(mark(deck.name, current == deck.id)) }, onClick = { onPick(deck.id) })
        }
        HorizontalDivider()
        DropdownMenuItem(text = { Text("New deck…") }, onClick = onNewDeck)
    }
}

private fun mark(label: String, current: Boolean) = if (current) "✓ $label" else label

/** "Unsorted" for scans in no deck. */
fun deckName(deck: DeckEntity?): String = deck?.name ?: "Unsorted"

/** The part of a deck a card is in, or the scanner adds to: [boards] are the parts offered (commander only on the card's screen). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BoardToggle(board: Board, onPick: (Board) -> Unit, modifier: Modifier = Modifier, boards: List<Board> = Board.addable) {
    SingleChoiceSegmentedButtonRow(modifier) {
        boards.forEachIndexed { i, b ->
            SegmentedButton(
                selected = b == board,
                onClick = { onPick(b) },
                shape = SegmentedButtonDefaults.itemShape(i, boards.size),
                icon = {},
                label = { Text(b.label, maxLines = 1) },
            )
        }
    }
}

/** Added / Name / Price; the current one shows its direction, and tapping it again flips that. */
@Composable
fun SortBar(sort: DeckSort, onTap: (SortKey) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(SortKey.ADDED to "Added", SortKey.NAME to "Name", SortKey.PRICE to "Price").forEach { (key, label) ->
            val current = key == sort.key
            FilterChip(
                selected = current,
                onClick = { onTap(key) },
                label = { Text(label) },
                trailingIcon = if (current) {
                    {
                        Icon(
                            if (sort.ascending) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                            contentDescription = if (sort.ascending) "ascending" else "descending",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                } else {
                    null
                },
            )
        }
    }
}

/**
 * A list's scroll position for [order]: a new order starts at its top (the list would otherwise
 * follow the row it showed to wherever it sorts, then jump), coming back to the screen in the same
 * order keeps the place. The order is in the saved key: one changed elsewhere meanwhile starts at
 * the top too.
 */
@Composable
fun rememberOrderListState(order: DeckSort): LazyListState =
    rememberSaveable(order, saver = LazyListState.Saver, key = "list in $order") { LazyListState() }

