package com.hawwwran.mtgscanner.ui.compare

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import com.hawwwran.mtgscanner.AppContainer
import com.hawwwran.mtgscanner.data.db.ScanEntity
import com.hawwwran.mtgscanner.data.scryfall.ScryfallCard
import com.hawwwran.mtgscanner.recognition.CardChoice
import com.hawwwran.mtgscanner.recognition.CardRef
import com.hawwwran.mtgscanner.recognition.Support
import com.hawwwran.mtgscanner.ui.printing.SetIcon
import com.hawwwran.mtgscanner.ui.rememberContainer
import kotlinx.coroutines.CancellationException
import java.io.File

/**
 * For a scan with a photo (a card added by name has none, nothing to compare). The scan and
 * Scryfall's image of the card in one frame, before/after style: a divider the user
 * drags (or taps) across, the scan left of it and the original right of it. The scan is the card
 * cut out of the photo and straightened ([com.hawwwran.mtgscanner.vision.CardCrops]); without a
 * crop, the photo's middle at the card's shape. Below it, the cards the photo may show instead
 * (docs/plans/likely-cards.md): [onPick] takes another card or printing, [onNone] says none of
 * them is right.
 */
@Composable
fun ScanVsOriginalDialog(scan: ScanEntity, onPick: (ScryfallCard) -> Unit, onNone: () -> Unit, onDismiss: () -> Unit) {
    val container = rememberContainer()
    val crop by produceState<CropState>(CropState.Loading, scan.id) { value = CropState.Done(container.crops.cropOf(scan)) }
    val choices by produceState<ChoiceList>(ChoiceList.Loading, scan.id) { value = loadChoices(container, scan) }
    val done = crop as? CropState.Done
    CompareDialog(
        scanImage = done?.let { it.file ?: File(scan.photoPath) },
        scanIsCrop = done?.file != null,
        choices = choices,
        current = scan.scryfallId,
        original = scan.largeImageUrl,
        onPick = onPick,
        onNone = onNone,
        onDismiss = onDismiss,
    )
}

/**
 * The same view for a card in view the scanner couldn't identify: [photo] is the card cut out of
 * the frame ([photoIsCrop]) or the whole frame, [cards] the likeliest first.
 */
@Composable
fun ChooseCardDialog(
    photo: Bitmap,
    photoIsCrop: Boolean,
    cards: List<CardChoice>,
    onPick: (ScryfallCard) -> Unit,
    onNone: () -> Unit,
    onDismiss: () -> Unit,
) {
    CompareDialog(photo, photoIsCrop, ChoiceList.Loaded(cards), current = null, original = null, onPick, onNone, onDismiss)
}

private sealed interface CropState {
    data object Loading : CropState
    data class Done(val file: File?) : CropState
}

private sealed interface ChoiceList {
    data object Loading : ChoiceList
    data class Loaded(val cards: List<CardChoice>) : ChoiceList
    data class Failed(val message: String) : ChoiceList
}

/** The scan's likely cards, worked out again from its stored photo. */
private suspend fun loadChoices(container: AppContainer, scan: ScanEntity): ChoiceList = try {
    ChoiceList.Loaded(container.likelyCards.ofScan(scan.photoPath, CardRef(scan.name, scan.scryfallId)))
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    // Deliberately wide, like loadPrintings: OCR, network and payload failures all just mean no list.
    ChoiceList.Failed(e.message ?: e.javaClass.simpleName)
}

