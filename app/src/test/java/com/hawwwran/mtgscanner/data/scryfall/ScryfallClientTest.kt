package com.hawwwran.mtgscanner.data.scryfall

import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import okio.Buffer

/** Online-only printings never come back from a lookup (user requirement). Scryfall is faked. */
class ScryfallClientTest {

    private fun card(set: String, number: String, digital: Boolean = false, promo: Boolean = false) =
        """{"id":"$set-$number","name":"Black Lotus","set":"$set","set_name":"$set","collector_number":"$number",""" +
            """"lang":"en","rarity":"rare","digital":$digital,"promo":$promo,"oracle_id":"lotus"}"""

    /** Path + query to response body; anything else is a 404. */
    private fun client(routes: Map<String, String>, seen: (Request) -> Unit = {}): ScryfallClient {
        val fake = Interceptor { chain ->
            seen(chain.request())
            val url = chain.request().url
            val key = url.encodedPath + (url.query?.let { "?$it" } ?: "")
            val body = routes[key]
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(if (body != null) 200 else 404)
                .message(if (body != null) "OK" else "Not Found")
                .body((body ?: "{}").toResponseBody("application/json".toMediaType()))
                .build()
        }
        return ScryfallClient(OkHttpClient.Builder().addInterceptor(fake).build())
    }

    private val paperPrintings = """{"data":[${card("p30a", "1", promo = true)},${card("lea", "232")},${card("leb", "233")}]}"""

    private val routes = mapOf(
        "/cards/named?exact=Black Lotus" to card("vma", "4", digital = true),
        "/cards/named?exact=Black Lotus&set=vma" to card("vma", "4", digital = true),
        "/cards/vma/4" to card("vma", "4", digital = true),
        "/cards/vma-4" to card("vma", "4", digital = true),
        "/cards/search?q=oracleid:lotus game:paper&unique=prints&order=released&dir=asc" to paperPrintings,
        "/sets" to """{"data":[{"code":"lea","digital":false},{"code":"vma","digital":true}]}""",
    )

    @Test
    fun `an online-only default for a title becomes the oldest regular paper printing`() = runBlocking {
        assertEquals("lea", client(routes).cardByName("Black Lotus", null)?.set)
    }

    @Test
    fun `online-only printings looked up directly are not found`() = runBlocking {
        val scryfall = client(routes)
        assertNull(scryfall.cardByName("Black Lotus", "vma"))
        assertNull(scryfall.cardByCollector("vma", "4", null))
        assertNull(scryfall.cardById("vma-4"))
    }

    @Test
    fun `the set list holds paper sets only`() = runBlocking {
        assertEquals(listOf("lea"), client(routes).paperSetCodes())
    }

    @Test
    fun `a title never printed on paper is no card`() = runBlocking {
        val onlineOnly = routes + ("/cards/search?q=oracleid:lotus game:paper&unique=prints&order=released&dir=asc" to """{"data":[]}""")
        assertNull(client(onlineOnly).cardByName("Black Lotus", null))
    }

    @Test
    fun `cards by id come in one collection request, online-only ones left out`() = runBlocking {
        val batch = routes + ("/cards/collection" to """{"data":[${card("lea", "232")},${card("vma", "4", digital = true)}]}""")
        assertEquals(setOf("lea-232"), client(batch).cardsById(listOf("lea-232", "vma-4", "gone-1")).keys)
    }

    @Test
    fun `identifiers are sent without the fields they leave out, online-only answers dropped`() = runBlocking {
        val batch = routes + ("/cards/collection" to """{"data":[${card("lea", "232")},${card("vma", "4", digital = true)}]}""")
        var sent = ""
        val scryfall = client(batch) { request -> request.body?.let { sent = Buffer().also(it::writeTo).readUtf8() } }
        val ids = listOf(CardIdentifier(set = "lea", collectorNumber = "232"), CardIdentifier(name = "Black Lotus", set = "vma"))
        assertEquals(listOf("lea-232"), scryfall.cardsByIdentifier(ids).map { it.id })
        assertEquals(
            """{"identifiers":[{"set":"lea","collector_number":"232"},{"name":"Black Lotus","set":"vma"}]}""",
            sent,
        )
    }

    @Test
    fun `cached cards by id need no request`() = runBlocking {
        // No collection route here: a request for it would fail.
        val scryfall = client(routes + ("/cards/leb-233" to card("leb", "233")))
        scryfall.cardById("leb-233")
        assertEquals(setOf("leb-233"), scryfall.cardsById(listOf("leb-233")).keys)
    }
}
