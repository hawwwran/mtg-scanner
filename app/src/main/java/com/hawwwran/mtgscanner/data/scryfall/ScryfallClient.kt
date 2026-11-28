package com.hawwwran.mtgscanner.data.scryfall

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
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
    /** Color letters ("W", "G"); lands count, since it covers the whole card. */
    @SerialName("color_identity") val colorIdentity: List<String> = emptyList(),
    /** Format key to "legal", "not_legal", "banned" or "restricted". */
    val legalities: Map<String, String> = emptyMap(),
    /** Missing on reversible cards, which have them per face only. */
    @SerialName("type_line") val typeLine: String? = null,
    @SerialName("oracle_text") val oracleText: String? = null,
    /** The TCGplayer product its prices come from; a foil sold as a product of its own isn't it (TcgplayerFoils). */
    @SerialName("tcgplayer_id") val tcgplayerId: Int? = null,
    /** When this copy came from Scryfall (decoded); a cached copy keeps its original time. */
    @Transient val fetchedAt: Long = System.currentTimeMillis(),
) {
    val normalImageUrl: String? get() = image { it.normal }

    val smallImageUrl: String? get() = image { it.small }

    val largeImageUrl: String? get() = image { it.large }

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
data class CardFace(
    @SerialName("image_uris") val imageUris: ImageUris? = null,
    @SerialName("type_line") val typeLine: String? = null,
    @SerialName("oracle_text") val oracleText: String? = null,
)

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
private data class SetEntry(
    val code: String,
    val digital: Boolean = false,
    /** "token" for the sets of tokens, emblems and helper cards. */
    @SerialName("set_type") val setType: String? = null,
    @SerialName("icon_svg_uri") val iconSvgUri: String? = null,
    /** The set's group on TCGplayer. */
    @SerialName("tcgplayer_id") val tcgplayerId: Int? = null,
)

/** A title's paper printings; [complete] is false when the search was cut off at the page limit. */
data class Printings(val cards: List<ScryfallCard>, val complete: Boolean)

/**
 * The printing to take when nothing printed on the card tells them apart: a regular one over a
 * promo, then the oldest (lists from [ScryfallClient.printings] are oldest first).
 */
fun List<ScryfallCard>.preferredPrinting(): ScryfallCard? = firstOrNull { !it.promo } ?: firstOrNull()

/**
 * Minimal Scryfall REST client. Scryfall requires a descriptive User-Agent (set on the shared
 * [OkHttpClient], see AppContainer) and an Accept header, and enforces rate limits
 * (https://scryfall.com/docs/api/rate-limits): 2 requests a second for search, named, random
 * and collection, each on its own, 10 a second for the rest. After a 429 Scryfall limits the
 * client for 30 s and asks it to stop meanwhile; ignoring 429s can get the app banned.
 */
class ScryfallClient(private val http: OkHttpClient) {

    private val json = Json { ignoreUnknownKeys = true }
    private val cardCache = ConcurrentHashMap<String, ScryfallCard>()
    private val notFound: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val printingsCache = ConcurrentHashMap<String, Printings>()
    private val newestCache = ConcurrentHashMap<String, List<ScryfallCard>>()
    @Volatile
    private var sets: Map<String, SetEntry>? = null
    private var setsFailedAt = 0L
    private val setsLoad = Mutex()
    private val general = Throttle(GENERAL_INTERVAL_MS)
    private val strict = STRICT_ENDPOINTS.associateWith { Throttle(STRICT_INTERVAL_MS) }

    @Volatile
    private var limitedUntil = 0L

    /** Null for an online-only printing too: a card in hand can't be one (a misread set code can). */
    suspend fun cardByCollector(set: String, number: String, lang: String?): ScryfallCard? {
        if (lang != null && lang != "en") {
            cached("c:$set/$number/$lang") { url("cards", set, number, lang) }?.let { return it.takeUnless { it.digital } }
        }
        return cached("c:$set/$number") { url("cards", set, number) }?.takeUnless { it.digital }
    }

    suspend fun cardById(id: String): ScryfallCard? = cached("i:$id") { url("cards", id) }?.takeUnless { it.digital }

    /**
     * Many cards by id: cached ones from the cache, the rest in one request per 75 (see
     * [freshCards]). Ids Scryfall doesn't know and online-only printings are left out.
     */
    suspend fun cardsById(ids: Collection<String>): Map<String, ScryfallCard> {
        val found = HashMap<String, ScryfallCard>()
        val missing = ids.distinct().filter { id ->
            val card = cardCache["i:$id"]
            if (card != null) found[id] = card
            card == null
        }
        freshCards(missing).collect { cards -> cards.forEach { found[it.id] = it } }
        return found.filterValues { !it.digital }
    }

    /**
     * The set's symbol (SVG, black; tinted by the caller), or null for a set Scryfall doesn't
     * know. All sets' symbols come with one `/sets` request per process (or with [paperSetCodes]).
     */
    suspend fun setIcon(code: String): String? = knownSets()[code]?.iconSvgUri

    /** The set's group on TCGplayer, from the same `/sets` request as [setIcon]; null when Scryfall names none. */
    suspend fun tcgplayerGroup(code: String): Int? = knownSets()[code]?.tcgplayerId

    private suspend fun knownSets(): Map<String, SetEntry> {
        sets?.let { return it }
        return setsLoad.withLock {
            sets ?: run {
                // After a failure (offline) not again for a minute: each icon on screen asks.
                if (System.currentTimeMillis() - setsFailedAt < SET_RETRY_MS) throw IOException("Set list unavailable")
                try {
                    // Not cancelled with the icon that asked: the download would be thrown away.
                    withContext(NonCancellable) { allSets() }
                } catch (e: IOException) {
                    setsFailedAt = System.currentTimeMillis()
                    throw e
                }
                sets!!
            }
        }
    }

    /** Also publishes them by code, whole: a reader never sees a half-filled map. */
    private suspend fun allSets(): List<SetEntry> {
        val body = getRequired(url("sets"))
        return withContext(Dispatchers.Default) {
            json.decodeFromString<SetsResponse>(body).data.also { all -> sets = all.associateBy { it.code } }
        }
    }

    /**
     * Fresh copies (today's prices) of the cards with these ids, past the cache: one list per
     * request of up to 75 (Scryfall's limit), so a caller can keep each before the next fails.
     * Ids Scryfall no longer knows are left out. Cached copies of the printings are replaced.
     */
    fun freshCards(ids: Collection<String>): Flow<List<ScryfallCard>> = flow {
        for (chunk in ids.distinct().chunked(COLLECTION_MAX)) emit(collection(chunk.map { CardIdentifier(id = it) }))
    }

    /**
     * Cards by name, name and set, or set and collector number, one request per 75. The answer
     * leaves out what Scryfall doesn't know, so the caller matches cards to identifiers; online-only
     * printings are left out too.
     */
    suspend fun cardsByIdentifier(ids: Collection<CardIdentifier>): List<ScryfallCard> =
        ids.distinct().chunked(COLLECTION_MAX).flatMap { collection(it) }.filterNot { it.digital }

    private suspend fun collection(ids: List<CardIdentifier>): List<ScryfallCard> {
        val body = json.encodeToString(CollectionRequest.serializer(), CollectionRequest(ids))
        val response = postRequired(url("cards", "collection"), body)
        // A few hundred KB of JSON per batch: decoded off whatever thread collects.
        return withContext(Dispatchers.Default) { json.decodeFromString<CollectionResponse>(response).data.also(::recache) }
    }

    private fun recache(fresh: List<ScryfallCard>) {
        val byId = fresh.associateBy { it.id }
        fresh.forEach { cardCache["i:${it.id}"] = it }
        cardCache.replaceAll { _, card -> byId[card.id] ?: card }
        printingsCache.replaceAll { _, p -> p.copy(cards = p.cards.map { byId[it.id] ?: it }) }
        newestCache.replaceAll { _, cards -> cards.map { byId[it.id] ?: it } }
    }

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
     * Paper printings of one card in [sets], oldest first: a few, so complete where [printings]
     * is cut off (basic lands).
     */
    suspend fun printingsIn(oracleId: String, sets: List<String>): Printings {
        val key = "$oracleId@${sets.joinToString(",")}"
        printingsCache[key]?.let { return it }
        val inSets = sets.joinToString(" or ", "(", ")") { "set:$it" }
        val (cards, end) = search("oracleid:$oracleId $inSets game:paper", "prints", MAX_PAGES, ScryfallCard.serializer())
        val printings = Printings(cards, complete = end == SearchEnd.COMPLETE)
        if (end != SearchEnd.BROKEN) printingsCache[key] = printings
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

    /** Codes of the paper sets of tokens, emblems and helper cards (the Monarch, dungeons). */
    suspend fun tokenSetCodes(): List<String> =
        allSets().filter { it.setType == "token" && !it.digital }.map { it.code }

    /** Set codes of paper sets; online-only sets (Vintage Masters, Alchemy) are left out. */
    suspend fun paperSetCodes(): List<String> =
        allSets().filterNot { it.digital }.map { it.code }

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

    private suspend fun get(url: HttpUrl): String? =
        execute(Request.Builder().url(url).header("Accept", "application/json").build())

    private suspend fun postRequired(url: HttpUrl, jsonBody: String): String =
        execute(Request.Builder().url(url).header("Accept", "application/json").post(jsonBody.toRequestBody(JSON)).build())
            ?: throw IOException("Scryfall 404 for ${url.encodedPath}")

    /** Body of a 2xx response, null on 404, throws [IOException] on anything else. */
    private suspend fun execute(request: Request): String? = withContext(Dispatchers.IO) {
        val url = request.url
        if (System.currentTimeMillis() < limitedUntil) throw IOException("Scryfall rate limit: paused for a moment")
        (strict[url.encodedPath] ?: general).await()
        http.newCall(request).execute().use { response ->
            when {
                response.isSuccessful -> response.body.string()
                response.code == 404 -> null
                response.code == 429 -> {
                    limitedUntil = System.currentTimeMillis() + RATE_LIMITED_MS
                    throw IOException("Scryfall rate limit (429) for ${url.encodedPath}: paused for 30 s")
                }
                else -> throw IOException("Scryfall ${response.code} for ${url.encodedPath}")
            }
        }
    }

    private fun url(vararg segments: String): HttpUrl =
        BASE.newBuilder().apply { segments.forEach { addPathSegment(it) } }.build()

    companion object {
        const val USER_AGENT = "MtgScanner/0.1 (com.hawwwran.mtgscanner)"

        /**
         * A printing's image on Scryfall's image server, from its id alone: no API request (those
         * are rate limited), the front face of a double-faced card. [size]: small, normal or large.
         */
        fun imageUrl(id: String, size: String = "small"): String = "https://cards.scryfall.io/$size/front/${id[0]}/${id[1]}/$id.jpg"
        private val BASE = "https://api.scryfall.com/".toHttpUrl()
        private const val GENERAL_INTERVAL_MS = 100L
        private const val STRICT_INTERVAL_MS = 500L
        private val STRICT_ENDPOINTS = listOf("/cards/search", "/cards/named", "/cards/random", "/cards/collection")
        private const val RATE_LIMITED_MS = 30_000L
        private const val SET_RETRY_MS = 60_000L
        private const val COLLECTION_MAX = 75
        private val JSON = "application/json".toMediaType()
        private const val MAX_PAGES = 4
        // ~900 online-only cards in 2026 at 175 per page; room to grow.
        private const val ONLINE_ONLY_MAX_PAGES = 20
    }
}

/** Keeps the requests that go through it [intervalMs] apart. */
private class Throttle(private val intervalMs: Long) {
    private val lock = Mutex()
    private var lastAt = 0L

    suspend fun await() = lock.withLock {
        val wait = lastAt + intervalMs - System.currentTimeMillis()
        if (wait > 0) delay(wait)
        lastAt = System.currentTimeMillis()
    }
}

/** One card as Scryfall's collection endpoint takes it: by id, name, name and set, or set and number. */
@Serializable
data class CardIdentifier(
    val id: String? = null,
    val name: String? = null,
    val set: String? = null,
    @SerialName("collector_number") val collectorNumber: String? = null,
)

@Serializable
private data class CollectionRequest(val identifiers: List<CardIdentifier>)

@Serializable
private data class CollectionResponse(val data: List<ScryfallCard>)
