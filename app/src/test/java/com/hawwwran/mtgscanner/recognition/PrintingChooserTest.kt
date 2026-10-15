package com.hawwwran.mtgscanner.recognition

import com.hawwwran.mtgscanner.data.scryfall.ScryfallCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrintingChooserTest {

    private fun card(
        set: String, released: String, artist: String, promo: Boolean = false, digital: Boolean = false, number: String = "1",
    ) = ScryfallCard(
        id = "$set/$number", name = "Quirion Ranger", set = set, setName = set, collectorNumber = number, lang = "en",
        rarity = "common", artist = artist, releasedAt = released, promo = promo, digital = digital,
    )

    // Scryfall's real printings of Quirion Ranger, oldest first.
    private val printings = listOf(
        card("vis", "1997-02-03", "Tom Kyffin"),
        card("f01", "2001-01-01", "Tom Kyffin", promo = true),
        card("prm", "2013-01-11", "Tom Kyffin", digital = true),
        card("mh2", "2021-06-18", "Allen Williams"),
        card("plst", "2024-08-02", "Tom Kyffin"),
    )

    @Test
    fun `artist and copyright year pick the original printing`() {
        assertEquals("vis", PrintingChooser.choose(printings, PrintedDetails("Tom Kyffin", 1996))?.set)
    }

    @Test
    fun `artist alone rules out the reprint with new art`() {
        assertEquals("vis", PrintingChooser.choose(printings, PrintedDetails("Tom Kyfin", null))?.set)
    }

    @Test
    fun `a misread artist still beats the wrong artist`() {
        assertEquals("mh2", PrintingChooser.choose(printings, PrintedDetails("Allen Wiliams", 2021))?.set)
    }

    @Test
    fun `details are read from old-frame credit and copyright lines`() {
        val lines = listOf(
            OcrLine("Quirion Ranger"),
            OcrLine("Illus. Tom Kyffin"),
            OcrLine("1996 Wizards of the Coast, Inc. All rights reserved"),
        )
        assertEquals(PrintedDetails("Tom Kyffin", 1996), PrintedDetails.from(lines))
    }

    @Test
    fun `ocr variants of the credit line are understood`() {
        assertEquals("Tom Kyffin", PrintedDetails.from(listOf(OcrLine("lllus Tom Kyffin"))).artist)
        assertEquals("Tom Kyffin", PrintedDetails.from(listOf(OcrLine("Illus. Tom Kyffin © 1996 Wizards"))).artist)
        assertEquals(1996, PrintedDetails.from(listOf(OcrLine("™ & © 1996Wizards of the Coast"))).copyrightYear)
    }

    @Test
    fun `the pool fills in small print another frame of the same title read`() {
        fun reading(title: String, vararg lines: String): FrameReading {
            val ocr = (listOf(title) + lines).map { OcrLine(it) }
            return FrameReading(ocr, collector = null, name = NameMatch(title, 1.0, ocr[0]))
        }
        val pool = DetailsPool()
        pool.add(reading("Quirion Ranger", "Illus. Tom Kyffin"), presenceEpoch = 0)
        pool.add(reading("Quirion Ranger", "1996 Wizards of the Coast"), presenceEpoch = 0)
        pool.add(reading("Quirion Ranger", "Illus. Tom Kyffin"), presenceEpoch = 0)
        pool.add(reading("Glacial Fortress", "Illus. Someone Else"), presenceEpoch = 0)
        pool.add(reading("Squirrel Sovereign", "TM & © 2021 Wizards of the Coast 415"), presenceEpoch = 0)
        assertEquals(PrintedDetails("Tom Kyffin", 1996), pool.hintsFor("Quirion Ranger", 0))
        assertEquals(PrintedDetails(null, 2021, "415"), pool.hintsFor("Squirrel Sovereign", 0))
        assertEquals(PrintedDetails(null, null), pool.hintsFor("Sungrass Prairie", 0))
        // A new copy of the card (next epoch) starts clean.
        assertEquals(PrintedDetails(null, null), pool.hintsFor("Quirion Ranger", 1))
    }

    // Squirrel Sovereign: the retro-frame reprint shares the art and artist with the regular
    // card, so only the number tells them apart.
    private val squirrel = listOf(
        card("mh2", "2021-06-18", "Ilse Gort", number = "175"),
        card("blc", "2024-08-02", "Ilse Gort", number = "240"),
        card("mh2", "2021-06-18", "Ilse Gort", number = "415"),
    )

    @Test
    fun `the number after the copyright is read from retro and 2003-2014 frames`() {
        fun number(vararg lines: String) = PrintedDetails.from(lines.map { OcrLine(it) }).collectorNumber
        // OCR of the retro-frame Squirrel Sovereign, from real scans.
        assertEquals("415", number("TM & O2021 \\Wizards of the Coast 415"))
        assertEquals("415", number("&O21 Was of the Coast 415"))
        assertEquals("415", number("3M& 21 Wizards of the Coast 415"))
        assertEquals("415", number("TM & © 2021 Wizards of the Coast415"))
        assertEquals("415", number("TM & © 2021 Wizards of the Coast 415 2/2"))
        assertEquals("123", number("™ & © 2009 Wizards of the Coast, Inc. 123/249"))
        assertEquals("123", number("™ & © 2009 Wizards of the Coast, lnc. 123/249"))
        assertEquals("23", number("Illus. Pete Venters", "023/143"))
        // A power/toughness joined to the copyright line doesn't hide a number read elsewhere.
        assertEquals("123", number("™ & © 2009 Wizards of the Coast, Inc. 2/2", "123/249"))
        // 2003-2014 frames always print the total; a bare number there is something else.
        assertNull(number("™ & © 2009 Wizards of the Coast, Inc. 212"))
    }

    @Test
    fun `power and toughness and misreads are not numbers`() {
        fun number(vararg lines: String) = PrintedDetails.from(lines.map { OcrLine(it) }).collectorNumber
        assertNull(number("TM & © 2021 Wizards of the Coast 2/2"))
        assertNull(number("2/2"))
        assertNull(number("TM & © 2021 Wizards of the Coast 4l5"))
        assertNull(number("TM & © 2021 Wizards of the Coast 2 2"))
        assertNull(number("1996 Wizards of the Coast, Inc. All rights reserved"))
    }

    @Test
    fun `a number names the one printing that carries it`() {
        fun byNumber(printings: List<ScryfallCard>, n: String) = PrintingChooser.byNumber(printings, PrintedDetails(null, null, n))
        assertEquals("mh2/415", byNumber(squirrel, "415")?.id)
        assertNull(byNumber(squirrel, "999"))
        val twoSets = squirrel + card("plst", "2024-08-02", "Ilse Gort", number = "415")
        assertNull(byNumber(twoSets, "415"))
    }

    @Test
    fun `a number the artist or year contradicts decides nothing`() {
        // A misread digit landing on another real printing, one with new art.
        val ranger = listOf(
            card("vis", "1997-02-03", "Tom Kyffin", number = "117"),
            card("mh2", "2021-06-18", "Allen Williams", number = "1"),
        )
        assertEquals("mh2/1", PrintingChooser.byNumber(ranger, PrintedDetails(null, null, "1"))?.id)
        assertNull(PrintingChooser.byNumber(ranger, PrintedDetails("Tom Kyffin", null, "1")))
        assertNull(PrintingChooser.byNumber(squirrel, PrintedDetails(null, 2015, "415")))
        assertEquals("mh2/415", PrintingChooser.byNumber(squirrel, PrintedDetails("Ilse Gort", 2021, "415"))?.id)
        // A credit too garbled to match any printing contradicts nothing.
        assertEquals("vis/117", PrintingChooser.byNumber(ranger, PrintedDetails("Torn Kyffm Xy", null, "117"))?.id)
    }

    @Test
    fun `a vetoed number doesn't win the weighing either`() {
        val ranger = listOf(
            card("vis", "1997-02-03", "Tom Kyffin", number = "117"),
            card("mh2", "2021-06-18", "Allen Williams", number = "1"),
        )
        assertEquals("vis/117", PrintingChooser.choose(ranger, PrintedDetails("Tom Kyffin", null, "1"))?.id)
        assertEquals("vis/117", PrintingChooser.choose(ranger, PrintedDetails(null, 1996, "1"))?.id)
    }

    @Test
    fun `small print is informative only if it can tell printings apart`() {
        assertFalse(PrintingChooser.informative(squirrel, PrintedDetails(null, null, "999")))
        assertTrue(PrintingChooser.informative(squirrel, PrintedDetails(null, null, "415")))
        assertTrue(PrintingChooser.informative(squirrel, PrintedDetails(null, 2021)))
    }

    @Test
    fun `a number outweighs the preference for regular printings`() {
        val withPromo = squirrel + card("pmh2", "2021-06-18", "Ilse Gort", promo = true, number = "9")
        assertEquals("pmh2/9", PrintingChooser.choose(withPromo, PrintedDetails("Ilse Gort", 2021, "9"))?.id)
        assertEquals("mh2/175", PrintingChooser.choose(withPromo, PrintedDetails("Ilse Gort", 2021))?.id)
    }

    @Test
    fun `an artist no printing has gives no choice rather than a guess`() {
        assertNull(PrintingChooser.choose(printings, PrintedDetails("Rebecca Guay", 1996)))
    }
}
