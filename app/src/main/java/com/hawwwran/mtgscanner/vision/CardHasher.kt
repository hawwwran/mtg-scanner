package com.hawwwran.mtgscanner.vision

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/** Two 256-bit hashes as 4 longs each; bit i of the hash is bit 63 - i % 64 of long i / 64. */
class CardHashes(val full: LongArray, val art: LongArray)

/**
 * Port of tools/carddb/cardhash.py; both must produce the same bits for the same image, and
 * any change to one goes into the other with a new [HASH_VERSION]. Only OpenCV calls are
 * used, the same C++ code the Python side runs.
 *
 * Input is RGB (Android bitmaps); Python reads BGR. Both convert to the same luma, which is
 * all the hashes use.
 */
object CardHasher {
    const val HASH_VERSION = 1
    const val CARD_W = 488
    const val CARD_H = 680
    private val ART = Rect(44, 85, 444 - 44, 371 - 85)

    fun hash(cardRgb: Mat): CardHashes = matScope {
        val card = if (cardRgb.cols() == CARD_W && cardRgb.rows() == CARD_H) {
            cardRgb
        } else {
            Mat().tracked().also { Imgproc.resize(cardRgb, it, Size(CARD_W.toDouble(), CARD_H.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA) }
        }
        val gray = Mat().tracked()
        Imgproc.cvtColor(card, gray, Imgproc.COLOR_RGB2GRAY)
        CardHashes(dhash256(gray), phash256(gray.submat(ART).tracked()))
    }

    /** 16x16 horizontal gradient signs of a 17x16 area-downscaled image. */
    fun dhash256(gray: Mat): LongArray = matScope {
        val small = Mat().tracked()
        Imgproc.resize(gray, small, Size(17.0, 16.0), 0.0, 0.0, Imgproc.INTER_AREA)
        val px = ByteArray(17 * 16).also { small.get(0, 0, it) }
        val bits = LongArray(4)
        for (r in 0 until 16) {
            for (c in 0 until 16) {
                val left = px[r * 17 + c].toInt() and 0xFF
                val right = px[r * 17 + c + 1].toInt() and 0xFF
                if (right > left) setBit(bits, r * 16 + c)
            }
        }
        bits
    }

    /** Signs of the 16x16 lowest DCT coefficients of a 64x64 image, against their median. */
    fun phash256(gray: Mat): LongArray = matScope {
        val small = Mat().tracked()
        Imgproc.resize(gray, small, Size(64.0, 64.0), 0.0, 0.0, Imgproc.INTER_AREA)
        val f = Mat().tracked()
        small.convertTo(f, CvType.CV_32F)
        val dct = Mat().tracked()
        Core.dct(f, dct)
        val low = FloatArray(256)
        dct.submat(0, 16, 0, 16).tracked().clone().tracked().get(0, 0, low)
        val sorted = low.sortedArray()
        // numpy's median of an even count: the mean of the two middle values.
        val median = (sorted[127] + sorted[128]) / 2f
        val bits = LongArray(4)
        for (i in 0 until 256) if (low[i] > median) setBit(bits, i)
        bits
    }

    private fun setBit(bits: LongArray, i: Int) {
        bits[i / 64] = bits[i / 64] or (1L shl (63 - i % 64))
    }

    /** 32 big-endian bytes as stored in the database, to the 4-long form. */
    fun fromBytes(bytes: ByteArray): LongArray = LongArray(4) { j ->
        var v = 0L
        for (k in 0 until 8) v = (v shl 8) or (bytes[j * 8 + k].toLong() and 0xFF)
        v
    }

    fun hamming(a: LongArray, b: LongArray): Int =
        java.lang.Long.bitCount(a[0] xor b[0]) + java.lang.Long.bitCount(a[1] xor b[1]) +
            java.lang.Long.bitCount(a[2] xor b[2]) + java.lang.Long.bitCount(a[3] xor b[3])
}
