package com.hawwwran.mtgscanner.ui.decks

import com.hawwwran.mtgscanner.data.ForgeImport.Target
import com.hawwwran.mtgscanner.data.parseForgeDeck
import org.junit.Assert.assertEquals
import org.junit.Test

class ForgeImportDialogTest {

    @Test
    fun `a commander deck shows its parts`() {
        val deck = parseForgeDeck(
            "[metadata]\nName=Tayam\nDeck Type=Commander\n[Commander]\n1 Tayam, Luminous Enigma\n[Main]\n97 Forest\n2 Plains\n" +
                "[Sideboard]\n1 Duress\n[Planes]\n1 Tazeem\n",
        )!!
        assertEquals(
            "Tayam\nFormat: Commander\n101 cards: 1 commander, 99 main deck, 1 sideboard\n1 card of planes, schemes and the like left out",
            forgeSummary(deck),
        )
    }

    @Test
    fun `a main deck alone is just counted, a format the app lacks named as Forge's`() {
        val deck = parseForgeDeck("[metadata]\nName=Burn\nDeck Type=Constructed\n[Main]\n60 Lightning Bolt\n")!!
        assertEquals("Burn\nFormat: none (Forge: Constructed)\n60 cards", forgeSummary(deck))
    }

    @Test
    fun `no name and no type`() {
        assertEquals("Imported deck\nFormat: none\n1 card", forgeSummary(parseForgeDeck("[Main]\n1 Forest\n")!!))
    }

    private val commanderDeck = parseForgeDeck("[metadata]\nDeck Type=Commander\n[Commander]\n1 Tayam, Luminous Enigma\n[Main]\n99 Forest\n")!!
    private val plainDeck = parseForgeDeck("[Main]\n60 Forest\n")!!

    @Test
    fun `the destination says what doesn't carry over`() {
        assertEquals("It becomes a new deck.", forgeDestination(commanderDeck, Target.NewDeck))
        assertEquals(
            "Its cards go into Pocket cards, all in one list (it has no commander or sideboard).",
            forgeDestination(commanderDeck, Target.IntoDeck(7, "Pocket cards", hasParts = false)),
        )
        assertEquals("Its cards go into Goblins, which keeps its own format.", forgeDestination(commanderDeck, Target.IntoDeck(7, "Goblins", hasParts = true)))
        assertEquals("Its cards go into Unsorted.", forgeDestination(plainDeck, Target.IntoDeck(null, "Unsorted", hasParts = false)))
    }
}
