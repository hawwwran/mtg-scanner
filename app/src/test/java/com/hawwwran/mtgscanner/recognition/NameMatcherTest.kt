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
            "Squirrel Sovereign", "Who // What // When // Where // Why", "Well Done", "Black Lotus",
            "Glamorous Outlaw", "Dredge", "Stinkweed Imp", "Vanishing", "Wizards of the _____",
        ),
    )

    private fun line(text: String, top: Int = 0) = OcrLine(text, Box(0, top, 100, top + 20))
    private fun line(text: String, left: Int, top: Int, right: Int, height: Int = 20) =
        OcrLine(text, Box(left, top, right, top + height))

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
    fun `the copyright line split before Coast is no title`() {
        // Glamorous Outlaw with its title covered (2026-10-16): "™ &" read as "A".
        for (text in listOf("AWizarda of the", "AVizards of the", "Wizards of the")) {
            assertNull(text, matcher.bestMatch(listOf(line("Vampire Rogue", 10), line(text, 400), line("Coast", 420))))
        }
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
    fun `a word OCR split off the end of a text line is not a title`() {
        // "...stole it from Leafpaw, who" read as two lines side by side.
        val m = matcher.bestMatch(
            listOf(
                line("Bquirrel Bovereign", 40, 40, 400),
                line("Lightroot, who stole u from Leafpaw,", 40, 700, 560),
                line("who", 572, 701, 612),
            ),
        )!!
        assertEquals("Squirrel Sovereign", m.name)
    }

    @Test
    fun `a stray character before a single-word title does not hide it`() {
        // A transform card's sun icon read as "O".
        val m = matcher.bestMatch(listOf(line("O", 10, 40, 30), line("Island", 40, 40, 200)))!!
        assertEquals("Island", m.name)
    }

    @Test
    fun `a card name split off after a short word of rules text is not a title`() {
        val m = matcher.bestMatch(
            listOf(
                line("Glacial Fortrcss", 40, 40, 400),
                line("unless you control a Plains or", 40, 700, 500),
                line("an", 510, 700, 540),
                line("Island.", 550, 700, 640),
            ),
        )!!
        assertEquals("Glacial Fortress", m.name)
    }

    @Test
    fun `a multi-word name in small type under a title is still a title`() {
        // Flavor-named cards print the real name right under the big in-universe title.
        val m = matcher.bestMatch(listOf(line("Godzilla, King of the Monsters", 40, 40, 500), line("Glacial Fortress", 40, 62, 300)))!!
        assertEquals("Glacial Fortress", m.name)
    }

    @Test
    fun `a single-word title with its mana cost after it is still a title`() {
        val m = matcher.bestMatch(listOf(line("Island", 40, 40, 200), line("1UU", 420, 40, 470)))!!
        assertEquals("Island", m.name)
    }

    @Test
    fun `a mana cost OCR ran into the title is cut off`() {
        // Live frames of the showcase Glamorous Outlaw (snc/309) from a scanning box.
        for (text in listOf("Glamorous OutlawA0G0)", "Glamorous Outlaw/AH O00)", "Glamorous Outlaw 309", "Glamorous OutlawG096", "Glamorous Outlaw30-0")) {
            assertEquals(text, "Glamorous Outlaw", matcher.bestMatch(listOf(line(text)))?.name)
        }
    }

    @Test
    fun `a title with its cost run in beats a lone word of the rules text`() {
        // The frame that added "Who // What // When // Where // Why" (stored scan OCR, box at 2x):
        // "When" read as a line of its own, the title only with its cost.
        val m = matcher.bestMatch(
            listOf(
                line("Glamorous Outlaw000)", 40, 40, 700),
                line("Ccreafure Vampire Rogue", 40, 640, 500),
                line("1Glamorous Outlaw enters the", 40, 700, 600),
                line("When", 40, 760, 120),
            ),
        )
        assertEquals("Glamorous Outlaw", m?.name)
    }

    @Test
    fun `a keyword line under the title keeps its cost`() {
        // "Dredge" is a card too; only the top line of the text, the title, loses a cost.
        val m = matcher.bestMatch(listOf(line("Stinkweed lmp", 40, 40, 300), line("Creature — Imp", 40, 360, 300), line("Dredge 5", 40, 440, 160)))
        assertEquals("Stinkweed Imp", m?.name)
    }

    @Test
    fun `a keyword line at the top of a close-up keeps its cost`() {
        // The title is out of frame; "Vanishing" is a card too. A single-word title is too short to run into its cost.
        val m = matcher.bestMatch(listOf(line("Vanishing 3", 40, 500, 200), line("At the beginning of your upkeep, remove", 40, 540, 500)))
        assertNull(m)
    }

    @Test
    fun `a mana cost read with a lowercase glyph right after a title does not hide it`() {
        val m = matcher.bestMatch(listOf(line("Island", 40, 40, 200), line("oG", 210, 40, 240)))
        assertEquals("Island", m?.name)
    }

    @Test
    fun `a sentence ending in a number is not cut`() {
        assertNull(matcher.bestMatch(listOf(line("Island 2,"))))
    }

    @Test
    fun `a word OCR split off the start of a rules line is not a title`() {
        // "When" is a face of "Who // What // When // Where // Why"; the title wasn't read.
        val m = matcher.bestMatch(
            listOf(
                line("When", 343, 1418, 415, height = 57),
                line("Glamorous Outlaw enters the", 425, 1418, 954, height = 57),
                line("battlefield, it deals 2 damage to each", 305, 1457, 964, height = 60),
            ),
        )
        assertNull(m)
    }

    @Test
    fun `a card name split off after a one-letter word is not a title`() {
        val m = matcher.bestMatch(
            listOf(line("Glacial Fortrcss", 40, 40, 400), line("Search your library for a", 40, 700, 480), line("Island", 490, 700, 600)),
        )!!
        assertEquals("Glacial Fortress", m.name)
    }

    @Test
    fun `a mana cost before a single-word title does not hide it`() {
        // Futureshifted frames put the cost left of the name.
        val m = matcher.bestMatch(listOf(line("1G", 10, 40, 40), line("Island", 50, 40, 200)))!!
        assertEquals("Island", m.name)
    }

    @Test
    fun `a single-word name in small type under a big flavor title is still a title`() {
        val m = matcher.bestMatch(listOf(line("Anguirus, Armored Killer", 40, 40, 500, height = 40), line("Island", 40, 85, 160)))!!
        assertEquals("Island", m.name)
    }

    @Test
    fun `a neighbouring card's text further along the row does not hide a title`() {
        // Binder: the card on the left ends with its mana cost, then card borders and a gap.
        val m = matcher.bestMatch(listOf(line("2GG", 300, 40, 350), line("Island", 400, 40, 560)))!!
        assertEquals("Island", m.name)
    }

    @Test
    fun `a lone word continuing a paragraph is not a title`() {
        // OCR of a live frame of the retro-frame Squirrel Sovereign: "who" ends a flavor line.
        val m = matcher.bestMatch(
            listOf(line("Bquirrel Bovereign", 40), line("Lightroot, who stole u from Leafpaw,", 700), line("who", 722)),
        )!!
        assertEquals("Squirrel Sovereign", m.name)
    }

    @Test
    fun `an exact title beats a fuzzy one above it`() {
        // Another card's title above the scanned one, misread.
        val m = matcher.bestMatch(listOf(line("Sungrass Prarie", 50), line("Glacial Fortress", 300)))!!
        assertEquals("Glacial Fortress", m.name)
    }

    @Test
    fun `every card name in view is listed`() {
        // The signed Black Lotus in a stand, with another card standing behind it.
        val lines = listOf(line("222", 10), line("Well Done", 30), line("Black Lorus", 300), line("Mono Arilact", 330))
        assertEquals(setOf("Well Done", "Black Lotus"), matcher.names(lines))
        val matches = matcher.matches(lines).associate { it.name to it.score }
        assertEquals(1.0, matches["Well Done"]!!, 0.0)
        assertTrue(matches["Black Lotus"]!! < 1.0)
    }

    @Test
    fun `higher line wins a tie`() {
        val m = matcher.bestMatch(listOf(line("Island", 500), line("Plains", 20)))!!
        assertEquals("Plains", m.name)
    }

    /** False adds of the user's Goblin deck (2026-10-17): the title misread, a lower line spelling a card name. */
    private val goblins = NameMatcher(
        listOf(
            "Goblin Pyromancer", "Goblin Wizard", "_____ Goblin", "Skirk Drill Sergeant", "Skirk Fire Marshal",
            "Out of the Way", "Pyrokinesis", "Jaya Ballard, Task Mage", "Goblin Sledder", "Sacrifice", "Hypnotic Specter",
            "Emeritus of Conflict // Lightning Bolt", "Lightning Bolt",
        ),
    )

    @Test
    fun `a type line's subtypes are no title`() {
        // "Creature — Goblin Wizard" read as two lines; Goblin Wizard is a card.
        val wizard = goblins.bestMatch(
            listOf(line("Goblin Dyromancer", 40, 40, 400, 30), line("Creature", 40, 560, 200, 30), line("Goblin Wizard", 260, 560, 470, 30)),
        )
        assertEquals("Goblin Pyromancer", wizard?.name)
        val goblin = goblins.bestMatch(
            listOf(line("9kirk Drill Sergeant", 40, 40, 450, 30), line("Creature", 40, 560, 200, 30), line("Goblin", 260, 560, 360, 30)),
        )
        assertEquals("Skirk Drill Sergeant", goblin?.name)
    }

    @Test
    fun `flavor text spelling a card name is no title`() {
        val m = goblins.bestMatch(
            listOf(
                line("kirk Fire Marshal", 40, 40, 420, 30),
                line("He's boss because he's smart enough to get", 40, 800, 600, 22),
                line("out of the way.", 40, 824, 240, 22),
            ),
        )
        assertEquals("Skirk Fire Marshal", m?.name)
    }

    @Test
    fun `a quote's speaker is no title, also without the dash`() {
        val m = goblins.bestMatch(
            listOf(
                line("Dyrokinesis", 40, 40, 300, 30),
                line("\"Anybody want some... toast?\"", 40, 800, 500, 22),
                line("Jaya Balard, Task Mage", 60, 824, 400, 22),
            ),
        )
        assertEquals("Pyrokinesis", m?.name)
    }

    @Test
    fun `a word starting a rules paragraph is no title`() {
        // "Sacrifice a Goblin: Target creature / gets +1/+1 until end of turn." split up.
        val m = goblins.bestMatch(
            listOf(
                line("Goblin ledder", 40, 40, 350, 30),
                line("Sacrifice", 40, 620, 160, 22),
                line("a", 170, 620, 185, 22),
                line("gets +1/+1 until end of", 40, 644, 400, 22),
            ),
        )
        assertEquals("Goblin Sledder", m?.name)
    }

    @Test
    fun `a title with one capital read in lowercase is still a title`() {
        // 12 of 788 title lines in the user's scans, never two capitals.
        assertEquals("Hypnotic Specter", goblins.bestMatch(listOf(line("hypnotic Specter")))?.name)
        assertNull(goblins.bestMatch(listOf(line("jaya Ballard, task mage"))))
    }

    @Test
    fun `a card's own name wins over another card's face`() {
        assertEquals("Lightning Bolt", goblins.bestMatch(listOf(line("Lightning Bolt")))?.name)
        assertEquals("Lightning Bolt", goblins.bestMatch(listOf(line("Lighoning Bolr")))?.name)
        assertEquals("Emeritus of Conflict // Lightning Bolt", goblins.bestMatch(listOf(line("Emeritus of Conflict")))?.name)
    }

    @Test
    fun `bounded levenshtein stops early`() {
        assertEquals(1, NameMatcher.boundedLevenshtein("kitten", "sitten", 3))
        assertEquals(3, NameMatcher.boundedLevenshtein("kitten", "sitting", 3))
        assertEquals(2, NameMatcher.boundedLevenshtein("abcdef", "uvwxyz", 1))
    }
}
