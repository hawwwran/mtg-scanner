package com.hawwwran.mtgscanner.data

import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import androidx.core.graphics.scale
import com.hawwwran.mtgscanner.data.db.ScanDao
import com.hawwwran.mtgscanner.data.db.ScanEntity
import com.hawwwran.mtgscanner.data.scryfall.ScryfallCard
import com.hawwwran.mtgscanner.recognition.FrameReading
import com.hawwwran.mtgscanner.recognition.Method
import com.hawwwran.mtgscanner.recognition.Resolution
import com.hawwwran.mtgscanner.recognition.StarLine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

enum class ScanSource { CAMERA, GALLERY }

enum class UpgradeResult { UPGRADED, KEPT_BY_HAND, GONE }

/** [scope] outlives the screens: it saves the user's finish picks. */
class ScanRepository(private val dao: ScanDao, private val photoDir: File, scope: CoroutineScope) {

    /** Read-modify-write updates of one scan (upgrade, changePrinting) mustn't interleave. */
    private val updates = Mutex()

    /** Printing picks run in the order made (a slow lookup can't land after a later pick). */
    private val picks = Mutex()

    /** The printing the user picked by hand for this scan, or null. */
    suspend fun pickedByHand(id: Long): String? = dao.get(id)?.takeIf { it.methodEnum == Method.MANUAL }?.scryfallId

    fun observeAll(): Flow<List<ScanEntity>> = dao.observeAll()

    fun observe(id: Long): Flow<ScanEntity?> = dao.observe(id)

    /** [starLines]: bottom lines read with the foil star, in this frame or others of the card. */
    suspend fun add(
        found: Resolution.Found,
        reading: FrameReading,
        photo: Bitmap,
        source: ScanSource,
        starLines: Set<StarLine> = setOfNotNull(found.starLine),
    ): Long {
        val file = withContext(Dispatchers.IO) { savePhoto(photo) }
        val scan = ScanEntity(
            createdAt = System.currentTimeMillis(),
            source = source.name,
            photoPath = file.absolutePath,
            ocrText = reading.ocrText,
        ).withMatch(found).copy(starLines = StarLine.joinAll(starLines))
        try {
            return dao.insert(scan)
        } catch (e: SQLiteException) {
            withContext(Dispatchers.IO) { file.delete() }
            throw e
        }
    }

    /**
     * Replaces an earlier, less precise match of the same physical card (e.g. title-only) with
     * [found]. The original photo stays; it usually shows the whole card. [UpgradeResult.GONE]
     * if the scan was deleted meanwhile; a printing the user picked stays (star lines are still noted).
     */
    suspend fun upgrade(
        id: Long,
        found: Resolution.Found,
        reading: FrameReading,
        starLines: Set<StarLine>,
    ): UpgradeResult = updates.withLock {
        val scan = dao.get(id) ?: return@withLock UpgradeResult.GONE
        if (scan.methodEnum == Method.MANUAL) {
            addStarLinesLocked(scan, starLines)
            return@withLock UpgradeResult.KEPT_BY_HAND
        }
        val upgraded = scan.withMatch(found).copy(
            nameAgrees = found.nameAgrees ?: scan.nameAgrees,
            ocrText = scan.ocrText + "\n--- upgraded from a later frame ---\n" + reading.ocrText,
            starLines = StarLine.merged(scan.starLines, starLines),
        )
        dao.update(upgraded)
        UpgradeResult.UPGRADED
    }

    /**
     * The user picked another printing of the scanned card; photo stays, and the OCR text notes
     * what the recognizer had chosen (to measure it later). Finishes even if the screen that
     * asked is closed meanwhile.
     */
    suspend fun changePrinting(id: Long, card: suspend () -> ScryfallCard) = withContext(NonCancellable) {
        picks.withLock { changePrinting(id, card()) }
    }

    private suspend fun changePrinting(id: Long, card: ScryfallCard) {
        updates.withLock {
            val scan = dao.get(id) ?: return@withLock
            val note = "\n--- printing chosen by hand; was ${scan.setCode.uppercase()} #${scan.collectorNumber} via ${scan.method} ---"
            // The language is the physical card's, read off it; the picked printing may not exist in it.
            val updated = scan.withMatch(Resolution.Found(card, Method.MANUAL, scan.nameAgrees))
            dao.update(updated.copy(lang = scan.lang, ocrText = scan.ocrText + note))
        }
    }

    private class FinishPick(val id: Long, val finish: Finish, val onFailure: (SQLiteException) -> Unit)

    /** One consumer saves picks in the order made: quick taps end on the last one. */
    private val finishPicks = Channel<FinishPick>(Channel.UNLIMITED)

    init {
        scope.launch {
            for (pick in finishPicks) {
                try {
                    updates.withLock { dao.setFinishByHand(pick.id, pick.finish.name) }
                } catch (e: SQLiteException) {
                    pick.onFailure(e)
                }
            }
        }
    }

    /** The finish the user picked; saved in the background, [onFailure] runs off the main thread. */
    fun pickFinish(id: Long, finish: Finish, onFailure: (SQLiteException) -> Unit) {
        finishPicks.trySend(FinishPick(id, finish, onFailure))
    }

    /** Star lines read after the add, while the card was still in view. */
    suspend fun addStarLines(id: Long, lines: Set<StarLine>) {
        if (lines.isEmpty()) return
        updates.withLock { dao.get(id)?.let { addStarLinesLocked(it, lines) } }
    }

    private suspend fun addStarLinesLocked(scan: ScanEntity, lines: Set<StarLine>) {
        val known = StarLine.parseAll(scan.starLines)
        if (!known.containsAll(lines)) dao.setStarLines(scan.id, StarLine.joinAll(known + lines))
    }

    suspend fun delete(id: Long) {
        val scan = dao.get(id) ?: return
        dao.delete(id)
        withContext(Dispatchers.IO) { File(scan.photoPath).delete() }
    }

    private fun savePhoto(photo: Bitmap): File {
        photoDir.mkdirs()
        val longSide = maxOf(photo.width, photo.height)
        val scaled = if (longSide > MAX_PHOTO_SIDE) {
            val f = MAX_PHOTO_SIDE.toFloat() / longSide
            photo.scale((photo.width * f).toInt(), (photo.height * f).toInt())
        } else {
            photo
        }
        val file = File(photoDir, "${UUID.randomUUID()}.jpg")
        file.outputStream().use { scaled.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        return file
    }

    private companion object {
        const val MAX_PHOTO_SIDE = 2000
    }
}

/** How the stored match was made, if the name still exists. */
val ScanEntity.methodEnum: Method? get() = Method.entries.firstOrNull { it.name == method }

private fun ScanEntity.withMatch(found: Resolution.Found): ScanEntity {
    val card = found.card
    return copy(
        scryfallId = card.id,
        name = card.name,
        setCode = card.set,
        setName = card.setName,
        collectorNumber = card.collectorNumber,
        lang = card.lang,
        rarity = card.rarity,
        imageUrl = card.normalImageUrl,
        priceEur = card.prices.eur?.toDoubleOrNull(),
        priceEurFoil = card.prices.eurFoil?.toDoubleOrNull(),
        priceUsd = card.prices.usd?.toDoubleOrNull(),
        priceUsdFoil = card.prices.usdFoil?.toDoubleOrNull(),
        priceUsdEtched = card.prices.usdEtched?.toDoubleOrNull(),
        finishes = card.finishes.joinToString(","),
        method = found.method.name,
        nameAgrees = found.nameAgrees,
    )
}
