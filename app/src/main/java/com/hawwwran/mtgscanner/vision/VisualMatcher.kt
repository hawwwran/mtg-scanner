package com.hawwwran.mtgscanner.vision

import android.graphics.Bitmap
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc

/**
 * Identifies a card from its picture: outline candidates (CardDetector) are warped, hashed in
 * both upright and upside-down orientation, and looked up in the [VisualIndex]; the closest
 * hit wins. GrabCut, the slow detector, only runs when the fast one found nothing convincing.
 */
class VisualMatcher(private val index: VisualIndex) {

    /**
     * Best hit for the card in [photo], restricted to one card's printings when [name] is
     * known from the title. Null when nothing card-shaped was found.
     */
    fun match(photo: Bitmap, name: String? = null): VisualHit? = matScope {
        if (name != null && !index.hasName(name)) return@matScope null
        // bitmapToMat takes only ARGB_8888 / RGB_565; 10-bit HEIF or 16-bit PNG decode to others.
        val argb = if (photo.config == Bitmap.Config.ARGB_8888) photo else photo.copy(Bitmap.Config.ARGB_8888, false)
        if (argb == null) return@matScope null // copy fails under memory pressure
        val rgba = Mat().tracked()
        Utils.bitmapToMat(argb, rgba)
        if (argb !== photo) argb.recycle()
        val rgb = Mat().tracked()
        Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
        rgba.release()

        val fast = bestOf(rgb, CardDetector.contourCandidates(rgb), name)
        val chosen = if (fast != null && isConfident(fast.first, name)) {
            fast
        } else {
            val slow = bestOf(rgb, CardDetector.grabCutCandidates(rgb), name)
            listOfNotNull(fast, slow).reduceOrNull { a, b -> if (better(a.first, b.first, name) === a.first) a else b }
        }
        chosen?.let { (hit, query) -> index.withTies(hit, query) }
    }

    /** The best hit over all candidate quads, with the hashes that produced it. */
    private fun bestOf(rgb: Mat, quads: List<Quad>, name: String?): Pair<VisualHit, CardHashes>? {
        var best: Pair<VisualHit, CardHashes>? = null
        for (quad in quads) {
            val card = CardDetector.warp(rgb, quad)
            try {
                for (upsideDown in listOf(false, true)) {
                    if (upsideDown) Core.rotate(card, card, Core.ROTATE_180)
                    val hashes = CardHasher.hash(card)
                    val hit = index.search(hashes, name) ?: continue
                    if (best == null || better(best.first, hit, name) === hit) best = hit to hashes
                }
            } finally {
                card.release()
            }
        }
        return best
    }

    companion object {
        /** A confident hit beats an unconfident one; otherwise the closer one wins. */
        fun better(a: VisualHit?, b: VisualHit?, name: String?): VisualHit? {
            if (a == null || b == null) return a ?: b
            val ac = isConfident(a, name)
            val bc = isConfident(b, name)
            if (ac != bc) return if (ac) a else b
            return if (b.distance < a.distance) b else a
        }

        // Calibrated with tools/carddb/eval_photos.py against the full database (112,780 faces):
        // the 12 test photos showing a whole card matched at 71-141 bits with 36-108 bits to
        // the next card name; images without a card (and the two partial-card photos) came
        // closest at 167-216 bits with at most 9 bits to the next name. A small sample: the
        // margin rule does most of the work, the distance cap is a backstop.
        const val MAX_DISTANCE = 160
        const val MIN_NAME_MARGIN = 25

        /**
         * A picture that beats every other scan of the card by this much can overrule a number
         * read by the copyright. On the test photos the right printing led the card's next scan
         * by 20-24 bits (Doctor Who lands) to 65-90 (Squirrel Sovereign, retro vs regular frame);
         * a crop too poor to tell left them within [VisualIndex.TIE_SLACK].
         */
        const val MIN_PRINTING_MARGIN = 20

        /** A name-restricted search only picks among printings, so it needs no name margin. */
        fun isConfident(hit: VisualHit, restrictedToName: String?): Boolean =
            hit.distance <= MAX_DISTANCE && (restrictedToName != null || (hit.nameMargin ?: 0) >= MIN_NAME_MARGIN)
    }
}
