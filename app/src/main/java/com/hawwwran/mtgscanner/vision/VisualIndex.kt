package com.hawwwran.mtgscanner.vision

import android.database.sqlite.SQLiteDatabase
import android.util.Log
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.hypot

/** One database hit. Distances are Hamming bits over both hashes (0..512). */
data class VisualHit(
    val scryfallId: String,
    val name: String,
    val setCode: String,
    val collectorNumber: String,
    val distance: Int,
    /**
     * How much closer this is than the best entry with a different card name; null for a
     * search restricted to one name, where only the printing is being chosen.
     */
    val nameMargin: Int?,
    /**
     * Scryfall ids of this card's printings within [VisualIndex.TIE_SLACK] bits of the best,
     * itself included. Reprints with the same art have near-identical scans, so the picture
     * can't choose among these; [VisualMatcher] fills it for the final hit only.
     */
    val ties: List<String> = listOf(scryfallId),
    /**
     * Corners TL, TR, BR, BL of the matched card in the photo (x0, y0 .. x3, y3), as
     * [VisualMatcher] found it; null for a hit not made from a photo.
     */
    val outline: List<Double>? = null,
    /** The card lies upside down in [outline] (its top edge is the outline's bottom). */
    val upsideDown: Boolean = false,
) {
    /**
     * Whether the point lies on the card [outline] (convex, clockwise on screen); true without
     * one. Border text (set line, copyright) sits a few percent in from the edge, and the crop
     * can be a little inside the card (a sleeve inset), so up to 5 % of the card's size across
     * that edge outside still counts.
     */
    fun covers(x: Double, y: Double): Boolean {
        val o = outline ?: return true
        fun corner(i: Int) = o[2 * (i % 4)] to o[2 * (i % 4) + 1]
        return (0 until 4).all { i ->
            val (ax, ay) = corner(i)
            val (bx, by) = corner(i + 1)
            val (cx, cy) = corner(i + 2)
            // The adjacent edge's length: the card's size across this edge.
            val across = hypot(cx - bx, cy - by)
            // Signed distance from the edge, positive inside.
            ((bx - ax) * (y - ay) - (by - ay) * (x - ax)) / hypot(bx - ax, by - ay) >= -BORDER_SLACK * across
        }
    }

    private companion object {
        const val BORDER_SLACK = 0.05
    }
}

/**
 * The card image-hash database built by tools/carddb/build_db.py, held in memory for brute
 * force search: ~113k faces x 64 bytes of hashes, a few ms per query on a phone.
 */
