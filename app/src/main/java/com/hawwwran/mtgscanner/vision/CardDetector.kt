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
import org.opencv.imgproc.LineSegmentDetector
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Four corners TL, TR, BR, BL of a portrait card, in image pixels. */
class Quad(val pts: Array<Point>) {
    fun scaled(f: Double) = Quad(Array(4) { Point(pts[it].x * f, pts[it].y * f) })
}

/**
 * Port of tools/carddb/detect_card.py (see its docstring for why there are three sources and
 * why several candidates come back). Input is RGB.
 */
object CardDetector {
    // The bottom-left strip: the card's lowest 14 % (and 2 % below it), its left 60 %
    // (detect_card.py keeps these in step). Width fixed, height to the strip's shape
    // (a card is 63 x 88 mm), so the text keeps its proportions: ~3x what a card half the frame
    // wide shows.
    private const val STRIP_HEIGHT = 0.14
    private const val STRIP_BELOW = 0.02
    private const val STRIP_SKIP_RIGHT = 0.40
    const val STRIP_W = 1200
    val STRIP_H = (STRIP_W * (STRIP_HEIGHT + STRIP_BELOW) * 88 / ((1 - STRIP_SKIP_RIGHT) * 63)).toInt()

    private const val DETECT_SIDE = 1000
    private const val MIN_AREA_FRAC = 0.05
    private const val ASPECT_MIN = 0.62
    private const val ASPECT_MAX = 0.80
    private const val GRABCUT_SIDE = 400
    private const val GRABCUT_MARGIN = 0.06
    private val FRAME_PRESETS = listOf(doubleArrayOf(0.08, 0.04, 0.08, 0.06))
    private val SLEEVE_INSETS = listOf(0.0, 0.035)
    private const val GRABCUT_SEED = 12345
    private const val GRABCUT_ITERATIONS = 12 // see detect_card.py: 4 swung with the seed

    // Line source.

    private const val LSD_MIN_SEGMENT = 0.025
    private val MERGE_ANGLE = Math.toRadians(2.0)
    private const val MERGE_DISTANCE = 4.0
    private const val MIN_LINE_SUPPORT = 0.06
    private const val MAX_LINES = 40
    private val PARALLEL = Math.toRadians(8.0)
    private val PERPENDICULAR = Math.toRadians(15.0)
    private const val MIN_CARD_SIDE = 0.12
    private const val PAIR_ASPECT_SLACK = 0.05
    private const val MIN_SIDE_COVER = 0.3
    private const val MIN_MEAN_COVER = 0.5
    private const val LINE_QUADS_BY_AREA = 4
    private const val LINE_QUADS_BY_COVER = 4

    /**
     * One detector for the process: each holds image-sized native buffers until destroyed,
     * which a detector per call would leave to the GC (see MatScope). Not thread-safe.
     */
    private val lsd: LineSegmentDetector by lazy { Imgproc.createLineSegmentDetector() }

