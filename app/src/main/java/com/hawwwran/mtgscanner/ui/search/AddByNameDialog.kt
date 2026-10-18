package com.hawwwran.mtgscanner.ui.search

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.hawwwran.mtgscanner.data.Board
import com.hawwwran.mtgscanner.data.isIoOrDbFailure
import com.hawwwran.mtgscanner.data.scryfall.ScryfallCard
import com.hawwwran.mtgscanner.data.scryfall.ScryfallClient
import com.hawwwran.mtgscanner.ui.compare.CARD_ASPECT
import com.hawwwran.mtgscanner.ui.decks.BoardToggle
import com.hawwwran.mtgscanner.ui.decks.rememberDeck
import com.hawwwran.mtgscanner.ui.decks.deckName
import com.hawwwran.mtgscanner.ui.inBackground
import com.hawwwran.mtgscanner.ui.printing.CurrentPrinting
import com.hawwwran.mtgscanner.ui.printing.EditionSheet
import com.hawwwran.mtgscanner.ui.printing.SetIcon
import com.hawwwran.mtgscanner.ui.rememberContainer
import com.hawwwran.mtgscanner.ui.then
import com.hawwwran.mtgscanner.ui.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Adds a card by name, like picking among the likely cards: the typed text narrows the matching
 * cards (the catalog's names, as [com.hawwwran.mtgscanner.recognition.NameSearch] ranks them) to
 * tap; the picked card shows big, its printing chip opens the edition sheet, and Add puts it in
 * [deckId] (null = Unsorted) in the part the toggle beside the search sets, the scanner's part
 * too. The dialog stays for the next card.
 */
@Composable
fun AddByNameDialog(deckId: Long?, onDismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val container = rememberContainer()
    val catalog by container.catalog.catalog.collectAsStateWithLifecycle()
    val index by container.visual.index.collectAsStateWithLifecycle()
    val board by container.decks.targetBoard.collectAsStateWithLifecycle()
    val target = rememberDeck(deckId)
    val deck = if (deckId == null || target != null) deckName(target) else ""
    val hasParts = target?.hasParts == true
    var query by remember { mutableStateOf("") }
    val results by produceState(emptyList<String>(), query, catalog) {
        // A short pause first: a key pressed meanwhile cancels this search before it starts.
        if (query.isNotEmpty()) delay(SEARCH_PAUSE_MS)
        value = withContext(Dispatchers.Default) { catalog?.search?.find(query).orEmpty() }
    }
    var picked by remember { mutableStateOf<String?>(null) }
    var printing by remember { mutableStateOf<ScryfallCard?>(null) }
    // The user chose the printing in the edition sheet; until then it is Scryfall's default.
    var printingPicked by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }

    // Down to one card: that's the one (also when a keystroke leaves the same one).
    LaunchedEffect(results, query) { if (picked == null) results.singleOrNull()?.let { picked = it } }
    // The picked card's printing to start from: Scryfall's for its name.
    LaunchedEffect(picked) {
        printing = null
        printingPicked = false
        loading = false
        val name = picked ?: return@LaunchedEffect
        loading = true
        try {
            printing = container.scryfall.cardByName(name, null)
        } catch (e: Exception) {
            if (!e.isIoOrDbFailure()) throw e
            toast(context, "Couldn't look $name up: ${e.message}")
        } finally {
            loading = false
        }
    }
    LaunchedEffect(Unit) { focus.requestFocus() }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close") }
                    Text("Add to $deck", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = {
                            query = it
                            picked = null
                        },
                        singleLine = true,
                        placeholder = { Text("Card name") },
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                IconButton(onClick = {
                                    query = ""
                                    picked = null
                                }) { Icon(Icons.Default.Clear, contentDescription = "Clear") }
                            }
                        },
                        modifier = Modifier.weight(1f).focusRequester(focus),
                    )
                    if (hasParts) BoardToggle(board, container.decks::setTargetBoard, Modifier.width(196.dp))
                }
                Matches(results, picked, catalogReady = catalog != null, query = query, imageOf = { index?.anyPrintingOf(it) }) { picked = it }
                Box(Modifier.weight(1f).fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                    val shown = printing
                    when {
                        shown != null -> AsyncImage(
                            model = shown.largeImageUrl,
                            contentDescription = shown.name,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.aspectRatio(CARD_ASPECT).clip(RoundedCornerShape(12.dp)),
                        )
                        loading -> CircularProgressIndicator()
                        else -> Text(
                            if (query.isEmpty()) "Type a card's name" else "Pick the card",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    printing?.let { p ->
                        AssistChip(
                            onClick = { editing = true },
                            label = { Text("${p.set.uppercase()} #${p.collectorNumber} ▾", maxLines = 1) },
                            leadingIcon = { SetIcon(p.set, p.rarity) },
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Button(onClick = {
                        val card = printing ?: return@Button
                        // A deck not read yet keeps the part picked; ScanRepository makes a binder's main.
                        val part = if (deckId == null || target?.hasParts == false) Board.MAIN else board
                        val chosen = printingPicked
                        container.inBackground(context, "Couldn't add ${card.name}") { container.scans.addByName(card, chosen, deckId, part) }
                            .then(container) {
                                toast(context, "Added ${card.name}" + if (hasParts) " to ${part.title.lowercase()}" else "")
                            }
                        query = ""
                        picked = null
                        focus.requestFocus()
                    }, enabled = printing != null) { Text("Add") }
                }
            }
        }
    }
    val current = printing
    if (editing && current != null) {
        EditionSheet(
            CurrentPrinting(current.id, current.name, current.set, current.collectorNumber, settled = printingPicked),
            onPick = { card ->
                printing = card
                printingPicked = true
                editing = false
            },
            onDismiss = { editing = false },
        )
    }
}

/** The cards the text matches, narrowing as it is typed; [imageOf] gives a printing id to show one by. */
@Composable
private fun Matches(names: List<String>, picked: String?, catalogReady: Boolean, query: String, imageOf: (String) -> String?, onPick: (String) -> Unit) {
    when {
        !catalogReady -> Note("The card list isn't loaded yet (offline?)")
        query.isNotEmpty() && names.isEmpty() -> Note("No card is called that")
        else -> LazyRow(
            Modifier.fillMaxWidth().height(140.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(names, key = { it }) { name ->
                val shape = RoundedCornerShape(4.dp)
                Column(Modifier.width(72.dp).clickable { onPick(name) }, horizontalAlignment = Alignment.CenterHorizontally) {
                    AsyncImage(
                        model = imageOf(name)?.let { ScryfallClient.imageUrl(it) },
                        contentDescription = name,
                        modifier = Modifier.size(64.dp, 89.dp).clip(shape)
                            .then(if (name == picked) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, shape) else Modifier),
                    )
                    Text(name, style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

private const val SEARCH_PAUSE_MS = 150L

@Composable
private fun Note(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
    )
}
