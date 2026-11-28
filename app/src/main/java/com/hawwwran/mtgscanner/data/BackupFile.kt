package com.hawwwran.mtgscanner.data

import com.hawwwran.mtgscanner.data.db.DeckEntity
import com.hawwwran.mtgscanner.data.db.PricePoint
import com.hawwwran.mtgscanner.data.db.ScanEntity
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.decodeToSequence
import kotlinx.serialization.json.encodeToStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * What a backup file holds: decks, every column of their scans and the photos, so a deck
 * exported, deleted and imported is as it was. A ZIP of [BACKUP_ENTRY] (this, as JSON) and
 * the photos under `photos/` (the card crops too, when made, and the decks' covers). [kind]
 * says whether it is one deck's or everything (then with the [settings], and every printing's
 * price history as [PRICES_ENTRY] beside it).
 */
@Serializable
data class Backup(
    val app: String = APP,
    val format: Int = FORMAT,
    val kind: Kind,
    val exportedAt: Long,
    val decks: List<BackupDeck>,
    val scans: List<BackupScan>,
    val settings: BackupSettings? = null,
) {
    enum class Kind { DECK, ALL }

    /** Cards in the file, copies included, as an import stores them ([toEntity]). */
    val cards: Int get() = scans.sumOf { it.storedCopies }

    companion object {
        const val APP = "mtgscanner"
        const val FORMAT = 1
    }
}

/**
 * [key] ties scans to it within the file; ids are given anew on import. [inTotal] is missing in
 * files from before it: counted. [cover] is the cover photo's entry, "" for none. [kind] is a
 * [DeckKind] name; files from before binders hold decks. [format] is the [Format] key it is
 * checked against (null for none, and in files from before formats).
 */
@Serializable
data class BackupDeck(
    val key: Int,
    val name: String,
    val createdAt: Long,
    val inTotal: Boolean = true,
    val cover: String = "",
    val kind: String = DeckKind.DECK.name,
    val format: String? = null,
)

/** A [ScanEntity] without its ids and file path: [deck] is a [BackupDeck.key] (null = Unsorted), [photo] the photo's entry ("" for none). */
@Serializable
data class BackupScan(
    val deck: Int?,
    val photo: String,
    val createdAt: Long,
    val source: String,
    val ocrText: String,
    val scryfallId: String,
    val name: String,
    val setCode: String,
    val setName: String,
    val collectorNumber: String,
    val lang: String,
    val rarity: String,
    val imageUrl: String?,
    val priceEur: Double?,
    val priceEurFoil: Double?,
    val priceUsd: Double?,
    val priceUsdFoil: Double?,
    val priceUsdEtched: Double?,
    val pricesAt: Long,
    val method: String,
    val nameAgrees: Boolean?,
    val finishes: String,
    val starLines: String,
    val finishByHand: String?,
    val colorIdentity: String?,
    /** Missing in files from before deck parts: main. */
    val board: String = "MAIN",
    /** Missing in files from before it: the card's own language, whose printing a scan kept then. */
    val printingLang: String? = null,
    /** Missing in files from before it: one. */
    val copies: Int = 1,
    /** Missing in files from before it: counted. */
    val inTotal: Boolean = true,
) {
    /** A count the app never writes (hand-edited, damaged) is brought into range. */
    val storedCopies: Int get() = copies.coerceIn(1, MAX_COPIES)
}

/**
 * A printing's price history ([PricePoint]s): [at] the retrievals' times, oldest first, each price
 * column's values at the same index (null in the file where a retrieval had none). Arrays, not an
 * object per retrieval: the history grows with every refresh, and a backup holds all of it.
 */
@Serializable
class BackupPrices(
    val scryfallId: String,
    val at: LongArray,
    @Serializable(with = PriceColumnSerializer::class) val eur: DoubleArray,
    @Serializable(with = PriceColumnSerializer::class) val eurFoil: DoubleArray,
    @Serializable(with = PriceColumnSerializer::class) val usd: DoubleArray,
    @Serializable(with = PriceColumnSerializer::class) val usdFoil: DoubleArray,
    @Serializable(with = PriceColumnSerializer::class) val usdEtched: DoubleArray,
) {
    /** Back as points; a row without a price, or past a column cut short (hand-edited, damaged), is left out. */
    fun toPoints(): List<PricePoint> {
        val rows = minOf(at.size, eur.size, eurFoil.size, usd.size, usdFoil.size, usdEtched.size)
        val price = { column: DoubleArray, row: Int -> column[row].takeUnless { it.isNaN() } }
        return (0 until rows).mapNotNull { i ->
            pricePoint(scryfallId, at[i], price(eur, i), price(eurFoil, i), price(usd, i), price(usdFoil, i), price(usdEtched, i))
        }
    }
}

