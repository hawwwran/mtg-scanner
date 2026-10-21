package com.hawwwran.mtgscanner.data

import com.hawwwran.mtgscanner.data.db.DeckEntity
import com.hawwwran.mtgscanner.data.db.ScanEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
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
 * says whether it is one deck's or everything (then with the [settings]).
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
    val parts = scans.groupBy { Board.of(it.board) }
    val lines = { cards: List<ScanEntity> ->
        cards.groupBy { Triple(it.name, it.setCode, it.collectorNumber) }
            .entries
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.key.first })
            .joinToString("\n") { (printing, rows) ->
                "${rows.sumOf { it.copies }} ${printing.first} (${printing.second.uppercase()}) ${printing.third}"
            }
    }
    if (parts.keys.all { it == Board.MAIN }) return lines(scans)
    return Board.entries.mapNotNull { board -> parts[board]?.let { "${board.header}\n${lines(it)}" } }.joinToString("\n\n")
}

private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

private const val BACKUP_ENTRY = "backup.json"
private const val PHOTOS = "photos/"

/** Writes [backup] and the [files] it names (entry name to file; missing files are left out) as a ZIP. */
fun writeBackup(out: OutputStream, backup: Backup, files: Map<String, File>) {
    ZipOutputStream(out.buffered()).use { zip ->
        // JPEGs don't shrink; stored as they are.
        zip.setLevel(Deflater.NO_COMPRESSION)
        zip.putNextEntry(ZipEntry(BACKUP_ENTRY))
        zip.write(json.encodeToString(Backup.serializer(), backup).toByteArray())
        zip.closeEntry()
        for ((name, file) in files) {
            if (!file.exists()) continue
            zip.putNextEntry(ZipEntry(name))
            file.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
        }
    }
}

/** The entry name a scan's photo (or its crop) is kept under. */
fun photoEntry(file: File): String = PHOTOS + file.name

/**
 * Reads a backup ZIP. Each photo entry is written to the file [stage] gives for its name (null
 * skips it); returns the backup and the staged files by entry name. Throws [IOException] for a
 * file that isn't a backup of this app (the caller deletes what was staged).
 */
fun readBackup(input: InputStream, stage: (String) -> File?, staged: MutableMap<String, File>): Backup {
    var backup: Backup? = null
    ZipInputStream(input.buffered()).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            val name = entry.name
            when {
                entry.isDirectory -> Unit
                name == BACKUP_ENTRY -> backup = try {
                    json.decodeFromString(Backup.serializer(), zip.readBytes().decodeToString())
                } catch (e: IllegalArgumentException) {
                    throw IOException("Not a backup of this app (${e.message})", e)
                }
                // One level under photos/, nothing else: a crafted name mustn't leave the folder.
                name.startsWith(PHOTOS) && '/' !in name.removePrefix(PHOTOS) && ".." !in name -> {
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
