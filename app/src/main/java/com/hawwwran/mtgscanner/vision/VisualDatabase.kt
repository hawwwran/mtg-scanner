package com.hawwwran.mtgscanner.vision

import android.content.res.AssetManager
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * Owns the on-device image-hash database (files/carddb/carddb.sqlite) and the in-memory
 * [VisualIndex] built from it. Image matching is off while [index] is null.
 *
 * The database ships inside the APK (assets/carddb/, from tools/carddb/out/app-assets) and is
 * copied out on first launch, because SQLite needs a real file. A newer build arriving later
 * (a bundled one after an app update, or one from [CardDbUpdater]) replaces it; "newer" is
 * the `built_at` stamp in the database's own meta table, so there is no separate version file
 * to drift.
 */
class VisualDatabase(dir: File, private val assets: AssetManager) {
    val file = File(dir, "carddb.sqlite")

    private val _index = MutableStateFlow<VisualIndex?>(null)
    val index: StateFlow<VisualIndex?> = _index

    private val lock = Mutex()
    private val initialized = CompletableDeferred<Unit>()

    /** Installs the bundled database if it is newer than the installed one, then loads. */
    suspend fun initialize() {
        try {
            lock.withLock {
                withContext(Dispatchers.IO) {
                    val bundled = bundledBuiltAt()
                    val installed = if (file.exists()) readBuiltAt(file) else null
                    val installBundled = bundled != null && (installed == null || bundled > installed)
                    if (installBundled) installBundled(bundled!!, installed)
                    load()
                    // An installed file that claims a valid build but doesn't load (damaged) would
                    // otherwise block every reinstall, since nothing is ever "newer" than it.
                    if (_index.value == null && bundled != null && !installBundled) {
                        installBundled(bundled, installed)
                        load()
                    }
                }
            }
        } finally {
            initialized.complete(Unit)
        }
    }

    /** Suspends until [initialize] has run once; tests use it to wait for the startup load. */
    suspend fun awaitInitialized() = initialized.await()

    /** Installs a downloaded database if it is newer than the installed one. */
    suspend fun installIfNewer(builtAt: String, source: () -> InputStream): Boolean = lock.withLock {
        withContext(Dispatchers.IO) {
            val installed = installedBuiltAt()
            if (installed != null && builtAt <= installed) return@withContext false
            source().use { replaceWith(it) }
            load()
            true
        }
    }

    /**
     * The installed build, or null when there is none usable: missing, built for another hash
     * version, or not loadable (then any download should replace it).
     */
    fun installedBuiltAt(): String? = if (file.exists() && _index.value != null) readBuiltAt(file) else null

    private fun installBundled(bundled: String, installed: String?) {
        try {
            assets.open("$ASSET_DIR/carddb.sqlite").use { replaceWith(it) }
            Log.i(TAG, "Installed bundled image database $bundled (was ${installed ?: "none"})")
        } catch (e: IOException) {
            // Disk full and the like: keep whatever is installed rather than crash at startup
            // (and again on every launch, since the bundle stays newer).
            Log.w(TAG, "Could not install the bundled image database", e)
        }
    }

    private fun bundledBuiltAt(): String? = try {
        val manifest = assets.open("$ASSET_DIR/manifest.json").use { it.readBytes().decodeToString() }
        val obj = Json.parseToJsonElement(manifest).jsonObject
        val version = obj["hash_version"]?.jsonPrimitive?.content?.toIntOrNull()
        if (version == CardHasher.HASH_VERSION) obj["built_at"]?.jsonPrimitive?.content else null
    } catch (e: IOException) {
        null // no bundled database in this build
    } catch (e: SerializationException) {
        Log.w(TAG, "Malformed bundled manifest", e)
        null
    } catch (e: IllegalArgumentException) {
        Log.w(TAG, "Bundled manifest is not a JSON object", e)
        null
    }

    private fun replaceWith(input: InputStream) {
        file.parentFile!!.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        try {
            tmp.outputStream().use { input.copyTo(it) }
            if (!tmp.renameTo(file)) throw IOException("Could not replace $file")
        } finally {
            tmp.delete() // no-op after a successful rename
        }
    }

    private fun load() {
        val started = System.currentTimeMillis()
        _index.value = try {
            VisualIndex.load(file)
        } catch (e: SQLiteException) {
            // A damaged or foreign file turns image matching off instead of crashing startup.
            Log.w(TAG, "Unreadable image database $file", e)
            null
        }
        Log.i(TAG, "Image index: ${_index.value?.size ?: "none"} entries in ${System.currentTimeMillis() - started} ms")
    }

    private fun readBuiltAt(db: File): String? = try {
        SQLiteDatabase.openDatabase(db.path, null, SQLiteDatabase.OPEN_READONLY).use { conn ->
            val meta = buildMap {
                conn.rawQuery("SELECT key, value FROM meta", null).use { c ->
                    while (c.moveToNext()) put(c.getString(0), c.getString(1))
                }
            }
            meta["built_at"].takeIf { meta["hash_version"]?.toIntOrNull() == CardHasher.HASH_VERSION }
        }
    } catch (e: SQLiteException) {
        null
    }

    private companion object {
        const val TAG = "VisualDatabase"
        const val ASSET_DIR = "carddb"
    }
}
