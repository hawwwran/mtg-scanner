package com.hawwwran.mtgscanner.data.scryfall

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

@Serializable
data class ScryfallCard(
    val id: String,
    val name: String,
    val set: String,
    @SerialName("set_name") val setName: String,
    @SerialName("collector_number") val collectorNumber: String,
    val lang: String,
    val rarity: String,
    @SerialName("printed_name") val printedName: String? = null,
    @SerialName("image_uris") val imageUris: ImageUris? = null,
    @SerialName("card_faces") val cardFaces: List<CardFace>? = null,
    val prices: Prices = Prices(),
    val artist: String? = null,
    @SerialName("released_at") val releasedAt: String? = null,
    val digital: Boolean = false,
    val promo: Boolean = false,
    @SerialName("oracle_id") val oracleId: String? = null,
) {
    val normalImageUrl: String?
        get() = imageUris?.normal ?: cardFaces?.firstNotNullOfOrNull { it.imageUris?.normal }

    /** True if [ocrName] (an English catalog name) names this card or one of its faces. */
    fun isNamed(ocrName: String): Boolean =
        name == ocrName || name.split(" // ").contains(ocrName) || printedName == ocrName
}

@Serializable
data class CardFace(@SerialName("image_uris") val imageUris: ImageUris? = null)

@Serializable
data class ImageUris(val small: String? = null, val normal: String? = null, val large: String? = null)

@Serializable
data class Prices(
    val eur: String? = null,
    @SerialName("eur_foil") val eurFoil: String? = null,
    val usd: String? = null,
    @SerialName("usd_foil") val usdFoil: String? = null,
)

@Serializable
private data class CatalogResponse(val data: List<String>)

@Serializable
private data class CardListResponse(
    val data: List<ScryfallCard>,
    @SerialName("next_page") val nextPage: String? = null,
)

@Serializable
private data class SetsResponse(val data: List<SetEntry>)

@Serializable
private data class SetEntry(val code: String)

/**
 * Minimal Scryfall REST client. Scryfall requires a descriptive User-Agent (set on the shared
 * [OkHttpClient], see AppContainer) and an Accept header, and asks clients to keep ~100 ms
 * between requests; [throttle] enforces that.
 */
class ScryfallClient(private val http: OkHttpClient) {

    private val json = Json { ignoreUnknownKeys = true }
    private val cardCache = ConcurrentHashMap<String, ScryfallCard>()
    private val notFound: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val printingsCache = ConcurrentHashMap<String, List<ScryfallCard>>()
    private val throttle = Mutex()
    private var lastRequestAt = 0L

    suspend fun cardByCollector(set: String, number: String, lang: String?): ScryfallCard? {
        if (lang != null && lang != "en") {
            cached("c:$set/$number/$lang") { url("cards", set, number, lang) }?.let { return it }
        }
        return cached("c:$set/$number") { url("cards", set, number) }
    }

    suspend fun cardById(id: String): ScryfallCard? = cached("i:$id") { url("cards", id) }

    suspend fun cardByName(name: String, set: String?): ScryfallCard? =
        cached("n:$name@${set.orEmpty()}") {
            url("cards", "named").newBuilder()
                .addQueryParameter("exact", name)
                .apply { if (set != null) addQueryParameter("set", set) }
                .build()
        }

    /**
     * Paper printings of one card, oldest first. Searched by oracle id rather than by name, so
     * titles with quotes or punctuation need no query escaping. Stops after [MAX_PAGES] pages
     * (175 each); only basic lands and a few staples have more.
     */
    suspend fun printings(oracleId: String): List<ScryfallCard> {
        printingsCache[oracleId]?.let { return it }
        val all = mutableListOf<ScryfallCard>()
        var next: HttpUrl? = url("cards", "search").newBuilder()
            .addQueryParameter("q", "oracleid:$oracleId game:paper")
            .addQueryParameter("unique", "prints")
            .addQueryParameter("order", "released")
            .addQueryParameter("dir", "asc")
            .build()
        var pages = 0
        while (next != null && pages++ < MAX_PAGES) {
            val page = json.decodeFromString<CardListResponse>(get(next) ?: break)
            all += page.data
            next = page.nextPage?.toHttpUrl()
        }
        return all.also { printingsCache[oracleId] = it }
    }

    suspend fun cardNames(): List<String> =
        json.decodeFromString<CatalogResponse>(getRequired(url("catalog", "card-names"))).data

    suspend fun setCodes(): List<String> =
        json.decodeFromString<SetsResponse>(getRequired(url("sets"))).data.map { it.code }

    /** 404s are cached too: continuous scanning would otherwise re-ask for a misread card every frame. */
    private suspend fun cached(key: String, url: () -> HttpUrl): ScryfallCard? {
        cardCache[key]?.let { return it }
        if (key in notFound) return null
        val body = get(url())
        if (body == null) {
            notFound += key
            return null
        }
        return json.decodeFromString<ScryfallCard>(body).also { cardCache[key] = it }
    }

    private suspend fun getRequired(url: HttpUrl): String =
        get(url) ?: throw IOException("Scryfall 404 for ${url.encodedPath}")

    /** Body of a 2xx response, null on 404, throws [IOException] on anything else. */
    private suspend fun get(url: HttpUrl): String? = withContext(Dispatchers.IO) {
        throttle.withLock {
            val wait = lastRequestAt + MIN_INTERVAL_MS - System.currentTimeMillis()
            if (wait > 0) delay(wait)
            lastRequestAt = System.currentTimeMillis()
        }
        val request = Request.Builder().url(url).header("Accept", "application/json").build()
        http.newCall(request).execute().use { response ->
            when {
                response.isSuccessful -> response.body.string()
                response.code == 404 -> null
                else -> throw IOException("Scryfall ${response.code} for ${url.encodedPath}")
            }
        }
    }

    private fun url(vararg segments: String): HttpUrl =
        BASE.newBuilder().apply { segments.forEach { addPathSegment(it) } }.build()

    companion object {
        const val USER_AGENT = "MtgScanner/0.1 (com.hawwwran.mtgscanner)"
        private val BASE = "https://api.scryfall.com/".toHttpUrl()
        private const val MIN_INTERVAL_MS = 100L
        private const val MAX_PAGES = 4
    }
}
