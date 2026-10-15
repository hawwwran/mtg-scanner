package com.hawwwran.mtgscanner.recognition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CollectorLineParserTest {

    private val known = setOf("who", "mh3", "m21", "soi", "mb1", "40k", "dsk")
    private val parser = CollectorLineParser { it in known }

    private fun line(text: String, top: Int, left: Int = 100, height: Int = 20) =
        OcrLine(text, Box(left, top, left + 200, top + height))

    @Test
    fun `rarity-first layout with bullet`() {
        val info = parser.parse(listOf(line("R 0311", 1000), line("WHO • EN", 1024)))!!
        assertEquals("who", info.setCode)
        assertEquals("311", info.collectorNumber)
        assertEquals('R', info.rarity)
        assertEquals("en", info.lang)
        assertEquals("who/311", info.key)
    }

    @Test
    fun `tokens and emblems point at the set's token set`() {
        val emblem = parser.parse(listOf(line("E 0017", 1000), line("DSK • EN", 1024)))!!
        assertEquals("tdsk/17", emblem.key)
        assertEquals("tdsk", emblem.scryfallSet)
        // The Spanish article "El" before a set line is no emblem number 1.
        assertNull(parser.parse(listOf(line("El oponente", 1000), line("DSK • SP", 1024)))?.collectorNumber)
        assertEquals("tdsk", parser.parse(listOf(line("T 0004", 1000), line("DSK • EN", 1024)))!!.scryfallSet)
        assertEquals("dsk", parser.parse(listOf(line("R 0075", 1000), line("DSK • EN", 1024)))!!.scryfallSet)
        assertTrue(FrameReading(listOf(line("KAITO, BANE OF NIGHTMARES", 40), line("Emblem", 500)), null, null).isEmblem)
        // A planeswalker's ultimate: "...You get an" / "emblem."
        assertFalse(FrameReading(listOf(line("Kaito, Bane of Nightmares", 40), line("emblem.", 900)), null, null).isEmblem)
        assertTrue(FrameReading(listOf(line("CHANDRA, TORCH OF DEFIANCE", 40), line("Emblem — Chandra", 500)), null, null).isEmblem)
    }

    @Test
    fun `only a real star between set and language marks a foil`() {
        fun mark(setLine: String) = parser.parse(listOf(line("R 0075", 1000), line(setLine, 1024)))!!.starSeparator
        assertTrue(mark("DSK ★ EN"))
        assertFalse(mark("DSK • EN"))
        // OCR also renders the plain bullet as "*".
        assertFalse(mark("DSK * EN"))
    }

    @Test
    fun `a star line counts only with its number`() {
        assertEquals(StarLine("dsk", "75"), parser.parse(listOf(line("R 0075", 1000), line("DSK ★ EN", 1024)))!!.starLine)
        assertEquals(StarLine("tdsk", "5"), parser.parse(listOf(line("T 0005", 1000), line("DSK ★ EN", 1024)))!!.starLine)
        // The set alone can't tell this card's line from another of the set in view.
        assertNull(parser.parse(listOf(line("DSK ★ EN", 1024)))!!.starLine)
        assertNull(parser.parse(listOf(line("R 0075", 1000), line("DSK • EN", 1024)))!!.starLine)
        // "*" is both the bullet and the star to OCR: no star.
        assertNull(parser.parse(listOf(line("R 0075", 1000), line("DSK*EN ANNA PAVLEEVA", 1024)))!!.starLine)
    }

    @Test
    fun `number-slash-total layout`() {
        val info = parser.parse(listOf(line("0123/0280 M", 1000), line("MH3 • EN", 1024)))!!
        assertEquals("mh3/123", info.key)
        assertEquals('M', info.rarity)
    }

    @Test
    fun `separator read as dot, dash or dropped`() {
        for (sep in listOf("WHO . EN", "WHO-EN", "WHO EN", "WHO · EN", "WHO o EN")) {
            val info = parser.parse(listOf(line("R 0311", 1000), line(sep, 1024)))
            assertEquals(sep, "who/311", info?.key)
        }
    }

    @Test
    fun `star separator is reported`() {
        val info = parser.parse(listOf(line("R 0311", 1000), line("WHO ★ EN", 1024)))!!
        assertTrue(info.starSeparator)
    }

    @Test
    fun `artist name on the set line is ignored`() {
        val info = parser.parse(listOf(line("R 0285", 1000), line("WHO • EN Nestor Ossandon Leal", 1024)))!!
        assertEquals("who/285", info.key)
    }

    @Test
    fun `ocr letter-digit confusions are repaired`() {
        val info = parser.parse(listOf(line("R O3l1", 1000), line("WH0 • EN", 1024)))!!
        assertEquals("who/311", info.key)
        val digits = parser.parse(listOf(line("C 12", 1000), line("4OK • EN", 1024)))!!
        assertEquals("40k/12", digits.key)
    }

    @Test
    fun `set codes shaped like rarity plus number are not read as the number`() {
        for (code in listOf("M21", "SOI", "MB1")) {
            val info = parser.parse(listOf(line("R 0150", 1000), line("$code • EN", 1024)))
            assertEquals(code, "${code.lowercase()}/150", info?.key)
        }
    }

    @Test
    fun `both lines merged into one`() {
        assertEquals("who/311", parser.parse(listOf(line("R 0311 WHO • EN", 1000)))?.key)
    }

    @Test
    fun `language codes map to scryfall codes`() {
        assertEquals("ja", parser.parse(listOf(line("R 0311", 1000), line("WHO • JP", 1024)))!!.lang)
        assertEquals("es", parser.parse(listOf(line("R 0311", 1000), line("WHO • SP", 1024)))!!.lang)
    }

    @Test
    fun `unknown set code is rejected`() {
        assertNull(parser.parse(listOf(line("R 0311", 1000), line("XYZ • EN", 1024))))
    }

    @Test
    fun `mixed-case rules text does not pose as a set line`() {
        assertNull(parser.parse(listOf(line("Create a Who token", 500), line("Whoen you do", 524))))
    }

    @Test
    fun `set line without a readable number keeps the set`() {
        val info = parser.parse(listOf(line("WHO • EN", 1024)))!!
        assertEquals("who", info.setCode)
        assertNull(info.collectorNumber)
    }

    @Test
    fun `number line must sit just above the set line`() {
        val far = parser.parse(listOf(line("R 0311", 200), line("WHO • EN", 1024)))!!
        assertNull(far.collectorNumber)
        val below = parser.parse(listOf(line("WHO • EN", 1000), line("R 0311", 1024)))!!
        assertNull(below.collectorNumber)
    }

    @Test
    fun `without boxes the previous line is the number line`() {
        val info = parser.parse(listOf(OcrLine("R 0311"), OcrLine("WHO • EN")))!!
        assertEquals("who/311", info.key)
    }
}
