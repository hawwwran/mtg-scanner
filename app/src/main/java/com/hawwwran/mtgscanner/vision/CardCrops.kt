package com.hawwwran.mtgscanner.vision

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.hawwwran.mtgscanner.data.cardCropFile
import com.hawwwran.mtgscanner.data.db.ScanEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The card cut out of a scan's photo and straightened, to show beside Scryfall's image. Made on
 * first use (a picture match on the stored photo, up to a few seconds with GrabCut) and kept next
 * to the photo.
 */
class CardCrops(private val visual: VisualDatabase, private val scope: CoroutineScope) {

    /** Photos with no card to find, so reopening the comparison doesn't search again this session. */
    private val noCard: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Crops being made; on the app scope, so closing the comparison doesn't throw the work away. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val oneAtATime = Dispatchers.Default.limitedParallelism(1) // each is a full photo and maybe GrabCut

    private val making = ConcurrentHashMap<String, Deferred<File?>>()

    /** The crop, or null without the image database or when the photo shows no card it can find. */
    suspend fun cropOf(scan: ScanEntity): File? {
        cardCropFile(scan.photoPath).takeIf { it.exists() }?.let { return it }
        // make() catches what it expects; anything else is a bug and surfaces at await.
        val job = making.computeIfAbsent(scan.photoPath) {
            scope.async(oneAtATime) { make(scan).also { making.remove(scan.photoPath) } }
        }
        return job.await()
    }

    private suspend fun make(scan: ScanEntity): File? {
        val file = cardCropFile(scan.photoPath)
        if (file.exists()) return file
        if (scan.photoPath in noCard) return null
        val index = visual.index.value ?: return null
        // ARGB_8888 (the default, said outright): the matcher then needs no copy, whose failure
        // under memory pressure would look like "no card" and be remembered as such.
        val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val photo = BitmapFactory.decodeFile(scan.photoPath, options) ?: return null
        return try {
            // Restricted to the matched card, it finds that card even with another one in view.
            val card = VisualMatcher(index).cardImage(photo, scan.name, CROP_W, CROP_H)
            if (card == null) {
                noCard += scan.photoPath
                return null
            }
            // Written aside and renamed: a half-written file would otherwise pass as the crop.
            val part = File(file.path + ".part")
            var saved = false
            try {
                val written = withContext(Dispatchers.IO) { part.outputStream().use { card.compress(Bitmap.CompressFormat.JPEG, 90, it) } }
                saved = written && part.renameTo(file)
            } finally {
                card.recycle()
                if (!saved) part.delete()
            }
            if (saved) file else null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Deliberately wide, like the recognizer's picture matching: OpenCV, bitmap and file
            // handling can fail in many ways, and the photo itself is still there to show.
            Log.w(TAG, "Card crop of scan ${scan.id} failed", e)
            null
        } finally {
            photo.recycle()
        }
    }

    private companion object {
        const val TAG = "CardCrops"

        // Scryfall's large image size, so the two line up in the comparison.
        const val CROP_W = 672
        const val CROP_H = 936
    }
}
