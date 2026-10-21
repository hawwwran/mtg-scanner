package com.hawwwran.mtgscanner.ui.decks

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hawwwran.mtgscanner.data.Board
import com.hawwwran.mtgscanner.data.ForgeDeck
import com.hawwwran.mtgscanner.data.ForgeImport
import com.hawwwran.mtgscanner.ui.count
import com.hawwwran.mtgscanner.ui.inBackground
import com.hawwwran.mtgscanner.ui.rememberContainer
import com.hawwwran.mtgscanner.ui.then
import com.hawwwran.mtgscanner.ui.toast

/**
 * A Forge deck read and not imported yet ([ForgeImport.awaiting]): its name, format and cards,
 * for the user to see it is the file they meant (the user asked for it). Import looks the cards
 * up and adds them in the background.
 */
@Composable
fun ForgeImportDialog() {
    val context = LocalContext.current.applicationContext
    val container = rememberContainer()
    val forge = container.forgeImport
    val pending by forge.awaiting.collectAsStateWithLifecycle()
    val asked = pending ?: return
    AlertDialog(
        onDismissRequest = { forge.answered(asked) },
        title = { Text("Import this deck?") },
        text = { Text(forgeSummary(asked.deck) + "\n\n" + forgeDestination(asked.deck, asked.target)) },
        confirmButton = {
            TextButton(onClick = {
                // A second tap before the dialog went would import it twice.
                if (!forge.answered(asked)) return@TextButton
                container.inBackground(context, "Couldn't import") {
                    when (val target = asked.target) {
                        ForgeImport.Target.NewDeck -> forgeImported(forge.importAsDeck(asked.deck), into = false)
                        is ForgeImport.Target.IntoDeck -> forgeImported(forge.importInto(asked.deck, target.deckId, target.name), into = true)
                    }
                }.then(container) { toast(context, it) }
            }) { Text("Import") }
        },
        dismissButton = { TextButton(onClick = { forge.answered(asked) }) { Text("Cancel") } },
    )
}

/**
 * The deck as the file has it: name, format (Forge's own name for one the app doesn't check),
 * the cards with each part's count when it has more than the main deck, and the cards of
 * sections without a part here, which stay out.
 */
internal fun forgeSummary(deck: ForgeDeck): String {
    val format = deck.format?.title ?: deck.deckType?.let { "none (Forge: $it)" } ?: "none"
    val parts = Board.entries.mapNotNull { board ->
        deck.cards.filter { it.board == board }.sumOf { it.count }.takeIf { it > 0 }?.let { board to it }
    }
    val total = count(parts.sumOf { it.second }, "card")
    val cards = if (parts.all { it.first == Board.MAIN }) total else "$total: " + parts.joinToString { (board, n) -> "$n ${board.title.lowercase()}" }
    val leftOut = deck.cards.filter { it.board == null }.sumOf { it.count }
    return listOfNotNull(
        deck.title,
        "Format: $format",
        cards,
        "${count(leftOut, "card")} of planes, schemes and the like left out".takeIf { leftOut > 0 },
    ).joinToString("\n")
}

/**
 * Where the cards go, and what of the file doesn't carry over there: into a deck, its format stays
 * (the file's is only shown), and a binder or Unsorted takes every part as one list.
 */
internal fun forgeDestination(deck: ForgeDeck, target: ForgeImport.Target): String = when (target) {
    ForgeImport.Target.NewDeck -> "It becomes a new deck."
    is ForgeImport.Target.IntoDeck -> {
        val parts = deck.cards.mapNotNull { it.board }.toSet()
        "Its cards go into ${target.name}" + when {
            !target.hasParts && parts.any { it != Board.MAIN } -> ", all in one list (it has no commander or sideboard)."
            target.hasParts && deck.format != null -> ", which keeps its own format."
            else -> "."
        }
    }
}

/**
 * What a Forge deck's import did: "Added 58 cards to Goblins" ([into]) or "Imported Goblins: 58
 * cards", the cards of sections left out, then the cards Scryfall didn't know, counted before
 * they are named: Android 12 on cuts a toast after two lines.
 */
internal fun forgeImported(result: ForgeImport.Imported, into: Boolean): String {
    val added = count(result.cards, "card")
    val head = if (into) "Added $added to ${result.deckName}" else "Imported ${result.deckName}: $added"
    val leftOut = if (result.leftOut > 0) ", ${result.leftOut} from other sections left out" else ""
    val missing = if (result.missing.isEmpty()) "" else ", ${result.missing.size} not found: ${result.missing.joinToString(", ")}"
    return head + leftOut + missing
}
