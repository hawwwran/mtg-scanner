package com.hawwwran.mtgscanner.ui.settings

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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hawwwran.mtgscanner.BuildConfig
import com.hawwwran.mtgscanner.data.Money
import com.hawwwran.mtgscanner.ui.rememberContainer

/** The currency prices show in, the scanner's beep and vibration, and what data the app runs on. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val container = rememberContainer()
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

            Section("About")
            Info("Image database", index?.let { "${"%,d".format(it.size)} card faces, built ${it.builtAt.take(10)}" } ?: "not installed")
            Info("Card names", catalog?.let { "%,d".format(it.names.size) } ?: "not loaded yet")
            Info("Version", BuildConfig.VERSION_NAME)
        }
    }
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
