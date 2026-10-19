package com.hawwwran.mtgscanner.ui.decks

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Rule
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hawwwran.mtgscanner.data.DeckChecks
import com.hawwwran.mtgscanner.data.Format
import com.hawwwran.mtgscanner.data.Validation
import com.hawwwran.mtgscanner.data.stored
import com.hawwwran.mtgscanner.data.db.DeckEntity
import com.hawwwran.mtgscanner.data.db.FORMAT_UNKNOWN
import com.hawwwran.mtgscanner.data.db.ScanEntity
import com.hawwwran.mtgscanner.ui.count
import com.hawwwran.mtgscanner.ui.formatLegalityAge
import com.hawwwran.mtgscanner.ui.rememberContainer

/**
 * A check's result as the decks list keeps it ([Validation.stored]): "✓", "✗ 3" or "?" (nothing
 * found, cards not checked); null before a check. The deck screen and the decks list both show it so.
 */
private fun verdict(stored: Int?): String? = when (stored) {
    null -> null
    FORMAT_UNKNOWN -> "?"
    0 -> "✓"
    else -> "✗ $stored"
}

@Composable
private fun verdictColor(stored: Int?): Color = when (stored) {
    0 -> MaterialTheme.colorScheme.primary
    null, FORMAT_UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
    else -> MaterialTheme.colorScheme.error
}

/**
 * Under a deck's title: its format with the result ("Commander ✗ 3") and the first thing to fix,
 * or "Format: none". [onOpen] opens the picker.
 */
@Composable
fun FormatBar(format: Format?, checks: DeckChecks?, onOpen: () -> Unit) {
    val check = format?.let { checks?.results?.get(it) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AssistChip(
            onClick = onOpen,
            label = {
                if (format == null) {
                    Text("Format: none")
                } else {
                    // "…" while the deck is being checked.
                    Text("${format.title} ${verdict(check?.stored) ?: "…"}", color = verdictColor(check?.stored))
                }
            },
            leadingIcon = { Icon(Icons.AutoMirrored.Outlined.Rule, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize)) },
        )
        if (check != null && !check.isValid) {
            Text(
                check.summary.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = verdictColor(check.stored),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * The format picker: None and every format with this deck's result in it, any of them pickable
 * (an invalid one too); under them the current format's problems and how old the card rules are.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FormatSheet(format: Format?, checks: DeckChecks?, now: Long, onPick: (Format?) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Text("Format", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            FormatOption("None", null, selected = format == null, onClick = { onPick(null) })
            Format.entries.forEach { f -> FormatOption(f.title, checks?.results?.get(f), selected = f == format, onClick = { onPick(f) }) }
            val check = format?.let { checks?.results?.get(it) }
            if (check != null && !check.isValid) {
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Problems(check)
            }
            checks?.asOf?.let {
                Text(
                    "${formatLegalityAge(it, now).replaceFirstChar(Char::uppercase)}; refresh prices to update it",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/** One choice: its name, and for a format this deck's result there with the first thing to fix. */
@Composable
private fun FormatOption(title: String, check: Validation?, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            check?.summary?.takeIf { !check.isValid }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (check != null) Text(verdict(check.stored).orEmpty(), color = verdictColor(check.stored), style = MaterialTheme.typography.titleMedium)
    }
}

/** The deck's own problems, then how many cards are marked and how many weren't checked. */
@Composable
private fun Problems(check: Validation) {
    val lines = check.problems.map { it.text } +
        listOfNotNull(
            "${count(check.invalid.size, "card")} marked in the list".takeIf { check.invalid.isNotEmpty() },
            "${count(check.unchecked, "card")} not checked: no rules known yet (refresh prices)".takeIf { check.unchecked > 0 },
        )
    Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("In ${check.format.title}", style = MaterialTheme.typography.titleSmall)
        lines.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
    }
}

/**
 * "⚠ 3": shows only the marked cards (Maybe's included, so a candidate's problem shows too) while
 * selected. Short, since it shares the bar with the sort chips and the search.
 */
@Composable
fun ProblemsChip(count: Int, selected: Boolean, onToggle: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onToggle,
        label = { Text("$count") },
        leadingIcon = {
            Icon(
                Icons.Outlined.WarningAmber,
                contentDescription = if (selected) "Showing only cards with problems" else "Show only cards with problems",
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(18.dp),
            )
        },
    )
}

/**
 * The decks list's note on a deck with a format: its result when the deck was last opened
 * ("Commander ✗ 3"). Nothing for a deck without one, or made a binder (it keeps the column, in
 * case it comes back).
 */
@Composable
fun FormatNote(deck: DeckEntity, modifier: Modifier = Modifier) {
    val format = Format.of(deck.format)?.takeIf { deck.hasParts } ?: return
    Text(
        format.title + verdict(deck.formatProblems)?.let { " $it" }.orEmpty(),
        style = MaterialTheme.typography.bodySmall,
        color = verdictColor(deck.formatProblems),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/**
 * The card's screen: how the card stands in its deck's format, with the marks the deck's list
 * shows (checked against the whole deck: copies and colors depend on the rest). Nothing while
 * the check runs.
 */
@Composable
fun CardLegality(scan: ScanEntity, deck: DeckEntity) {
    val format = Format.of(deck.format) ?: return
    val container = rememberContainer()
    val scansFlow = remember(deck.id) { container.decks.observeScans(deck.id) }
    val scans by scansFlow.collectAsStateWithLifecycle(initialValue = null)
    val check by produceState<Validation?>(null, scans, format) {
        value = scans?.let { container.cardRules.check(it).results.getValue(format) }
    }
    val result = check ?: return
    val marks = result.marks[scan.id].orEmpty()
    val (text, color) = when {
        scan.id in result.unknown -> "${format.title}: not checked, no rules known yet (refresh prices)" to MaterialTheme.colorScheme.onSurfaceVariant
        marks.isEmpty() -> "Fits ${format.title}" to MaterialTheme.colorScheme.primary
        else -> "${format.title}: ${marks.joinToString(" · ") { it.text }}" to MaterialTheme.colorScheme.error
    }
    Text(text, style = MaterialTheme.typography.bodyMedium, color = color)
}
