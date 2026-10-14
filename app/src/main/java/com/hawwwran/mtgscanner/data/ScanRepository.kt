package com.hawwwran.mtgscanner.data

import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import androidx.core.graphics.scale
import com.hawwwran.mtgscanner.data.db.ScanDao
import com.hawwwran.mtgscanner.data.db.ScanEntity
import com.hawwwran.mtgscanner.recognition.FrameReading
import com.hawwwran.mtgscanner.recognition.Resolution
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

enum class ScanSource { CAMERA, GALLERY }

class ScanRepository(private val dao: ScanDao, private val photoDir: File) {

    fun observeAll(): Flow<List<ScanEntity>> = dao.observeAll()

    fun observe(id: Long): Flow<ScanEntity?> = dao.observe(id)

    suspend fun add(found: Resolution.Found, reading: FrameReading, photo: Bitmap, source: ScanSource): Long {
        val file = withContext(Dispatchers.IO) { savePhoto(photo) }
        val scan = ScanEntity(
            createdAt = System.currentTimeMillis(),
            source = source.name,
            photoPath = file.absolutePath,
            ocrText = reading.ocrText,
        ).withMatch(found)
        try {
            return dao.insert(scan)
        } catch (e: SQLiteException) {
            withContext(Dispatchers.IO) { file.delete() }
            throw e
        }
    }

    /**
     * Replaces an earlier, less precise match of the same physical card (e.g. title-only) with
     * [found]. The original photo stays; it usually shows the whole card.
     */
    /** False if the earlier scan is gone (deleted meanwhile). */
    suspend fun upgrade(id: Long, found: Resolution.Found, reading: FrameReading): Boolean {
        val scan = dao.get(id) ?: return false
        val upgraded = scan.withMatch(found).copy(
            nameAgrees = found.nameAgrees ?: scan.nameAgrees,
            ocrText = scan.ocrText + "\n--- upgraded from a later frame ---\n" + reading.ocrText,
        )
        dao.update(upgraded)
        return true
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
        method = found.method.name,
        nameAgrees = found.nameAgrees,
    )
}
