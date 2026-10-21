package com.hawwwran.mtgscanner.ui.decks

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.hawwwran.mtgscanner.data.Backup
import com.hawwwran.mtgscanner.data.Backups
import com.hawwwran.mtgscanner.data.ForgeImport
import com.hawwwran.mtgscanner.data.UNSORTED_ID
import com.hawwwran.mtgscanner.ui.count
import com.hawwwran.mtgscanner.ui.inBackground
import com.hawwwran.mtgscanner.ui.rememberContainer
import com.hawwwran.mtgscanner.ui.then
import com.hawwwran.mtgscanner.ui.toast
import java.time.LocalDate

/**
 * File actions for the decks on one screen: export a deck as a backup (cards, photos, everything
 * an import needs to bring it back as it was), its decklist (the text other tools take) to a file
 * or the clipboard, and import a deck file's cards into a deck (a deck backup's, or a Forge
 * deck's). [deckId] null = Unsorted. One set of system pickers serves every deck; which deck
 * asked is kept across the picker (also when the system recreates the screen meanwhile).
 */
class DeckFiles internal constructor(
    val export: (deckId: Long?, name: String) -> Unit,
    val exportList: (deckId: Long?, name: String) -> Unit,
    val copyList: (deckId: Long?, name: String) -> Unit,
    val importCards: (deckId: Long?, name: String) -> Unit,
)

/** The work runs on the app's scope, so leaving the screen doesn't cut it off. */
@Composable
fun rememberDeckFiles(): DeckFiles {
    val context = LocalContext.current.applicationContext
    val container = rememberContainer()
    val backups = container.backups
    var askedId by rememberSaveable { mutableLongStateOf(UNSORTED_ID) }
    var askedName by rememberSaveable { mutableStateOf("") }
    val asked = { askedId.takeIf { it != UNSORTED_ID } }
    val noteAsked = { deckId: Long?, name: String ->
        askedId = deckId ?: UNSORTED_ID
        askedName = name
    }
    val exportZip = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ZIP)) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val (deckId, name) = asked() to askedName
        container.inBackground(context, "Couldn't export $name") { backups.exportDeck(deckId, uri) }
            .then(container) { toast(context, "Exported $name (${count(it, "card")})") }
    }
    val exportText = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val (deckId, name) = asked() to askedName
        container.inBackground(context, "Couldn't export the list") { backups.writeText(uri, backups.decklist(deckId)) }
            .then(container) { toast(context, "List of $name saved") }
    }
    val importFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val (deckId, name) = asked() to askedName
        container.inBackground(context, "Couldn't import") {
            container.forgeImport.read(uri)?.let { forge ->
                return@inBackground forgeImported(container.forgeImport.importInto(forge, deckId, name), into = true)
            }
            val staged = backups.read(uri)
            if (staged.backup.kind == Backup.Kind.DECK) {
                "Added ${count(backups.import(staged, Backups.Target.IntoDeck(deckId)).cards, "card")} to $name"
            } else {
                backups.discard(staged)
                "That's a full backup: import it in Settings"
            }
        }.then(container) { toast(context, it) }
    }
    return DeckFiles(
        export = { deckId, name ->
            noteAsked(deckId, name)
            exportZip.launch(fileName(name, "zip"))
        },
        exportList = { deckId, name ->
            noteAsked(deckId, name)
            exportText.launch(fileName(name, "txt"))
        },
        copyList = { deckId, _ ->
            // "List": a deck's decklist or a binder's card list.
            container.inBackground(context, "Couldn't copy the list") { backups.decklist(deckId) }.then(container) { text ->
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Card list", text))
                // Android 13 on shows its own note of a copy.
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) toast(context, "List copied")
            }
        },
        importCards = { deckId, name ->
            noteAsked(deckId, name)
            importFile.launch(IMPORT_TYPES)
        },
    )
}

/**
 * What a Forge deck's import did: "Added 58 cards to Goblins" ([into]) or "Imported Goblins (58
 * cards)", then the first cards Scryfall didn't know (Android 12 on shows two lines of a toast)
 * and the cards of sections left out.
 */
internal fun forgeImported(result: ForgeImport.Imported, into: Boolean): String {
    val added = count(result.cards, "card")
    val missing = result.missing.takeIf { it.isNotEmpty() }?.let { names ->
        "; not found: " + names.take(2).joinToString(", ") + if (names.size > 2) " and ${names.size - 2} more" else ""
    }.orEmpty()
    val leftOut = if (result.leftOut > 0) "; ${count(result.leftOut, "card")} of other sections left out" else ""
    return (if (into) "Added $added to ${result.deckName}" else "Imported ${result.deckName} ($added)") + missing + leftOut
}

/** "Green deck 2026-10-16.zip": the name without the characters file systems refuse. */
internal fun fileName(name: String, extension: String) = "${name.replace(UNSAFE, "_")} ${LocalDate.now()}.$extension"

private val UNSAFE = Regex("""[\\/:*?"<>|]""")

internal const val ZIP = "application/zip"
/** Backups and Forge decks (`.dck`, which most file providers call octet-stream or text). */
internal val IMPORT_TYPES = arrayOf(ZIP, "application/x-zip-compressed", "application/octet-stream", "text/*")
