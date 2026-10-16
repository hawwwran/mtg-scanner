package com.hawwwran.mtgscanner.recognition

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * The likely cards of stored scans: [CardRecognizer.alternatives] on the scan's photo, OCR'd
 * again (1-3 s). The last few are kept, so reopening the comparison is instant.
 */
class LikelyCards(private val recognizer: CardRecognizer) {

    private val recent = object : LinkedHashMap<String, List<CardChoice>>(KEPT, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<CardChoice>>) = size > KEPT
    }

    /** [chosen]: the scan's printing, listed first. Failures (OCR, network) propagate. */
    suspend fun ofScan(photoPath: String, chosen: CardRef): List<CardChoice> {
        val key = "$photoPath|${chosen.id}"
        synchronized(recent) { recent[key] }?.let { return it }
        // ARGB_8888 (the default, said outright): the matcher then needs no copy.
        val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val photo = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(photoPath, options) } ?: throw IOException("the photo is missing")
        val reading = recognizer.read(InputImage.fromBitmap(photo, 0))
        val cards = recognizer.alternatives(photo, reading, chosen).cards
        synchronized(recent) { recent[key] = cards }
        return cards
    }

    private companion object {
        const val KEPT = 4
    }
}
