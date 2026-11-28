package com.hawwwran.mtgscanner.ui.decks

import android.database.sqlite.SQLiteException
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.hawwwran.mtgscanner.data.Board
import com.hawwwran.mtgscanner.data.CardProblem
import com.hawwwran.mtgscanner.data.DeckChecks
import com.hawwwran.mtgscanner.data.Finish
import com.hawwwran.mtgscanner.data.Format
import com.hawwwran.mtgscanner.data.PriceTotals
import com.hawwwran.mtgscanner.data.bestEffort
import com.hawwwran.mtgscanner.data.db.DeckEntity
import com.hawwwran.mtgscanner.data.db.ScanEntity
import com.hawwwran.mtgscanner.data.methodEnum
import com.hawwwran.mtgscanner.data.priceNote
import com.hawwwran.mtgscanner.data.sortScans
import com.hawwwran.mtgscanner.data.stored
import com.hawwwran.mtgscanner.ui.count
import com.hawwwran.mtgscanner.ui.formatOldestPrice
import com.hawwwran.mtgscanner.ui.formatPriceAge
import com.hawwwran.mtgscanner.ui.inBackground
import com.hawwwran.mtgscanner.ui.rememberContainer
import com.hawwwran.mtgscanner.ui.rememberNow
import com.hawwwran.mtgscanner.ui.search.AddByNameDialog
import com.hawwwran.mtgscanner.ui.withCopies
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/**
 * The cards of one deck or binder ([deckId] null = Unsorted, scans in neither), one row per
 * physical card (or a binder pocket's copies of one), in the order the sort bar picks; the search
 * keeps the cards whose name matches ([search] open with that text). A deck is checked against
 * every format whenever it is shown (`docs/plans/legality.md`): its own format's result under the
 * title, the cards breaking it marked. A card swiped away is deleted with an Undo offer.
 * [onScanInto] opens the scanner with this deck as the target, [onTakeCover] the camera for its
 * cover, [onValueHistory] its value over time.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeckScreen(
    deckId: Long?,
    search: String?,
    onBack: () -> Unit,
    onOpenScan: (Long) -> Unit,
    onScanInto: () -> Unit,
    onTakeCover: () -> Unit,
    onValueHistory: () -> Unit,
) {
    val context = LocalContext.current
    val container = rememberContainer()
    val decks = container.decks
    val deckFlow = remember(deckId) { deckId?.let { decks.observe(it) } ?: flowOf(null) }
    val deck: DeckEntity? by deckFlow.collectAsStateWithLifecycle(initialValue = null)
    // The deck gone (deleted here or elsewhere): back to the list. The delete dialog can't do
    // this itself, it closes first.
    LeaveWhenDeckGone(deckId, onBack)
    val scansFlow = remember(deckId) { decks.observeScans(deckId) }
    // Null until the first read, so the empty state doesn't flash.
    val loaded by scansFlow.collectAsStateWithLifecycle(initialValue = null)
    val sort by decks.sort.collectAsStateWithLifecycle()
    val pricing by container.pricing.collectAsStateWithLifecycle()
    val scans = remember(loaded, sort, pricing) { sortScans(loaded.orEmpty(), sort, pricing::of) }
    val totals = remember(scans, pricing) { PriceTotals(scans, pricing::of) }
    val tokens = remember(scans) { scans.filter { it.board == Board.TOKENS.name }.sumOf { it.copies } }
    val cardSearch = rememberListSearch(search)
    val query = cardSearch.query
    // Binders and Unsorted have no format.
    val isDeck = deck?.hasParts == true
    val checks by produceState<DeckChecks?>(null, loaded, isDeck) {
        value = loaded?.takeIf { isDeck }?.let { container.cardRules.check(it) }
    }
    val format = Format.of(deck?.format)
    val check = format?.let { checks?.results?.get(it) }
    val problems = check?.marks.orEmpty()
    var problemsOnly by rememberSaveable { mutableStateOf(false) }
    // Off by itself once nothing is marked any more.
    val onlyProblems = problemsOnly && problems.isNotEmpty()
    // Indices into scans (totals keeps its prices by the same index), each with where its name matched.
    val shown = remember(scans, query, onlyProblems, problems) {
        scans.indices.mapNotNull { i -> if (onlyProblems && scans[i].id !in problems) null else query.match(scans[i].name)?.let { i to it } }
    }
    // What the decks list shows for the deck: this check, kept.
    LaunchedEffect(check) {
        val d = deck ?: return@LaunchedEffect
        if (check != null && d.formatProblems != check.stored) bestEffort { decks.setFormatCheck(d.id, check) }
    }
    val now by rememberNow()
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var refreshing by remember { mutableStateOf(false) }
    var addingByName by remember { mutableStateOf(false) }
    val files = rememberDeckFiles()

    /**
     * A swiped-away card goes to Recently deleted at once, with an Undo offer at the bottom (the
     * bin in Settings restores it later). False when it couldn't be deleted.
     */
    suspend fun deleteWithUndo(scan: ScanEntity): Boolean {
        val removed = try {
            container.scans.remove(scan.id)
        } catch (e: SQLiteException) {
            Toast.makeText(context, "Couldn't delete: ${e.message}", Toast.LENGTH_LONG).show()
            null
        } ?: return false
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val result = snackbar.showSnackbar("Deleted ${removed.name}", actionLabel = "Undo", duration = SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed) {
                container.inBackground(context, "Couldn't restore ${removed.name}") { container.scans.restore(removed) }
            }
        }
        return true
    }

    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var emptying by remember { mutableStateOf(false) }
    var changingKind by remember { mutableStateOf(false) }
    var pickingFormat by remember { mutableStateOf(false) }
    val noun = deck?.deckKind?.noun ?: "deck"

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Column(Modifier.clickable(enabled = deck != null) { renaming = true }) {
                            Text(if (deckId == null) "Unsorted" else deck?.name.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (loaded != null) {
                                Text(
                                    // Tokens are no deck card: counted apart.
                                    "${count(totals.cards - tokens, "card")}${if (tokens > 0) " + ${count(tokens, "token")}" else ""} · ${pricing.format(totals.total)}" +
                                        (if (totals.unpriced > 0) " (+${totals.unpriced} without a price)" else "") +
                                        (totals.oldestPricesAt?.let { " · ${formatOldestPrice(it, now)}" } ?: "") +
                                        // Last: the rows say it too, the price age nowhere else here.
                                        (if (totals.outOfTotal > 0) " · ${totals.outOfTotal} not in total" else ""),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                    },
                    actions = {
                        if (refreshing) {
                            CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), strokeWidth = 2.dp)
                        } else {
                            IconButton(onClick = {
                                refreshing = true
                                val ids = scans.map { it.scryfallId }
                                val done = container.inBackground(context, "Couldn't refresh prices") { container.scans.refreshPrices(ids) }
                                scope.launch {
                                    val n = done.await()
                                    refreshing = false
                                    if (n != null) snackbar.showSnackbar("${if (isDeck) "Prices and legality" else "Prices"} updated (${count(n, "printing")})")
                                }
                            }, enabled = scans.isNotEmpty()) {
                                Icon(Icons.Default.Refresh, contentDescription = if (isDeck) "Refresh prices and legality" else "Refresh prices")
                            }
                        }
                        IconButton(onClick = { addingByName = true }) { Icon(Icons.Default.Search, contentDescription = "Add by name") }
                        IconButton(onClick = onScanInto) { Icon(Icons.Default.CameraAlt, contentDescription = "Scan into this $noun") }
                        if (deckId == null) {
                            DeckMenuButton(
                                null,
                                deckName(null),
                                files,
                                onEmpty = { emptying = true }.takeIf { scans.isNotEmpty() },
                                onValueHistory = onValueHistory,
                            )
                        } else {
                            // Once the deck is read: its name goes into file names and messages.
                            deck?.let { d ->
                                DeckMenuButton(
                                    d.id,
                                    d.name,
                                    files,
                                    d.inTotal,
                                    onRename = { renaming = true },
                                    onDelete = { deleting = true },
                                    hasCover = d.coverPath != null,
                                    onTakeCover = onTakeCover,
                                    kind = d.deckKind,
                                    onChangeKind = { changingKind = true },
                                    onValueHistory = onValueHistory,
                                )
                            }
                        }
                    },
                )
                if (isDeck) FormatBar(format, checks, onOpen = { pickingFormat = true })
                if (scans.size > 1 || cardSearch.open || problems.isNotEmpty()) {
                    ListBar(
                        sort,
                        onSort = { decks.setSort(sort.tapped(it)) },
                        sortable = scans.size > 1,
                        search = cardSearch,
                        hint = "Card name",
                        extra = if (problems.isNotEmpty()) {
                            { ProblemsChip(problems.size, onlyProblems, onToggle = { problemsOnly = !onlyProblems }) }
                        } else {
                            null
                        },
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (loaded == null) return@Scaffold
        if (shown.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text(if (scans.isEmpty()) "No cards here yet" else "No card matches “${cardSearch.text.trim()}”")
            }
        } else {
            // A new search starts at the top, as a new order does.
            val listState = rememberOrderListState(sort, of = query)
            // A deck lists its parts apart, each in the chosen order; Unsorted and binders have none.
            val hasParts = deck?.hasParts == true
            val parts = remember(shown) { shown.groupBy { Board.of(scans[it.first].board) } }
            // The search's keyboard mustn't hide the last rows.
            LazyColumn(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(), state = listState) {
                for (board in Board.entries) {
                    val rows = parts[board] ?: continue
                    if (hasParts) {
                        item(key = "part-${board.name}") {
                            val total = totals.totalOf(rows.map { it.first })
                            PartHeader(board, rows.sumOf { (i, _) -> scans[i].copies }, pricing.format(total))
                        }
                    }
                    items(rows, key = { scans[it.first].id }) { (i, marks) ->
                        val scan = scans[i]
                        SwipeToDelete(onDelete = { deleteWithUndo(scan) }) {
                            ScanRow(
                                scan,
                                marks,
                                problems[scan.id].orEmpty(),
                                totals.owned[i],
                                totals.prices[i]?.let(pricing::format),
                                now,
                                onClick = { onOpenScan(scan.id) },
                            )
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }

    if (addingByName) AddByNameDialog(deckId, onDismiss = { addingByName = false })
    val current = deck
    if (renaming && current != null) RenameDeckDialog(current, onClose = { renaming = false })
    if (deleting && current != null) DeleteDeckDialog(current, totals.cards, onClose = { deleting = false }, onDeleted = onBack)
    if (emptying) EmptyUnsortedDialog(totals.cards, onClose = { emptying = false })
    if (changingKind && current != null) {
        ChangeKindDialog(current, onClose = { changingKind = false })
    }
    if (pickingFormat && current != null) {
        FormatSheet(format, checks, now, onPick = { picked ->
            pickingFormat = false
            container.inBackground(context, "Couldn't set the format") { decks.setFormat(current.id, picked) }
        }, onDismiss = { pickingFormat = false })
    }
}

@Composable
private fun ScanRow(
    scan: ScanEntity,
    marks: List<IntRange>,
    problems: List<CardProblem>,
    finish: Finish,
    price: String?,
    now: Long,
    onClick: () -> Unit,
) {
    val crops = rememberContainer().crops
    // The card cut out of the photo, made while the row is shown and kept; the photo meanwhile.
    // None for a card added by name.
    val hasPhoto = scan.hasPhoto
    val made = remember(scan.photoPath, scan.name) { if (hasPhoto) crops.existing(scan) else null }
    val crop by produceState(made, scan.photoPath, scan.name) { if (hasPhoto) value = crops.cropWhileShown(scan) }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (hasPhoto) {
            AsyncImage(
                model = crop ?: File(scan.photoPath),
                contentDescription = null,
                contentScale = if (crop != null) ContentScale.Fit else ContentScale.Crop,
                modifier = Modifier.size(48.dp, 64.dp).clip(RoundedCornerShape(4.dp)),
            )
        } else {
            Spacer(Modifier.size(48.dp, 64.dp))
        }
        AsyncImage(
            model = scan.imageUrl,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier.size(48.dp, 64.dp),
        )
        Column(Modifier.weight(1f)) {
            val name = withCopies(scan.name, scan.copies)
            // The marks are the name's: shifted past a "3× " in front of it.
            val shift = name.length - scan.name.length
            Text(
                marked(name, marks.map { it.first + shift..it.last + shift }),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                listOfNotNull("${scan.setCode.uppercase()} #${scan.collectorNumber}", scan.lang.uppercase(), scan.rarity, finish.tag)
                    .joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
            )
            val method = scan.methodEnum
            when {
                method?.exactPrinting == true -> Unit
                method?.byPicture == true ->
                    Text("Printing matched by picture", style = MaterialTheme.typography.bodySmall)
                else -> Text("Printing unverified", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            if (problems.isNotEmpty()) {
                Text(
                    problems.joinToString(" · ") { it.text },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            // Left out of the sums: greyed, as a deck left out of the total is in the decks list.
            Text(
                price ?: "–",
                style = MaterialTheme.typography.titleSmall,
                color = if (scan.inTotal) Color.Unspecified else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                listOfNotNull(
                    "not in total".takeUnless { scan.inTotal },
                    "each".takeIf { scan.copies > 1 && price != null },
                    formatPriceAge(scan.pricesAt, now),
                    scan.priceNote?.takeIf { price != null },
                ).joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private const val SWIPE_TO_DELETE = 0.4f

@Composable
private fun PartHeader(board: Board, cards: Int, total: String) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "${board.title} · ${count(cards, "card")}",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
        )
        Text(total, style = MaterialTheme.typography.labelLarge)
    }
}


/**
 * Swiped from right to left past [SWIPE_TO_DELETE] of its width, [content] uncovers red with a
 * trash icon; [onDelete] false puts it back. One way and that far, however fast: the default
 * (either way, 56 dp, or any quick flick) deleted a card when a scroll drifted sideways.
 */
@Suppress("DEPRECATION") // the constructor taking confirmValueChange: the only way to veto a flick
@Composable
private fun SwipeToDelete(onDelete: suspend () -> Boolean, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    var width by remember { mutableFloatStateOf(0f) }
    // Not rememberSwipeToDismissBoxState: that one is saved per list key, so a row brought back
    // by Undo (same id) came back swiped and was deleted again at once.
    val state = remember {
        lateinit var swipe: SwipeToDismissBoxState
        swipe = SwipeToDismissBoxState(
            SwipeToDismissBoxValue.Settled,
            density,
            // A flick fast enough dismisses at any distance: only how far it went counts here.
            confirmValueChange = { target ->
                target == SwipeToDismissBoxValue.Settled || abs(swipe.requireOffset()) >= width * SWIPE_TO_DELETE
            },
            positionalThreshold = { total -> total * SWIPE_TO_DELETE },
        )
        swipe
    }
    val scope = rememberCoroutineScope()
    SwipeToDismissBox(
        state = state,
        modifier = Modifier.onSizeChanged { width = it.width.toFloat() },
        backgroundContent = {
            val direction = state.dismissDirection
            if (direction != SwipeToDismissBoxValue.Settled) {
                Box(
                    Modifier.fillMaxSize().background(MaterialTheme.colorScheme.error).padding(horizontal = 24.dp),
                    contentAlignment = if (direction == SwipeToDismissBoxValue.EndToStart) Alignment.CenterEnd else Alignment.CenterStart,
                ) {
                    Icon(Icons.Default.Delete, contentDescription = "Delete", tint = MaterialTheme.colorScheme.onError)
                }
            }
        },
        enableDismissFromStartToEnd = false,
        onDismiss = { scope.launch { if (!onDelete()) state.reset() } },
    ) {
        // Opaque, or the red would show through the row.
        Box(Modifier.background(MaterialTheme.colorScheme.background)) { content() }
    }
}

