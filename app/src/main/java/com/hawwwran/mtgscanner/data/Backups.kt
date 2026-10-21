package com.hawwwran.mtgscanner.data

import android.content.ContentResolver
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.util.Log
import androidx.room.withTransaction
import com.hawwwran.mtgscanner.data.db.DeckEntity
import com.hawwwran.mtgscanner.data.db.ScanDatabase
import com.hawwwran.mtgscanner.data.db.ScanEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Backup files out and in ([Backup] has the format). An import is read whole and its photos
 * written under new names first ([read]), then put in the database in one transaction
 * ([import]): a broken file changes nothing, and what was staged is deleted ([discard]).
 */
class Backups(
    private val db: ScanDatabase,
    private val photoDir: File,
    private val resolver: ContentResolver,
    private val decks: DeckRepository,
    private val settings: Settings,
    private val scans: ScanRepository,
) {
    private val scanDao = db.scans()
    private val deckDao = db.decks()

    /** One deck ([deckId] null = Unsorted) with its cards' photos; returns how many cards. */
    suspend fun exportDeck(deckId: Long?, uri: Uri): Int = withContext(Dispatchers.IO) {
        val deck = deckId?.let { deckDao.get(it) ?: throw IOException("The deck is gone") }
        val cards = scanDao.observeInDeck(deckId).first()
        write(uri, Backup.Kind.DECK, listOfNotNull(deck), cards, settings = null)
        cards.sumOf { it.copies }
    }

    /** Every deck and card, with the settings; returns how many cards. */
    suspend fun exportAll(uri: Uri): Int = withContext(Dispatchers.IO) {
        val (all, cards) = db.withTransaction { deckDao.all() to scanDao.all() }
        val sort = decks.sort.value
        val kept = BackupSettings(settings.money.value.code, settings.beep.value, settings.vibrate.value, sort.key.name, sort.ascending)
        write(uri, Backup.Kind.ALL, all, cards, kept)
        cards.sumOf { it.copies }
    }

    suspend fun decklist(deckId: Long?): String = decklist(scanDao.observeInDeck(deckId).first())

    suspend fun writeText(uri: Uri, text: String) = withContext(Dispatchers.IO) {
        resolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) } ?: throw IOException("Can't write there")
    }

    private fun write(uri: Uri, kind: Backup.Kind, decks: List<DeckEntity>, cards: List<ScanEntity>, settings: BackupSettings?) {
        val keys = backupDecks(decks)
        val backup = Backup(
            kind = kind,
            exportedAt = System.currentTimeMillis(),
            decks = keys.values.toList(),
            // A card added by name has no photo.
            scans = cards.map { it.toBackup(it.deckId?.let { id -> keys[id]?.key }, if (it.hasPhoto) photoEntry(File(it.photoPath)) else "") },
            settings = settings,
        )
        val files = (cards.flatMap { scanFiles(it.photoPath) } + decks.mapNotNull { it.coverPath?.let(::File) }).associateBy(::photoEntry)
        resolver.openOutputStream(uri, "wt")?.use { writeBackup(it, backup, files) } ?: throw IOException("Can't write there")
    }

    /** A backup read and its photos written, not in the database yet. */
    class Staged(val backup: Backup, internal val files: Map<String, File>)

    private val _awaiting = MutableStateFlow<Staged?>(null)

    /**
     * A full backup read and waiting for the user to say replace or add. Kept here rather than on
     * the screen asking, which a configuration change or leaving would drop with its files.
     */
    val awaiting: StateFlow<Staged?> = _awaiting

    fun ask(staged: Staged) {
        _awaiting.value?.let { stale -> stale.files.values.forEach { it.delete() } }
        _awaiting.value = staged
    }

    /** The question is answered (the import runs) or dropped ([discard] too); false when it already was (a second tap). */
    fun answered(staged: Staged): Boolean = _awaiting.compareAndSet(staged, null)

    suspend fun read(uri: Uri): Staged = withContext(Dispatchers.IO) {
        photoDir.mkdirs()
        // A photo and its crop get one new name: the crop's is the photo's with "-card".
        val newNames = HashMap<String, String>()
        val staged = HashMap<String, File>()
        var result: Staged? = null
        try {
            val backup = resolver.openInputStream(uri)?.use { input ->
                readBackup(input, stage = { entry -> File(photoDir, stagedName(entry, newNames)) }, staged)
            } ?: throw IOException("Can't read that file")
            result = Staged(backup, staged)
            result
        } finally {
            if (result == null) staged.values.forEach { it.delete() }
        }
    }

    private fun stagedName(entry: String, newNames: MutableMap<String, String>): String {
        val name = entry.substringAfterLast('/').removeSuffix(".jpg")
        val crop = name.endsWith(CROP_SUFFIX)
        val base = newNames.getOrPut(name.removeSuffix(CROP_SUFFIX)) { UUID.randomUUID().toString() }
        return if (crop) "$base$CROP_SUFFIX.jpg" else "$base.jpg"
    }

    /** Where an import's cards go: the decks they were in (new decks), those replacing everything here, or one deck. */
    sealed interface Target {
        data object AsSaved : Target
        data object ReplacingAll : Target
        /** [deckId] null = Unsorted. */
        data class IntoDeck(val deckId: Long?) : Target
    }

    /** Decks made and cards added. */
    data class Imported(val decks: List<String>, val cards: Int)

    /** Finishes even if the screen that asked is closed meanwhile; a failure keeps nothing of it. */
    suspend fun import(staged: Staged, target: Target): Imported = withContext(NonCancellable + Dispatchers.IO) {
        val backup = staged.backup
        var imported: Imported? = null
        try {
            imported = scans.inTransaction {
                if (target == Target.ReplacingAll) {
                    scanDao.deleteAll()
                    deckDao.deleteAll()
                }
                val made = if (target is Target.IntoDeck) {
                    emptyMap()
                } else {
                    backup.decks.associate {
                        val cover = staged.files[it.cover]?.absolutePath
                        val kind = DeckKind.of(it.kind).name
                        val deck = DeckEntity(
                            name = it.name,
                            createdAt = it.createdAt,
                            inTotal = it.inTotal,
                            coverPath = cover,
                            kind = kind,
                            format = Format.of(it.format)?.key,
                        )
                        it.key to deck.copy(id = deckDao.insert(deck))
                    }
                }
                // A deck deleted while the file was picked: its cards go to Unsorted, as a scan's do.
                val intoDeck = (target as? Target.IntoDeck)?.deckId?.let { deckDao.get(it) }
                for (scan in backup.scans) {
                    val deck = if (target is Target.IntoDeck) intoDeck else scan.deck?.let(made::get)
                    // A photo the file lacks: the card still comes back, without its picture. None at
                    // all: a card added by name.
                    val photo = if (scan.photo.isEmpty()) "" else (staged.files[scan.photo] ?: File(photoDir, "${UUID.randomUUID()}.jpg")).absolutePath
                    scanDao.insert(scan.toEntity(deck?.id, photo, deck?.hasParts == true))
                }
                Imported(if (target is Target.IntoDeck) emptyList() else backup.decks.map { it.name }, backup.cards)
            }
        } finally {
            if (imported == null) discard(staged)
        }
        // Photos in the file no card of it names, and covers of decks not made (cards imported into a deck).
        val covers = if (target is Target.IntoDeck) emptyList() else backup.decks.mapNotNull { staged.files[it.cover] }
        val used = (backup.scans.flatMap { scan -> staged.files[scan.photo]?.let { scanFiles(it.absolutePath) }.orEmpty() } + covers).toSet()
        staged.files.values.filter { it !in used }.forEach { it.delete() }
        // Committed: what follows tidies up, and a failure there mustn't report the import as failed
        // (the user would import again and get every card twice).
        if (target == Target.ReplacingAll) {
            backup.settings?.let(::restore)
            try {
                decks.validateTarget()
            } catch (e: SQLiteException) {
                Log.w(TAG, "Target deck not checked after the import", e)
            }
            scans.sweepOrphanFiles()
        }
        imported!!
    }

    suspend fun discard(staged: Staged) = withContext(Dispatchers.IO) { staged.files.values.forEach { it.delete() } }

    private fun restore(kept: BackupSettings) {
        Money.entries.firstOrNull { it.code == kept.currency }?.let(settings::setMoney)
        settings.setBeep(kept.beep)
        settings.setVibrate(kept.vibrate)
        SortKey.entries.firstOrNull { it.name == kept.sortKey }?.let { decks.setSort(DeckSort(it, kept.sortAscending)) }
    }

    private companion object {
        const val TAG = "Backups"
        const val CROP_SUFFIX = "-card"
    }
}
