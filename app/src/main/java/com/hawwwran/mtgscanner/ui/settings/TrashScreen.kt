package com.hawwwran.mtgscanner.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.hawwwran.mtgscanner.data.ScanRepository
import com.hawwwran.mtgscanner.data.TRASH_DAYS
import com.hawwwran.mtgscanner.ui.count
import com.hawwwran.mtgscanner.ui.decks.deckName
import com.hawwwran.mtgscanner.ui.formatPriceAge
import com.hawwwran.mtgscanner.ui.inBackground
import com.hawwwran.mtgscanner.ui.rememberContainer
import com.hawwwran.mtgscanner.ui.rememberNow
import com.hawwwran.mtgscanner.ui.then
import com.hawwwran.mtgscanner.ui.toast
import com.hawwwran.mtgscanner.ui.withCopies
import java.io.File

/**
 * Recently deleted cards, newest first: each restores into the deck it was in (Unsorted if that
 * deck is gone). They go for good after [TRASH_DAYS] days or when the bin is emptied.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrashScreen(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val container = rememberContainer()
    val trashFlow = remember { container.scans.observeTrash() }
    val trashed by trashFlow.collectAsStateWithLifecycle(initialValue = null)
    val decksFlow = remember { container.decks.observeAll() }
    // Null until read: a deck not found among them then means Unsorted, not "not loaded yet".
    val decks by decksFlow.collectAsStateWithLifecycle(initialValue = null)
    val now by rememberNow()
    var emptying by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Recently deleted") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
                actions = {
                    if (!trashed.isNullOrEmpty()) TextButton(onClick = { emptying = true }) { Text("Empty") }
                },
            )
        },
    ) { padding ->
        val list = trashed ?: return@Scaffold
        if (list.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text("Nothing deleted in the last $TRASH_DAYS days")
            }
            return@Scaffold
        }
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            items(list, key = { it.scan.id }) { item ->
                // The deck it goes back to; Unsorted when it was deleted meanwhile.
                val from = decks?.let { all -> deckName(item.scan.deckId?.let { id -> all.firstOrNull { it.id == id } }) }
                TrashRow(item, from, now) {
                    container.inBackground(context, "Couldn't restore ${item.scan.name}") { container.scans.restoreFromTrash(item.scan.id) }
                        .then(container) { restored -> toast(context, "Restored ${item.scan.name} to ${restored.deckName ?: deckName(null)}") }
                }
                HorizontalDivider()
            }
        }
    }

    if (emptying) {
        val n = trashed?.sumOf { it.scan.copies } ?: 0
        AlertDialog(
            onDismissRequest = { emptying = false },
            title = { Text("Empty Recently deleted?") },
            text = { Text("${count(n, "card")} and their photos are deleted for good.") },
            confirmButton = {
                TextButton(onClick = {
                    emptying = false
                    container.inBackground(context, "Couldn't empty it") { container.scans.emptyTrash() }
                }) { Text("Empty") }
            },
            dismissButton = { TextButton(onClick = { emptying = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun TrashRow(item: ScanRepository.Trashed, deck: String?, now: Long, onRestore: () -> Unit) {
    val scan = item.scan
    val crops = rememberContainer().crops
    val crop = remember(scan.photoPath) { crops.existing(scan) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // The card cut out of the photo if it was made, else the photo; Scryfall's image for a card added by name.
        val image: Any? = if (scan.hasPhoto) crop ?: File(scan.photoPath) else scan.imageUrl
        AsyncImage(
            model = image,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier.size(48.dp, 64.dp).clip(RoundedCornerShape(4.dp)),
        )
        Column(Modifier.weight(1f)) {
            Text(withCopies(scan.name, scan.copies), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull("${scan.setCode.uppercase()} #${scan.collectorNumber}", deck?.let { "from $it" }).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "Deleted ${formatPriceAge(item.deletedAt, now)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = onRestore) { Text("Restore") }
    }
}
