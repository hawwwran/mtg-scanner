package com.hawwwran.mtgscanner.vision

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/** tools/carddb/build_db.py writes this next to carddb.sqlite.gz. */
@Serializable
data class CardDbManifest(
    @SerialName("hash_version") val hashVersion: Int,
    @SerialName("built_at") val builtAt: String,
    val count: Int,
    val file: String,
    val size: Long,
    val sha256: String,
)

/**
 * Keeps the image database current from a static server: fetch `manifest.json` from
 * [baseUrl], and when it describes a newer build than the installed one (with the hash
 * version this app computes), download the gzip, check its sha256 and hand it to
 * [VisualDatabase.installIfNewer]. Static hosting is enough; the server runs nothing.
 * Off while [baseUrl] is empty.
 */
class CardDbUpdater(
    private val http: OkHttpClient,
    private val db: VisualDatabase,
    private val baseUrl: String,
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** True if a new database was installed. */
    suspend fun update(): Boolean = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank()) return@withContext false
        val gz = File(db.file.parentFile, "carddb.sqlite.gz.download")
        try {
            val remote = json.decodeFromString<CardDbManifest>(fetch("manifest.json").use { it.string() })
            if (remote.hashVersion != CardHasher.HASH_VERSION) {
                Log.w(TAG, "Server database uses hash v${remote.hashVersion}, app computes v${CardHasher.HASH_VERSION}")
                return@withContext false
            }
            val installed = db.installedBuiltAt()
            if (installed != null && remote.builtAt <= installed) return@withContext false

            gz.parentFile!!.mkdirs()
            fetch(remote.file).use { body -> gz.outputStream().use { body.byteStream().copyTo(it) } }
            if (sha256(gz) != remote.sha256) throw IOException("sha256 mismatch for ${remote.file}")
            db.installIfNewer(remote.builtAt) { GZIPInputStream(gz.inputStream()) }
                .also { if (it) Log.i(TAG, "Installed image database ${remote.builtAt} (${remote.count} cards)") }
        } catch (e: IOException) {
            Log.w(TAG, "Image database update failed", e)
            false
        } catch (e: SerializationException) {
            Log.w(TAG, "Unexpected manifest", e)
            false
        } finally {
            gz.delete()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun fetch(name: String): ResponseBody {
        val url = baseUrl.toHttpUrl().newBuilder().addPathSegment(name).build()
        val response = http.newCall(Request.Builder().url(url).build()).execute()
        if (!response.isSuccessful) {
            response.close()
            throw IOException("HTTP ${response.code} for $url")
        }
        return response.body
    }

    private companion object {
        const val TAG = "CardDbUpdater"
    }
}
