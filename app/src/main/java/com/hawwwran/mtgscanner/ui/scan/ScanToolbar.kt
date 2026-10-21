package com.hawwwran.mtgscanner.ui.scan

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.hawwwran.mtgscanner.data.Finish
import com.hawwwran.mtgscanner.data.db.ScanEntity
import com.hawwwran.mtgscanner.data.methodEnum
import com.hawwwran.mtgscanner.data.priceNote
import com.hawwwran.mtgscanner.recognition.CardChoice
import com.hawwwran.mtgscanner.ui.decks.CopiesStepper
import com.hawwwran.mtgscanner.ui.decks.rememberCopiesShown
import com.hawwwran.mtgscanner.ui.formatPriceAge
import com.hawwwran.mtgscanner.ui.printing.LanguagePicker
import com.hawwwran.mtgscanner.ui.printing.SetIcon
import com.hawwwran.mtgscanner.ui.rememberContainer
import com.hawwwran.mtgscanner.ui.rememberNow

/**
 * What the last scan added, each part a quick edit (the user's design): the image and the name
 * open the scan vs original view (with the likely cards to pick from), the edition chip picks
 * another printing, the finish chip steps to the printing's next finish, the language chip sets
 * the card's language ([onLanguageMenu]: its menu is up), the trash deletes a false match. With
 * [showCopies] (scanning into a binder, whose pocket can hold several), "×1" under the trash
 * steps the copies ([onCopies] gets -1 or 1; [onCopiesMenu]: its menu is up).
 */
@Composable
fun ScanToolbar(
    scan: ScanEntity,
    onCompare: () -> Unit,
    onEdition: () -> Unit,
    onFinish: () -> Unit,
    onLanguage: (String) -> Unit,
    onLanguageMenu: (Boolean) -> Unit,
    onDelete: () -> Unit,
    showCopies: Boolean,
    onCopies: (Int) -> Unit,
    onCopiesMenu: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val finish = scan.finish
    val options = scan.finishOptions
    // A Surface, not a background: it gives the text its color (black otherwise, unreadable in dark mode).
    Surface(modifier.fillMaxWidth(), shape = BAR_SHAPE, color = barColor(), contentColor = MaterialTheme.colorScheme.onSurface) {
        Row(
            Modifier.padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AsyncImage(
                model = scan.imageUrl,
                contentDescription = "Compare with your scan",
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(56.dp, 78.dp).clip(RoundedCornerShape(4.dp)).clickable(onClick = onCompare),
            )
            Column(Modifier.weight(1f)) {
                Text(
                    scan.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable(onClick = onCompare),
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AssistChip(
                        onClick = onEdition,
                        label = { Text("${scan.setCode.uppercase()} #${scan.collectorNumber}", maxLines = 1) },
                        leadingIcon = { SetIcon(scan.setCode, scan.rarity) },
                    )
                    FilterChip(
                        selected = finish != Finish.NONFOIL,
                        onClick = onFinish,
                        enabled = options.size > 1,
                        label = { Text(finish.label.replaceFirstChar { it.uppercase() }) },
                    )
                    LanguagePicker(scan.lang, onPick = onLanguage, onOpenChange = onLanguageMenu) { open ->
                        AssistChip(onClick = open, label = { Text(scan.lang.uppercase(), maxLines = 1) })
                    }
                }
                val now by rememberNow()
                val pricing by rememberContainer().pricing.collectAsStateWithLifecycle()
                val price = pricing.of(scan)?.let(pricing::format)
                val method = scan.methodEnum
                // The old banner's warning stays: a printing the text didn't pin down is worth a look.
                val note = when {
                    method?.exactPrinting == true -> null
                    method?.byPicture == true -> "printing by picture"
                    else -> "printing unverified"
                }
                val priceNote = scan.priceNote?.let { " ($it)" }.orEmpty() + if (scan.copies > 1) " each" else ""
                Text(
                    listOfNotNull(
                        price?.let { "$it$priceNote · ${formatPriceAge(scan.pricesAt, now)}" } ?: "no price",
                        note,
                        "not in total".takeUnless { scan.inTotal },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                IconButton(onClick = onDelete) { Icon(Icons.Default.Delete, contentDescription = "Delete this scan") }
                if (rememberCopiesShown(showCopies, scan.id)) CopiesButton(scan.copies, onCopies, onCopiesMenu)
            }
        }
    }
}

/** "×2", opening a stepper for the copies; [onOpenChange] tells when it is up. */
@Composable
private fun CopiesButton(copies: Int, onStep: (Int) -> Unit, onOpenChange: (Boolean) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val openChange by rememberUpdatedState(onOpenChange)
    LaunchedEffect(open) { openChange(open) }
    DisposableEffect(Unit) { onDispose { openChange(false) } }
    Box {
        Surface(onClick = { open = true }, shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.secondaryContainer) {
            Text("×$copies", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Text(
                "Copies",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            CopiesStepper(copies, onStep, Modifier.padding(horizontal = 8.dp))
        }
    }
}

/**
 * A card in view the scanner couldn't identify: the likeliest card, [others] more to choose from.
 * Tapping it opens the scan vs original view to pick one; × says none of them is right.
 */
@Composable
fun UnidentifiedBar(likeliest: CardChoice, others: Int, onOpen: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        onClick = onOpen,
        modifier = modifier.fillMaxWidth(),
        shape = BAR_SHAPE,
        color = barColor(),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(
            Modifier.padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AsyncImage(
                model = likeliest.printings.first().normalImageUrl,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(56.dp, 78.dp).clip(RoundedCornerShape(4.dp)),
            )
            Column(Modifier.weight(1f)) {
                Text("Can't reliably identify this card", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.error)
                Text(likeliest.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (others > 0) "Likeliest of ${others + 1}: tap to compare and pick" else "Tap to compare and pick",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = "None of these") }
        }
    }
}

private val BAR_SHAPE = RoundedCornerShape(12.dp)

/** See-through: the camera stays visible behind. Not a scheme color, so a Surface needs its content color given. */
@Composable
private fun barColor() = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)
