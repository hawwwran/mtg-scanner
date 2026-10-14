package com.hawwwran.mtgscanner.recognition

import com.hawwwran.mtgscanner.data.scryfall.ScryfallCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PrintingChooserTest {

    private fun card(set: String, released: String, artist: String, promo: Boolean = false, digital: Boolean = false) =
        ScryfallCard(
            id = set, name = "Quirion Ranger", set = set, setName = set, collectorNumber = "1", lang = "en",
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
    fun `digital printings are never chosen`() {
        assertNull(PrintingChooser.choose(listOf(card("prm", "2013-01-11", "Tom Kyffin", digital = true)), PrintedDetails("Tom Kyffin", null)))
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
        assertEquals(PrintedDetails("Tom Kyffin", 1996), pool.hintsFor("Quirion Ranger", 0))
        assertEquals(PrintedDetails(null, null), pool.hintsFor("Sungrass Prairie", 0))
        // A new copy of the card (next epoch) starts clean.
        assertEquals(PrintedDetails(null, null), pool.hintsFor("Quirion Ranger", 1))
    }

    @Test
    fun `an artist no printing has gives no choice rather than a guess`() {
        assertNull(PrintingChooser.choose(printings, PrintedDetails("Rebecca Guay", 1996)))
    }
}