/** [current]: the scan's printing (null for a card not added); [original]: its image, shown until the list is in. */
@Composable
private fun CompareDialog(
    scanImage: Any?,
    scanIsCrop: Boolean,
    choices: ChoiceList,
    current: String?,
    original: String?,
    onPick: (ScryfallCard) -> Unit,
    onNone: () -> Unit,
    onDismiss: () -> Unit,
) {
    var cardIndex by remember { mutableIntStateOf(0) }
    var printingIndex by remember { mutableIntStateOf(0) }
    val cards = (choices as? ChoiceList.Loaded)?.cards.orEmpty()
    val choice = cards.getOrNull(cardIndex)
    val selected = choice?.printings?.getOrNull(printingIndex)
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Color.Black)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label("Your scan")
                Spacer(Modifier.weight(1f))
                Label("Scryfall")
                IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White) }
            }
            Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                if (scanImage == null) {
                    CircularProgressIndicator()
                } else {
                    ScanVsOriginal(scan = scanImage, scanIsCrop = scanIsCrop, original = selected?.largeImageUrl ?: original)
                }
            }
            Surface(shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp), modifier = Modifier.padding(top = 12.dp)) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when (choices) {
                        ChoiceList.Loading -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text("Looking for likely cards...", style = MaterialTheme.typography.bodyMedium)
                        }
                        is ChoiceList.Failed -> Text("Couldn't list likely cards: ${choices.message}", style = MaterialTheme.typography.bodyMedium)
                        is ChoiceList.Loaded -> if (choice == null || selected == null) {
                            Text("No likely cards found.", style = MaterialTheme.typography.bodyMedium)
                        } else {
                            Selected(choice, selected)
                            if (choice.printings.size > 1) {
                                Printings(choice.printings, printingIndex) { printingIndex = it }
                            }
                            Cards(cards, cardIndex, current) { i ->
                                cardIndex = i
                                printingIndex = 0
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = onNone) { Text("None of these") }
                        val sameCard = choice?.printings?.any { it.id == current } == true
                        Button(onClick = { selected?.let(onPick) }, enabled = selected != null && selected.id != current) {
                            Text(if (sameCard) "Use this printing" else "Use this card")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Label(text: String) {
    Text(text, color = Color.White, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(16.dp))
}

@Composable
private fun Selected(choice: CardChoice, printing: ScryfallCard) {
    Column {
        Text(printing.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            listOf("${printing.set.uppercase()} #${printing.collectorNumber}", why(choice.support)).filter { it.isNotEmpty() }.joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** What the card is offered on, in the recognizer's terms (bits: picture distance, lower is closer). */
private fun why(s: Support): String = listOfNotNull(
    "recognised".takeIf { s.chosen },
    "bottom line".takeIf { s.setLine },
    s.title?.let { if (it >= 1.0) "title" else "title, ${(it * 100).toInt()} % alike" },
    s.picture?.let { "picture $it bits" },
).joinToString(", ")

@Composable
private fun Printings(printings: List<ScryfallCard>, selected: Int, onSelect: (Int) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        itemsIndexed(printings, key = { _, p -> p.id }) { i, p ->
            FilterChip(
                selected = i == selected,
                onClick = { onSelect(i) },
                label = { Text("${p.set.uppercase()} #${p.collectorNumber}", maxLines = 1) },
                leadingIcon = { SetIcon(p.set, p.rarity) },
            )
        }
    }
}

@Composable
private fun Cards(cards: List<CardChoice>, selected: Int, current: String?, onSelect: (Int) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        itemsIndexed(cards, key = { _, c -> c.name }) { i, c ->
            val shape = RoundedCornerShape(4.dp)
            Column(Modifier.width(72.dp).clickable { onSelect(i) }, horizontalAlignment = Alignment.CenterHorizontally) {
                AsyncImage(
                    model = c.printings.first().smallImageUrl,
                    contentDescription = c.name,
                    modifier = Modifier.size(64.dp, 89.dp).clip(shape)
                        .then(if (i == selected) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, shape) else Modifier),
                )
                val isCurrent = c.printings.any { it.id == current }
                Text(
                    (if (isCurrent) "✓ " else "") + c.name,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
fun ScanVsOriginal(scan: Any, scanIsCrop: Boolean, original: String?, modifier: Modifier = Modifier) {
    var split by remember { mutableFloatStateOf(0.5f) }
    BoxWithConstraints(
        modifier
            .aspectRatio(CARD_ASPECT)
            .clip(RoundedCornerShape(12.dp))
            .pointerInput(Unit) { detectTapGestures { split = (it.x / size.width).coerceIn(0f, 1f) } }
            .pointerInput(Unit) {
                detectDragGestures { change, _ -> split = (change.position.x / size.width).coerceIn(0f, 1f) }
            },
    ) {
        AsyncImage(model = original, contentDescription = "Scryfall image", contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
        AsyncImage(
            model = scan,
            contentDescription = "Your scan",
            // A crop already has the card's shape; the whole photo is cut to it around the middle.
            contentScale = if (scanIsCrop) ContentScale.FillBounds else ContentScale.Crop,
            modifier = Modifier.fillMaxSize().drawWithContent { clipRect(right = size.width * split) { this@drawWithContent.drawContent() } },
        )
        val x = constraints.maxWidth * split
        Box(Modifier.offset { IntOffset(x.toInt() - 1.dp.roundToPx(), 0) }.width(2.dp).fillMaxHeight().background(Color.White))
        Box(
            Modifier
                .offset { IntOffset(x.toInt() - 14.dp.roundToPx(), constraints.maxHeight / 2 - 14.dp.roundToPx()) }
                .size(28.dp)
                .background(Color.White, CircleShape)
                .border(2.dp, Color.Black.copy(alpha = 0.4f), CircleShape),
        )
    }
}

/** A card's width over its height (63 x 88 mm). */
const val CARD_ASPECT = 63f / 88f
