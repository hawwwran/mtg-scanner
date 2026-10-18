package com.hawwwran.mtgscanner.data

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.core.graphics.scale
import java.io.File
import java.util.UUID

private const val MAX_DECODE_SIDE = 4000

/**
 * Decodes a photo for recognition: upright (ImageDecoder applies EXIF rotation), in a software
 * bitmap (ML Kit and JPEG re-encoding need CPU-readable pixels), long side capped so a 50 MP
 * photo doesn't take ~200 MB of heap. 4000 px keeps 12 MP photos at full detail; a deck cover
 * passes its own [maxSide].
 */
fun decodeForScan(source: ImageDecoder.Source, maxSide: Int = MAX_DECODE_SIDE): Bitmap =
    ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val longSide = maxOf(info.size.width, info.size.height)
        if (longSide > maxSide) {
            val f = maxSide.toFloat() / longSide
            decoder.setTargetSize((info.size.width * f).toInt(), (info.size.height * f).toInt())
        }
    }

/** Writes [photo] into [dir] under a new name, its long side at most [maxSide]. */
fun saveJpeg(photo: Bitmap, dir: File, maxSide: Int): File {
    dir.mkdirs()
    val longSide = maxOf(photo.width, photo.height)
    val scaled = if (longSide > maxSide) {
        val f = maxSide.toFloat() / longSide
        photo.scale((photo.width * f).toInt(), (photo.height * f).toInt())
    } else {
        photo
    }
    val file = File(dir, "${UUID.randomUUID()}.jpg")
    file.outputStream().use { scaled.compress(Bitmap.CompressFormat.JPEG, 88, it) }
    return file
}
