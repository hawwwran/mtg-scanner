package com.hawwwran.mtgscanner.ui.decks

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.hawwwran.mtgscanner.data.Board
import com.hawwwran.mtgscanner.data.DeckKind
import com.hawwwran.mtgscanner.data.DeckSort
import com.hawwwran.mtgscanner.data.MAX_COPIES
import com.hawwwran.mtgscanner.data.SearchQuery
import com.hawwwran.mtgscanner.data.SortKey
import com.hawwwran.mtgscanner.data.bestEffort
import com.hawwwran.mtgscanner.data.db.DeckEntity
import com.hawwwran.mtgscanner.ui.count
import com.hawwwran.mtgscanner.ui.inBackground
import com.hawwwran.mtgscanner.ui.rememberContainer
import com.hawwwran.mtgscanner.ui.rememberIsShown
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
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
 * ⋮ with a deck's or a binder's actions: its value over time ([onValueHistory]), Rename and
 * Delete when given (Unsorted has neither, but Empty), whether it counts in the sum over all
 * decks ([inTotal], a deck's), its cover photo
 * (taken or retaken by [onTakeCover], removed here), moving it to the other list
 * ([onChangeKind]), then its files: export, decklist (to a file or the clipboard), import cards
 * into it. [deckId] null = Unsorted; [kind] null for it too.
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
    kind: DeckKind? = null,
    onChangeKind: (() -> Unit)? = null,
    onValueHistory: (() -> Unit)? = null,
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
            onValueHistory?.let { item("Value history", it) }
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
            onChangeKind?.let { item(if (kind == DeckKind.BINDER) "Move to Decks" else "Move to Binders", it) }
            if (deckId != null && hasCover) {
                item("Remove cover photo") {
                    container.inBackground(context, "Couldn't remove the cover") { container.decks.setCover(deckId, null) }
                }
            }
            if (onValueHistory != null || onRename != null || onDelete != null || onEmpty != null || inTotal != null || onTakeCover != null) {
                HorizontalDivider()
            }
            // A binder's list has no parts: a card list, not a decklist.
            val list = if (kind == DeckKind.BINDER) "card list" else "decklist"
            item("Export ${(kind ?: DeckKind.DECK).noun}…") { files.export(deckId, name) }
            item("Export $list…") { files.exportList(deckId, name) }
            item("Copy $list") { files.copyList(deckId, name) }
            item("Import cards…") { files.importCards(deckId, name) }
        }
    }
}

/** Renames [deck] in the background; [onClose] closes the dialog. */
@Composable
fun RenameDeckDialog(deck: DeckEntity, onClose: () -> Unit) {
    val context = LocalContext.current
    val container = rememberContainer()
    val noun = deck.deckKind.noun
    DeckNameDialog("Rename $noun", deck.name, "Rename", onConfirm = { name ->
        onClose()
        container.inBackground(context, "Couldn't rename the $noun") { container.decks.rename(deck.id, name) }
    }, onDismiss = onClose)
}

/**
 * Moves [deck] to the other list. A deck becoming a binder loses its parts: asked first when
 * any of its cards are outside the main deck (counted in the database, not from a list that may
 * still be loading), done at once otherwise.
 */
