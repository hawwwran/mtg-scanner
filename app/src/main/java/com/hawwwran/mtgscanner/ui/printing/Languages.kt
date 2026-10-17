package com.hawwwran.mtgscanner.ui.printing

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue

/** The languages Magic cards are printed in, by Scryfall's codes (shown uppercased, as elsewhere). */
val CARD_LANGUAGES = listOf(
    "en" to "English",
    "de" to "German",
    "fr" to "French",
    "it" to "Italian",
    "es" to "Spanish",
    "pt" to "Portuguese",
    "ja" to "Japanese",
    "ko" to "Korean",
    "ru" to "Russian",
    "zhs" to "Chinese (simplified)",
    "zht" to "Chinese (traditional)",
    "ph" to "Phyrexian",
)

/**
 * Picks the physical card's language; [anchor] draws what opens it. [onOpenChange] tells when
 * the menu is up (the scanner holds meanwhile).
 */
@Composable
fun LanguagePicker(
    lang: String,
    onPick: (String) -> Unit,
    onOpenChange: (Boolean) -> Unit = {},
    anchor: @Composable (open: () -> Unit) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val openChange by rememberUpdatedState(onOpenChange)
    LaunchedEffect(open) { openChange(open) }
    DisposableEffect(Unit) { onDispose { openChange(false) } }
    Box {
        anchor { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            CARD_LANGUAGES.forEach { (code, name) ->
                DropdownMenuItem(
                    text = { Text("$name (${code.uppercase()})") },
                    // Also the current one: a scan stored before the English price rule gets it then.
                    onClick = {
                        open = false
                        onPick(code)
                    },
                    trailingIcon = if (code == lang) {
                        { Icon(Icons.Default.Check, contentDescription = "Current") }
                    } else {
                        null
                    },
                )
            }
        }
    }
}
