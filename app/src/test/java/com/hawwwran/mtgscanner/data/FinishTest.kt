package com.hawwwran.mtgscanner.data

import com.hawwwran.mtgscanner.data.Finish.ETCHED
import com.hawwwran.mtgscanner.data.Finish.FOIL
import com.hawwwran.mtgscanner.data.Finish.NONFOIL
import com.hawwwran.mtgscanner.data.db.ScanEntity
import com.hawwwran.mtgscanner.recognition.StarLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FinishTest {

    private val both = listOf(NONFOIL, FOIL)

    @Test
    fun `a star read makes a foil, unless the printing has no foil`() {
        assertEquals(FOIL, finishOf(both, byHand = null, starRead = true))
        assertEquals(NONFOIL, finishOf(both, byHand = null, starRead = false))
        assertEquals(NONFOIL, finishOf(listOf(NONFOIL), byHand = null, starRead = true))
    }

    @Test
    fun `a printing made in one finish settles it`() {
        assertEquals(FOIL, finishOf(listOf(FOIL), byHand = NONFOIL, starRead = false))
        assertEquals(ETCHED, finishOf(listOf(ETCHED), byHand = null, starRead = true))
    }

    @Test
    fun `etched sits beside the other finishes`() {
        // Commander Legends style: plain or etched, no traditional foil.
        assertEquals(ETCHED, finishOf(listOf(NONFOIL, ETCHED), byHand = null, starRead = true))
        assertEquals(NONFOIL, finishOf(listOf(NONFOIL, ETCHED), byHand = null, starRead = false))
        // Foil or etched, never plain.
        assertEquals(FOIL, finishOf(listOf(FOIL, ETCHED), byHand = null, starRead = false))
        assertEquals(ETCHED, finishOf(listOf(NONFOIL, FOIL, ETCHED), byHand = ETCHED, starRead = true))
    }

    @Test
    fun `the user's pick stands over a star while the printing has it`() {
        assertEquals(NONFOIL, finishOf(both, byHand = NONFOIL, starRead = true))
        assertEquals(FOIL, finishOf(both, byHand = FOIL, starRead = false))
        assertEquals(NONFOIL, finishOf(listOf(NONFOIL, ETCHED), byHand = FOIL, starRead = false))
    }

    private fun scan(set: String, number: String, finishes: String, vararg stars: StarLine) = ScanEntity(
        createdAt = 0, source = "CAMERA", photoPath = "", ocrText = "",
        setCode = set, collectorNumber = number, finishes = finishes, starLines = StarLine.joinAll(stars.toList()),
    )

    @Test
    fun `a star counts while it is the matched printing's`() {
        val star = StarLine("woe", "188")
        // A guessed reprint: the star read isn't its line.
        val guessed = scan("fdn", "42", "nonfoil,foil", star)
        assertEquals(NONFOIL, guessed.finish)
        // Corrected to the printing the bottom line named: foil.
        assertEquals(FOIL, guessed.copy(setCode = "woe", collectorNumber = "188").finish)
    }

    @Test
    fun `unknown finishes offer non-foil and foil`() {
        assertEquals(both, scan("woe", "188", "").finishOptions)
    }

    @Test
    fun `the price is the owned finish's`() {
        val scan = scan("woe", "188", "nonfoil,foil").copy(priceEur = 1.0, priceEurFoil = 3.0, priceUsdEtched = 5.0)
        assertEquals(1.0, scan.priceEurOwned)
        assertEquals(3.0, scan.copy(finishByHand = FOIL.name).priceEurOwned)
        val etched = scan.copy(finishes = "etched")
        assertNull(etched.priceEurOwned)
        assertEquals(5.0, etched.priceUsdOwned)
    }
}
