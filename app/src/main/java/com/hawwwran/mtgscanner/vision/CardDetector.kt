package com.hawwwran.mtgscanner.vision

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfInt
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Size
import org.opencv.geometry.Geometry
import org.opencv.imgproc.Imgproc
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Four corners TL, TR, BR, BL of a portrait card, in image pixels. */
class Quad(val pts: Array<Point>) {
    fun scaled(f: Double) = Quad(Array(4) { Point(pts[it].x * f, pts[it].y * f) })
}

/**
 * Port of tools/carddb/detect_card.py (see its docstring for why there are two sources and
 * why several candidates come back). Input is RGB.
 */
object CardDetector {
    private const val DETECT_SIDE = 1000
    private const val MIN_AREA_FRAC = 0.05
    private const val ASPECT_MIN = 0.62
    private const val ASPECT_MAX = 0.80
    private const val GRABCUT_SIDE = 400
    private const val GRABCUT_MARGIN = 0.06
    private const val MAX_CANDIDATES = 6
    private val FRAME_PRESETS = listOf(doubleArrayOf(0.08, 0.04, 0.08, 0.06))
    private val SLEEVE_INSETS = listOf(0.0, 0.035)
    private const val GRABCUT_SEED = 12345
    private const val GRABCUT_ITERATIONS = 12 // see detect_card.py: 4 swung with the seed

    /** Fast source: closed outlines and their inner-frame expansions, full-res coords. */
    fun contourCandidates(rgb: Mat): List<Quad> = matScope {
        val (small, scale) = scaled(rgb, DETECT_SIDE)
        small.tracked()
        val gray = Mat().tracked()
        Imgproc.cvtColor(small, gray, Imgproc.COLOR_RGB2GRAY)
        Imgproc.GaussianBlur(gray, gray, Size(5.0, 5.0), 0.0)
        val edges = Mat().tracked()
        val median = median(gray)
        Imgproc.Canny(gray, edges, 0.66 * median, 1.33 * median)

        val quads = mutableListOf<Quad>()
        for (q in contourQuads(edges).take(2)) {
            quads += q
            FRAME_PRESETS.forEach { p -> quads += expand(q, p[0], p[1], p[2], p[3]) }
        }
        val tolerance = 0.01 * hypot(small.rows().toDouble(), small.cols().toDouble())
        dedupe(quads, tolerance).take(MAX_CANDIDATES).map { it.scaled(1 / scale) }
    }

    /** Slow source: the foreground outline and its sleeve insets, full-res coords. */
    fun grabCutCandidates(rgb: Mat): List<Quad> = matScope {
        val (small, scale) = scaled(rgb, GRABCUT_SIDE)
        small.tracked()
        val w = small.cols()
        val h = small.rows()
        val rect = Rect(
            roundHalfUp(w * GRABCUT_MARGIN), roundHalfUp(h * GRABCUT_MARGIN),
            roundHalfUp(w * (1 - 2 * GRABCUT_MARGIN)), roundHalfUp(h * (1 - 2 * GRABCUT_MARGIN)),
        )
        // Same input as the Python side (BGR) and a fixed seed: GrabCut seeds its colour models
        // with k-means from OpenCV's RNG, so otherwise outlines vary run to run.
        val bgr = Mat().tracked()
        Imgproc.cvtColor(small, bgr, Imgproc.COLOR_RGB2BGR)
        val mask = Mat().tracked()
        Core.setRNGSeed(GRABCUT_SEED)
        Imgproc.grabCut(bgr, mask, rect, Mat().tracked(), Mat().tracked(), GRABCUT_ITERATIONS, Imgproc.GC_INIT_WITH_RECT)
        // Foreground = GC_FGD (1) or GC_PR_FGD (3): exactly the odd mask values.
        val fg = Mat().tracked()
        Core.bitwise_and(mask, Mat(mask.size(), CvType.CV_8U, org.opencv.core.Scalar(1.0)).tracked(), fg)
        Core.multiply(fg, org.opencv.core.Scalar(255.0), fg)
        Imgproc.morphologyEx(fg, fg, Imgproc.MORPH_OPEN, Mat.ones(5, 5, CvType.CV_8U).tracked())
        val contours = mutableListOf<MatOfPoint>()
        Imgproc.findContours(fg, contours, Mat().tracked(), Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_NONE)
        contours.forEach { it.tracked() }
        val outline = contours.maxByOrNull { Geometry.contourArea(it) } ?: return@matScope emptyList()
        val q = approxQuad(outline)?.let { fitSides(outline, it) }
        if (q == null || aspect(q) !in ASPECT_MIN..ASPECT_MAX) return@matScope emptyList()
        SLEEVE_INSETS.map { i -> expand(q, -i, -i, -i, -i).scaled(1 / scale) }
    }

