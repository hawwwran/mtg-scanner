package com.hawwwran.mtgscanner.data

import android.graphics.Bitmap
import android.graphics.ImageDecoder

private const val MAX_DECODE_SIDE = 4000

/**
 * Decodes a photo for recognition: upright (ImageDecoder applies EXIF rotation), in a software
 * bitmap (ML Kit and JPEG re-encoding need CPU-readable pixels), long side capped so a 50 MP
 * photo doesn't take ~200 MB of heap. 4000 px keeps 12 MP photos at full detail.
 */
fun decodeForScan(source: ImageDecoder.Source): Bitmap =
    ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val longSide = maxOf(info.size.width, info.size.height)
        if (longSide > MAX_DECODE_SIDE) {
            val f = MAX_DECODE_SIDE.toFloat() / longSide
            decoder.setTargetSize((info.size.width * f).toInt(), (info.size.height * f).toInt())
        }
    }
