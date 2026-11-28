package com.hawwwran.mtgscanner.data.scryfall

import android.util.Log
import com.hawwwran.mtgscanner.recognition.NameMatcher
import com.hawwwran.mtgscanner.recognition.NameSearch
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

class Catalog(val setCodes: Set<String>, val names: NameMatcher, all: List<String>) {
    /** Looks cards up by name as the user types it. */
    val search: NameSearch by lazy { NameSearch(all) }
}

/**
 * The lookup lists recognition needs offline: every paper set code (validates the collector
 * line) and every English card name (title matching) minus the cards never printed on paper.
 * All come from Scryfall, are cached as JSON in [dir], and are refreshed when older than
 * [MAX_AGE_MS], also in a process that stays alive that long. A stale cache is used while a
 * refresh keeps failing.
 */
class CardCatalog(private val scryfall: ScryfallClient, private val dir: File) {

    private val _catalog = MutableStateFlow<Catalog?>(null)
    val catalog: StateFlow<Catalog?> = _catalog

    private val _tokenSets = MutableStateFlow<Set<String>>(emptySet())

    /** Codes of the token sets (Scryfall's set type "token"): empty until read. */
    val tokenSets: StateFlow<Set<String>> = _tokenSets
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
            // Named apart from the older all-sets "sets.json", so a cache that still lists online-only
            // sets isn't trusted as fresh; that file only serves as a stale fallback.
            val sets = load("paper-sets.json", legacy = "sets.json") { scryfall.paperSetCodes() }
            val names = load("card-names.json") { scryfall.cardNames() }
            if (sets == null || names == null) return@withContext _catalog.value
            // Optional: without it, tokens just aren't sorted into a deck's Tokens part yet.
            val tokenSets = load(TOKEN_SETS) { scryfall.tokenSetCodes() }
            tokenSets?.let { _tokenSets.value = it.list.toHashSet() }
            // The online-only names are optional (lookups never return those cards anyway) and
            // take several search pages: on first launch title matching starts without them.
            var onlineOnly = readCache(ONLINE_ONLY)
            if (onlineOnly?.stale != false) {
                if (_catalog.value == null) publish(sets, names, onlineOnly)
                refresh(ONLINE_ONLY) { scryfall.onlineOnlyCardNames() }?.let { onlineOnly = it }
            }
            publish(sets, names, onlineOnly)
            // A failing online-only list waits an hour, not keepFresh's quick backoff.
            val onlineOnlyUntil = onlineOnly?.takeUnless { it.stale }?.freshUntil
                ?: (System.currentTimeMillis() + ONLINE_ONLY_RETRY_MS)
            // A token list not read (offline at the first launch with it) is asked again in an hour, not in 3 days.
            val tokenSetsUntil = tokenSets?.takeUnless { it.stale }?.freshUntil ?: (System.currentTimeMillis() + ONLINE_ONLY_RETRY_MS)
            freshUntil = minOf(sets.freshUntil, names.freshUntil, onlineOnlyUntil, tokenSetsUntil)
            _catalog.value
        }
    }

    /** Cache file versions the published catalog was built from. */
    private var builtFrom: List<Long?>? = null

    /** Builds and publishes the catalog, unless it was built from these very files already. */
    private fun publish(sets: Loaded, names: Loaded, onlineOnly: Loaded?) {
        val from = listOf(sets.version, names.version, onlineOnly?.version)
        if (from == builtFrom) return
        val skip = onlineOnly?.list.orEmpty().toHashSet()
        val paper = names.list.filterNot { it in skip }
        _catalog.value = Catalog(sets.list.toHashSet(), NameMatcher(paper), paper)
        builtFrom = from
    }

    /** [freshUntil] 0 = a stale cache, which keepFresh keeps retrying; [version] = the file's mtime. */
    private class Loaded(val list: List<String>, val freshUntil: Long, val version: Long) {
        val stale: Boolean get() = freshUntil == 0L
    }

    /** Decoded cache files by name, so an unchanged file isn't parsed again on every retry. */
    private val decoded = HashMap<String, Pair<Long, List<String>>>()

    /** The cached list, refetched first when stale; a failed refetch falls back to the stale cache. */
    private suspend fun load(fileName: String, legacy: String? = null, fetch: suspend () -> List<String>): Loaded? {
        if (isUpToDate(File(dir, fileName))) readCache(fileName)?.let { return it }
        return refresh(fileName, legacy, fetch) ?: readCache(fileName, legacy)
    }

    private fun isUpToDate(file: File) = file.exists() && System.currentTimeMillis() - file.lastModified() < MAX_AGE_MS

    /** The cache file, or (as stale) the file an older build kept the list in. */
    private fun readCache(fileName: String, legacy: String? = null): Loaded? {
        val file = File(dir, fileName)
        val cache = file.takeIf { it.exists() } ?: legacy?.let { File(dir, it) }?.takeIf { it.exists() } ?: return null
        val version = cache.lastModified()
        val upToDate = cache == file && isUpToDate(file)
        val list = decoded[cache.name]?.takeIf { it.first == version }?.second ?: try {
            Json.decodeFromString(LIST, cache.readText()).also { decoded[cache.name] = version to it }
        } catch (e: IOException) {
            Log.w(TAG, "Reading cached ${cache.name} failed", e)
            return null
        } catch (e: SerializationException) {
            Log.w(TAG, "Discarding corrupt ${cache.name}", e)
            cache.delete()
            return null
        }
        return Loaded(list, if (upToDate) version + MAX_AGE_MS else 0L, version)
    }

    /** Fetches and caches the list; null on failure. Success deletes the [legacy] file. */
    private suspend fun refresh(fileName: String, legacy: String? = null, fetch: suspend () -> List<String>): Loaded? {
        val file = File(dir, fileName)
        return try {
            val list = fetch()
            dir.mkdirs()
            // Write-then-rename, so a kill mid-write can't leave a truncated cache behind.
            val tmp = File(dir, "$fileName.tmp")
            tmp.writeText(Json.encodeToString(LIST, list))
            if (!tmp.renameTo(file)) throw IOException("Could not replace $file")
            legacy?.let {
                File(dir, it).delete()
                decoded.remove(it)
            }
            val version = file.lastModified()
            decoded[fileName] = version to list
            Loaded(list, version + MAX_AGE_MS, version)
        } catch (e: IOException) {
            Log.w(TAG, "Refreshing $fileName failed; falling back to cache", e)
            null
        } catch (e: SerializationException) {
            Log.w(TAG, "Unexpected $fileName payload; falling back to cache", e)
            null
        }
    }

    companion object {
        private const val TAG = "CardCatalog"
        private const val MAX_AGE_MS = 3L * 24 * 60 * 60 * 1000
        private const val RETRY_START_MS = 5_000L
        private const val RETRY_MAX_MS = 10 * 60_000L
        private const val ONLINE_ONLY = "online-only-names.json"
        private const val TOKEN_SETS = "token-sets.json"
        private const val ONLINE_ONLY_RETRY_MS = 60 * 60_000L
        private val LIST = ListSerializer(String.serializer())
    }
}
