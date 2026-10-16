package com.hawwwran.mtgscanner.ui.scan

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.hawwwran.mtgscanner.data.db.ScanEntity
import kotlinx.coroutines.delay

/**
 * The deck's newest scans as a row of toolbars, the newest last and shown. Swiping right brings
 * earlier ones back to fix; swiping left returns. [onBrowse] tells whether an earlier one is
 * shown: the scanner holds meanwhile, so the next card can't be added while the user fixes one.
 * A new newest scan (an add, an Undo) brings the row back to it.
 */
@Composable
fun ScanHistory(
    scans: List<ScanEntity>,
    onBrowse: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    toolbar: @Composable (ScanEntity) -> Unit,
) {
    val pager = rememberPagerState(initialPage = scans.lastIndex) { scans.size }
    val newest = scans.last().id
    // An earlier scan the user swiped to; null while the newest is followed. Not the page index:
    // right after an add the pager is still a page short of the new newest, which isn't browsing.
    var viewing by remember { mutableStateOf<Long?>(null) }
    val current by rememberUpdatedState(scans)
    LaunchedEffect(newest) {
        viewing = null
        pager.animateScrollToPage(current.lastIndex)
    }
    LaunchedEffect(pager.settledPage) {
        viewing = current.getOrNull(pager.settledPage)?.id?.takeIf { it != current.last().id }
    }
    val earlier = viewing != null
    LaunchedEffect(earlier) { onBrowse(earlier) }
    DisposableEffect(Unit) { onDispose { onBrowse(false) } }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (earlier) {
            Text(
                "Earlier scan, ${scans.lastIndex - pager.settledPage} back · swipe left for the newest",
                color = Color.White,
                style = MaterialTheme.typography.labelMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.5f)).padding(vertical = 2.dp),
            )
        }
        HorizontalPager(
            state = pager,
            contentPadding = PaddingValues(horizontal = 12.dp),
            pageSpacing = 8.dp,
            key = { scans[it].id },
        ) { page -> toolbar(scans[page]) }
    }
}

/**
 * Big icons over the camera: pause while frames aren't read ([running] false), a play blink when
 * reading starts again, a check blink with each add's beep ([matched] counts the adds).
 */
@Composable
fun ScanStateOverlay(running: Boolean, matched: Int, modifier: Modifier = Modifier) {
    var starts by remember { mutableIntStateOf(0) }
    var wasRunning by remember { mutableStateOf(running) }
    LaunchedEffect(running) {
        if (running && !wasRunning) starts++
        wasRunning = running
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        if (!running) BigIcon(Icons.Default.Pause, "Scanning paused")
        Blink(starts, Icons.Default.PlayArrow, "Scanning")
        Blink(matched, Icons.Default.Check, "Card added", background = Color(0xCC2E7D32))
    }
}

/** [icon], shown for a moment each time [count] goes up. */
@Composable
private fun Blink(count: Int, icon: ImageVector, description: String, background: Color = SCRIM) {
    if (count == 0) return
    val alpha = remember { Animatable(0f) }
    LaunchedEffect(count) {
        alpha.snapTo(1f)
        delay(350)
        alpha.animateTo(0f, tween(450))
    }
    if (alpha.value > 0f) BigIcon(icon, description, background, Modifier.alpha(alpha.value))
}

@Composable
private fun BigIcon(icon: ImageVector, description: String, background: Color = SCRIM, modifier: Modifier = Modifier) {
    Box(modifier.size(120.dp).background(background, CircleShape), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = description, tint = Color.White, modifier = Modifier.size(80.dp))
    }
}

private val SCRIM = Color.Black.copy(alpha = 0.5f)
