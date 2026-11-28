package com.hawwwran.mtgscanner.ui.update

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hawwwran.mtgscanner.ui.rememberContainer
import com.hawwwran.mtgscanner.ui.toast
import com.hawwwran.mtgscanner.update.UpdateState
import com.hawwwran.mtgscanner.update.Updater

/**
 * A yellow bar while a newer release is out: Install downloads it (in the background, so leaving
 * the screen doesn't stop it) and opens Android's installer once it is ready and this screen is
 * shown: Android blocks starting it from the background. The cross hides the bar until the next
 * release.
 */
@Composable
fun UpdateBar() {
    val context = LocalContext.current
    val updater = rememberContainer().updater
    // Collected only while the screen is started: a download finished meanwhile is picked up on return.
    val state by updater.state.collectAsStateWithLifecycle()
    val ready = state as? UpdateState.Ready
    LaunchedEffect(ready) {
        ready ?: return@LaunchedEffect
        when (updater.install(context, ready.apk)) {
            Updater.InstallStart.LAUNCHED -> Unit
            Updater.InstallStart.NEEDS_PERMISSION -> toast(context, "Allow MTG Scanner to install apps, then tap Install again")
            Updater.InstallStart.FAILED -> toast(context, "Couldn't open the installer")
        }
        updater.handedOver()
    }
    val release = when (val s = state) {
        is UpdateState.Available -> s.release
        is UpdateState.Downloading -> s.release
        is UpdateState.Ready -> s.release
        UpdateState.None -> return
    }
    val text = when (val s = state) {
        // In the background Android freezes the app: the download waits for its return.
        is UpdateState.Downloading -> "Downloading version ${release.versionName}: ${s.percent} % (keep the app open)"
        is UpdateState.Available -> if (s.failed) "Version ${release.versionName}: download cut short; Install goes on" else "Version ${release.versionName} is available"
        else -> "Version ${release.versionName} is ready"
    }
    Row(
        Modifier.fillMaxWidth().background(BAR).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = INK, modifier = Modifier.weight(1f))
        if (state is UpdateState.Available) {
            TextButton(onClick = { updater.download(release) }) { Text("Install", color = INK) }
            IconButton(onClick = { updater.dismiss(release) }) {
                Icon(Icons.Default.Close, contentDescription = "Hide until the next version", tint = INK)
            }
        }
    }
}

// Yellow in light and dark alike, with dark text on it.
private val BAR = Color(0xFFFFD54F)
private val INK = Color(0xFF1F1B00)
