package com.hawwwran.mtgscanner.ui.decks

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.hawwwran.mtgscanner.data.PriceTotals
import com.hawwwran.mtgscanner.data.Finish
import com.hawwwran.mtgscanner.data.db.DeckEntity
import com.hawwwran.mtgscanner.data.db.ScanEntity
import com.hawwwran.mtgscanner.data.methodEnum
import com.hawwwran.mtgscanner.ui.count
import com.hawwwran.mtgscanner.ui.formatEur
import com.hawwwran.mtgscanner.ui.formatOldestPrice
import com.hawwwran.mtgscanner.ui.formatPriceAge
import com.hawwwran.mtgscanner.ui.inBackground
import com.hawwwran.mtgscanner.ui.rememberContainer
import com.hawwwran.mtgscanner.ui.rememberNow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import java.io.File

/**
 * The cards of one deck ([deckId] null = Unsorted, scans in no deck), newest first, one row per
 * physical card. [onScanInto] opens the scanner with this deck as the target.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeckScreen(deckId: Long?, onBack: () -> Unit, onOpenScan: (Long) -> Unit, onScanInto: () -> Unit) {
    val context = LocalContext.current
    val container = rememberContainer()
    val decks = container.decks
    val deckFlow = remember(deckId) { deckId?.let { decks.observe(it) } ?: flowOf(null) }
    val deck: DeckEntity? by deckFlow.collectAsStateWithLifecycle(initialValue = null)
    val scansFlow = remember(deckId) { decks.observeScans(deckId) }
    // Null until the first read, so the empty state doesn't flash.
    val loaded by scansFlow.collectAsStateWithLifecycle(initialValue = null)
    val scans = loaded.orEmpty()
    val totals = remember(scans) { PriceTotals(scans) }
    val now by rememberNow()
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var refreshing by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column(Modifier.clickable(enabled = deck != null) { renaming = true }) {
                        Text(if (deckId == null) "Unsorted" else deck?.name.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (loaded != null) {
                            Text(
                                "${count(scans.size, "card")} · ${formatEur(totals.eur)}" +
                                    (if (totals.unpriced > 0) " (+${totals.unpriced} without €)" else "") +
                                    (totals.oldestPricesAt?.let { " · ${formatOldestPrice(it, now)}" } ?: ""),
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
                                if (n != null) snackbar.showSnackbar("Prices updated (${count(n, "printing")})")
                            }
                        }, enabled = scans.isNotEmpty()) { Icon(Icons.Default.Refresh, contentDescription = "Refresh prices") }
                    }
                    IconButton(onClick = onScanInto) { Icon(Icons.Default.CameraAlt, contentDescription = "Scan into this deck") }
                    if (deckId != null) DeckMenuButton(onRename = { renaming = true }, onDelete = { deleting = true })
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (loaded == null) return@Scaffold
        if (scans.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text("No cards here yet")
            }
        } else {
            LazyColumn(Modifier.fillMaxSize().padding(padding)) {
                itemsIndexed(scans, key = { _, scan -> scan.id }) { i, scan ->
                    ScanRow(scan, totals.owned[i], now, onClick = { onOpenScan(scan.id) })
                    HorizontalDivider()
                }
            }
        }
    }

    val current = deck
    if (renaming && current != null) RenameDeckDialog(current, onClose = { renaming = false })
    if (deleting && current != null) DeleteDeckDialog(current, scans.size, onClose = { deleting = false }, onDeleted = onBack)
}

@Composable
private fun ScanRow(scan: ScanEntity, finish: Finish, now: Long, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AsyncImage(
            model = File(scan.photoPath),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(48.dp, 64.dp).clip(RoundedCornerShape(4.dp)),
        )
        AsyncImage(
            model = scan.imageUrl,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier.size(48.dp, 64.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(scan.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(scan.pricesEur[finish]?.let(::formatEur) ?: "–", style = MaterialTheme.typography.titleSmall)
            Text(formatPriceAge(scan.pricesAt, now), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