class VisualIndex internal constructor(
    private val ids: Array<String>,
    private val names: Array<String>,
    private val sets: Array<String>,
    private val numbers: Array<String>,
    private val full: LongArray,
    private val art: LongArray,
    val builtAt: String,
) {
    val size: Int get() = ids.size
    private val byName: Map<String, IntArray> by lazy {
        names.indices.groupBy { names[it] }.mapValues { (_, v) -> v.toIntArray() }
    }

    /** Built once each: aligning a crop searches the same subset dozens of times. */
    private val inSet = ConcurrentHashMap<String, IntArray>()

    /** Entries of one card name, in one set if [set] is given; null when there are none. */
    private fun entries(name: String, set: String?): IntArray? {
        val all = byName[name] ?: return null
        if (set == null) return all
        return inSet.getOrPut("$set/$name") { all.filter { sets[it] == set }.toIntArray() }.takeIf { it.isNotEmpty() }
    }

    fun has(name: String, set: String? = null): Boolean = entries(name, set) != null

    /** A printing of the card (any): enough to show what the card looks like. */
    fun anyPrintingOf(name: String): String? = entries(name, null)?.firstOrNull()?.let { ids[it] }

    /** Printings (not faces) in the index for one card name (in [set]): 0 = unknown, 1 = no choice. */
    fun printingCount(name: String, set: String? = null): Int = entries(name, set)?.map { ids[it] }?.distinct()?.size ?: 0

    internal fun nameAt(i: Int): String = names[i]

    /** Best entry for [query] among all entries, or among one card name's printings (in [set]). */
    fun search(query: CardHashes, name: String? = null, set: String? = null): VisualHit? {
        if (name != null) {
            val subset = entries(name, set) ?: return null
            val best = subset.minByOrNull { distance(it, query) } ?: return null
            return hit(best, distance(best, query), null)
        }
        // One pass: the best entry, and the best entry whose name differs from it.
        var best = -1
        var bestDist = Int.MAX_VALUE
        var otherDist = Int.MAX_VALUE
        for (i in ids.indices) {
            val d = distance(i, query)
            if (d < bestDist) {
                // Names are pooled, so identity comparison is name comparison.
                if (best >= 0 && names[i] !== names[best]) otherDist = bestDist
                best = i
                bestDist = d
            } else if (d < otherDist && names[i] !== names[best]) {
                otherDist = d
            }
        }
        if (best < 0) return null
        return hit(best, bestDist, if (otherDist == Int.MAX_VALUE) null else otherDist - bestDist)
    }

    /**
     * The [k] card names nearest [query], nearest first, each as its best entry (no margin):
     * what else the picture could be. One pass, keeping the k best of distinct names.
     */
    fun nearestNames(query: CardHashes, k: Int): List<VisualHit> {
        val best = IntArray(k)
        val bestDist = IntArray(k)
        var n = 0
        for (i in ids.indices) {
            val d = distance(i, query)
            if (n == k && d >= bestDist[n - 1]) continue
            // Names are pooled, so identity comparison is name comparison.
            val same = (0 until n).firstOrNull { names[best[it]] === names[i] }
            if (same != null) {
                if (d >= bestDist[same]) continue
                best.copyInto(best, same, same + 1, n)
                bestDist.copyInto(bestDist, same, same + 1, n)
                n--
            }
            if (n < k) n++
            var pos = n - 1 // when full, the last (farthest) entry drops out
            while (pos > 0 && bestDist[pos - 1] > d) {
                best[pos] = best[pos - 1]
                bestDist[pos] = bestDist[pos - 1]
                pos--
            }
            best[pos] = i
            bestDist[pos] = d
        }
        return (0 until n).map { hit(best[it], bestDist[it], null) }
    }

    /** One card name's printings, nearest [query] first; a double-faced printing at its nearer face. */
    fun printingsBy(query: CardHashes, name: String): List<VisualHit> {
        val subset = entries(name, null) ?: return emptyList()
        return subset.map { it to distance(it, query) }
            .groupBy { (i, _) -> ids[i] }
            .map { (_, faces) -> faces.minBy { it.second } }
            .sortedBy { it.second }
            .map { (i, d) -> hit(i, d, null) }
    }

    private fun hit(i: Int, distance: Int, margin: Int?) =
        VisualHit(ids[i], names[i], sets[i], numbers[i], distance, margin)

    /** [hit]'s tied printings that are in [set]. */
    fun tiesIn(hit: VisualHit, set: String): List<String> =
        entries(hit.name, set)?.map { ids[it] }?.filter { it in hit.ties }?.distinct().orEmpty()

    /** The sets of one card name's [printings] (Scryfall ids). */
    fun setsOf(name: String, printings: Collection<String>): List<String> =
        entries(name, null)?.filter { ids[it] in printings }?.map { sets[it] }?.distinct().orEmpty()

    /** [hit] with its near-tied printings of the same card (in [set]) listed. */
    fun withTies(hit: VisualHit, query: CardHashes, set: String? = null): VisualHit {
        val subset = entries(hit.name, set) ?: return hit
        val ties = subset.filter { distance(it, query) <= hit.distance + TIE_SLACK }.map { ids[it] }.distinct()
        return hit.copy(ties = ties.ifEmpty { listOf(hit.scryfallId) })
    }

    private fun distance(i: Int, q: CardHashes): Int {
        val o = i * 4
        return java.lang.Long.bitCount(full[o] xor q.full[0]) + java.lang.Long.bitCount(full[o + 1] xor q.full[1]) +
            java.lang.Long.bitCount(full[o + 2] xor q.full[2]) + java.lang.Long.bitCount(full[o + 3] xor q.full[3]) +
            java.lang.Long.bitCount(art[o] xor q.art[0]) + java.lang.Long.bitCount(art[o + 1] xor q.art[1]) +
            java.lang.Long.bitCount(art[o + 2] xor q.art[2]) + java.lang.Long.bitCount(art[o + 3] xor q.art[3])
    }

    companion object {
        /**
         * Same-art reprints scored 0-9 bits apart on the test photos (Visions vs FNM promo vs
         * The List Quirion Ranger); the nearest different scan (a gold-bordered World
         * Championship copy of the same art) was 30+ bits away, new art 100+.
         */
        const val TIE_SLACK = 12

        /** Null if the file is missing or was built with another hash version. */
        fun load(file: File): VisualIndex? {
            if (!file.exists()) return null
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                val meta = buildMap {
                    db.rawQuery("SELECT key, value FROM meta", null).use { c ->
                        while (c.moveToNext()) put(c.getString(0), c.getString(1))
                    }
                }
                if (meta["hash_version"]?.toIntOrNull() != CardHasher.HASH_VERSION) return null
                db.rawQuery(
                    "SELECT id, name, set_code, collector_number, full_hash, art_hash FROM printings",
                    null,
                ).use { c ->
                    val n = c.count
                    val ids = arrayOfNulls<String>(n)
                    val names = arrayOfNulls<String>(n)
                    val sets = arrayOfNulls<String>(n)
                    val numbers = arrayOfNulls<String>(n)
                    val full = LongArray(n * 4)
                    val art = LongArray(n * 4)
                    // Names and set codes repeat a lot; share one String per value.
                    val pool = HashMap<String, String>()
                    var i = 0
                    while (c.moveToNext()) {
                        val fullBlob = c.getBlob(4)
                        val artBlob = c.getBlob(5)
                        if (fullBlob.size != 32 || artBlob.size != 32) {
                            Log.w("VisualIndex", "Malformed hash in $file; image matching off")
                            return null
                        }
                        ids[i] = c.getString(0)
                        names[i] = c.getString(1).let { pool.getOrPut(it) { it } }
                        sets[i] = c.getString(2).let { pool.getOrPut(it) { it } }
                        numbers[i] = c.getString(3)
                        CardHasher.fromBytes(fullBlob).copyInto(full, i * 4)
                        CardHasher.fromBytes(artBlob).copyInto(art, i * 4)
                        i++
                    }
                    @Suppress("UNCHECKED_CAST")
                    return VisualIndex(
                        ids as Array<String>, names as Array<String>, sets as Array<String>,
                        numbers as Array<String>, full, art, meta["built_at"].orEmpty(),
                    )
                }
            }
        }
    }
}
