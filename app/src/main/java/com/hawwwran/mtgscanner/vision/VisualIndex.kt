package com.hawwwran.mtgscanner.vision

import android.database.sqlite.SQLiteDatabase
import android.util.Log
import java.io.File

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
     * How much closer this is than the nearest printing of the same card outside [ties]; null
     * when the card has no other scan. Set with [ties].
     */
    val printingMargin: Int? = null,
)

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

    fun hasName(name: String): Boolean = name in byName

    /** Whether the printing with Scryfall id [id] of card [name] has a scan here. */
    fun hasPrinting(name: String, id: String): Boolean = byName[name]?.any { ids[it] == id } == true

    /** Printings (not faces) in the index for one card name: 0 = unknown, 1 = no choice. */
    fun printingCount(name: String): Int = byName[name]?.map { ids[it] }?.distinct()?.size ?: 0

    internal fun nameAt(i: Int): String = names[i]

    /** Best entry for [query] among all entries, or among one card name's printings. */
    fun search(query: CardHashes, name: String? = null): VisualHit? {
        if (name != null) {
            val subset = byName[name] ?: return null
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

    private fun hit(i: Int, distance: Int, margin: Int?) =
        VisualHit(ids[i], names[i], sets[i], numbers[i], distance, margin)

    /** [hit] with its near-tied printings of the same card listed, and its margin over the rest. */
    fun withTies(hit: VisualHit, query: CardHashes): VisualHit {
        val subset = byName[hit.name] ?: return hit
        val dist = subset.associateWith { distance(it, query) }
        val ties = subset.filter { dist.getValue(it) <= hit.distance + TIE_SLACK }.map { ids[it] }.distinct()
            .ifEmpty { listOf(hit.scryfallId) }
        val tied = ties.toSet()
        val nearestOther = subset.filter { ids[it] !in tied }.minOfOrNull { dist.getValue(it) }
        return hit.copy(ties = ties, printingMargin = nearestOther?.let { it - hit.distance })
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