/** A price column as a JSON array of prices, null where none (NaN in memory: JSON has no NaN). */
private object PriceColumnSerializer : KSerializer<DoubleArray> {
    private val list = ListSerializer(Double.serializer().nullable)
    override val descriptor: SerialDescriptor = list.descriptor

    override fun serialize(encoder: Encoder, value: DoubleArray) = encoder.encodeSerializableValue(list, value.map { it.takeUnless(Double::isNaN) })

    override fun deserialize(decoder: Decoder): DoubleArray = decoder.decodeSerializableValue(list).map { it ?: Double.NaN }.toDoubleArray()
}

@Serializable
data class BackupSettings(val currency: String, val beep: Boolean, val vibrate: Boolean, val sortKey: String, val sortAscending: Boolean)

fun ScanEntity.toBackup(deck: Int?, photo: String) = BackupScan(
    deck, photo, createdAt, source, ocrText, scryfallId, name, setCode, setName, collectorNumber, lang, rarity, imageUrl,
    priceEur, priceEurFoil, priceUsd, priceUsdFoil, priceUsdEtched, pricesAt, method, nameAgrees, finishes, starLines,
    finishByHand, colorIdentity, board, printingLang, copies, inTotal,
)

/**
 * Unsorted ([deckId] null) and a binder ([hasParts] false) have no parts: their cards are main
 * whatever the file says.
 */
fun BackupScan.toEntity(deckId: Long?, photoPath: String, hasParts: Boolean = deckId != null) = ScanEntity(
    createdAt = createdAt, source = source, photoPath = photoPath, ocrText = ocrText, scryfallId = scryfallId, name = name,
    setCode = setCode, setName = setName, collectorNumber = collectorNumber, lang = lang, rarity = rarity, imageUrl = imageUrl,
    priceEur = priceEur, priceEurFoil = priceEurFoil, priceUsd = priceUsd, priceUsdFoil = priceUsdFoil,
    priceUsdEtched = priceUsdEtched, pricesAt = pricesAt, method = method, nameAgrees = nameAgrees, finishes = finishes,
    starLines = starLines, finishByHand = finishByHand, deckId = deckId, colorIdentity = colorIdentity,
    board = if (hasParts) board else Board.MAIN.name,
    printingLang = printingLang ?: lang,
    copies = storedCopies,
    inTotal = inTotal,
)

/** The decks as the file keeps them, numbered from 1. */
fun backupDecks(decks: List<DeckEntity>): Map<Long, BackupDeck> =
    decks.mapIndexed { i, deck ->
        val cover = deck.coverPath?.let { photoEntry(File(it)) }.orEmpty()
        deck.id to BackupDeck(i + 1, deck.name, deck.createdAt, deck.inTotal, cover, deck.kind, deck.format)
    }.toMap()

/**
 * The text decklist tools take (Arena, Moxfield, Archidekt): "4 Lightning Bolt (M10) 146", one
 * line per printing, by name. With commanders, a sideboard or maybe part, each part under its
 * heading ("Commander", "Deck", "Sideboard", "Maybeboard"), a blank line between them.
 */
fun decklist(scans: List<ScanEntity>): String {
    // Tokens are no deck card: deck sites and Arena don't take them.
    val parts = scans.filter { Board.of(it.board) != Board.TOKENS }.groupBy { Board.of(it.board) }
    val lines = { cards: List<ScanEntity> ->
        cards.groupBy { Triple(it.name, it.setCode, it.collectorNumber) }
            .entries
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.key.first })
            .joinToString("\n") { (printing, rows) ->
                "${rows.sumOf { it.copies }} ${printing.first} (${printing.second.uppercase()}) ${printing.third}"
            }
    }
    if (parts.keys.all { it == Board.MAIN }) return lines(parts[Board.MAIN].orEmpty())
    return Board.entries.mapNotNull { board -> parts[board]?.let { "${board.header}\n${lines(it)}" } }.joinToString("\n\n")
}

