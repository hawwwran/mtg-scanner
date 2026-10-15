package com.hawwwran.mtgscanner.data.scryfall

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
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
    /** "normal", "split", "emblem", "token", ... */
    val layout: String? = null,
    /** "nonfoil", "foil", "etched". */
    val finishes: List<String> = emptyList(),
) {
    val normalImageUrl: String? get() = image { it.normal }

    val smallImageUrl: String? get() = image { it.small }

    /** Double-faced cards keep their images per face; the front one stands for the card. */
    private fun image(size: (ImageUris) -> String?): String? =
        imageUris?.let(size) ?: cardFaces?.firstNotNullOfOrNull { face -> face.imageUris?.let(size) }

    /**
     * True if [ocrName] (an English catalog name) names this card or one of its faces; an
     * emblem's title is its planeswalker's name (one face of a double-faced one).
     */
    fun isNamed(ocrName: String): Boolean =
        name == ocrName || name.split(" // ").contains(ocrName) || printedName == ocrName ||
            (layout == "emblem" && ocrName.split(" // ").any { name == "$it Emblem" })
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
    @SerialName("usd_etched") val usdEtched: String? = null,
)

@Serializable
private data class CatalogResponse(val data: List<String>)

@Serializable
private data class SearchPage<T>(
    val data: List<T>,
    @SerialName("next_page") val nextPage: String? = null,
)

/** Just the name, so odd objects (art series, reversible cards) can't fail a name search. */
@Serializable
private data class NamedCard(val name: String)

@Serializable
private data class SetsResponse(val data: List<SetEntry>)

@Serializable
private data class SetEntry(val code: String, val digital: Boolean = false)

/** A title's paper printings; [complete] is false when the search was cut off at the page limit. */
data class Printings(val cards: List<ScryfallCard>, val complete: Boolean)

/**
 * The printing to take when nothing printed on the card tells them apart: a regular one over a
 * promo, then the oldest (lists from [ScryfallClient.printings] are oldest first).
 */
fun List<ScryfallCard>.preferredPrinting(): ScryfallCard? = firstOrNull { !it.promo } ?: firstOrNull()

/**
 * Minimal Scryfall REST client. Scryfall requires a descriptive User-Agent (set on the shared
 * [OkHttpClient], see AppContainer) and an Accept header, and asks clients to keep ~100 ms
 * between requests; [throttle] enforces that.
 */
class ScryfallClient(private val http: OkHttpClient) {

    private val json = Json { ignoreUnknownKeys = true }
    private val cardCache = ConcurrentHashMap<String, ScryfallCard>()
    private val notFound: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val printingsCache = ConcurrentHashMap<String, Printings>()
    private val newestCache = ConcurrentHashMap<String, List<ScryfallCard>>()
    private val throttle = Mutex()
    private var lastRequestAt = 0L

    /** Null for an online-only printing too: a card in hand can't be one (a misread set code can). */
    suspend fun cardByCollector(set: String, number: String, lang: String?): ScryfallCard? {
        if (lang != null && lang != "en") {
            cached("c:$set/$number/$lang") { url("cards", set, number, lang) }?.let { return it.takeUnless { it.digital } }
        }
        return cached("c:$set/$number") { url("cards", set, number) }?.takeUnless { it.digital }
    }

    suspend fun cardById(id: String): ScryfallCard? = cached("i:$id") { url("cards", id) }?.takeUnless { it.digital }

    /**
     * Scryfall's preferred printing for a title, or with [set] the one in that set. An online-only
     * preference (Black Lotus defaults to Vintage Masters, an MTGO set) becomes the
     * [preferredPrinting] paper one. A card never printed on paper is no card at all. Unlike the
     * recognizer's optional printings lookups, a failure here propagates: without the list there
     * is no answer, and the caller reports a retryable lookup failure.
     */
    suspend fun cardByName(name: String, set: String?): ScryfallCard? {
        val card = cached("n:$name@${set.orEmpty()}") {
            url("cards", "named").newBuilder()
                .addQueryParameter("exact", name)
                .apply { if (set != null) addQueryParameter("set", set) }
                .build()
        } ?: return null
        if (!card.digital) return card
        if (set != null) return null
        return printings(card.oracleId ?: return null).cards.preferredPrinting()
    }