@Composable
fun ChangeKindDialog(deck: DeckEntity, onClose: () -> Unit) {
    val context = LocalContext.current
    val container = rememberContainer()
    val to = if (deck.hasParts) DeckKind.BINDER else DeckKind.DECK
    val change: () -> Unit = {
        onClose()
        // The scanner's part pick mustn't come back with the deck from the binders.
        if (container.decks.target.value == deck.id) container.decks.setTargetBoard(Board.MAIN)
        container.inBackground(context, "Couldn't move ${deck.name}") { container.scans.setDeckKind(deck.id, to) }
    }
    // Null while counting; -1 when the count failed: asked anyway.
    val inParts by produceState<Int?>(null, deck.id) {
        value = if (deck.hasParts) bestEffort { container.decks.cardsInParts(deck.id) } ?: -1 else 0
    }
    val n = inParts ?: return
    if (n == 0) {
        LaunchedEffect(Unit) { change() }
        return
    }
    val joining = if (n > 0) "${count(n, "card")} from them ${if (n == 1) "joins" else "join"}" else "their cards join"
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Move ${deck.name} to Binders?") },
        text = { Text("A binder has no sideboard, maybe or commander: $joining the rest.") },
        confirmButton = { TextButton(onClick = change) { Text("Move") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
}

/**
 * The deck or binder [deckId] as stored; null for Unsorted and while it loads, never the row of
 * the one before when [deckId] changes (a card just moved into a binder still showed its deck's
 * part toggle).
 */
@Composable
fun rememberDeck(deckId: Long?): DeckEntity? {
    val container = rememberContainer()
    val flow = remember(deckId) { deckId?.let(container.decks::observe) ?: flowOf(null) }
    val deck by flow.collectAsStateWithLifecycle(initialValue = null)
    return deck?.takeIf { it.id == deckId }
}

/**
 * Calls [onGone] once the deck [deckId] is read and isn't there (deleted, here or elsewhere); never
 * for Unsorted (null). Not before it is read: a flow starts with null too, and a saved "seen" flag
 * met that start when the screen came back from one above it.
 */
@Composable
fun LeaveWhenDeckGone(deckId: Long?, onGone: () -> Unit) {
    if (deckId == null) return
    val container = rememberContainer()
    val flow = remember(deckId) { container.decks.observe(deckId).map { it != null } }
    val exists by flow.collectAsStateWithLifecycle(initialValue = null)
    LaunchedEffect(exists) { if (exists == false) onGone() }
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
        text = if (cards == 0) "The ${deck.deckKind.noun} is empty." else "Its ${count(cards, "card")} ${if (cards == 1) "is" else "are"} deleted with it.",
        confirm = "Delete",
        failure = "Couldn't delete the ${deck.deckKind.noun}",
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
        text = "Its ${count(cards, "card")} ${if (cards == 1) "is" else "are"} deleted, with ${if (cards == 1) "its photo" else "their photos"}.",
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
 * Picks a deck or a binder: Unsorted, one of the decks or binders, or a new one named here
 * ([onNewDeck] gets the name and what it is). [anchor] draws what opens it, given the current
 * one's name (null while the decks load) and the opener. [onOpenChange] tells when the menu or
 * the name dialog is up; [onDecksLoaded] gets each list read (a caller can drop a deck id that
 * is gone).
 */
@Composable
fun DeckPicker(
    current: Long?,
    onPick: (Long?) -> Unit,
    onNewDeck: (String, DeckKind) -> Unit,
    onOpenChange: (Boolean) -> Unit = {},
    onDecksLoaded: (List<DeckEntity>) -> Unit = {},
    anchor: @Composable (name: String?, open: () -> Unit) -> Unit,
) {
    val container = rememberContainer()
    val decksFlow = remember { container.decks.observeAll() }
    val decks by decksFlow.collectAsStateWithLifecycle(initialValue = null)
    var menu by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf<DeckKind?>(null) }
    val open = menu || naming != null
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
            onNewDeck = { menu = false; naming = it },
            onDismiss = { menu = false },
        )
    }
    naming?.let { kind ->
        DeckNameDialog("New ${kind.noun}", "", "Create", onConfirm = { naming = null; onNewDeck(it, kind) }, onDismiss = { naming = null })
    }
}

/** Unsorted, the decks, the binders under their label, and "New deck…", "New binder…"; [onPick] gets null for Unsorted. */
@Composable
private fun DeckMenu(
    expanded: Boolean,
    decks: List<DeckEntity>,
    current: Long?,
    onPick: (Long?) -> Unit,
    onNewDeck: (DeckKind) -> Unit,
    onDismiss: () -> Unit,
) {
    val (deckRows, binders) = decks.partition { it.hasParts }
    val pick = @Composable { deck: DeckEntity ->
        DropdownMenuItem(text = { Text(mark(deck.name, current == deck.id)) }, onClick = { onPick(deck.id) })
    }
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(text = { Text(mark("Unsorted", current == null)) }, onClick = { onPick(null) })
        deckRows.forEach { pick(it) }
        if (binders.isNotEmpty()) {
            HorizontalDivider()
            Text(
                DeckKind.BINDER.plural,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
            binders.forEach { pick(it) }
        }
        HorizontalDivider()
        DeckKind.entries.forEach { kind -> DropdownMenuItem(text = { Text("New ${kind.noun}…") }, onClick = { onNewDeck(kind) }) }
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

/** − [copies] +: how many of the card one scan stands for (a binder pocket can hold several). [onStep] gets -1 or 1. */
@Composable
fun CopiesStepper(copies: Int, onStep: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onStep(-1) }, enabled = copies > 1) { Icon(Icons.Default.Remove, contentDescription = "One copy less") }
        Text("$copies", style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, modifier = Modifier.widthIn(min = 28.dp))
        IconButton(onClick = { onStep(1) }, enabled = copies < MAX_COPIES) { Icon(Icons.Default.Add, contentDescription = "One copy more") }
    }
}

