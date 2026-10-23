package com.hawwwran.mtgscanner.data

import android.util.Log
import com.hawwwran.mtgscanner.data.scryfall.ScryfallCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/**
 * Foil prices Scryfall lacks because TCGplayer sells the foil as a product of its own:
 * "Arcane Signet (0191) (Surge Foil)" beside "Arcane Signet (0191)", and Scryfall links the
 * printing to the plain one only, so its foil price stays empty (Cardmarket's too). In 2026-10
 * that was ~1600 printings from 2024 on, the Commander precons' surge and ripple foils (MSC,
 * FIC, M3C, TMC) and Secret Lair's rainbow foils; 1349 of them had such a product, none two.
 *
 * From TCGCSV (https://tcgcsv.com): TCGplayer's catalog and market prices, copied daily around
 * 20:00 UTC; free, no key, asks for an identifying User-Agent and a pause between requests. A
 * set's products and prices are kept until the next copy ([latestCopyAt]). [group] is the set's
 * TCGplayer group, which Scryfall names.
 */
class TcgplayerFoils(
    private val http: OkHttpClient,
    private val group: suspend (setCode: String) -> Int?,
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** Also guards the maps and [lastRequestAt]: one download at a time, [PAUSE_MS] apart. */
    private val downloads = Mutex()
    private val groups = HashMap<Int, Group>()
    /** When a read of the group began that hasn't finished: it failed. */
    private val triedAt = HashMap<Int, Long>()
    private var lastRequestAt = 0L

    private class Group(val byNumber: Map<String, List<TcgProduct>>, val foil: Map<Int, Double>, val at: Long)

    /**
     * The separately sold foil's market price (USD) of each of [cards] that [lacksFoilPrice], by
     * card id; null when TCGplayer has no such product. Cards whose set couldn't be read
     * (offline, a failed download) are left out, so a caller can keep the price it has. Doesn't
     * throw for those.
     */
    suspend fun prices(cards: Collection<ScryfallCard>): Map<String, Double?> {
        val found = HashMap<String, Double?>()
        for ((set, inSet) in cards.filter(::lacksFoilPrice).groupBy { it.set }) {
            try {
                val g = group(set)?.let { load(it) }
                inSet.forEach { card -> found[card.id] = g?.let { separateFoilPrice(card, it.byNumber, it.foil) } }
            } catch (e: IOException) {
                Log.w(TAG, "No TCGplayer foil prices for $set", e)
            } catch (e: SerializationException) {
                Log.w(TAG, "No TCGplayer foil prices for $set", e)
            }
        }
        return found
    }

    private suspend fun load(groupId: Int): Group = downloads.withLock {
        val now = System.currentTimeMillis()
        groups.values.removeAll { it.at < latestCopyAt(now) }
        groups[groupId]?.let { return@withLock it }
        // Each add of the set's cards asks: after a failure, not again for a minute.
        triedAt[groupId]?.let { if (now - it < RETRY_MS) throw IOException("TCGCSV group $groupId failed a moment ago") }
        triedAt[groupId] = now
        val products = fetch("$groupId/products", ProductEntry.serializer())
            .mapNotNull { p -> p.extendedData.firstOrNull { it.name == "Number" }?.let { TcgProduct(p.productId, p.name, it.value) } }
        val prices = fetch("$groupId/prices", PriceEntry.serializer())
        triedAt.remove(groupId)
        Group(
            products.groupBy { normalNumber(it.number) },
            prices.filter { it.subTypeName == "Foil" }.mapNotNull { p -> p.marketPrice?.let { p.productId to it } }.toMap(),
            now,
        ).also { groups[groupId] = it }
    }

    private suspend fun <T> fetch(path: String, item: KSerializer<T>): List<T> = withContext(Dispatchers.IO) {
        val wait = lastRequestAt + PAUSE_MS - System.currentTimeMillis()
        if (wait > 0) delay(wait)
        lastRequestAt = System.currentTimeMillis()
        val request = Request.Builder().url("$BASE/$path").header("Accept", "application/json").build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("TCGCSV ${response.code} for $path")
            // Secret Lair's products are 5 MB of JSON, mostly rules text: decoded as it arrives.
            json.decodeFromStream(Results.serializer(item), response.body.byteStream()).results
        }
    }

    @Serializable
    private class Results<T>(val results: List<T>)

    @Serializable
    private class ProductEntry(val productId: Int, val name: String, val extendedData: List<Field> = emptyList())

    @Serializable
    private class Field(val name: String, val value: String)

    @Serializable
    private class PriceEntry(val productId: Int, val subTypeName: String, val marketPrice: Double? = null)

    private companion object {
        const val TAG = "TcgplayerFoils"
        const val BASE = "https://tcgcsv.com/tcgplayer/1" // category 1: Magic
        const val PAUSE_MS = 250L
        const val RETRY_MS = 60_000L
    }
}

private const val DAY_MS = 86_400_000L

/** TCGCSV's daily copy, with a margin: 20:30 UTC. */
private const val COPY_AT_MS = 73_800_000L

/** When TCGCSV's latest daily copy was in place at [now]: a set read before it is read again. */
internal fun latestCopyAt(now: Long): Long {
    val today = now - now.mod(DAY_MS) + COPY_AT_MS
    return if (now >= today) today else today - DAY_MS
}

/** A TCGplayer product with its collector number as TCGplayer writes it ([normalNumber]). */
internal class TcgProduct(val id: Int, val name: String, val number: String)

/** Scryfall lists a foil beside the plain card but has no price for it (the column it would fill is null). */
internal fun lacksFoilPrice(card: ScryfallCard): Boolean =
    "nonfoil" in card.finishes && "foil" in card.finishes && card.prices.usdFoil?.toDoubleOrNull() == null

/**
 * The market price of the card's foil sold apart: the one product with its collector number
 * named after the card (or its front face) as a foil ("Arcane Signet (0191) (Surge Foil)",
 * "Find // Finality (Ripple Foil)"; all 1349 found end so), other than the one Scryfall links,
 * that has a foil price. [byNumber] by [normalNumber]; [foil]: foil market prices by product id.
 * Null for none or several.
 */
internal fun separateFoilPrice(card: ScryfallCard, byNumber: Map<String, List<TcgProduct>>, foil: Map<Int, Double>): Double? {
    val front = card.name.substringBefore(" // ")
    return byNumber[normalNumber(card.collectorNumber)].orEmpty()
        .filter { it.id != card.tcgplayerId && it.id in foil && it.name.endsWith("Foil)") }
        .filter { it.name.startsWith("${card.name} (") || it.name.startsWith("$front (") }
        .singleOrNull()
        ?.let { foil[it.id] }
}

/** "191" for TCGplayer's "0191" or "191/300", as Scryfall writes it. */
internal fun normalNumber(number: String): String = number.substringBefore('/').trimStart('0').ifEmpty { "0" }
