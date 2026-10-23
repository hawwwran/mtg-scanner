package com.hawwwran.mtgscanner.data

import com.hawwwran.mtgscanner.data.scryfall.Prices
import com.hawwwran.mtgscanner.data.scryfall.ScryfallCard
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Products and prices as TCGCSV had them for MSC (group 24554), 2026-10-21; TCGCSV is faked. */
class TcgplayerFoilsTest {

    private fun card(
        name: String = "Arcane Signet",
        number: String = "191",
        tcgplayerId: Int? = 697413,
        finishes: List<String> = listOf("nonfoil", "foil"),
        usdFoil: String? = null,
        set: String = "msc",
    ) = ScryfallCard(
        id = "$set-$number", name = name, set = set, setName = set, collectorNumber = number, lang = "en", rarity = "uncommon",
        prices = Prices(usd = "0.48", usdFoil = usdFoil), finishes = finishes, tcgplayerId = tcgplayerId,
    )

    private val products = listOf(
        TcgProduct(697413, "Arcane Signet (0191)", "191"),
        TcgProduct(697923, "Arcane Signet (0191) (Surge Foil)", "191"),
        TcgProduct(697561, "Arcane Signet (0192)", "192"),
        TcgProduct(697563, "Arcane Signet (0192) (Surge Foil)", "192"),
    ).groupBy { normalNumber(it.number) }
    private val foil = mapOf(697923 to 3.56, 697563 to 1.62)

    @Test
    fun `the foil sold apart with the card's number gives the price`() {
        assertEquals(3.56, separateFoilPrice(card(), products, foil)!!, 1e-9)
        assertEquals(1.62, separateFoilPrice(card(number = "192", tcgplayerId = 697561), products, foil)!!, 1e-9)
    }

    @Test
    fun `nothing for a number with no foil product, or for a product of another name`() {
        assertNull(separateFoilPrice(card(number = "193"), products, foil))
        assertNull(separateFoilPrice(card(name = "Arcane Sign"), products, foil))
    }

    @Test
    fun `the product Scryfall links never counts, even with a foil price`() {
        val linkedFoil = mapOf(697413 to 0.9)
        assertNull(separateFoilPrice(card(), products, linkedFoil))
    }

    @Test
    fun `only a product named as a foil counts`() {
        // Without Scryfall's link the plain product would pass for it otherwise.
        assertNull(separateFoilPrice(card(tcgplayerId = null), products, mapOf(697413 to 0.9)))
        val showcase = mapOf("191" to listOf(TcgProduct(2, "Arcane Signet (0191) (Showcase)", "191")))
        assertNull(separateFoilPrice(card(), showcase, mapOf(2 to 1.0)))
        assertEquals(3.56, separateFoilPrice(card(tcgplayerId = null), products, foil)!!, 1e-9)
    }

    @Test
    fun `two candidates are no answer`() {
        val two = products + ("191" to products.getValue("191") + TcgProduct(1, "Arcane Signet (Galaxy Foil)", "0191"))
        assertNull(separateFoilPrice(card(), two, foil + (1 to 2.0)))
    }

    @Test
    fun `a double-faced card's foil goes by its full name or its front face`() {
        val dfc = listOf(
            TcgProduct(10, "Find // Finality (Ripple Foil)", "235"),
            TcgProduct(20, "Murderous Rider (Surge Foil)", "236"),
        ).groupBy { it.number }
        val f = mapOf(10 to 0.5, 20 to 0.7)
        assertEquals(0.5, separateFoilPrice(card(name = "Find // Finality", number = "235", tcgplayerId = 1), dfc, f)!!, 1e-9)
        assertEquals(0.7, separateFoilPrice(card(name = "Murderous Rider // Swift End", number = "236", tcgplayerId = 2), dfc, f)!!, 1e-9)
    }

