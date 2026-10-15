package com.hawwwran.mtgscanner.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class VisualIndexTest {

    private val random = Random(7)
    private val namePool = (0 until 40).map { "Card $it" }

    private fun randomHash() = LongArray(4) { random.nextLong() }

    /** Pooled names, as VisualIndex.load builds them. */
    private fun index(n: Int): Pair<VisualIndex, List<CardHashes>> {
        val hashes = List(n) { CardHashes(randomHash(), randomHash()) }
        val full = LongArray(n * 4).also { a -> hashes.forEachIndexed { i, h -> h.full.copyInto(a, i * 4) } }
        val art = LongArray(n * 4).also { a -> hashes.forEachIndexed { i, h -> h.art.copyInto(a, i * 4) } }
        val index = VisualIndex(
            ids = Array(n) { "id$it" },
            names = Array(n) { namePool[random.nextInt(namePool.size)] },
            sets = Array(n) { "set" },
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
    fun `a stored hash is found at distance zero`() {
        val (index, hashes) = index(300)
        val hit = index.search(hashes[123])!!
        assertEquals(0, hit.distance)
    }

    @Test
    fun `ties and printing margin cover the card's other scans`() {
        val (index, hashes) = index(300)
        val name = index.nameAt(5)
        val hit = index.withTies(index.search(hashes[5], name = name)!!, hashes[5])
        val others = hashes.indices.filter { index.nameAt(it) == name && it != 5 }.map { dist(hashes[5], hashes[it]) }
        // Random 512-bit hashes are ~256 bits apart: nothing ties, the margin is the nearest other.
        assertEquals(listOf("id5"), hit.ties)
        assertEquals(others.minOrNull(), hit.printingMargin)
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
}
