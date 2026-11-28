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

    /** A time in the app's life (2026-10-26): no price is older ([HISTORY_BEGINS]). */
    private val t0 = 1_793_000_000_000L

    @get:Rule
    val temp = TemporaryFolder()

    private val scan = ScanEntity(
        id = 42, createdAt = 1_700_000_000_000, source = "CAMERA", photoPath = "/data/scans/abc.jpg", ocrText = "Forest\n189/199 L",
        scryfallId = "hou-189", name = "Forest", setCode = "hou", setName = "Hour of Devastation", collectorNumber = "189",
        lang = "en", rarity = "common", imageUrl = "https://cards.scryfall.io/normal/front/x.jpg", priceEur = 0.16,
        priceEurFoil = 0.5, priceUsd = 0.2, priceUsdFoil = null, priceUsdEtched = null, pricesAt = 1_700_000_100_000,
        method = "ZOOMED_LINE", nameAgrees = true, finishes = "nonfoil,foil", starLines = "hou/189", finishByHand = "FOIL",
        deckId = 7, colorIdentity = "", board = "SIDE", copies = 3, inTotal = false,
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
        val forest = scan.copy(copies = 1)
        val bolt = forest.copy(name = "Lightning Bolt", setCode = "m10", collectorNumber = "146")
        val text = decklist(listOf(forest, bolt, forest, forest.copy(setCode = "ddu", collectorNumber = "31"), bolt).map { it.copy(board = "MAIN") })
        assertEquals("2 Forest (HOU) 189\n1 Forest (DDU) 31\n2 Lightning Bolt (M10) 146", text)
    }

    @Test
    fun `a scan of several copies counts as that many, in the list and the file`() {
        val text = decklist(listOf(scan, scan.copy(copies = 1)).map { it.copy(board = "MAIN") })
        assertEquals("4 Forest (HOU) 189", text)
        val scans = listOf(scan.toBackup(null, ""), scan.copy(copies = 1).toBackup(null, ""))
        val backup = Backup(kind = Backup.Kind.DECK, exportedAt = 9, decks = emptyList(), scans = scans)
        assertEquals(4, backup.cards)
        // A count the app never stores is brought into range, and the file's count says so too.
        val damaged = scan.toBackup(null, "").copy(copies = 0)
        assertEquals(1, damaged.toEntity(deckId = null, photoPath = "").copies)
        assertEquals(1 + MAX_COPIES, backup.copy(scans = listOf(damaged, damaged.copy(copies = 500))).cards)
    }

    @Test
    fun `a deck with a sideboard lists its parts under their headings`() {
        val forest = scan.copy(copies = 1)
        val bolt = forest.copy(name = "Lightning Bolt", setCode = "m10", collectorNumber = "146", board = "MAIN")
        val text = decklist(listOf(bolt, bolt, forest, forest.copy(board = "MAYBE")))
        assertEquals("Deck\n2 Lightning Bolt (M10) 146\n\nSideboard\n1 Forest (HOU) 189\n\nMaybeboard\n1 Forest (HOU) 189", text)
    }

    @Test
    fun `tokens stay out of the decklist`() {
        val forest = scan.copy(copies = 1, board = "MAIN")
        val treasure = forest.copy(name = "Treasure", setCode = "ttrk", collectorNumber = "26", board = "TOKENS")
        assertEquals("1 Forest (HOU) 189", decklist(listOf(forest, treasure)))
        assertEquals("Deck\n1 Forest (HOU) 189\n\nSideboard\n1 Forest (HOU) 189", decklist(listOf(forest, forest.copy(board = "SIDE"), treasure)))
    }

    @Test
    fun `commanders come first, under their own heading`() {
        val forest = scan.copy(copies = 1)
        val atraxa = forest.copy(name = "Atraxa, Praetors' Voice", setCode = "c16", collectorNumber = "28", board = "COMMANDER")
        val tymna = forest.copy(name = "Tymna the Weaver", setCode = "c16", collectorNumber = "48", board = "COMMANDER")
        val text = decklist(listOf(forest.copy(board = "MAIN"), tymna, atraxa))
        assertEquals("Commander\n1 Atraxa, Praetors' Voice (C16) 28\n1 Tymna the Weaver (C16) 48\n\nDeck\n1 Forest (HOU) 189", text)
    }

    @Test
    fun `a deck left out of the total stays out, one from an older file counts`() {
        val proxies = DeckEntity(id = 7, name = "Proxies", createdAt = 5, inTotal = false)
        assertEquals(false, backupDecks(listOf(proxies)).getValue(7).inTotal)
        val old = """{"key":1,"name":"Green","createdAt":5}"""
        assertEquals(true, kotlinx.serialization.json.Json.decodeFromString(BackupDeck.serializer(), old).inTotal)
    }

    @Test
    fun `a binder stays a binder and its cards are main, a deck from an older file is a deck`() {
        val binder = DeckEntity(id = 7, name = "Rares", createdAt = 5, kind = DeckKind.BINDER.name)
        assertEquals("BINDER", backupDecks(listOf(binder)).getValue(7).kind)
        assertEquals("MAIN", scan.toBackup(deck = 1, photo = "").toEntity(deckId = 3, photoPath = "", hasParts = false).board)
        assertEquals("SIDE", scan.toBackup(deck = 1, photo = "").toEntity(deckId = 3, photoPath = "").board)
        val old = """{"key":1,"name":"Green","createdAt":5}"""
        assertEquals(DeckKind.DECK, DeckKind.of(kotlinx.serialization.json.Json.decodeFromString(BackupDeck.serializer(), old).kind))
    }

    @Test
    fun `a deck's cover travels as a photo entry, a deck from an older file has none`() {
        val cover = temp.newFile("box.jpg").apply { writeBytes(byteArrayOf(7, 8)) }
        val decks = backupDecks(
            listOf(DeckEntity(id = 7, name = "Goblins", createdAt = 5, coverPath = cover.path), DeckEntity(id = 8, name = "Bare", createdAt = 6)),
        )
        assertEquals("photos/box.jpg", decks.getValue(7).cover)
        assertEquals("", decks.getValue(8).cover)
        val backup = Backup(kind = Backup.Kind.ALL, exportedAt = 9, decks = decks.values.toList(), scans = emptyList())
        val zip = ByteArrayOutputStream().also { writeBackup(it, backup, mapOf(photoEntry(cover) to cover)) }
        val staged = HashMap<String, File>()
        val into = temp.newFolder("staged")
        assertEquals(backup, readBackup(ByteArrayInputStream(zip.toByteArray()), { File(into, it.substringAfter('/')) }, staged))
        assertTrue(staged.getValue("photos/box.jpg").readBytes().contentEquals(byteArrayOf(7, 8)))
        val old = """{"key":1,"name":"Green","createdAt":5}"""
        assertEquals("", kotlinx.serialization.json.Json.decodeFromString(BackupDeck.serializer(), old).cover)
    }

    @Test
    fun `a file from before the price language keeps the card's own`() {
        // Until then a scan held the printing in the card's language (Japanese-only basics among them).
        val japanese = scan.copy(lang = "ja", printingLang = "ja").toBackup(deck = null, photo = "").copy(printingLang = null)
        assertEquals("ja", japanese.toEntity(deckId = null, photoPath = "").printingLang)
    }

    @Test
    fun `a price is marked as another printing's only when it is`() {
        assertEquals("EN price", scan.copy(lang = "de", printingLang = "en").priceNote)
        assertEquals(null, scan.copy(lang = "ja", printingLang = "ja").priceNote)
        assertEquals(null, scan.priceNote)
    }

    @Test
    fun `a file from before deck parts and copies reads as main, one card`() {
        val old = """{"deck":null,"photo":"photos/a.jpg","createdAt":1,"source":"CAMERA","ocrText":"","scryfallId":"x","name":"Forest",""" +
            """"setCode":"hou","setName":"H","collectorNumber":"189","lang":"en","rarity":"common","imageUrl":null,"priceEur":null,""" +
            """"priceEurFoil":null,"priceUsd":null,"priceUsdFoil":null,"priceUsdEtched":null,"pricesAt":0,"method":"IMAGE",""" +
            """"nameAgrees":null,"finishes":"","starLines":"","finishByHand":null,"colorIdentity":null}"""
        val read = kotlinx.serialization.json.Json.decodeFromString(BackupScan.serializer(), old)
        assertEquals("MAIN", read.board)
        assertEquals(1, read.copies)
        assertTrue(read.toEntity(deckId = null, photoPath = "").inTotal)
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
    fun `a full backup carries the price history, by printing`() {
        val none = Double.NaN
        val history = listOf(
            BackupPrices("bolt", longArrayOf(t0 + 100, t0 + 200), doubleArrayOf(1.0, 1.5), doubleArrayOf(none, none), doubleArrayOf(none, none), doubleArrayOf(none, 4.0), doubleArrayOf(none, none)),
            BackupPrices("fow", longArrayOf(t0 + 86_400_000L * 2), doubleArrayOf(none), doubleArrayOf(none), doubleArrayOf(80.0), doubleArrayOf(none), doubleArrayOf(none)),
        )
        val points = listOf(
            pricePoint("bolt", t0 + 100, eur = 1.0),
            pricePoint("bolt", t0 + 200, eur = 1.5, usdFoil = 4.0),
            pricePoint("fow", t0 + 86_400_000L * 2, usd = 80.0),
        )
        assertEquals(points, history.flatMap { it.toPoints() })
        val backup = Backup(kind = Backup.Kind.ALL, exportedAt = 9, decks = emptyList(), scans = emptyList())
        val zip = ByteArrayOutputStream().also { writeBackup(it, backup, emptyMap(), history) }
        val into = temp.newFolder("staged-prices")
        val staged = HashMap<String, File>()
        assertEquals(backup, readBackup(ByteArrayInputStream(zip.toByteArray()), { File(into, it) }, staged))
        val read = staged.getValue("prices.json").inputStream().use { input -> backupPricesIn(input).toList() }
        assertEquals(points, read.flatMap { it.toPoints() })
        // A missing price is null in the file (JSON has no NaN).
        val json = """{"scryfallId":"x","at":[1793000000005,1793000000006],"eur":[1.5,null],"eurFoil":[null,null],"usd":[null,2.0],"usdFoil":[null,null],"usdEtched":[null,null]}"""
        val parsed = kotlinx.serialization.json.Json.decodeFromString(BackupPrices.serializer(), json)
        assertEquals(listOf(pricePoint("x", t0 + 5, eur = 1.5), pricePoint("x", t0 + 6, usd = 2.0)), parsed.toPoints())
        // A row without a price, or past a column cut short (hand-edited), is left out.
        val damaged = """{"scryfallId":"x","at":[1793000000005,1793000000006,1793000000007],"eur":[null,1.0,2.0],"eurFoil":[null,null],"usd":[null,null,null],"usdFoil":[null,null,null],"usdEtched":[null,null,null]}"""
        assertEquals(listOf(pricePoint("x", t0 + 6, eur = 1.0)), kotlinx.serialization.json.Json.decodeFromString(BackupPrices.serializer(), damaged).toPoints())
        // An entry that can't be read ends the history there; what came before it is read.
        val bad = """[{"scryfallId":"y","at":[${t0 + 5}],"eur":[1.0],"eurFoil":[null],"usd":[null],"usdFoil":[null],"usdEtched":[null]},{"scryfallId":"x"}]"""
        val seen = mutableListOf<String>()
        assertThrows(IllegalArgumentException::class.java) { backupPricesIn(ByteArrayInputStream(bad.toByteArray())).forEach { seen += it.scryfallId } }
        assertEquals(listOf("y"), seen)
        // A file with the history inside backup.json (this version's first builds) reads, without it.
        val inline = """{"kind":"ALL","exportedAt":1,"decks":[],"scans":[],"priceHistory":[{"scryfallId":"x"}]}"""
        assertEquals(0, kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString(Backup.serializer(), inline).scans.size)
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
