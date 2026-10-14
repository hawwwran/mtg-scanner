package com.hawwwran.mtgscanner.recognition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NameMatcherTest {

    private val matcher = NameMatcher(
        listOf(
            "Sungrass Prairie", "Glacial Fortress", "Island", "Plains", "Lim-Dûl's Vault",
            "Fire // Ice", "Brazen Borrower // Petty Theft", "Urza's Saga", "Bill Potts",
        ),
    )

    private fun line(text: String, top: Int = 0) = OcrLine(text, Box(0, top, 100, top + 20))

    @Test
    fun `exact title wins`() {
        val m = matcher.bestMatch(listOf(line("Sungrass Prairie", 10), line("Land", 400)))!!
        assertEquals("Sungrass Prairie", m.name)
        assertTrue(m.exact)
    }

    @Test
    fun `rules text naming the card does not match`() {
        assertNull(matcher.bestMatch(listOf(line("Glacial Fortress enters the battlefield tapped"))))
        assertNull(matcher.bestMatch(listOf(line("unless you control a Plains or an Island."))))
    }

    @Test
    fun `flavor text attribution is not a title`() {
        assertNull(matcher.bestMatch(listOf(line("—Bill Potts"), line("-Bill Potts"))))
        assertEquals("Bill Potts", matcher.bestMatch(listOf(line("Bill Potts")))?.name)
    }

    @Test
    fun `small ocr errors are tolerated`() {
        assertEquals("Glacial Fortress", matcher.bestMatch(listOf(line("Glacial Fortrcss")))?.name)
        assertEquals("Sungrass Prairie", matcher.bestMatch(listOf(line("Sungrass Prarie")))?.name)
    }

    @Test
    fun `short garbage does not fuzzy-match`() {
        assertNull(matcher.bestMatch(listOf(line("Islond"))))
        assertNull(matcher.bestMatch(listOf(line("Land"))))
    }

    @Test
    fun `diacritics and punctuation are normalised`() {
        assertEquals("Lim-Dûl's Vault", matcher.bestMatch(listOf(line("Lim-Dul's Vault")))?.name)
        assertEquals("Urza's Saga", matcher.bestMatch(listOf(line("Urza’s Saga")))?.name)
    }

    @Test
    fun `each face of a split or adventure card maps to the full name`() {
        assertEquals("Fire // Ice", matcher.bestMatch(listOf(line("Fire")))?.name)
        assertEquals("Brazen Borrower // Petty Theft", matcher.bestMatch(listOf(line("Brazen Borrower")))?.name)
    }

    @Test
    fun `a misread face of a split card resolves to the full name`() {
        assertEquals("Brazen Borrower // Petty Theft", matcher.bestMatch(listOf(line("Petty Thef7")))?.name)
    }

    @Test
    fun `higher line wins a tie`() {
        val m = matcher.bestMatch(listOf(line("Island", 500), line("Plains", 20)))!!
        assertEquals("Plains", m.name)
    }

    @Test
    fun `bounded levenshtein stops early`() {
        assertEquals(1, NameMatcher.boundedLevenshtein("kitten", "sitten", 3))
        assertEquals(3, NameMatcher.boundedLevenshtein("kitten", "sitting", 3))
        assertEquals(2, NameMatcher.boundedLevenshtein("abcdef", "uvwxyz", 1))
    }
}
