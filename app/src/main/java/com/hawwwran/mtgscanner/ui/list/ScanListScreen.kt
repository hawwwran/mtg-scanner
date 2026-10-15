package com.hawwwran.mtgscanner.ui.list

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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.hawwwran.mtgscanner.MtgScannerApp
import com.hawwwran.mtgscanner.data.Finish
import com.hawwwran.mtgscanner.data.db.ScanEntity
import com.hawwwran.mtgscanner.data.methodEnum
import com.hawwwran.mtgscanner.recognition.Method
import com.hawwwran.mtgscanner.ui.formatEur
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScanListScreen(onBack: () -> Unit, onOpenScan: (Long) -> Unit) {
    val context = LocalContext.current
    val scansFlow = remember { (context.applicationContext as MtgScannerApp).container.scans.observeAll() }
    val scans by scansFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val owned = remember(scans) { scans.map { it.finish } }
    val prices = scans.mapIndexed { i, scan -> scan.pricesEur[owned[i]] }
    val total = prices.sumOf { it ?: 0.0 }
    // Etched copies, and finishes Cardmarket lists no price for, aren't in the total.
    val unpriced = prices.count { it == null }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Scanned: ${scans.size} · ${formatEur(total)}" + if (unpriced > 0) " ($unpriced without €)" else "") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
            )
        },
    ) { padding ->
        if (scans.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text("No cards scanned yet")
            }
        } else {
            LazyColumn(Modifier.fillMaxSize().padding(padding)) {
                itemsIndexed(scans, key = { _, scan -> scan.id }) { i, scan ->
                    ScanRow(scan, owned[i], onClick = { onOpenScan(scan.id) })
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun ScanRow(scan: ScanEntity, finish: Finish, onClick: () -> Unit) {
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
        Text(scan.pricesEur[finish]?.let(::formatEur) ?: "–", style = MaterialTheme.typography.titleSmall)
    }
}
