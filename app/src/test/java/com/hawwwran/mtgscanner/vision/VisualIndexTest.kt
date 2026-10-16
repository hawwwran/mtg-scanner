package com.hawwwran.mtgscanner.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class VisualIndexTest {

    private val random = Random(7)
    private val namePool = (0 until 40).map { "Card $it" }

    private fun randomHash() = LongArray(4) { random.nextLong() }

    /** Pooled names, as VisualIndex.load builds them. */
    private fun index(n: Int, setOf: (Int) -> String = { "set" }): Pair<VisualIndex, List<CardHashes>> {
        val hashes = List(n) { CardHashes(randomHash(), randomHash()) }
        val full = LongArray(n * 4).also { a -> hashes.forEachIndexed { i, h -> h.full.copyInto(a, i * 4) } }
        val art = LongArray(n * 4).also { a -> hashes.forEachIndexed { i, h -> h.art.copyInto(a, i * 4) } }
        val index = VisualIndex(
            ids = Array(n) { "id$it" },
            names = Array(n) { namePool[random.nextInt(namePool.size)] },
            sets = Array(n) { setOf(it) },
            numbers = Array(n) { "$it" },
            full = full,
            art = art,
            builtAt = "test",
        )
        return index to hashes
    }

    private fun dist(a: CardHashes, b: CardHashes) =
        CardHasher.hamming(a.full, b.full) + CardHasher.hamming(a.art, b.art)

    @Test
    fun `one-pass search equals brute force, margin included`() {
        val (index, hashes) = index(500)
        repeat(50) {
            val query = CardHashes(randomHash(), randomHash())
            val hit = index.search(query)!!
            val all = hashes.indices.map { i -> i to dist(query, hashes[i]) }
            val bestDist = all.minOf { it.second }
            assertEquals(bestDist, hit.distance)
            val bestNames = all.filter { it.second == bestDist }.map { index.nameAt(it.first) }.toSet()
            // With ties the winner can be any of the tied entries; the margin is relative to it.
            val other = all.filter { index.nameAt(it.first) != hit.name }.minOf { it.second }
            assertEquals(other - bestDist, hit.nameMargin)
            assertTrue(hit.name in bestNames)
        }
    }

    @Test
    fun `nearest names equal brute force, one entry per name`() {
        val (index, hashes) = index(500)
        repeat(30) {
            val query = CardHashes(randomHash(), randomHash())
            val near = index.nearestNames(query, 5)
            val byName = hashes.indices.groupBy { index.nameAt(it) }.mapValues { (_, v) -> v.minOf { dist(query, hashes[it]) } }
            val expected = byName.values.sorted().take(5)
            assertEquals(expected, near.map { it.distance })
            assertEquals(5, near.map { it.name }.distinct().size)
            near.forEach { assertEquals(byName[it.name], it.distance) }
        }
        // Fewer names than asked for: all of them.
        val (small, smallHashes) = index(3)
        assertEquals(small.nearestNames(smallHashes[0], 10).size, (0 until 3).map { small.nameAt(it) }.distinct().size)
    }

    @Test
    fun `a name's printings come nearest first, each at its nearer face`() {
        val name = namePool[0]
        val a = CardHashes(randomHash(), randomHash())
        val b = CardHashes(randomHash(), randomHash())
        val faces = listOf("p1" to a, "p1" to b, "p2" to b)
        val index = VisualIndex(
            ids = faces.map { it.first }.toTypedArray(),
            names = Array(faces.size) { name },
            sets = Array(faces.size) { "set" },
            numbers = Array(faces.size) { "$it" },
            full = LongArray(faces.size * 4).also { arr -> faces.forEachIndexed { i, f -> f.second.full.copyInto(arr, i * 4) } },
            art = LongArray(faces.size * 4).also { arr -> faces.forEachIndexed { i, f -> f.second.art.copyInto(arr, i * 4) } },
            builtAt = "test",
        )
        val printings = index.printingsBy(b, name)
        assertEquals(listOf("p1", "p2"), printings.map { it.scryfallId })
        assertEquals(listOf(0, 0), printings.map { it.distance })
        val fromA = index.printingsBy(a, name)
        assertEquals(listOf("p1", "p2"), fromA.map { it.scryfallId })
        assertEquals(0, fromA[0].distance)
        assertTrue(index.printingsBy(a, "No Such Card").isEmpty())
    }

    @Test
    fun `a stored hash is found at distance zero`() {
        val (index, hashes) = index(300)
        val hit = index.search(hashes[123])!!
        assertEquals(0, hit.distance)
    }

    @Test
    fun `only near-identical scans of the card tie`() {
        val (index, hashes) = index(300)
        val hit = index.withTies(index.search(hashes[5], name = index.nameAt(5))!!, hashes[5])
        // Random 512-bit hashes are ~256 bits apart: nothing else is within TIE_SLACK.
        assertEquals(listOf("id5"), hit.ties)
    }

    @Test
    fun `a hit's outline tells what lies on the matched card`() {
        // A card tilted a little: TL, TR, BR, BL.
        val hit = VisualHit("id", "Card", "set", "1", 80, 50, outline = listOf(110.0, 100.0, 400.0, 120.0, 380.0, 520.0, 90.0, 500.0))
        assertTrue(hit.covers(240.0, 150.0)) // its title bar
        // Its set line just outside a crop slightly inside the card (bottom edge ~510 here;
        // the slack is 5 % of the ~400 px side across it, ~20 px), but not a line well below.
        assertTrue(hit.covers(240.0, 520.0))
        assertFalse(hit.covers(240.0, 540.0))
        assertFalse(hit.covers(240.0, 60.0)) // a title above it, on a card behind
        assertFalse(hit.covers(450.0, 300.0))
        assertTrue(hit.copy(outline = null).covers(0.0, 0.0))
    }

    @Test
    fun `restricted search stays within the name and has no margin`() {
        val (index, hashes) = index(300)
        val hit = index.search(hashes[5], name = index.nameAt(5))!!
        assertEquals(index.nameAt(5), hit.name)
        assertEquals(0, hit.distance)
        assertNull(hit.nameMargin)
        assertNull(index.search(hashes[5], name = "No Such Card"))
    }

    @Test
    fun `a search within a set keeps to the name's printings in it`() {
        val (index, hashes) = index(300) { if (it % 2 == 0) "even" else "odd" }
        val name = index.nameAt(5)
        assertEquals(0, index.search(hashes[5], name, set = "odd")!!.distance)
        val elsewhere = index.search(hashes[5], name, set = "even")!!
        assertEquals("even", elsewhere.setCode)
        assertTrue(elsewhere.distance > 0)
        assertTrue(index.withTies(elsewhere, hashes[5], set = "even").ties.none { it == "id5" })
        assertEquals(index.printingCount(name), index.printingCount(name, "even") + index.printingCount(name, "odd"))
        assertNull(index.search(hashes[5], name, set = "nowhere"))
    }
}