    @Test
    fun `only a printing with both finishes and no foil price is looked up`() {
        assertTrue(lacksFoilPrice(card()))
        assertFalse(lacksFoilPrice(card(usdFoil = "1.00")))
        assertFalse(lacksFoilPrice(card(finishes = listOf("foil"))))
        assertFalse(lacksFoilPrice(card(finishes = listOf("nonfoil"))))
    }

    @Test
    fun `numbers compare as Scryfall writes them`() {
        assertEquals("191", normalNumber("0191"))
        assertEquals("191", normalNumber("191/300"))
        assertEquals("0", normalNumber("000"))
    }

    private val productsJson = """{"totalItems":3,"success":true,"errors":[],"results":[
        {"productId":697413,"name":"Arcane Signet (0191)","extendedData":[{"name":"Rarity","displayName":"Rarity","value":"U"},{"name":"Number","displayName":"Card Number","value":"191"}]},
        {"productId":697923,"name":"Arcane Signet (0191) (Surge Foil)","extendedData":[{"name":"Number","displayName":"Card Number","value":"191"}]},
        {"productId":555,"name":"Marvel Super Heroes Commander Deck","extendedData":[]}]}"""
    private val pricesJson = """{"success":true,"errors":[],"results":[
        {"productId":697413,"lowPrice":0.2,"marketPrice":0.49,"subTypeName":"Normal"},
        {"productId":697923,"lowPrice":2.5,"marketPrice":3.56,"directLowPrice":null,"subTypeName":"Foil"}]}"""

    private fun foils(failing: Boolean = false, requested: MutableList<String> = mutableListOf()): TcgplayerFoils {
        val fake = Interceptor { chain ->
            val path = chain.request().url.encodedPath
            requested += path
            val body = if (failing) null else mapOf("/tcgplayer/1/24554/products" to productsJson, "/tcgplayer/1/24554/prices" to pricesJson)[path]
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (body != null) 200 else 500).message(if (body != null) "OK" else "Error")
                .body((body ?: "{}").toResponseBody("application/json".toMediaType()))
                .build()
        }
        return TcgplayerFoils(OkHttpClient.Builder().addInterceptor(fake).build(), { set -> if (set == "msc") 24554 else null })
    }

    @Test
    fun `a set is downloaded once for its cards, and a priced foil not at all`() = runBlocking {
        val requested = mutableListOf<String>()
        val tcg = foils(requested = requested)
        val found = tcg.prices(listOf(card(), card(number = "192"), card(number = "193", usdFoil = "1.10")))
        assertEquals(mapOf("msc-191" to 3.56, "msc-192" to null), found)
        assertEquals(found, tcg.prices(listOf(card(), card(number = "192"))))
        assertEquals(listOf("/tcgplayer/1/24554/products", "/tcgplayer/1/24554/prices"), requested)
    }

    @Test
    fun `a set TCGplayer has no group for has no foil price`() = runBlocking {
        assertEquals(mapOf("lea-1" to null), foils().prices(listOf(card(set = "lea", number = "1"))))
    }

    @Test
    fun `a failed download leaves the cards out, and isn't tried again at once`() = runBlocking {
        val requested = mutableListOf<String>()
        val tcg = foils(failing = true, requested = requested)
        assertEquals(emptyMap<String, Double?>(), tcg.prices(listOf(card())))
        assertEquals(emptyMap<String, Double?>(), tcg.prices(listOf(card(number = "192"))))
        assertEquals(listOf("/tcgplayer/1/24554/products"), requested)
    }

    @Test
    fun `a set is read again after TCGCSV's next daily copy`() {
        val day = 86_400_000L
        val copy = 20 * 3_600_000L + 30 * 60_000L
        val day0 = 20_000 * day
        assertEquals(day0 - day + copy, latestCopyAt(day0 + 10 * 3_600_000L))
        assertEquals(day0 + copy, latestCopyAt(day0 + copy))
        assertEquals(day0 + copy, latestCopyAt(day0 + 23 * 3_600_000L))
    }
}
