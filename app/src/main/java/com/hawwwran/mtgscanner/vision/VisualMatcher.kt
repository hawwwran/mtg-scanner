package com.hawwwran.mtgscanner.vision

import android.graphics.Bitmap
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Point
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import org.opencv.imgproc.Imgproc

/**
 * Identifies a card from its picture: outline candidates (CardDetector) are warped, hashed in
 * both upright and upside-down orientation, and looked up in the [VisualIndex]; the closest
 * hit wins. GrabCut, the slow detector, only runs when the fast ones found nothing convincing.
 * The winning crop's sides are then nudged to fit the matched card's printings best: a crop a
 * few percent off (sleeve edge, card off-centre in it) costs dozens of bits.
 * tools/carddb/eval_photos.py mirrors this flow.
 */
class VisualMatcher(private val index: VisualIndex) {

    /**
     * [nearest]: the nearest card names, each at its best printing; [printings]: per name asked
     * about (those and the text's), its printings nearest first; [crop]: the card, if asked for.
     */
    class Lookalikes(val nearest: List<VisualHit>, val printings: Map<String, List<VisualHit>>, val crop: Bitmap?)

    /** A hit and how it was produced, so the crop can be refined. */
    private class Candidate(val hit: VisualHit, val hashes: CardHashes, val quad: Quad, val upsideDown: Boolean)

    /**
     * Best hit for the card in [photo], restricted to one card's printings when [name] is
     * known from the title, and to those in [set] when the set line was read too. Null when
     * nothing card-shaped was found.
     */
    fun match(photo: Bitmap, name: String? = null, set: String? = null): VisualHit? = matScope {
        if (name != null && !index.has(name, set)) return@matScope null
        val inSet = set.takeIf { name != null }
        // A failed conversion is no "no card": the caller may retry.
        val rgb = rgbOf(photo)?.tracked() ?: throw IllegalStateException("Photo couldn't be converted (memory)")
        val refined = find(rgb, name, inSet) ?: return@matScope null
        // Ties from the aligned crop only: telling printings apart (a retro frame from the regular
        // one) is what aligning is for. Same-scan reprints are the same image, so they stay tied.
        val outline = List(8) { i -> refined.quad.pts[i / 2].let { if (i % 2 == 0) it.x else it.y } }
        index.withTies(refined.hit, refined.hashes, inSet).copy(outline = outline, upsideDown = refined.upsideDown)
    }

    /**
     * Card [name] cut out of [photo], straightened and upright at [width] x [height], when the
     * picture confidently shows it. Null for a name the index doesn't have: a search over all
     * cards would find another card in view. For showing, not matching.
     */
    fun cardImage(photo: Bitmap, name: String, width: Int, height: Int): Bitmap? = matScope {
        if (!index.has(name)) return@matScope null
        val rgb = rgbOf(photo)?.tracked() ?: return@matScope null
        val found = find(rgb, name, null)?.takeIf { isConfident(it.hit, name) } ?: return@matScope null
        val card = CardDetector.warpTo(rgb, found.quad, width, height).tracked()
        if (found.upsideDown) Core.rotate(card, card, Core.ROTATE_180)
        card.toArgbBitmap()
    }

    /**
     * What the card in [photo] looks like, for the user to choose from when recognition is
     * unsure: the [k] nearest card names, and the printings of those and of [names] (cards the
     * text named), nearest first. [withCrop]: the card cut out too, upright at [CROP_W] x
     * [CROP_H], to show beside the originals. Null when nothing card-shaped was found.
     */
    fun lookalikes(photo: Bitmap, names: Collection<String>, k: Int, withCrop: Boolean): Lookalikes? = matScope {
        val rgb = rgbOf(photo)?.tracked() ?: throw IllegalStateException("Photo couldn't be converted (memory)")
        val start = detect(rgb, null, null) ?: return@matScope null
        val found = align(rgb, start, null, null)
        val nearest = index.nearestNames(found.hashes, k)
        // The crop is aligned toward the picture's own best card: scored against both.
        val printings = (nearest.map { it.name } + names).distinct()
            .associateWith { printingsAgainst(listOf(found.hashes, start.hashes), it) }
            .filterValues { it.isNotEmpty() }
        val crop = if (withCrop) {
            val card = CardDetector.warpTo(rgb, found.quad, CROP_W, CROP_H).tracked()
            if (found.upsideDown) Core.rotate(card, card, Core.ROTATE_180)
            card.toArgbBitmap()
        } else {
            null
        }
        Lookalikes(nearest, printings, crop)
    }

    /**
     * [name]'s printings, nearest the card in [photo] first (found and aligned among that card's
     * printings); null when the index lacks the name or no card was found.
     */
    fun printingsOf(photo: Bitmap, name: String): List<VisualHit>? = matScope {
        if (!index.has(name)) return@matScope null
        val rgb = rgbOf(photo)?.tracked() ?: throw IllegalStateException("Photo couldn't be converted (memory)")
        val start = detect(rgb, name, null) ?: return@matScope null
        printingsAgainst(listOf(align(rgb, start, name, null).hashes, start.hashes), name)
    }