/**
 * [shown], or true once it was for [key]: outside a binder the copies control shows while a scan
 * has several, and stepping it down to one mustn't take the control from under the finger.
 */
@Composable
fun rememberCopiesShown(shown: Boolean, key: Any?): Boolean {
    var was by remember(key) { mutableStateOf(false) }
    LaunchedEffect(key, shown) { if (shown) was = true }
    return shown || was
}

/**
 * A list's search: [open] while its field shows, [text] what is typed. Closing it clears the
 * text: a filter nobody can see mustn't keep hiding rows.
 */
@Stable
class ListSearch(initiallyOpen: Boolean, initialText: String, openedHere: Boolean) {
    var open by mutableStateOf(initiallyOpen)
        private set
    var text by mutableStateOf(initialText)

    /**
     * Back closes the search only when the user opened it on this screen: a deck opened with the
     * decks list's search goes back to that list at once.
     */
    var closesOnBack by mutableStateOf(openedHere)
        private set

    val query: SearchQuery by derivedStateOf { SearchQuery(text) }

    /** The field gets the keyboard when opened by the user, not when a screen opens with a search. */
    internal var focus by mutableStateOf(false)

    fun show() {
        open = true
        focus = true
        closesOnBack = true
    }

    fun close() {
        open = false
        text = ""
    }

    companion object {
        val Saver = listSaver<ListSearch, Any>(
            save = { listOf(it.open, it.text, it.closesOnBack) },
            restore = { ListSearch(it[0] as Boolean, it[1] as String, it[2] as Boolean) },
        )
    }
}

/** A list's search, open with [initial] when given (a deck opened from the decks list's search). */
@Composable
fun rememberListSearch(initial: String? = null): ListSearch =
    rememberSaveable(saver = ListSearch.Saver) { ListSearch(!initial.isNullOrEmpty(), initial.orEmpty(), openedHere = false) }

/**
 * Above a list: the sort chips when [sortable], then [extra] (a deck's Problems only), the search
 * toggle at the end, and while searching the field under them ([hint] says what it finds). Back
 * closes a search opened here before the screen.
 */
@Composable
fun ListBar(
    sort: DeckSort,
    onSort: (SortKey) -> Unit,
    sortable: Boolean,
    search: ListSearch,
    hint: String,
    extra: (@Composable () -> Unit)? = null,
) {
    Column {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (sortable) SortChips(sort, onSort)
            extra?.invoke()
            Spacer(Modifier.weight(1f))
            IconToggleButton(checked = search.open, onCheckedChange = { if (it) search.show() else search.close() }) {
                // Not the magnifier: a deck's top bar has that for Add by name.
                Icon(Icons.Default.FilterList, contentDescription = if (search.open) "Close search" else "Search")
            }
        }
        if (search.open) {
            BackHandler(enabled = search.closesOnBack) { search.close() }
            SearchField(search, hint)
        }
    }
}

@Composable
private fun SearchField(search: ListSearch, hint: String) {
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        if (search.focus) {
            search.focus = false
            focusRequester.requestFocus()
        }
    }
    OutlinedTextField(
        value = search.text,
        onValueChange = { search.text = it },
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp).focusRequester(focusRequester),
        placeholder = { Text(hint) },
        leadingIcon = { Icon(Icons.Default.FilterList, contentDescription = null) },
        trailingIcon = { IconButton(onClick = search::close) { Icon(Icons.Default.Close, contentDescription = "Close search") } },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
    )
}

/** [text] with [marks] (where a search matched it) stood out like a highlighter's. */
@Composable
fun marked(text: String, marks: List<IntRange>): AnnotatedString {
    val style = SpanStyle(
        background = MaterialTheme.colorScheme.tertiaryContainer,
        color = MaterialTheme.colorScheme.onTertiaryContainer,
        fontWeight = FontWeight.Bold,
    )
    return buildAnnotatedString {
        append(text)
        marks.forEach { addStyle(style, it.first, it.last + 1) }
    }
}

/** Added / Name / Price; the current one shows its direction, and tapping it again flips that. */
@Composable
private fun SortChips(sort: DeckSort, onTap: (SortKey) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
 * the top too. [of] tells lists on one screen apart (the decks list's decks and binders).
 */
@Composable
fun rememberOrderListState(order: DeckSort, of: Any? = null): LazyListState =
    rememberSaveable(order, of, saver = LazyListState.Saver, key = "list of $of in $order") { LazyListState() }