private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

private const val BACKUP_ENTRY = "backup.json"
private const val PHOTOS = "photos/"

/**
 * A full backup's price history ([BackupPrices], a JSON array): an entry of its own, so it is
 * written and read a printing at a time ([backupPricesIn]), and one that can't be read costs the
 * history, not the cards. Staged with the photos on import.
 */
private const val PRICES_ENTRY = "prices.json"

fun isPricesEntry(name: String): Boolean = name == PRICES_ENTRY

/** The price history [readBackup] staged among [staged] files; null for a backup without one. */
fun stagedPrices(staged: Map<String, File>): File? = staged[PRICES_ENTRY]

/**
 * Writes [backup], its [prices] (a full backup's history) and the [files] it names (entry name to
 * file; missing files are left out) as a ZIP.
 */
@OptIn(ExperimentalSerializationApi::class) // encodeToStream, unchanged since 1.3
fun writeBackup(out: OutputStream, backup: Backup, files: Map<String, File>, prices: List<BackupPrices> = emptyList()) {
    ZipOutputStream(out.buffered()).use { zip ->
        // The JSON compressed (the price history is mostly numbers); JPEGs don't shrink, stored as they are.
        zip.setLevel(Deflater.DEFAULT_COMPRESSION)
        zip.putNextEntry(ZipEntry(BACKUP_ENTRY))
        json.encodeToStream(Backup.serializer(), backup, zip)
        zip.closeEntry()
        if (prices.isNotEmpty()) {
            zip.putNextEntry(ZipEntry(PRICES_ENTRY))
            // Streamed: not a string of tens of MB first (the list itself is built whole, compactly).
            json.encodeToStream(ListSerializer(BackupPrices.serializer()), prices, zip)
            zip.closeEntry()
        }
        zip.setLevel(Deflater.NO_COMPRESSION)
        for ((name, file) in files) {
            if (!file.exists()) continue
            zip.putNextEntry(ZipEntry(name))
            file.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
        }
    }
}

/**
 * The price history staged from a backup's [PRICES_ENTRY], a printing at a time as it is read
 * from [input]: never the whole of it in memory. An entry that can't be read throws where it is
 * (what came before is read), as the history is best effort to whoever records it.
 */
@OptIn(ExperimentalSerializationApi::class) // decodeToSequence, unchanged since 1.3
fun backupPricesIn(input: InputStream): Sequence<BackupPrices> =
    json.decodeToSequence(input, BackupPrices.serializer(), DecodeSequenceMode.ARRAY_WRAPPED)

/** The entry name a scan's photo (or its crop) is kept under. */
fun photoEntry(file: File): String = PHOTOS + file.name

/**
 * Reads a backup ZIP. Each photo entry is written to the file [stage] gives for its name (null
 * skips it); returns the backup and the staged files by entry name. Throws [IOException] for a
 * file that isn't a backup of this app (the caller deletes what was staged).
 */
@OptIn(ExperimentalSerializationApi::class) // decodeFromStream, unchanged since 1.3
fun readBackup(input: InputStream, stage: (String) -> File?, staged: MutableMap<String, File>): Backup {
    var backup: Backup? = null
    ZipInputStream(input.buffered()).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            val name = entry.name
            when {
                entry.isDirectory -> Unit
                name == BACKUP_ENTRY -> backup = try {
                    json.decodeFromStream(Backup.serializer(), zip)
                } catch (e: IllegalArgumentException) {
                    throw IOException("Not a backup of this app (${e.message})", e)
                }
                // A second history (a damaged or crafted file): the first stands.
                name == PRICES_ENTRY && name in staged -> Unit
                // One level under photos/, or the price history, nothing else: a crafted name mustn't leave the folder.
                name == PRICES_ENTRY || name.startsWith(PHOTOS) && '/' !in name.removePrefix(PHOTOS) && ".." !in name -> {
                    val file = stage(name) ?: continue
                    // Listed before it is written: a copy failing halfway is cleaned up too.
                    staged[name] = file
                    file.outputStream().use { zip.copyTo(it) }
                }
            }
        }
    }
    val read = backup ?: throw IOException("Not a backup of this app (no $BACKUP_ENTRY)")
    if (read.app != Backup.APP || read.format > Backup.FORMAT) throw IOException("Not a backup this version can read")
    return read
}