    /**
     * [name]'s printings nearest first, each at its distance to the nearer of [crops]: a crop
     * aligned toward one printing fits it better than the rest, and the crop as detected keeps
     * that from passing for a difference between printings.
     */
    private fun printingsAgainst(crops: List<CardHashes>, name: String): List<VisualHit> =
        crops.distinct()
            .flatMap { index.printingsBy(it, name) }
            .groupBy { it.scryfallId }
            .map { (_, hits) -> hits.minBy { it.distance } }
            .sortedBy { it.distance }

    /** The best candidate quad: the fast detectors, GrabCut when they aren't convincing, then aligned. */
    private fun find(rgb: Mat, name: String?, set: String?): Candidate? = detect(rgb, name, set)?.let { align(rgb, it, name, set) }

    /** The best candidate quad as detected: the fast detectors, GrabCut when they aren't convincing. */
    private fun detect(rgb: Mat, name: String?, set: String?): Candidate? {
        val fast = bestOf(rgb, CardDetector.fastCandidates(rgb), name, set)
        if (fast != null && isConfident(fast.hit, name)) return fast
        val slow = bestOf(rgb, CardDetector.grabCutCandidates(rgb), name, set)
        return listOfNotNull(fast, slow).reduceOrNull { a, b -> if (better(a.hit, b.hit, name) === a.hit) a else b }
    }

    private fun hashAt(rgb: Mat, quad: Quad, upsideDown: Boolean): CardHashes {
        val card = CardDetector.warp(rgb, quad)
        try {
            if (upsideDown) Core.rotate(card, card, Core.ROTATE_180)
            return CardHasher.hash(card)
        } finally {
            card.release()
        }
    }

    /** The best hit over all candidate quads (one warp each, hashed both ways up), with what produced it. */
    private fun bestOf(rgb: Mat, quads: List<Quad>, name: String?, set: String?): Candidate? {
        var best: Candidate? = null
        for (quad in quads) {
            val card = CardDetector.warp(rgb, quad)
            try {
                for (upsideDown in listOf(false, true)) {
                    if (upsideDown) Core.rotate(card, card, Core.ROTATE_180)
                    val hashes = CardHasher.hash(card)
                    val hit = index.search(hashes, name, set) ?: continue
                    if (best == null || better(best.hit, hit, name) === hit) best = Candidate(hit, hashes, quad, upsideDown)
                }
            } finally {
                card.release()
            }
        }
        return best
    }

    /**
     * Coordinate descent on the four sides' offsets (each tried ± a step, the step halved when
     * nothing improves), scored against the printings of [name] (in [set]), or of the card the picture
     * names by a clear margin; its distance may still be over the limit, since a better crop is
     * what brings it under. Few references, so each try costs one warp and hash.
     */
    private fun align(rgb: Mat, start: Candidate, name: String?, set: String?): Candidate {
        if (isConfident(start.hit, name) && start.hit.distance <= ALIGN_SKIP_DISTANCE) return start
        val target = name ?: start.hit.name.takeIf { (start.hit.nameMargin ?: 0) >= ALIGN_MIN_NAME_MARGIN } ?: return start
        var offsets = DoubleArray(4)
        var bestHashes: CardHashes? = null
        var best = index.search(start.hashes, target, set)?.distance ?: return start
        var step = ALIGN_STEP
        var evals = 0
        while (step >= ALIGN_MIN_STEP && evals < ALIGN_MAX_EVALS) {
            var improved = false
            for (side in 0 until 4) {
                for (sign in intArrayOf(1, -1)) {
                    if (evals >= ALIGN_MAX_EVALS) break
                    val trial = offsets.copyOf().also { it[side] += sign * step }
                    val hashes = hashAt(rgb, start.quad.expanded(trial), start.upsideDown)
                    evals++
                    val d = index.search(hashes, target, set)?.distance ?: continue
                    if (d < best) {
                        best = d
                        offsets = trial
                        bestHashes = hashes
                        improved = true
                        break // the other direction would only go back to where this side was
                    }
                }
            }
            if (!improved) step /= 2
        }
        val hashes = bestHashes ?: return start
        val hit = index.search(hashes, name, set) ?: return start
        // Unrestricted, the nudged crop must still show the card the nudging aimed at, and be at
        // least as convincing as the start: a lower distance with a thinner name margin isn't.
        if (name == null && hit.name != target) return start
        if (better(start.hit, hit, name) !== hit) return start
        return Candidate(hit, hashes, start.quad.expanded(offsets), start.upsideDown)
    }

    private fun Quad.expanded(o: DoubleArray) = CardDetector.expand(this, o[0], o[1], o[2], o[3])