    /** The card at 488x680: warped at 2x, then area-downscaled (warpPerspective has no area mode). */
    fun warp(rgb: Mat, quad: Quad): Mat = matScope {
        val w2 = CardHasher.CARD_W * 2.0
        val h2 = CardHasher.CARD_H * 2.0
        val src = MatOfPoint2f(*quad.pts).tracked()
        val dst = MatOfPoint2f(Point(0.0, 0.0), Point(w2 - 1, 0.0), Point(w2 - 1, h2 - 1), Point(0.0, h2 - 1)).tracked()
        val big = Mat().tracked()
        val m = Geometry.getPerspectiveTransform(src, dst).tracked()
        Imgproc.warpPerspective(rgb, big, m, Size(w2, h2), Imgproc.INTER_LINEAR)
        val card = Mat()
        Imgproc.resize(big, card, Size(CardHasher.CARD_W.toDouble(), CardHasher.CARD_H.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
        card
    }

    /** Grow a quad outward in its own perspective-corrected frame (negative = shrink). */
    fun expand(q: Quad, left: Double, top: Double, right: Double, bottom: Double): Quad = matScope {
        val unit = MatOfPoint2f(Point(0.0, 0.0), Point(1.0, 0.0), Point(1.0, 1.0), Point(0.0, 1.0)).tracked()
        val m = Geometry.getPerspectiveTransform(unit, MatOfPoint2f(*q.pts).tracked()).tracked()
        val grown = MatOfPoint2f(
            Point(-left, -top), Point(1 + right, -top), Point(1 + right, 1 + bottom), Point(-left, 1 + bottom),
        ).tracked()
        val out = MatOfPoint2f().tracked()
        Core.perspectiveTransform(grown, out, m)
        Quad(out.toArray())
    }

    private fun scaled(rgb: Mat, side: Int): Pair<Mat, Double> {
        val scale = min(1.0, side.toDouble() / max(rgb.rows(), rgb.cols()))
        val small = Mat()
        Imgproc.resize(
            rgb, small, Size(roundHalfUp(rgb.cols() * scale).toDouble(), roundHalfUp(rgb.rows() * scale).toDouble()),
            0.0, 0.0, Imgproc.INTER_AREA,
        )
        return small to scale
    }

    /** floor(x + 0.5), as detect_card.py rounds; Kotlin's roundToInt and Python's round differ at .5. */
    private fun roundHalfUp(x: Double): Int = floor(x + 0.5).toInt()

    /** numpy's median of a uint8 image: the mean of the two middle values for an even count. */
    private fun median(gray: Mat): Double {
        val px = ByteArray(gray.rows() * gray.cols()).also { gray.get(0, 0, it) }
        val hist = IntArray(256)
        for (b in px) hist[b.toInt() and 0xFF]++
        fun valueAt(rank: Int): Int {
            var seen = 0
            for (v in 0 until 256) {
                seen += hist[v]
                if (seen > rank) return v
            }
            return 255
        }
        val n = px.size
        return (valueAt((n - 1) / 2) + valueAt(n / 2)) / 2.0
    }

    private fun contourQuads(edges: Mat): List<Quad> = matScope {
        val closed = Mat().tracked()
        Imgproc.morphologyEx(edges, closed, Imgproc.MORPH_CLOSE, Mat.ones(5, 5, CvType.CV_8U).tracked())
        val contours = mutableListOf<MatOfPoint>()
        Imgproc.findContours(closed, contours, Mat().tracked(), Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_SIMPLE)
        contours.forEach { it.tracked() }
        val minArea = MIN_AREA_FRAC * edges.rows() * edges.cols()
        contours.asSequence()
            .filter { Geometry.contourArea(it) >= minArea }
            .mapNotNull { approxQuad(it) }
            .filter { aspect(it) in ASPECT_MIN..ASPECT_MAX }
            .map { it to area(it) }
            .sortedByDescending { it.second }
            .map { it.first }
            .toList()
    }

    private fun approxQuad(contour: MatOfPoint): Quad? = matScope {
        val hullIdx = MatOfInt().tracked()
        Geometry.convexHull(contour, hullIdx)
        val all = contour.toArray()
        val hull = MatOfPoint2f(*hullIdx.toArray().map { all[it] }.toTypedArray()).tracked()
        val perimeter = Geometry.arcLength(hull, true)
        for (eps in doubleArrayOf(0.02, 0.03, 0.04, 0.06)) {
            val approx = MatOfPoint2f().tracked()
            Geometry.approxPolyDP(hull, approx, eps * perimeter, true)
            // total(), not rows(): OpenCV 5 returns the polygon as a 1xN row.
            if (approx.total() == 4L) return@matScope order(approx.toArray())
        }
        null
    }

    /**
     * Corners from a robust line through each side's outline points, instead of the four
     * outline points approxPolyDP kept, which sit on mask noise (glare, sleeve edges). The outer
     * 15 % of each side is skipped (rounded corners). Falls back to [q] on thin data.
     */
    private fun fitSides(outline: MatOfPoint, q: Quad): Quad = matScope {
        val pts = outline.toArray()
        val lines = Array(4) { DoubleArray(4) }
        for (i in 0 until 4) {
            val a = q.pts[i]
            val b = q.pts[(i + 1) % 4]
            val length = dist(a, b)
            val ux = (b.x - a.x) / length
            val uy = (b.y - a.y) / length
            val near = pts.filter { p ->
                val rx = p.x - a.x
                val ry = p.y - a.y
                val t = rx * ux + ry * uy
                val off = kotlin.math.abs(-rx * uy + ry * ux)
                t > 0.15 * length && t < 0.85 * length && off < 0.04 * length
            }
            if (near.size < 10) return@matScope q
            val line = Mat().tracked()
            Geometry.fitLine(MatOfPoint2f(*near.toTypedArray()).tracked(), line, Geometry.DIST_HUBER, 0.0, 0.01, 0.01)
            val v = FloatArray(4).also { line.get(0, 0, it) }
            lines[i] = DoubleArray(4) { v[it].toDouble() }
        }
        val corners = Array(4) { i ->
            val (vx1, vy1, x1, y1) = lines[(i + 3) % 4]
            val (vx2, vy2, x2, y2) = lines[i]
            val det = vx1 * -vy2 + vx2 * vy1
            if (kotlin.math.abs(det) < 1e-6) return@matScope q
            val t = ((x2 - x1) * -vy2 + vx2 * (y2 - y1)) / det
            Point(x1 + t * vx1, y1 + t * vy1)
        }
        order(corners)
    }

    private fun order(pts: Array<Point>): Quad {
        val tl = pts.minBy { it.x + it.y }
        val br = pts.maxBy { it.x + it.y }
        val tr = pts.minBy { it.y - it.x }
        val bl = pts.maxBy { it.y - it.x }
        val q = arrayOf(tl, tr, br, bl)
        // Lying sideways: rotate the corner order a quarter turn so short sides are top/bottom.
        return if (dist(q[0], q[1]) > dist(q[0], q[3])) Quad(arrayOf(q[3], q[0], q[1], q[2])) else Quad(q)
    }

    private fun aspect(q: Quad): Double {
        val p = q.pts
        val w = (dist(p[0], p[1]) + dist(p[3], p[2])) / 2
        val h = (dist(p[0], p[3]) + dist(p[1], p[2])) / 2
        return min(w, h) / max(w, h)
    }

    private fun area(q: Quad): Double = matScope { Geometry.contourArea(MatOfPoint2f(*q.pts).tracked()) }

    private fun dedupe(quads: List<Quad>, tolerance: Double): List<Quad> {
        val kept = mutableListOf<Quad>()
        for (q in quads) {
            val dup = kept.any { k -> (0 until 4).all { i -> maxOf(kotlin.math.abs(q.pts[i].x - k.pts[i].x), kotlin.math.abs(q.pts[i].y - k.pts[i].y)) <= tolerance } }
            if (!dup) kept += q
        }
        return kept
    }

    private fun dist(a: Point, b: Point) = hypot(a.x - b.x, a.y - b.y)
}
