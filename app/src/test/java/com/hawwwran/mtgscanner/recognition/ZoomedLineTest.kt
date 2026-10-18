package com.hawwwran.mtgscanner.recognition

import com.hawwwran.mtgscanner.data.scryfall.ScryfallCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The strip OCR as the phone read it (device run, 2026-10-15, strips at 2x their size in the frame). */
class ZoomedLineTest {

    private fun card(set: String, number: String) = ScryfallCard(
        id = "$set-$number", name = "X", set = set, setName = set, collectorNumber = number, lang = "en", rarity = "rare",
    )

    /** Lines in reading order, no boxes: the number is then the line before the set line. */
    private fun lines(vararg text: String) = text.map { OcrLine(it) }

    private val elrond = listOf(card("ltr", "49"), card("ltr", "307"), card("ltr", "500"), card("ltr", "799"))

    @Test
    fun `zero read as nine still names the printing`() {
        val read = ZoomedLine.read(lines("S", "V0397", "LTR EN ANATO FINNSTARK"), elrond)!!
        assertEquals("ltr", read.set)
        assertEquals("307", read.printing?.collectorNumber)
        assertFalse(read.star)
    }

    @Test
    fun `the star comes out as an A between set and language`() {
        val sage = listOf(card("woe", "37"), card("woe", "301"), card("plst", "WOE-37"))
        val read = ZoomedLine.read(lines("I've heard of her.\"", "S9937", "WOEAENMICHEL GI9RGI"), sage)!!
        assertEquals("37", read.printing?.collectorNumber)
        assertTrue(read.star)
        val lookout = listOf(card("woe", "188"), card("woe", "322"))
        assertTrue(ZoomedLine.read(lines("them", "V0188", "WOEAENDMITRYy BURMAK"), lookout)!!.star)
    }

    @Test
    fun `plain bullets read as a space or an I are no star`() {
        val rites = listOf(card("wot", "37"), card("woe", "100"))
        // As OCR listed them: the number first, the flavor line between; the boxes tell what's above.
        val read = ZoomedLine.read(
            listOf(
                OcrLine("V9937", Box(134, 234, 326, 278)),
                OcrLine("The Witch's Way", Box(247, 27, 1015, 126)),
                OcrLine("WOTIENHARRY CONWAY", Box(176, 278, 772, 340)),
            ),
            rites,
        )!!
        assertEquals("wot", read.set)
        assertEquals("37", read.printing?.collectorNumber)
        assertFalse(read.star)
        val ash = listOf(card("woe", "201"), card("woe", "310"))
        assertEquals("201", ZoomedLine.read(lines("jorgehammers!\"", "V9291", "WOE ENsON BAJNYILLE"), ash)!!.printing?.collectorNumber)
    }

    @Test
    fun `rules text and a closer set don't pass as the set line`() {
        assertNull(ZoomedLine.read(lines("One enemy creature gets -2/-2"), listOf(card("one", "5"))))
        // M19 reads exactly; M10 only through 9 for 0.
        val lands = listOf(card("m10", "230"), card("m19", "261"))
        assertEquals("m19", ZoomedLine.read(lines("C 0261", "M19 • EN"), lands)!!.set)
    }

    @Test
    fun `merged lines, stray marks, other languages, an asterisk`() {
        val lookout = listOf(card("woe", "188"), card("woe", "322"))
        val merged = ZoomedLine.read(lines("U 0188 WOE A EN DMITRY"), lookout)!!
        assertEquals("188", merged.printing?.collectorNumber)
        assertTrue(merged.star)
        val spanish = ZoomedLine.read(lines("V0188", "|WOE • SP DMITRY"), lookout)!!
        assertEquals("es", spanish.lang)
        assertFalse(spanish.star)
        // "*" is what OCR makes of plain bullets too: no star.
        assertFalse(ZoomedLine.read(lines("218/281 U", "SNC*EN CHRJS SEAMAN"), listOf(card("snc", "218")))!!.star)
    }

    @Test
    fun `numbers over a total and look-alike set letters`() {
        val tubes = listOf(card("unf", "194"), card("unf", "475"))
        assertEquals("194", ZoomedLine.read(lines("WE ARE FILLED WIT", "194/244 C", "UNF EN MATT GASER"), tubes)!!.printing?.collectorNumber)
        assertEquals("307", ZoomedLine.read(lines("V9307", "LJR EN ANATO"), elrond)!!.printing?.collectorNumber)
    }

    @Test
    fun `a copyright year is no number, and confirming one printing needs its exact number`() {
        val lookout = listOf(card("woe", "23"), card("woe", "188"))
        assertNull(ZoomedLine.read(lines("2023 Wizards of the Coast", "flavor", "WOE • EN"), lookout)!!.printing)
        assertNull(ZoomedLine.read(lines("V0187", "WOE • EN"), listOf(card("woe", "188")), maxOff = 0)!!.printing)
        assertEquals("188", ZoomedLine.read(lines("V9188", "WOE • EN"), listOf(card("woe", "188")), maxOff = 0)!!.printing?.collectorNumber)
    }

    @Test
    fun `a whole frame's number with its padding zero read as nine`() {
        // LTR's Forests; 721 and 722 are surge foils with the pictures of 280 and 281.
        val forests = listOf("270", "271", "280", "281", "721", "722").map { card("ltr", it) }
        assertEquals("280", ZoomedLine.closest("9280", forests, maxOff = 1)?.collectorNumber)
        assertEquals("721", ZoomedLine.closest("9721", forests, maxOff = 1)?.collectorNumber)
        // One off from 280 and from 281 alike.
        assertNull(ZoomedLine.closest("9283", forests, maxOff = 1))
        assertNull(ZoomedLine.closest("9350", forests, maxOff = 1))
    }

    @Test
    fun `no set line, or a number two printings fit, pins nothing`() {
        assertNull(ZoomedLine.read(lines("Illus. Tom Kyffin", "1996 Wizards of the Coast"), elrond))
        // A rules line starting with a set's code isn't its set line.
        assertNull(ZoomedLine.read(lines("ONE OF THEM DIES"), listOf(card("one", "5"))))
        // A digit where the two differ that is neither: one character off from each.
        val twins = listOf(card("woe", "100"), card("woe", "400"))
        assertNull(ZoomedLine.read(lines("V9700", "WOE EN"), twins)!!.printing)
    }
}