    /**
     * Paper printings of one card, oldest first. Searched by oracle id rather than by name, so
     * titles with quotes or punctuation need no query escaping. Stops after [MAX_PAGES] pages
     * (175 each); only basic lands and a few staples have more.
     */
    suspend fun printings(oracleId: String): Printings {
        printingsCache[oracleId]?.let { return it }
        val (cards, end) = search("oracleid:$oracleId game:paper", "prints", MAX_PAGES, ScryfallCard.serializer())
        val printings = Printings(cards, complete = end == SearchEnd.COMPLETE)
        // A list broken off mid-search is used once; a later scan of the title asks again.
        if (end != SearchEnd.BROKEN) printingsCache[oracleId] = printings
        return printings
    }

    /**
     * The newest paper printings, for cards with more than [printings] lists (basic lands):
     * those are the likeliest in hand. Up to [MAX_PAGES] pages, newest first.
     */
    suspend fun newestPrintings(oracleId: String): List<ScryfallCard> {
        newestCache[oracleId]?.let { return it }
        val (cards, end) = search("oracleid:$oracleId game:paper", "prints", MAX_PAGES, ScryfallCard.serializer(), newestFirst = true)
        if (end != SearchEnd.BROKEN) newestCache[oracleId] = cards
        return cards
    }

    suspend fun cardNames(): List<String> =
        json.decodeFromString<CatalogResponse>(getRequired(url("catalog", "card-names"))).data

    /**
     * Names of cards never printed on paper (Arena and MTGO-only designs), to take out of
     * [cardNames]. Throws rather than return a partial list.
     */
    suspend fun onlineOnlyCardNames(): List<String> {
        val (cards, end) = search("-in:paper include:extras", "cards", ONLINE_ONLY_MAX_PAGES, NamedCard.serializer())
        if (end != SearchEnd.COMPLETE) throw IOException("Online-only card list incomplete ($end)")
        return cards.map { it.name }
    }

    /** Set codes of paper sets; online-only sets (Vintage Masters, Alchemy) are left out. */
    suspend fun paperSetCodes(): List<String> =
        json.decodeFromString<SetsResponse>(getRequired(url("sets"))).data.filterNot { it.digital }.map { it.code }

    private enum class SearchEnd { COMPLETE, PAGE_LIMIT, BROKEN }

    /** Pages of a card search, oldest first, and how it ended; no results is an empty, complete list. */
    private suspend fun <T> search(
        query: String,
        unique: String,
        maxPages: Int,
        item: KSerializer<T>,
        newestFirst: Boolean = false,
    ): Pair<List<T>, SearchEnd> {
        val all = mutableListOf<T>()
        var next: HttpUrl? = url("cards", "search").newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("unique", unique)
            .addQueryParameter("order", "released")
            .addQueryParameter("dir", if (newestFirst) "desc" else "asc")
            .build()
        var pages = 0
        while (next != null) {
            if (pages++ == maxPages) return all to SearchEnd.PAGE_LIMIT
            // A 404 is "no results" on the first page; later, a page that vanished mid-search.
            val body = get(next) ?: return all to (if (pages == 1) SearchEnd.COMPLETE else SearchEnd.BROKEN)
            val page = json.decodeFromString(SearchPage.serializer(item), body)
            all += page.data
            next = page.nextPage?.toHttpUrl()
        }
        return all to SearchEnd.COMPLETE
    }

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
        // ~900 online-only cards in 2026 at 175 per page; room to grow.
        private const val ONLINE_ONLY_MAX_PAGES = 20
    }
}
