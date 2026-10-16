package com.hawwwran.mtgscanner.recognition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StallWatchTest {

    private fun reading(vararg text: String, title: NameMatch? = null) =
        FrameReading(text.map { OcrLine(it, null) }, collector = null, name = title)

    private val text = reading("Kreatur — Mensch Schurke", "Wenn der Unhold ins Spiel kommt")
    private val nothing = reading("|")

    private fun title(name: String, score: Double) = NameMatch(name, score, OcrLine(name, null))

    /** Frames every 300 ms from [from] to [to]; the times of those that fired. */
    private fun StallWatch.frames(from: Long, to: Long, reading: FrameReading = text, identified: Boolean = false): List<Long> =
        (from..to step 300).filter { offer(reading, identified, it) }

    @Test
    fun `an unidentified card in view fires once after five seconds`() {
        val w = StallWatch()
        assertEquals(listOf(5100L), w.frames(0, 9000))
        assertTrue(w.isCurrent(w.presence))
    }

    @Test
    fun `an identified card never fires`() {
        val w = StallWatch()
        assertTrue(w.frames(0, 9000, identified = true).isEmpty())
    }

    @Test
    fun `a card accepted mid-way ends the presence and starts the clock again`() {
        val w = StallWatch()
        w.frames(0, 3000)
        val first = w.presence
        assertFalse(w.offer(text, identified = true, nowMs = 3300))
        assertFalse(w.isCurrent(first))
        // The accepted card's acceptance ends (it left, another unreadable one came).
        assertEquals(listOf(8700L), w.frames(3600, 9000))
        assertEquals(first + 1, w.presence)
    }

    @Test
    fun `no text for a while is the card gone`() {
        val w = StallWatch()
        w.frames(0, 3000)
        // A short gap (a hand over the card) doesn't end the presence.
        assertTrue(w.frames(3300, 3900, reading = nothing).isEmpty())
        assertEquals(listOf(5100L), w.frames(4200, 6000))
        // A long one does: the next card gets its own five seconds.
        w.frames(6300, 8000, reading = nothing)
        assertFalse(w.isCurrent(1))
        assertEquals(listOf(13200L), w.frames(8100, 14000))
    }

    @Test
    fun `a held scanner restarts the clock`() {
        val w = StallWatch()
        w.frames(0, 4500)
        // A picker was open for half a minute over the card.
        w.resumed(34500)
        assertTrue(w.frames(34500, 39000).isEmpty())
        assertEquals(listOf(39600L), w.frames(39300, 40000))
    }

    @Test
    fun `titles read meanwhile are pooled, best read of each`() {
        val w = StallWatch()
        w.offer(reading("Glamorous Outlw", title = title("Glamorous Outlaw", 0.9)), false, 0)
        w.offer(reading("Glamorous Outlaw", title = title("Glamorous Outlaw", 1.0)), false, 300)
        w.offer(reading("Glamorous Outlw", title = title("Glamorous Outlaw", 0.9)), false, 600)
        w.offer(reading("Gloomy Outlaw xx", title = title("Gloomy Outlaw", 0.86)), false, 900)
        assertEquals(mapOf("Glamorous Outlaw" to 1.0, "Gloomy Outlaw" to 0.86), w.titles().associate { it.name to it.score })
        w.reset()
        assertTrue(w.titles().isEmpty())
    }
}
