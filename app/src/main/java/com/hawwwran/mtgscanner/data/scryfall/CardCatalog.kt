package com.hawwwran.mtgscanner.data.scryfall

import android.util.Log
import com.hawwwran.mtgscanner.recognition.NameMatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

class Catalog(val setCodes: Set<String>, val names: NameMatcher)

/**
 * The two lookup lists recognition needs offline: every set code (validates the collector
 * line) and every English card name (title matching). Both come from Scryfall, are cached
 * as JSON in [dir], and are refreshed when older than [MAX_AGE_MS], also in a process that
 * stays alive that long. A stale cache is used while a refresh keeps failing.
 */
class CardCatalog(private val scryfall: ScryfallClient, private val dir: File) {

    private val _catalog = MutableStateFlow<Catalog?>(null)
    val catalog: StateFlow<Catalog?> = _catalog
    private val loading = Mutex()

    /** When the loaded lists go stale; 0 = nothing fresh loaded. */
    @Volatile
    private var freshUntil = 0L

    private fun isFresh() = System.currentTimeMillis() < freshUntil

    /**
     * Runs for the process lifetime: retries with backoff while no fresh catalog could be
     * loaded (first launch offline, or an old cache), then refreshes when it goes stale.
     */
    suspend fun keepFresh() {
        var wait = RETRY_START_MS
        while (true) {
            ensureLoaded()
            if (isFresh()) {
                wait = RETRY_START_MS
                delay(freshUntil - System.currentTimeMillis())
            } else {
                delay(wait)
                wait = (wait * 2).coerceAtMost(RETRY_MAX_MS)
            }
        }
    }

    /** The current catalog, loading (or refreshing a stale one) first if needed. */
    suspend fun ensureLoaded(): Catalog? = loading.withLock {
        if (isFresh()) return _catalog.value
        withContext(Dispatchers.IO) {
            val sets = load("sets.json") { scryfall.setCodes() }
            val names = load("card-names.json") { scryfall.cardNames() }
            if (sets != null && names != null) {
                freshUntil = minOf(sets.freshUntil, names.freshUntil)
                _catalog.value = Catalog(sets.list.toHashSet(), NameMatcher(names.list))
            }
            _catalog.value
        }
    }

    private class Loaded(val list: List<String>, val freshUntil: Long)

    private suspend fun load(fileName: String, fetch: suspend () -> List<String>): Loaded? {
        val file = File(dir, fileName)
        val upToDate = file.exists() && System.currentTimeMillis() - file.lastModified() < MAX_AGE_MS
        if (!upToDate) {
            try {
                val list = fetch()
                dir.mkdirs()
                // Write-then-rename, so a kill mid-write can't leave a truncated cache behind.
                val tmp = File(dir, "$fileName.tmp")
                tmp.writeText(Json.encodeToString(LIST, list))
                if (!tmp.renameTo(file)) throw IOException("Could not replace $file")
                return Loaded(list, System.currentTimeMillis() + MAX_AGE_MS)
            } catch (e: IOException) {
                Log.w(TAG, "Refreshing $fileName failed; falling back to cache", e)
            } catch (e: SerializationException) {
                Log.w(TAG, "Unexpected $fileName payload; falling back to cache", e)
            }
        }
        return try {
            if (!file.exists()) return null
            // A stale cache gets freshUntil 0, so keepFresh keeps retrying the refresh.
            Loaded(Json.decodeFromString(LIST, file.readText()), if (upToDate) file.lastModified() + MAX_AGE_MS else 0L)
        } catch (e: IOException) {
            Log.w(TAG, "Reading cached $fileName failed", e)
            null
        } catch (e: SerializationException) {
            Log.w(TAG, "Discarding corrupt $fileName", e)
            file.delete()
            null
        }
    }

    companion object {
        private const val TAG = "CardCatalog"
        private const val MAX_AGE_MS = 3L * 24 * 60 * 60 * 1000
        private const val RETRY_START_MS = 5_000L
        private const val RETRY_MAX_MS = 10 * 60_000L
        private val LIST = ListSerializer(String.serializer())
    }
}
