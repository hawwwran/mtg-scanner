package com.hawwwran.mtgscanner.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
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
import com.hawwwran.mtgscanner.MtgScannerApp
import com.hawwwran.mtgscanner.data.db.ScanEntity
import com.hawwwran.mtgscanner.recognition.Method
import com.hawwwran.mtgscanner.ui.formatEur
import com.hawwwran.mtgscanner.ui.formatUsd
import kotlinx.coroutines.launch
import java.io.File
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScanDetailScreen(id: Long, onBack: () -> Unit) {
    val context = LocalContext.current
    val repo = remember { (context.applicationContext as MtgScannerApp).container.scans }
    val scanFlow = remember(id) { repo.observe(id) }
    val scan by scanFlow.collectAsStateWithLifecycle(initialValue = null)
    val scope = rememberCoroutineScope()
    var confirmDelete by remember { mutableStateOf(false) }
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
            Details(s)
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

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this scan?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    scope.launch {
                        repo.delete(id)
                        onBack()
                    }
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
private fun Details(s: ScanEntity) {
    val method = when (s.method) {
        Method.COLLECTOR_LINE.name -> "Bottom line (exact printing)"
        Method.SET_AND_NAME.name -> "Title + set code (number not read)"
        Method.TITLE_OVER_NUMBER.name -> "Title + set code (the number read didn't match)"
        Method.TITLE_AND_NUMBER.name -> "Title + number by the copyright (exact printing)"
        Method.TITLE_AND_DETAILS.name -> "Title + small print (most likely printing)"
        Method.TITLE_AND_IMAGE.name -> "Title + picture (printing by image match)"
        Method.IMAGE.name -> "Picture only (no readable text)"
        else -> "Title only (printing may differ)"
    }
    val titleCheck = when (s.nameAgrees) {
        true -> "matches"
        false -> "DIFFERS: check the match"
        null -> "title not read"
    }
    val rows = listOf(
        "Set" to "${s.setName} (${s.setCode.uppercase()}) #${s.collectorNumber}",
        "Language / rarity" to "${s.lang.uppercase()} · ${s.rarity}",
        "Cardmarket" to listOfNotNull(s.priceEur?.let(::formatEur), s.priceEurFoil?.let { "foil ${formatEur(it)}" }).joinToString(" · ").ifEmpty { "–" },
        "TCGplayer" to listOfNotNull(s.priceUsd?.let(::formatUsd), s.priceUsdFoil?.let { "foil ${formatUsd(it)}" }).joinToString(" · ").ifEmpty { "–" },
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