    /** Fast sources: closed outlines with their inner-frame expansions, then line quads; full-res coords. */
    fun fastCandidates(rgb: Mat): List<Quad> = matScope {
        val (small, scale) = scaled(rgb, DETECT_SIDE)
        small.tracked()
        val gray = Mat().tracked()
        Imgproc.cvtColor(small, gray, Imgproc.COLOR_RGB2GRAY)
        val blurred = Mat().tracked()
        Imgproc.GaussianBlur(gray, blurred, Size(5.0, 5.0), 0.0)
        val edges = Mat().tracked()
        val median = median(blurred)
        Imgproc.Canny(blurred, edges, 0.66 * median, 1.33 * median)

        val quads = mutableListOf<Quad>()
        for (q in contourQuads(edges).take(2)) {
            quads += q
            FRAME_PRESETS.forEach { p -> quads += expand(q, p[0], p[1], p[2], p[3]) }
        }
        quads += lineQuads(gray)
        val tolerance = 0.01 * hypot(small.rows().toDouble(), small.cols().toDouble())
        dedupe(quads, tolerance).map { it.scaled(1 / scale) }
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

    /** The card at 488x680, as hashed. */
    fun warp(rgb: Mat, quad: Quad): Mat = warpTo(rgb, quad, CardHasher.CARD_W, CardHasher.CARD_H)

    /** The card at [width] x [height]: warped at 2x, then area-downscaled (warpPerspective has no area mode). */
    fun warpTo(rgb: Mat, quad: Quad, width: Int, height: Int): Mat = matScope {
        val big = straightened(rgb, quad, width * 2, height * 2, Imgproc.INTER_LINEAR).tracked()
        val card = Mat()
        Imgproc.resize(big, card, Size(width.toDouble(), height.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
        card
    }

    /** [quad] mapped onto a [width] x [height] rectangle, corners to corners. */
    private fun straightened(rgb: Mat, quad: Quad, width: Int, height: Int, interpolation: Int): Mat = matScope {
        val w = width.toDouble()
        val h = height.toDouble()
        val src = MatOfPoint2f(*quad.pts).tracked()
        val dst = MatOfPoint2f(Point(0.0, 0.0), Point(w - 1, 0.0), Point(w - 1, h - 1), Point(0.0, h - 1)).tracked()
        val m = Geometry.getPerspectiveTransform(src, dst).tracked()
        val out = Mat()
        Imgproc.warpPerspective(rgb, out, m, Size(w, h), interpolation)
        out
    }

    /**
     * Where in the photo the card's bottom-left lies: 2015-on frames print number, rarity, set and
     * language there (and the foil star). [quad] as detected; [upsideDown] when the card lies upside
     * down in it, so that its bottom-left is the quad's top-right. A little below the card's edge
     * is included: a detected outline can sit just inside it (a sleeve).
     */
    fun bottomLeftRegion(quad: Quad, upsideDown: Boolean): Quad =
        if (upsideDown) {
            expand(quad, -STRIP_SKIP_RIGHT, STRIP_BELOW, 0.0, -(1 - STRIP_HEIGHT))
        } else {
            expand(quad, 0.0, -(1 - STRIP_HEIGHT), -STRIP_SKIP_RIGHT, STRIP_BELOW)
        }

    /** [region] (from [bottomLeftRegion]) straightened, upright and enlarged to [STRIP_W] x [STRIP_H] for OCR. */
    fun bottomLeftStrip(rgb: Mat, region: Quad, upsideDown: Boolean): Mat {
        // Enlarging, so cubic: warpTo's area downscale is for shrinking.
        val strip = straightened(rgb, region, STRIP_W, STRIP_H, Imgproc.INTER_CUBIC)
        if (upsideDown) Core.rotate(strip, strip, Core.ROTATE_180)
        return strip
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
            if (approx.total() == 4L) return@matScope cyclicOrder(approx.toArray().toList())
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
                val off = abs(-rx * uy + ry * ux)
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
            if (abs(det) < 1e-6) return@matScope q
            val t = ((x2 - x1) * -vy2 + vx2 * (y2 - y1)) / det
            Point(x1 + t * vx1, y1 + t * vy1)
        }
        cyclicOrder(corners.toList())
    }

    private fun aspect(q: Quad): Double {
        val p = q.pts
        val w = (dist(p[0], p[1]) + dist(p[3], p[2])) / 2
        val h = (dist(p[0], p[3]) + dist(p[1], p[2])) / 2
        return min(w, h) / max(w, h)
    }

    private fun area(q: Quad): Double = abs(signedArea(q.pts))

    private fun dedupe(quads: List<Quad>, tolerance: Double): List<Quad> {
        val kept = mutableListOf<Quad>()
        for (q in quads) {
            val dup = kept.any { k -> (0 until 4).all { i -> maxOf(abs(q.pts[i].x - k.pts[i].x), abs(q.pts[i].y - k.pts[i].y)) <= tolerance } }
            if (!dup) kept += q
        }
        return kept
    }

    private fun dist(a: Point, b: Point) = hypot(a.x - b.x, a.y - b.y)

    /** Segments sharing one infinite line; see detect_card.py `_Line`. */
    private class Line(val theta: Double) {
        var rho = 0.0
        val spans = mutableListOf<DoubleArray>()
        var support = 0.0
        private val c = cos(theta)
        private val s = sin(theta)
        fun along(x: Double, y: Double) = x * c + y * s
        fun across(x: Double, y: Double) = -x * s + y * c

        /** The point halfway along the segments' overall extent (spans sorted by [mergedLines]). */
        fun middle(): Point {
            val t = (spans.first()[0] + spans.maxOf { it[1] }) / 2
            return Point(t * c - rho * s, t * s + rho * c)
        }
    }

    private fun angleBetween(a: Double, b: Double): Double {
        val d = abs(a - b) % PI
        return min(d, PI - d)
    }

    private fun mergedLines(gray: Mat): List<Line> = matScope {
        val longSide = max(gray.rows(), gray.cols())
        val found = Mat().tracked()
        synchronized(lsd) { lsd.detect(gray, found) }
        val raw = FloatArray((found.total() * 4).toInt()).also { if (it.isNotEmpty()) found.get(0, 0, it) }
        val segs = (raw.indices step 4).map { i -> DoubleArray(4) { raw[i + it].toDouble() } }
            .sortedByDescending { hypot(it[2] - it[0], it[3] - it[1]) }
        val lines = mutableListOf<Line>()
        for ((x1, y1, x2, y2) in segs) {
            val length = hypot(x2 - x1, y2 - y1)
            if (length < LSD_MIN_SEGMENT * longSide) break // sorted: the rest are shorter
            val theta = atan2(y2 - y1, x2 - x1).mod(PI)
            val mx = (x1 + x2) / 2
            val my = (y1 + y2) / 2
            val home = lines.firstOrNull { angleBetween(theta, it.theta) < MERGE_ANGLE && abs(it.across(mx, my) - it.rho) < MERGE_DISTANCE }
                ?: Line(theta).also { it.rho = it.across(mx, my); lines += it }
            val a = home.along(x1, y1)
            val b = home.along(x2, y2)
            home.spans += doubleArrayOf(min(a, b), max(a, b))
            home.support += length
        }
        lines.filter { it.support >= MIN_LINE_SUPPORT * longSide }.sortedByDescending { it.support }.take(MAX_LINES)
            .onEach { line -> line.spans.sortWith(compareBy({ it[0] }, { it[1] })) }
    }

    /** Between near-parallel lines where they are: sides converging in perspective are closer at one end. */
    private fun separation(a: Line, b: Line): Double {
        val ma = a.middle()
        val mb = b.middle()
        return (abs(a.across(mb.x, mb.y) - a.rho) + abs(b.across(ma.x, ma.y) - b.rho)) / 2
    }

    private fun intersection(a: Line, b: Line): Point? {
        val a11 = -sin(a.theta)
        val a12 = cos(a.theta)
        val b11 = -sin(b.theta)
        val b12 = cos(b.theta)
        val det = a11 * b12 - a12 * b11
        if (abs(det) < 1e-9) return null
        return Point((a.rho * b12 - a12 * b.rho) / det, (a11 * b.rho - a.rho * b11) / det)
    }

    private fun cover(line: Line, p: Point, q: Point): Double {
        val t0 = min(line.along(p.x, p.y), line.along(q.x, q.y))
        val t1 = max(line.along(p.x, p.y), line.along(q.x, q.y))
        if (t1 - t0 < 1) return 0.0
        var covered = 0.0
        var end = Double.NEGATIVE_INFINITY
        for ((s0, s1) in line.spans) {
            val a = maxOf(s0, t0, end)
            val b = min(s1, t1)
            if (b > a) {
                covered += b - a
                end = b
            }
        }
        return covered / (t1 - t0)
    }

    private fun lineQuads(gray: Mat): List<Quad> {
        val h = gray.rows()
        val w = gray.cols()
        val longSide = max(h, w).toDouble()
        val lines = mergedLines(gray)
        val pairs = buildList {
            for (i in lines.indices) for (j in i + 1 until lines.size) {
                val a = lines[i]
                val b = lines[j]
                if (angleBetween(a.theta, b.theta) < PARALLEL) {
                    val sep = separation(a, b)
                    if (sep >= MIN_CARD_SIDE * longSide) add(Triple(a, b, sep))
                }
            }
        }
        val slack = 0.02 * longSide
        val found = mutableListOf<Triple<Double, Double, Quad>>() // area, mean cover, quad
        for (i in pairs.indices) for (j in i + 1 until pairs.size) {
            val (a, b, s1) = pairs[i]
            val (c, d, s2) = pairs[j]
            if (abs(angleBetween(a.theta, c.theta) - PI / 2) > PERPENDICULAR) continue
            if (min(s1, s2) / max(s1, s2) !in (ASPECT_MIN - PAIR_ASPECT_SLACK)..(ASPECT_MAX + PAIR_ASPECT_SLACK)) continue
            val corners = listOf(intersection(a, c), intersection(c, b), intersection(b, d), intersection(d, a))
            if (corners.any { it == null }) continue
            val p = corners.map { it!! }
            if (p.any { it.x < -slack || it.x > w + slack || it.y < -slack || it.y > h + slack }) continue
            val covers = doubleArrayOf(cover(c, p[0], p[1]), cover(b, p[1], p[2]), cover(d, p[2], p[3]), cover(a, p[3], p[0]))
            if (covers.min() < MIN_SIDE_COVER || covers.average() < MIN_MEAN_COVER) continue
            val q = cyclicOrder(p)
            if (aspect(q) in ASPECT_MIN..ASPECT_MAX) found += Triple(abs(signedArea(q.pts)), covers.average(), q)
        }
        val tolerance = 0.01 * hypot(h.toDouble(), w.toDouble())
        val byArea = dedupe(found.sortedByDescending { it.first }.map { it.third }, tolerance).take(LINE_QUADS_BY_AREA)
        val byCover = dedupe(found.sortedByDescending { it.second }.map { it.third }, tolerance).take(LINE_QUADS_BY_COVER)
        return dedupe(byArea + byCover, tolerance)
    }

    /**
     * TL, TR, BR, BL of a portrait card from corners already in cyclic order (either direction),
     * as every source produces them; see detect_card.py `_cyclic_order`.
     */
    private fun cyclicOrder(corners: List<Point>): Quad {
        var p = if (signedArea(corners.toTypedArray()) < 0) corners.reversed() else corners
        val start = p.indices.minBy { p[it].x + p[it].y }
        p = p.drop(start) + p.take(start)
        // Lying sideways: rotate the corner order a quarter turn so short sides are top/bottom.
        if (dist(p[0], p[1]) > dist(p[0], p[3])) p = listOf(p[3], p[0], p[1], p[2])
        return Quad(p.toTypedArray())
    }

    private fun signedArea(p: Array<Point>): Double =
        (0 until 4).sumOf { i -> p[i].x * p[(i + 1) % 4].y - p[(i + 1) % 4].x * p[i].y } / 2
}