    companion object {
        /** Cut-out cards to show are Scryfall's large image size, so the two line up side by side. */
        const val CROP_W = 672
        const val CROP_H = 936

        /**
         * The card's bottom-left strip (collector number, set, language; the foil star) out of
         * [photo], enlarged and straightened, for OCR: [outline] and [upsideDown] as a [VisualHit]
         * gives them. Only the strip's surroundings are converted, not the whole photo. Null
         * when the strip lies outside the photo or the bitmap can't be converted.
         */
        fun bottomLeftStrip(photo: Bitmap, outline: List<Double>, upsideDown: Boolean): Bitmap? = matScope {
            val quad = Quad(Array(4) { Point(outline[2 * it], outline[2 * it + 1]) })
            val region = CardDetector.bottomLeftRegion(quad, upsideDown)
            // The region's bounding box, with room for the cubic warp's neighbours at its edges.
            val left = (floor(region.pts.minOf { it.x }).toInt() - MARGIN).coerceAtLeast(0)
            val top = (floor(region.pts.minOf { it.y }).toInt() - MARGIN).coerceAtLeast(0)
            val right = (ceil(region.pts.maxOf { it.x }).toInt() + MARGIN).coerceAtMost(photo.width)
            val bottom = (ceil(region.pts.maxOf { it.y }).toInt() + MARGIN).coerceAtMost(photo.height)
            if (right - left < MIN_SIDE || bottom - top < MIN_SIDE) return@matScope null // off the photo
            val around = Bitmap.createBitmap(photo, left, top, right - left, bottom - top)
            val rgb = try {
                rgbOf(around)?.tracked() ?: return@matScope null
            } finally {
                if (around !== photo) around.recycle()
            }
            val shifted = Quad(Array(4) { Point(region.pts[it].x - left, region.pts[it].y - top) })
            // Twice its size in the frame read best (device runs, 2026-10-15: 3x and sharpening didn't help).
            val width = (2 * hypot(region.pts[1].x - region.pts[0].x, region.pts[1].y - region.pts[0].y)).toInt()
                .coerceIn(STRIP_MIN_W, STRIP_MAX_W)
            CardDetector.bottomLeftStrip(rgb, shifted, upsideDown, width).tracked().toArgbBitmap()
        }

        private const val STRIP_MIN_W = 600
        private const val STRIP_MAX_W = 1400
        private const val MARGIN = 3
        private const val MIN_SIDE = 16

        /** A confident hit beats an unconfident one; otherwise the closer one wins. */
        fun better(a: VisualHit?, b: VisualHit?, name: String?): VisualHit? {
            if (a == null || b == null) return a ?: b
            val ac = isConfident(a, name)
            val bc = isConfident(b, name)
            if (ac != bc) return if (ac) a else b
            return if (b.distance < a.distance) b else a
        }

        // Calibrated with tools/carddb/eval_photos.py against the full database (112,780 faces):
        // of the 19 test photos showing a whole card, 18 matched by picture alone at 58-116 bits
        // with 65-123 bits to the next card name (the 19th, a sleeve-skewed crop at 164 bits and
        // a 28-bit lead, only with its title read); 33 images without a card and the
        // partial-card photos came closest at 141-200 bits with at most 24 bits to the next name
        // (28 in an earlier run of the same images), and restricted to a title at 190+ bits. A
        // small sample: the margin rule does most of the work, the distance cap is a backstop.
        const val MAX_DISTANCE = 160
        const val MIN_NAME_MARGIN = 40

        /**
         * Enough of a lead to aim the crop at a card; accepting it still takes [MIN_NAME_MARGIN].
         * Aligning toward a card inflates its lead, so this has to stay above every no-card
         * image's lead (at most 28); real cards led by 28-98 before aligning.
         */
        private const val ALIGN_MIN_NAME_MARGIN = 30

        /** A confident crop this close gains little from aligning (58-89 bits on the test photos). */
        private const val ALIGN_SKIP_DISTANCE = 90

        private const val ALIGN_STEP = 0.01 // of the card's width/height
        private const val ALIGN_MIN_STEP = 0.0025
        private const val ALIGN_MAX_EVALS = 80

        /** A name-restricted search only picks among printings, so it needs no name margin. */
        fun isConfident(hit: VisualHit, restrictedToName: String?): Boolean =
            hit.distance <= MAX_DISTANCE && (restrictedToName != null || (hit.nameMargin ?: 0) >= MIN_NAME_MARGIN)
    }
}

/** RGB pixels of [photo], untracked (the caller owns them); null when it can't be converted (memory pressure). */
private fun rgbOf(photo: Bitmap): Mat? = matScope {
    // bitmapToMat takes only ARGB_8888 / RGB_565; 10-bit HEIF or 16-bit PNG decode to others.
    val argb = if (photo.config == Bitmap.Config.ARGB_8888) photo else photo.copy(Bitmap.Config.ARGB_8888, false)
    if (argb == null) return@matScope null // copy fails under memory pressure
    val rgba = Mat().tracked()
    Utils.bitmapToMat(argb, rgba)
    if (argb !== photo) argb.recycle()
    val rgb = Mat()
    try {
        Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
    } catch (e: Exception) {
        rgb.release() // handed out untracked: the caller tracks it only once it's returned
        throw e
    }
    rgb
}

private fun Mat.toArgbBitmap(): Bitmap = Bitmap.createBitmap(cols(), rows(), Bitmap.Config.ARGB_8888).also { Utils.matToBitmap(this, it) }
