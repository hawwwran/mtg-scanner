package com.hawwwran.mtgscanner.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hawwwran.mtgscanner.BuildConfig
import com.hawwwran.mtgscanner.data.Backup
import com.hawwwran.mtgscanner.data.Backups
import com.hawwwran.mtgscanner.data.ForgeImport
import com.hawwwran.mtgscanner.data.Money
import com.hawwwran.mtgscanner.data.TRASH_DAYS
import com.hawwwran.mtgscanner.ui.count
import com.hawwwran.mtgscanner.ui.decks.IMPORT_TYPES
import com.hawwwran.mtgscanner.ui.decks.ZIP
import com.hawwwran.mtgscanner.ui.decks.fileName
import com.hawwwran.mtgscanner.ui.inBackground
import com.hawwwran.mtgscanner.ui.rememberContainer
import com.hawwwran.mtgscanner.ui.then
import com.hawwwran.mtgscanner.ui.toast
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch

/**
 * The currency prices show in, the scanner's beep and vibration, export and import of everything,
 * and what data the app runs on.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit, onTrash: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val container = rememberContainer()
    val backups = container.backups
    // A full backup read and waiting for the user to say replace or add.
    val pending by backups.awaiting.collectAsStateWithLifecycle()
    val exportAll = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ZIP)) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        container.inBackground(context, "Couldn't export") { backups.exportAll(uri) }
            .then(container) {
                toast(context, "Exported everything (${count(it.cards, "card")})" + if (it.withHistory) "" else ", without the price history: it couldn't be read")
            }
    }
    val importFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        container.inBackground(context, "Couldn't import") {
            container.forgeImport.read(uri)?.let { forge ->
                container.forgeImport.ask(ForgeImport.Pending(forge, ForgeImport.Target.NewDeck))
                return@inBackground null to null
            }
            val staged = backups.read(uri)
            if (staged.backup.kind == Backup.Kind.DECK) imported(backups.import(staged, Backups.Target.AsSaved)) to null else null to staged
        }.then(container) { (done, full) ->
            done?.let { toast(context, it) }
            full?.let(backups::ask)
        }
    }
    val settings = container.settings
    val money by settings.money.collectAsStateWithLifecycle()
    val beep by settings.beep.collectAsStateWithLifecycle()
    val vibrate by settings.vibrate.collectAsStateWithLifecycle()
    val rates by container.rates.rates.collectAsStateWithLifecycle()
    val index by container.visual.index.collectAsStateWithLifecycle()
    val catalog by container.catalog.catalog.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Section("Prices", first = true)
            Money.entries.forEach { m ->
                Choice(label(m), source(m), selected = m == money) { settings.setMoney(m) }
            }
            Note(
                rates?.let { "Exchange rates of ${it.date} (European Central Bank)." }
                    ?: "Exchange rates not loaded yet (offline?): converted prices show once they are.",
            )

            Section("Scanner")
            Toggle("Beep when a card is added", beep, settings::setBeep)
            Toggle("Vibrate when a card is added or corrected", vibrate, settings::setVibrate)

            Section("Data")
            Action("Export everything…", "Every deck and card with its photos, and these settings") {
                exportAll.launch(fileName("MTG scanner backup", "zip"))
            }
            Action("Import…", "A deck file comes back as its deck, a Forge deck (.dck) becomes one; a full backup replaces or adds to what is here") {
                importFile.launch(IMPORT_TYPES)
            }
            Action("Recently deleted", "Cards deleted in the last $TRASH_DAYS days, to restore") { onTrash() }

            Section("About")
            Info("Image database", index?.let { "${"%,d".format(it.size)} card faces, built ${it.builtAt.take(10)}" } ?: "not installed")
            Info("Card names", catalog?.let { "%,d".format(it.names.size) } ?: "not loaded yet")
            Info("Version", "${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})")
            val updater = container.updater
            if (updater.enabled) {
                Action("Check for updates", "A newer release shows as a yellow bar on the first screen") {
                    container.inBackground(context, "Couldn't check for updates") {
                        updater.check(byHand = true)?.let { "Version ${it.versionName} is available: see the bar on the first screen" } ?: "Up to date"
                    }.then(container) { toast(context, it) }
                }
            } else {
                Note("A development build: it doesn't look for updates, the released app does.")
            }
        }
    }

    pending?.let { staged ->
        val backup = staged.backup
        val finish = finish@{ target: Backups.Target ->
            // A second tap before the dialog went would import it twice.
            if (!backups.answered(staged)) return@finish
            container.inBackground(context, "Couldn't import") { imported(backups.import(staged, target)) }
                .then(container) { toast(context, it) }
        }
        val cancel = cancel@{
            if (!backups.answered(staged)) return@cancel
            container.appScope.launch { backups.discard(staged) }
        }
        AlertDialog(
            onDismissRequest = { cancel() },
            title = { Text("Import a full backup") },
            text = {
                Text(
                    "${count(backup.decks.size, "deck")} and ${count(backup.cards, "card")}, exported " +
                        "${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(backup.exportedAt))}. " +
                        "Replace everything on this phone with it (its settings too), or add it to what is here?",
                )
            },
            confirmButton = { TextButton(onClick = { finish(Backups.Target.ReplacingAll) }) { Text("Replace everything") } },
            dismissButton = {
                Row {
                    TextButton(onClick = { cancel() }) { Text("Cancel") }
                    TextButton(onClick = { finish(Backups.Target.AsSaved) }) { Text("Add") }
                }
            },
        )
    }
}

private fun imported(result: Backups.Imported): String = when (result.decks.size) {
    0 -> "Imported ${count(result.cards, "card")}"
    1 -> "Imported ${result.decks.single()} (${count(result.cards, "card")})"
    else -> "Imported ${count(result.decks.size, "deck")}, ${count(result.cards, "card")}"
}

private fun label(m: Money) = when (m) {
    Money.EUR -> "Euro (€)"
    Money.USD -> "US dollar ($)"
    Money.GBP -> "British pound (£)"
    Money.CZK -> "Czech koruna (Kč)"
}

private fun source(m: Money) = when (m) {
    Money.EUR -> "Cardmarket; TCGplayer converted where Cardmarket has none"
    Money.USD -> "TCGplayer; Cardmarket converted where TCGplayer has none"
    Money.GBP, Money.CZK -> "Cardmarket converted; TCGplayer where Cardmarket has none"
}

@Composable
private fun Section(title: String, first: Boolean = false) {
    if (!first) HorizontalDivider(Modifier.padding(top = 8.dp))
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun Choice(title: String, detail: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Toggle(title: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!on) }.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = onChange)
    }
}

@Composable
private fun Action(title: String, detail: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Info(title: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.4f))
        Text(value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(0.6f))
    }
}

@Composable
private fun Note(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
}
