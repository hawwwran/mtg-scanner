package com.hawwwran.mtgscanner.data

import com.hawwwran.mtgscanner.data.db.DeckEntity
import com.hawwwran.mtgscanner.data.db.ScanEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BackupFileTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val scan = ScanEntity(
        id = 42, createdAt = 1_700_000_000_000, source = "CAMERA", photoPath = "/data/scans/abc.jpg", ocrText = "Forest\n189/199 L",
        scryfallId = "hou-189", name = "Forest", setCode = "hou", setName = "Hour of Devastation", collectorNumber = "189",
        lang = "en", rarity = "common", imageUrl = "https://cards.scryfall.io/normal/front/x.jpg", priceEur = 0.16,
        priceEurFoil = 0.5, priceUsd = 0.2, priceUsdFoil = null, priceUsdEtched = null, pricesAt = 1_700_000_100_000,
        method = "ZOOMED_LINE", nameAgrees = true, finishes = "nonfoil,foil", starLines = "hou/189", finishByHand = "FOIL",
        deckId = 7, colorIdentity = "", board = "SIDE",
    )

    @Test
    fun `a scan comes back with every column but its ids and file`() {
        val back = scan.toBackup(deck = 1, photo = "photos/abc.jpg").toEntity(deckId = 3, photoPath = "/new/u.jpg")
        assertEquals(scan.copy(id = 0, deckId = 3, photoPath = "/new/u.jpg"), back)
        // Unsorted has no parts: a sideboard card imported into it is main.
        assertEquals("MAIN", scan.toBackup(deck = null, photo = "").toEntity(deckId = null, photoPath = "").board)
    }

    @Test
    fun `the decklist counts copies per printing, by name`() {
        val bolt = scan.copy(name = "Lightning Bolt", setCode = "m10", collectorNumber = "146")
        val text = decklist(listOf(scan, bolt, scan, scan.copy(setCode = "ddu", collectorNumber = "31"), bolt).map { it.copy(board = "MAIN") })
        assertEquals("2 Forest (HOU) 189\n1 Forest (DDU) 31\n2 Lightning Bolt (M10) 146", text)
    }

    @Test
    fun `a deck with a sideboard lists its parts under their headings`() {
        val bolt = scan.copy(name = "Lightning Bolt", setCode = "m10", collectorNumber = "146", board = "MAIN")
        val text = decklist(listOf(bolt, bolt, scan, scan.copy(board = "MAYBE")))
        assertEquals("Deck\n2 Lightning Bolt (M10) 146\n\nSideboard\n1 Forest (HOU) 189\n\nMaybeboard\n1 Forest (HOU) 189", text)
    }

    @Test
    fun `a file from before deck parts reads as main`() {
        val old = """{"deck":null,"photo":"photos/a.jpg","createdAt":1,"source":"CAMERA","ocrText":"","scryfallId":"x","name":"Forest",""" +
            """"setCode":"hou","setName":"H","collectorNumber":"189","lang":"en","rarity":"common","imageUrl":null,"priceEur":null,""" +
            """"priceEurFoil":null,"priceUsd":null,"priceUsdFoil":null,"priceUsdEtched":null,"pricesAt":0,"method":"IMAGE",""" +
            """"nameAgrees":null,"finishes":"","starLines":"","finishByHand":null,"colorIdentity":null}"""
        assertEquals("MAIN", kotlinx.serialization.json.Json.decodeFromString(BackupScan.serializer(), old).board)
    }

    @Test
    fun `a backup and its photos read back as written`() {
        val photo = temp.newFile("abc.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val crop = temp.newFile("abc-card.jpg").apply { writeBytes(byteArrayOf(4, 5)) }
        val decks = backupDecks(listOf(DeckEntity(id = 7, name = "Green", createdAt = 5)))
        val backup = Backup(
            kind = Backup.Kind.DECK,
            exportedAt = 9,
            decks = decks.values.toList(),
            scans = listOf(scan.toBackup(decks[7]!!.key, photoEntry(photo))),
        )
        val zip = ByteArrayOutputStream().also { writeBackup(it, backup, listOf(photo, crop).associateBy(::photoEntry)) }
        val into = temp.newFolder("staged")
        val staged = HashMap<String, File>()
        val read = readBackup(ByteArrayInputStream(zip.toByteArray()), { File(into, it.substringAfter('/')) }, staged)
        assertEquals(backup, read)
        assertEquals(setOf("photos/abc.jpg", "photos/abc-card.jpg"), staged.keys)
        assertTrue(staged.getValue("photos/abc.jpg").readBytes().contentEquals(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun `entries outside the photos folder are not written`() {
        val zip = ByteArrayOutputStream()
        ZipOutputStream(zip).use { z ->
            z.putNextEntry(ZipEntry("backup.json"))
            z.write("""{"kind":"DECK","exportedAt":1,"decks":[],"scans":[]}""".toByteArray())
            z.closeEntry()
            for (name in listOf("photos/../../evil.jpg", "photos/sub/x.jpg", "other.jpg")) {
                z.putNextEntry(ZipEntry(name))
                z.write(1)
                z.closeEntry()
            }
        }
        val asked = mutableListOf<String>()
        readBackup(ByteArrayInputStream(zip.toByteArray()), { asked += it; null }, HashMap())
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `a file of another kind is refused`() {
        val notZip = ByteArrayInputStream("hello".toByteArray())
        assertThrows(IOException::class.java) { readBackup(notZip, { null }, HashMap()) }
        val zip = ByteArrayOutputStream()
        ZipOutputStream(zip).use { z ->
            z.putNextEntry(ZipEntry("backup.json"))
            z.write("""{"app":"other","kind":"DECK","exportedAt":1,"decks":[],"scans":[]}""".toByteArray())
            z.closeEntry()
        }
        assertThrows(IOException::class.java) { readBackup(ByteArrayInputStream(zip.toByteArray()), { null }, HashMap()) }
    }
}
