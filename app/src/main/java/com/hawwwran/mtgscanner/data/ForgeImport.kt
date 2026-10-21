package com.hawwwran.mtgscanner.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.hawwwran.mtgscanner.data.db.DeckEntity
import com.hawwwran.mtgscanner.data.scryfall.ScryfallCard
import com.hawwwran.mtgscanner.data.scryfall.ScryfallClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream

/**
 * Forge deck files ([ForgeDeck]) into a deck: every card looked up on Scryfall first, then all
 * added at once ([ScanRepository.addImported]), without photos, as cards added by name are. A
 * card Scryfall doesn't know (a typo, an online-only card) is left out and named in the result.
 */
class ForgeImport(private val resolver: ContentResolver, private val scryfall: ScryfallClient, private val scans: ScanRepository) {

    /**
     * The deck in the file, named after the file when it names none; null for a ZIP (a backup of
     * this app). Throws [IOException] when it is neither.
     */
    suspend fun read(uri: Uri): ForgeDeck? = withContext(Dispatchers.IO) {
        val text = resolver.openInputStream(uri)?.use { input ->
            val head = ByteArray(2)
            val headRead = input.readFully(head)
            if (headRead == 2 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()) return@withContext null
            val rest = ByteArray(MAX_BYTES + 1 - headRead)
            val restRead = input.readFully(rest)
            if (headRead + restRead > MAX_BYTES) throw IOException("Not a backup or a Forge deck (too big)")
            (head.copyOf(headRead) + rest.copyOf(restRead)).decodeToString()
        } ?: throw IOException("Can't read that file")
        val deck = parseForgeDeck(text) ?: throw IOException("Not a backup or a Forge deck")
        if (!deck.name.isNullOrBlank()) return@withContext deck
        val file = displayName(uri)?.let { if (it.endsWith(".dck", ignoreCase = true)) it.dropLast(4) else it }
        deck.copy(name = file?.ifBlank { null })
    }

    /** Fills [buffer] or reads to the end; returns how many bytes it read. */
    private fun InputStream.readFully(buffer: ByteArray): Int {
        var n = 0
        while (n < buffer.size) {
            val read = read(buffer, n, buffer.size - n)
            if (read < 0) break
            n += read
        }
        return n
    }

    private fun displayName(uri: Uri): String? = try {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (e: IllegalArgumentException) {
        Log.w(TAG, "No file name for $uri", e)
        null
    }

    /**
     * [cards] added (copies counted) to [deckName], the [missing] card names Scryfall doesn't know,
     * and [leftOut] cards of sections without a part here (planes, schemes, ...).
     */
    data class Imported(val deckName: String, val cards: Int, val missing: List<String>, val leftOut: Int)

    /** Into [deckId] (null = Unsorted), named [deckName] in the result; Unsorted if it was deleted meanwhile. */
    suspend fun importInto(deck: ForgeDeck, deckId: Long?, deckName: String): Imported =
        import(deck) { cards -> if (scans.addImported(cards, deckId) == null && deckId != null) UNSORTED else deckName }

    /** As a new deck, in the format its Deck Type names, if the app has it. */
    suspend fun importAsDeck(deck: ForgeDeck): Imported {
        val name = deck.name?.trim()?.ifEmpty { null } ?: DEFAULT_NAME
        val entity = DeckEntity(name = name, createdAt = System.currentTimeMillis(), format = deck.format?.key)
        return import(deck) { cards ->
            scans.addImported(cards, null, entity)
            name
        }
    }

    /** [add] puts the cards in and names where they went. */
    private suspend fun import(deck: ForgeDeck, add: suspend (List<ImportedCard>) -> String): Imported {
        val (kept, leftOut) = deck.cards.partition { it.board != null }
        if (kept.isEmpty()) throw IOException(if (leftOut.isEmpty()) "No cards in that deck file" else "No main deck, sideboard or commander in that file")
        val found = resolveForge(
            kept.map { it.printing }.distinct(),
            lookup = scryfall::cardsByIdentifier,
            printingsInSet = { card -> card.oracleId?.let { scryfall.printingsIn(it, listOf(card.set)).cards } ?: listOf(card) },
            byName = { name -> scryfall.cardByName(name, null) },
        )
        val cards = kept.mapNotNull { line ->
            val match = found[line.printing] ?: return@mapNotNull null
            ImportedCard(match.card, match.exact, line.count, line.board!!, if (line.foil) foilFinish(match.card) else null)
        }
        val missing = kept.filter { it.printing !in found }.map { it.printing.name }.distinct()
        if (cards.isEmpty()) throw IOException("None of its cards found on Scryfall")
        if (missing.isNotEmpty()) Log.i(TAG, "Not found: ${missing.joinToString("; ")}")
        return Imported(add(cards), cards.sumOf { it.count }, missing, leftOut.sumOf { it.count })
    }

    /** A foil line's finish, as a foil star read off the card would make it; a printing with no shiny finish stays as printed. */
    private fun foilFinish(card: ScryfallCard): Finish? {
        val options = card.finishes.mapNotNull { f -> Finish.entries.firstOrNull { it.scryfall == f } }
        return finishOf(options, byHand = null, starRead = true).takeIf { it != Finish.NONFOIL }
    }

    private companion object {
        const val TAG = "ForgeImport"
        const val DEFAULT_NAME = "Imported deck"
        const val UNSORTED = "Unsorted"

        // A deck file is a few KB; anything this big is something else.
        const val MAX_BYTES = 1 shl 20
    }
}
