package com.hawwwran.mtgscanner.data

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException

/**
 * The ECB's reference rates per euro for the currencies Scryfall doesn't quote, from Frankfurter
 * (https://frankfurter.dev: free, no key). Kept in [file], so offline the last ones stand; asked
 * again when older than [maxAgeMs] (the ECB publishes once a working day). [http] is its own
 * client: the app's shared one names itself to Scryfall.
 */
class ExchangeRates(private val http: OkHttpClient, private val file: File, private val maxAgeMs: Long = 12 * 3_600_000L) {
    private val _rates = MutableStateFlow<Rates?>(null)
    val rates: StateFlow<Rates?> = _rates

    private val json = Json { ignoreUnknownKeys = true }

    /** Keeps [rates] fresh for the process's life: refreshed when stale, retried with backoff when offline. */
    suspend fun keepFresh() {
        var stored = withContext(Dispatchers.IO) { if (file.exists()) parse(file.readText()) else null }
        stored?.let { _rates.value = it }
        var wait = RETRY_START_MS
        while (true) {
            // Only rates that were read count as fresh: a damaged file is fetched again at once.
            val age = if (stored != null) System.currentTimeMillis() - file.lastModified() else Long.MAX_VALUE
            if (age < maxAgeMs) {
                wait = RETRY_START_MS
                delay(maxAgeMs - age)
                continue
            }
            val fresh = fetch()
            if (fresh != null) {
                stored = fresh
                _rates.value = fresh
            } else {
                delay(wait)
                wait = (wait * 2).coerceAtMost(RETRY_MAX_MS)
            }
        }
    }

    /** Fetched and stored; null when offline or failing. */
    private suspend fun fetch(): Rates? = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder().url(URL).header("Accept", "application/json").build()
            val body = http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("Rates: HTTP ${response.code}")
                response.body.string()
            }
            val rates = parse(body) ?: return@withContext null
            // Written aside and renamed: a half-written file would pass for fresh rates.
            file.parentFile?.mkdirs()
            val part = File(file.path + ".part")
            part.writeText(body)
            if (!part.renameTo(file)) throw IOException("Rates not stored")
            rates
        } catch (e: IOException) {
            Log.w(TAG, "Exchange rates not refreshed", e)
            null
        }
    }

    private fun parse(text: String): Rates? = try {
        val response = json.decodeFromString<RatesResponse>(text)
        Rates(Money.entries.mapNotNull { m -> response.rates[m.code]?.let { m to it } }.toMap(), response.date)
    } catch (e: SerializationException) {
        Log.w(TAG, "Exchange rates unreadable", e)
        null
    } catch (e: IllegalArgumentException) {
        Log.w(TAG, "Exchange rates unreadable", e)
        null
    }

    @Serializable
    private data class RatesResponse(val date: String, val rates: Map<String, Double>)

    private companion object {
        const val TAG = "ExchangeRates"
        const val URL = "https://api.frankfurter.dev/v1/latest?base=EUR&symbols=USD,GBP,CZK"
        const val RETRY_START_MS = 60_000L
        const val RETRY_MAX_MS = 3_600_000L
    }
}
