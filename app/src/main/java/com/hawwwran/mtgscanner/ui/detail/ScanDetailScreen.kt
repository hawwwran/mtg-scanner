package com.hawwwran.mtgscanner.ui.detail

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.hawwwran.mtgscanner.data.Board
import com.hawwwran.mtgscanner.data.DeckKind
import com.hawwwran.mtgscanner.data.Finish
import com.hawwwran.mtgscanner.data.Money
import com.hawwwran.mtgscanner.data.Pricing
import com.hawwwran.mtgscanner.data.ScanSource
import com.hawwwran.mtgscanner.data.TRASH_DAYS
import com.hawwwran.mtgscanner.data.db.ScanEntity
import com.hawwwran.mtgscanner.data.priceNote
import com.hawwwran.mtgscanner.data.scryfall.ScryfallCard
import com.hawwwran.mtgscanner.recognition.Method
import com.hawwwran.mtgscanner.ui.compare.ScanVsOriginalDialog
import com.hawwwran.mtgscanner.ui.decks.BoardToggle
import com.hawwwran.mtgscanner.ui.decks.CardLegality
import com.hawwwran.mtgscanner.ui.decks.CopiesStepper
import com.hawwwran.mtgscanner.ui.decks.DeckPicker
import com.hawwwran.mtgscanner.ui.decks.rememberCopiesShown
import com.hawwwran.mtgscanner.ui.decks.rememberDeck
import com.hawwwran.mtgscanner.ui.formatPriceAge
import com.hawwwran.mtgscanner.ui.history.CardPriceHistory
import com.hawwwran.mtgscanner.ui.inBackground
import com.hawwwran.mtgscanner.ui.printing.EditionSheet
import com.hawwwran.mtgscanner.ui.printing.LanguagePicker
import com.hawwwran.mtgscanner.ui.printing.changeLanguage
import com.hawwwran.mtgscanner.ui.printing.changePrinting
import com.hawwwran.mtgscanner.ui.printing.currentPrinting
import com.hawwwran.mtgscanner.ui.rememberContainer
import com.hawwwran.mtgscanner.ui.rememberIsShown
import com.hawwwran.mtgscanner.ui.rememberNow
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScanDetailScreen(id: Long, onBack: () -> Unit, onTakePhoto: () -> Unit) {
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
    var comparing by remember { mutableStateOf(false) }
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
                // The card cut out and straightened, as the comparison shows it; the photo until it's
                // made. A card added by name has none.
                if (s.hasPhoto) {
                    val made = remember(s.photoPath, s.name) { container.crops.existing(s) }
                    val crop by produceState(made, s.photoPath, s.name) { value = container.crops.cropOf(s) }
                    LabeledImage("Your scan", crop ?: File(s.photoPath), Modifier.weight(1f)) { comparing = true }
                }
                LabeledImage("Scryfall", s.imageUrl, Modifier.weight(1f)) { if (s.hasPhoto) comparing = true }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onTakePhoto) {
                    Icon(Icons.Default.CameraAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (s.hasPhoto) "Retake photo" else "Take photo")
                }
                LanguagePicker(s.lang, onPick = { container.changeLanguage(context, s, it) }) { open ->
                    OutlinedButton(onClick = open) { Text("Language: ${s.lang.uppercase()} ▾") }
                }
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
            val deck = rememberDeck(s.deckId)
            // A binder's pocket can hold several; elsewhere only a scan that has some (moved out of one).
            if (rememberCopiesShown(deck?.deckKind == DeckKind.BINDER || s.copies > 1, s.id)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Copies", style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.width(8.dp))
                    CopiesStepper(s.copies, onStep = { delta ->
                        container.inBackground(context, "Couldn't change the copies") { repo.addCopies(s.id, delta) }
                    })
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Count in the price total", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Off: its price is left out of the deck's and every total (a proxy)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = s.inTotal, onCheckedChange = {
                    container.inBackground(context, "Couldn't change the card") { repo.flipInTotal(s.id) }
                })
            }
            // Only here can a card be made a commander. A token's part is the deck's Tokens, set by itself.
            if (deck?.hasParts == true && Board.of(s.board) == Board.TOKENS) {
                Text("A token: in the deck's Tokens, no deck card", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (deck?.hasParts == true) {
                BoardToggle(Board.of(s.board), onPick = { board ->
                    container.inBackground(context, "Couldn't move the card") { repo.setBoard(s.id, board) }
                }, boards = Board.choosable)
                CardLegality(s, deck)
            }
            // Under the controls: it appears once read, and mustn't move them under the finger.
            CardPriceHistory(s)
            Text("OCR text", style = MaterialTheme.typography.titleSmall)
            Text(s.ocrText.ifBlank { "(none)" }, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
    }

    // The comparison's and the edition sheet's picks, saved in the background; "Change printing" waits.
    val pick = { s: ScanEntity, card: ScryfallCard ->
        saving = true
        val done = container.changePrinting(context, s, card)
        scope.launch {
            done.await()
            saving = false
        }
    }

    if (comparing) {
        scan?.let { s ->
            ScanVsOriginalDialog(
                s,
                onPick = { card ->
                    comparing = false
                    pick(s, card)
                },
                // As the delete button: asked first.
                onNone = {
                    comparing = false
                    confirmDelete = true
                },
                onDismiss = { comparing = false },
            )
        }
    }

    if (pickPrinting) {
        scan?.let { s ->
            EditionSheet(s.currentPrinting, onPick = { card ->
                pickPrinting = false
                pick(s, card)
            }, onDismiss = { pickPrinting = false })
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this scan?") },
            text = { Text("It goes to Recently deleted (in Settings), where it can be restored for $TRASH_DAYS days.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    val done = container.inBackground(context, "Couldn't delete the scan") {
                        // Already gone (deleted elsewhere meanwhile) is done too: the screen closes.
                        repo.remove(id)
                        Unit
                    }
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
    val added = if (s.source == ScanSource.IMPORT.name) "Imported from a deck file" else "Added by name"
    val method = when (s.method) {
        Method.COLLECTOR_LINE.name -> "Bottom line (exact printing)"
        Method.SET_AND_NAME.name -> "Title + set code (number not read)"
        Method.TITLE_OVER_NUMBER.name -> "Title + set code (the number read didn't match)"
        Method.TITLE_AND_NUMBER.name -> "Title + number by the copyright (exact printing)"
        Method.ZOOMED_LINE.name -> "Bottom line read zoomed in (exact printing)"
        Method.TITLE_AND_DETAILS.name -> "Title + small print (most likely printing)"
        Method.TITLE_AND_IMAGE.name -> "Title + picture (printing by image match)"
        Method.IMAGE.name -> "Picture only (no readable text)"
        Method.MANUAL.name -> "Chosen by hand"
        Method.SEARCH.name -> added
        Method.SEARCH_DEFAULT.name -> "$added (Scryfall's printing, may differ)"
        else -> "Title only (printing may differ)"
    }
    val finish = owned.label.replaceFirstChar { it.uppercase() } + when {
        options.size == 1 -> " (the only finish printed)"
        s.finishByHand == owned.name -> " (chosen by hand)"
        owned != Finish.NONFOIL && s.starRead -> " (★ on the bottom line)"
        else -> ""
    }
    val pricing by rememberContainer().pricing.collectAsStateWithLifecycle()
    val price = pricing.of(s)?.let {
        pricing.format(it) + (s.priceNote?.let { note -> " ($note)" } ?: "") +
            if (s.copies > 1) " each · ${pricing.format(it * s.copies)} for ${s.copies}" else ""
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
        "Price" to (price ?: "–") + if (s.inTotal) "" else " · not in total",
        "Cardmarket" to prices(owned, s.pricesEur, Pricing(Money.EUR, null)::format),
        "TCGplayer" to prices(owned, s.pricesUsd, Pricing(Money.USD, null)::format),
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

/** Which deck or binder the card is in; moves it, also into one made here. */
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
                if (moved.await() == false) Toast.makeText(context, "That one was just deleted", Toast.LENGTH_LONG).show()
            }
        },
        onNewDeck = { name, kind ->
            container.inBackground(context, "Couldn't create the ${kind.noun}") { container.scans.moveToDeck(s.id, container.decks.create(name, kind)) }
        },
    ) { name, open ->
        OutlinedButton(onClick = open, enabled = name != null) { Text("In: ${name ?: "..."} ▾") }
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
