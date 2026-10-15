package com.hawwwran.mtgscanner.ui.detail

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.hawwwran.mtgscanner.data.Finish
import com.hawwwran.mtgscanner.data.db.ScanEntity
import com.hawwwran.mtgscanner.data.methodEnum
import com.hawwwran.mtgscanner.data.scryfall.ScryfallCard
import com.hawwwran.mtgscanner.data.scryfall.ScryfallClient
import com.hawwwran.mtgscanner.recognition.Method
import com.hawwwran.mtgscanner.ui.formatEur
import com.hawwwran.mtgscanner.ui.decks.DeckPicker
import com.hawwwran.mtgscanner.ui.inBackground
import com.hawwwran.mtgscanner.ui.rememberContainer
import com.hawwwran.mtgscanner.ui.rememberIsShown
import com.hawwwran.mtgscanner.ui.rememberNow
import com.hawwwran.mtgscanner.ui.formatPriceAge
import com.hawwwran.mtgscanner.ui.formatUsd
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import java.io.File
import java.io.IOException
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScanDetailScreen(id: Long, onBack: () -> Unit) {
    val context = LocalContext.current
    val container = rememberContainer()
    val repo = container.scans
    val scanFlow = remember(id) { repo.observe(id) }
    val scan by scanFlow.collectAsStateWithLifecycle(initialValue = null)
    val scope = rememberCoroutineScope()
    var confirmDelete by remember { mutableStateOf(false) }
    val isShown = rememberIsShown()
    var pickPrinting by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var zoomed by remember { mutableStateOf<Any?>(null) }
    val uriHandler = LocalUriHandler.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(scan?.name ?: "") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
                actions = {
                    scan?.let { s ->
                        IconButton(onClick = { uriHandler.openUri("https://scryfall.com/card/${s.setCode}/${s.collectorNumber}") }) {
                            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "Open on Scryfall")
                        }
                    }
                    IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Default.Delete, contentDescription = "Delete") }
                },
            )
        },
    ) { padding ->
        val s = scan ?: return@Scaffold
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LabeledImage("Your scan", File(s.photoPath), Modifier.weight(1f)) { zoomed = File(s.photoPath) }
                LabeledImage("Scryfall", s.imageUrl, Modifier.weight(1f)) { zoomed = s.imageUrl }
            }
            val owned = s.finish
            val options = s.finishOptions
            Details(s, owned, options)
            if (options.size > 1) {
                FinishPicker(options, owned, enabled = !saving) { finish ->
                    val appContext = context.applicationContext
                    repo.pickFinish(id, finish) { e ->
                        container.appScope.launch(Dispatchers.Main) {
                            Toast.makeText(appContext, "Couldn't save: ${e.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { pickPrinting = true }, enabled = !saving) { Text(if (saving) "Saving printing..." else "Change printing") }
                RefreshPriceButton(s.scryfallId)
            }
            DeckButton(s)
            Text("OCR text", style = MaterialTheme.typography.titleSmall)
            Text(s.ocrText.ifBlank { "(none)" }, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
    }

    zoomed?.let { model ->
        Dialog(onDismissRequest = { zoomed = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Box(Modifier.fillMaxSize().background(Color.Black).clickable { zoomed = null }) {
                AsyncImage(model = model, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            }
        }
    }

    if (pickPrinting) {
        scan?.let { s ->
            PrintingPicker(
                scan = s,
                scryfall = container.scryfall,
                onPick = { card ->
                    pickPrinting = false
                    saving = true
                    val appContext = context.applicationContext
                    // App scope: leaving the screen mustn't drop the pick halfway (language lookup).
                    container.appScope.launch {
                        try {
                            repo.changePrinting(id) { container.scryfall.inLanguage(card, s.lang) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // Deliberately wide, like the list loader: any failure means the pick didn't stick.
                            withContext(Dispatchers.Main) {
                                Toast.makeText(appContext, "Couldn't change the printing: ${e.message}", Toast.LENGTH_LONG).show()
                            }
                        } finally {
                            saving = false
                        }
                    }
                },
                onDismiss = { pickPrinting = false },
            )
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this scan?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    val done = container.inBackground(context, "Couldn't delete the scan") { repo.delete(id) }
                    scope.launch { if (done.await() != null && isShown()) onBack() }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun LabeledImage(label: String, model: Any?, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        AsyncImage(
            model = model,
            contentDescription = label,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxWidth().height(260.dp).clickable(onClick = onClick),
        )
    }
}

@Composable
private fun Details(s: ScanEntity, owned: Finish, options: List<Finish>) {
    val now by rememberNow()
    val method = when (s.method) {
        Method.COLLECTOR_LINE.name -> "Bottom line (exact printing)"
        Method.SET_AND_NAME.name -> "Title + set code (number not read)"
        Method.TITLE_OVER_NUMBER.name -> "Title + set code (the number read didn't match)"
        Method.TITLE_AND_NUMBER.name -> "Title + number by the copyright (exact printing)"
        Method.TITLE_AND_DETAILS.name -> "Title + small print (most likely printing)"
        Method.TITLE_AND_IMAGE.name -> "Title + picture (printing by image match)"
        Method.IMAGE.name -> "Picture only (no readable text)"
        Method.MANUAL.name -> "Printing chosen by hand"
        else -> "Title only (printing may differ)"
    }
    val finish = owned.label.replaceFirstChar { it.uppercase() } + when {
        options.size == 1 -> " (the only finish printed)"
        s.finishByHand == owned.name -> " (chosen by hand)"
        owned != Finish.NONFOIL && s.starRead -> " (★ on the bottom line)"
        else -> ""
    }
    val titleCheck = when (s.nameAgrees) {
        true -> "matches"
        false -> "DIFFERS: check the match"
        null -> "title not read"
    }
    val rows = listOf(
        "Set" to "${s.setName} (${s.setCode.uppercase()}) #${s.collectorNumber}",
        "Language / rarity" to "${s.lang.uppercase()} · ${s.rarity}",
        "Finish" to finish,
        "Cardmarket" to prices(owned, s.pricesEur, ::formatEur),
        "TCGplayer" to prices(owned, s.pricesUsd, ::formatUsd),
        "Prices fetched" to formatPriceAge(s.pricesAt, now),
        "Recognised via" to method,
        "Title check" to titleCheck,
        "Scanned" to "${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(s.createdAt))} · ${s.source.lowercase()}",
    )
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        rows.forEach { (label, value) ->
            Row {
                Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.4f))
                Text(value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(0.6f))
            }
        }
    }
}

private sealed interface PrintingList {
    data object Loading : PrintingList
    data class Loaded(val cards: List<ScryfallCard>, val complete: Boolean) : PrintingList
    data class Failed(val message: String) : PrintingList
}

/**
 * The card's paper printings to pick from, oldest first, the current one marked. Loaded from
 * Scryfall when opened. The picture can't tell printings Scryfall shows with the same scan
 * apart (Alpha vs Beta), so the user picks. The list is English printings; the scan's
 * language is kept when the user picks (see [inLanguage]).
 */
@Composable
private fun PrintingPicker(scan: ScanEntity, scryfall: ScryfallClient, onPick: (ScryfallCard) -> Unit, onDismiss: () -> Unit) {
    val list by produceState<PrintingList>(PrintingList.Loading, scan.scryfallId) {
        value = try {
            // Reversible cards have no oracle id of their own; their face's name finds the card's.
            val oracleId = scryfall.cardById(scan.scryfallId)?.oracleId
                ?: scryfall.cardByName(scan.name.substringBefore(" // "), null)?.oracleId
            if (oracleId == null) {
                PrintingList.Failed("Card not found on Scryfall")
            } else {
                val printings = scryfall.printings(oracleId)
                // Too many to list them all (basic lands): the newest too, the likeliest in hand.
                val cards = if (printings.complete) printings.cards else printings.cards + newestOrNone(scryfall, oracleId)
                // Pages fetched one by one can repeat a printing if Scryfall's index shifts.
                PrintingList.Loaded(cards.distinctBy { it.id }.sortedBy { it.releasedAt.orEmpty() }, printings.complete)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Deliberately wide: network, payload and lookup failures all just mean no list.
            PrintingList.Failed(e.message ?: e.javaClass.simpleName)
        }
    }
    val isCurrent = { card: ScryfallCard -> card.set == scan.setCode && card.collectorNumber == scan.collectorNumber }
    val currentIsExact = scan.methodEnum?.exactPrinting == true
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Printing of ${scan.name}") },
        text = {
            when (val l = list) {
                PrintingList.Loading -> CircularProgressIndicator()
                is PrintingList.Failed -> Text("Couldn't load printings: ${l.message}")
                is PrintingList.Loaded -> if (l.cards.isEmpty()) {
                    Text("No paper printings found.")
                } else {
                    Column {
                        if (!l.complete) {
                            Text("Not every printing could be listed.", style = MaterialTheme.typography.bodySmall)
                        }
                        val listState = rememberLazyListState(initialFirstVisibleItemIndex = l.cards.indexOfFirst(isCurrent).coerceAtLeast(0))
                        LazyColumn(Modifier.heightIn(max = 480.dp), state = listState) {
                            items(l.cards, key = { it.id }) { card ->
                                val current = isCurrent(card)
                                // Tapping a guessed current printing confirms it; one read off the card needs no confirming.
                                PrintingRow(card, current) { if (current && currentIsExact) onDismiss() else onPick(card) }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Best effort: without the newest printings the oldest ones still list. */
private suspend fun newestOrNone(scryfall: ScryfallClient, oracleId: String): List<ScryfallCard> = try {
    scryfall.newestPrintings(oracleId)
} catch (e: IOException) {
    emptyList()
} catch (e: SerializationException) {
    emptyList()
}

/** [card] in the scan's language when Scryfall has that printing in it, else as listed (also on failure). */
private suspend fun ScryfallClient.inLanguage(card: ScryfallCard, lang: String): ScryfallCard {
    if (lang == card.lang) return card
    return try {
        cardByCollector(card.set, card.collectorNumber, lang) ?: card
    } catch (e: IOException) {
        card
    } catch (e: SerializationException) {
        card
    }
}

@Composable
private fun PrintingRow(card: ScryfallCard, current: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick)
            .background(if (current) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .padding(vertical = 6.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AsyncImage(model = card.smallImageUrl, contentDescription = null, modifier = Modifier.width(48.dp).height(67.dp))
        Column(Modifier.weight(1f)) {
            Text("${card.setName} (${card.set.uppercase()})", style = MaterialTheme.typography.bodyMedium)
            Text(
                listOfNotNull("#${card.collectorNumber}", card.releasedAt?.take(4), card.rarity, "promo".takeIf { card.promo })
                    .joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/** Which deck the card is in; moves it, also into a deck made here. */
@Composable
private fun DeckButton(s: ScanEntity) {
    val context = LocalContext.current
    val container = rememberContainer()
    val scope = rememberCoroutineScope()
    DeckPicker(
        current = s.deckId,
        onPick = { deckId ->
            val moved = container.inBackground(context, "Couldn't move the card") { container.scans.moveToDeck(s.id, deckId) }
            scope.launch {
                if (moved.await() == false) Toast.makeText(context, "That deck was just deleted", Toast.LENGTH_LONG).show()
            }
        },
        onNewDeck = { name ->
            container.inBackground(context, "Couldn't create the deck") { container.scans.moveToDeck(s.id, container.decks.create(name)) }
        },
    ) { name, open ->
        OutlinedButton(onClick = open, enabled = name != null) { Text("Deck: ${name ?: "..."} ▾") }
    }
}

/** Today's price of the card's printing (every scan of it gets it); finishes if the screen closes. */
@Composable
private fun RefreshPriceButton(scryfallId: String) {
    val context = LocalContext.current
    val container = rememberContainer()
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    TextButton(onClick = {
        refreshing = true
        val done = container.inBackground(context, "Couldn't refresh the price") { container.scans.refreshPrices(listOf(scryfallId)) }
        scope.launch {
            done.await()
            refreshing = false
        }
    }, enabled = !refreshing) { Text(if (refreshing) "Refreshing..." else "Refresh price") }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FinishPicker(options: List<Finish>, owned: Finish, enabled: Boolean, onPick: (Finish) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { i, finish ->
            // Also when already shown: it then stands against a later star read or printing change.
            SegmentedButton(
                selected = owned == finish,
                onClick = { onPick(finish) },
                enabled = enabled,
                shape = SegmentedButtonDefaults.itemShape(i, options.size),
            ) { Text(finish.label.replaceFirstChar { it.uppercase() }) }
        }
    }
}

/** The owned finish's price first; the other finishes' for comparison. */
private fun prices(owned: Finish, byFinish: Map<Finish, Double?>, format: (Double) -> String): String {
    val mine = (byFinish[owned]?.let(format) ?: "–") + (owned.tag?.let { " ($it)" } ?: "")
    val others = byFinish.filterKeys { it != owned }.mapNotNull { (f, price) -> price?.let { "${f.label} ${format(it)}" } }
    return (listOf(mine) + others).joinToString(" · ")
}
