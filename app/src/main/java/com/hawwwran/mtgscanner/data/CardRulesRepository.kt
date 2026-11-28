package com.hawwwran.mtgscanner.data

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.util.Log
import com.hawwwran.mtgscanner.data.db.CardRulesEntity
import com.hawwwran.mtgscanner.data.db.ScanDatabase
import com.hawwwran.mtgscanner.data.db.ScanEntity
import com.hawwwran.mtgscanner.data.scryfall.ScryfallCard
import java.io.File
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A card's rules and when they were last known true: the bundle's build or Scryfall's answer. */
data class KnownRules(val rules: CardRules, val asOf: Long)

/** The bundled card database's rules for some names, as of the Scryfall data it was built from. */
class BundledRules(val asOf: Long, val rules: Map<String, CardRules>)

/** A deck checked against every format at once (the picker shows them all); [asOf]: its oldest card rules, null when none were known. */
class DeckChecks(val results: Map<Format, Validation>, val asOf: Long?)

/**
 * Card rules by name (`docs/plans/legality.md`): the bundled card database's ([cardDb], written
 * by tools/carddb/build_db.py), or the ones Scryfall gave on a refresh or an add (`card_rules`),
 * which win when fetched after the bundle's Scryfall data (the user: "updated data being more
 * correct than built-in db"). [installed] waits for the app's startup to install a newer bundled database:
 * read before that, a deck opened at once was checked against the old one.
 */
class CardRulesRepository(db: ScanDatabase, private val cardDb: File, private val installed: suspend () -> Unit) {
    private val saved = db.cardRules()

    /** Never fails: a source that can't be read leaves its cards to the other, or unchecked. */
    suspend fun rulesFor(names: Collection<String>): Map<String, KnownRules> = withContext(Dispatchers.IO) {
        installed()
        val wanted = names.distinct()
        val kept = try {
            wanted.chunked(MAX_NAMES).flatMap { saved.get(it) }
        } catch (e: SQLiteException) {
            Log.w(TAG, "Kept card rules unreadable", e)
            emptyList()
        }
        newest(readBundled(wanted), kept)
    }

    /** The deck's scans against every format; milliseconds for a deck, so done whenever it is shown. */
    suspend fun check(scans: List<ScanEntity>): DeckChecks = checkDeck(scans, rulesFor(scans.map { it.name }))

    private fun readBundled(names: List<String>): BundledRules? {
        if (!cardDb.exists()) return null
        return try {
            SQLiteDatabase.openDatabase(cardDb.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                val meta = db.rawQuery("SELECT key, value FROM meta WHERE key IN ('bulk_updated_at', 'built_at', 'legality_formats')", null).use { c ->
                    buildMap { while (c.moveToNext()) put(c.getString(0), c.getString(1)) }
                }
                // A database built before the cards table has no rules: every card is unchecked.
                val formats = meta["legality_formats"]?.split(',') ?: return null
                // The data's own date, not the build's: a refresh between the two is newer.
                val asOf = (meta["bulk_updated_at"] ?: meta["built_at"])?.let { OffsetDateTime.parse(it).toInstant().toEpochMilli() } ?: 0
                // A database from before the paper rarities has the rest: rarities then come from the scans.
                val hasRarities = db.rawQuery("SELECT name FROM pragma_table_info('cards') WHERE name = 'uncommon'", null).use { it.count > 0 }
                val rarities = if (hasRarities) "common, uncommon" else "NULL, NULL"
                val rules = names.chunked(MAX_NAMES).flatMap { chunk ->
                    val sql = "SELECT name, legalities, type_line, oracle_text, $rarities FROM cards " +
                        "WHERE name IN (${chunk.joinToString(",") { "?" }})"
                    db.rawQuery(sql, chunk.toTypedArray()).use { c ->
                        buildList {
                            while (c.moveToNext()) {
                                val legalities = Legality.fromLetters(formats, c.getString(1))
                                val common = if (c.isNull(4)) null else c.getInt(4) == 1
                                val uncommon = if (c.isNull(5)) null else c.getInt(5) == 1
                                add(CardRules(c.getString(0), legalities, c.getString(2), c.getString(3), common, uncommon))
                            }
                        }
                    }
                }
                BundledRules(asOf, rules.associateBy { it.name })
            }
        } catch (e: SQLiteException) {
            Log.w(TAG, "No card rules from $cardDb", e)
            null
        } catch (e: DateTimeParseException) {
            Log.w(TAG, "No card rules from $cardDb", e)
            null
        }
    }

    private companion object {
        const val TAG = "CardRules"

        // Under SQLite's limit on query parameters.
        const val MAX_NAMES = 500
    }
}

/**
 * Each name's rules from the newer source: a row fetched after the bundle's data beats it, keeping
 * the bundle's paper rarities (one card object tells only its own printing's).
 */
fun newest(bundled: BundledRules?, saved: List<CardRulesEntity>): Map<String, KnownRules> {
    val known = bundled?.rules?.mapValues { KnownRules(it.value, bundled.asOf) }.orEmpty().toMutableMap()
    for (row in saved) {
        val other = known[row.name]
        if (other == null || row.fetchedAt > other.asOf) {
            known[row.name] = KnownRules(row.toRules(other?.rules?.printedCommon, other?.rules?.printedUncommon), row.fetchedAt)
        }
    }
    return known
}

/** [scans] against every [Format], with the rules [known] for their names; the Tokens part is no deck card. */
fun checkDeck(scans: List<ScanEntity>, known: Map<String, KnownRules>): DeckChecks {
    val entries = scans.filter { Board.of(it.board) != Board.TOKENS }.map { DeckEntry(it.id, it.name, Board.of(it.board), it.copies, it.colorIdentity, known[it.name]?.rules, it.rarity) }
    return DeckChecks(
        Format.entries.associateWith { validate(entries, it) },
        scans.filter { Board.of(it.board) != Board.MAYBE && Board.of(it.board) != Board.TOKENS }.mapNotNull { known[it.name]?.asOf }.minOrNull(),
    )
}

/** What Scryfall's answer says about the card's rules, to keep ([CardRulesEntity]). */
fun ScryfallCard.rulesRow(): CardRulesEntity = CardRulesEntity(
    name = name,
    legalities = legalities.entries.joinToString(",") { (format, value) -> "$format:${Legality.ofScryfall(value).letter}" },
    // Joined as the card database joins a double-faced card's faces.
    typeLine = typeLine ?: cardFaces.orEmpty().joinToString(" // ") { it.typeLine.orEmpty() },
    oracleText = oracleText ?: cardFaces.orEmpty().joinToString("\n//\n") { it.oracleText.orEmpty() },
    fetchedAt = fetchedAt,
)

/** [printedCommon] / [printedUncommon]: the paper rarities, which a kept row doesn't have. */
fun CardRulesEntity.toRules(printedCommon: Boolean? = null, printedUncommon: Boolean? = null): CardRules {
    val pairs = legalities.split(',').filter { ':' in it }.associate { it.substringBefore(':') to Legality.ofLetter(it.substringAfter(':').first()) }
    return CardRules(name, pairs, typeLine, oracleText, printedCommon, printedUncommon)
}
