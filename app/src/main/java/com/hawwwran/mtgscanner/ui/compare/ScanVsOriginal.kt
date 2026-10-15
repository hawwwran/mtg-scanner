package com.hawwwran.mtgscanner.ui.compare

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import com.hawwwran.mtgscanner.ui.rememberContainer
import com.hawwwran.mtgscanner.data.db.ScanEntity
import java.io.File

/**
 * The scan and Scryfall's image of the card in one frame, before/after style: a divider the user
 * drags (or taps) across, the scan left of it and the original right of it. The scan is the card
 * cut out of the photo and straightened ([com.hawwwran.mtgscanner.vision.CardCrops]); without a
 * crop, the photo's middle at the card's shape.
 */
@Composable
fun ScanVsOriginalDialog(scan: ScanEntity, onDismiss: () -> Unit) {
    val crops = rememberContainer().crops
    val crop by produceState<CropState>(CropState.Loading, scan.id) { value = CropState.Done(crops.cropOf(scan)) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            when (val c = crop) {
                CropState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                is CropState.Done -> ScanVsOriginal(
                    scan = c.file ?: File(scan.photoPath),
                    scanIsCrop = c.file != null,
                    original = scan.largeImageUrl,
                    modifier = Modifier.align(Alignment.Center).padding(16.dp),
                )
            }
            Label("Your scan", Modifier.align(Alignment.TopStart))
            Label("Scryfall", Modifier.align(Alignment.TopEnd).padding(end = 48.dp))
            IconButton(onClick = onDismiss, modifier = Modifier.align(Alignment.TopEnd)) {
                Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White)
            }
        }
    }
}

private sealed interface CropState {
    data object Loading : CropState
    data class Done(val file: File?) : CropState
}

@Composable
private fun Label(text: String, modifier: Modifier) {
    Text(text, color = Color.White, style = MaterialTheme.typography.labelLarge, modifier = modifier.padding(16.dp))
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
private const val CARD_ASPECT = 63f / 88f
