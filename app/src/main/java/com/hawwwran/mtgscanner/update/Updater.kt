package com.hawwwran.mtgscanner.update

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import androidx.core.content.edit
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * A release as its `update.json` describes it (`.project-manager/release` writes it next to the
 * APK): the APK's address, size and SHA-256.
 */
@Serializable
data class Release(val versionCode: Int, val versionName: String, val url: String, val sha256: String, val size: Long)

/** What the update bar shows. */
sealed interface UpdateState {
    data object None : UpdateState

    /** [failed]: the last download didn't work. */
    data class Available(val release: Release, val failed: Boolean = false) : UpdateState

    data class Downloading(val release: Release, val percent: Int) : UpdateState

    /** Downloaded and checked: the installer opens once the screen is shown ([Updater.handedOver] then). */
    data class Ready(val release: Release, val apk: File) : UpdateState
}

/**
 * The app isn't in a store: it updates itself from its GitHub releases (`docs/signing.md`). [url]
 * is the latest release's `update.json`; [check] reads it, [download] fetches the APK in [scope]
 * (it outlives the screen) and checks it, [install] hands it to Android's installer, which asks the
 * user and takes only an APK signed with the installed app's key. Empty [url] (debug builds, another
 * app id that a release can't update): off. [installed] is this build's version code.
 */
class Updater(
    private val http: OkHttpClient,
    private val prefs: SharedPreferences,
    private val cacheDir: File,
    private val url: String,
    private val installed: Int,
    private val scope: CoroutineScope,
) {
    val enabled: Boolean get() = url.isNotEmpty()

    private val json = Json { ignoreUnknownKeys = true }
    private val folder get() = File(cacheDir, UPDATE_DIR)

    /** One download at a time: a second tap mustn't write over the first's file. */
    private val downloading = AtomicBoolean(false)

    private val _state = MutableStateFlow(offeredState())
    val state: StateFlow<UpdateState> = _state

    /** At launch: drops the APK of a version now installed, and asks again when the last answer is older than [CHECK_EVERY_MS]. Best effort. */
    suspend fun checkIfDue() {
        if (!enabled) return
        withContext(Dispatchers.IO) {
            folder.listFiles()?.filter { (it.name.removePrefix("mtg-scanner-").removeSuffix(".apk").toIntOrNull() ?: 0) <= installed }?.forEach { it.delete() }
        }
        if (System.currentTimeMillis() - prefs.getLong(CHECKED_AT, 0) < CHECK_EVERY_MS) return
        try {
            check()
        } catch (e: IOException) {
            Log.w(TAG, "Update check failed", e)
        } catch (e: SerializationException) {
            Log.w(TAG, "Update check failed", e)
        } catch (e: IllegalArgumentException) {
            // update.json that isn't one: SerializationException's kin.
            Log.w(TAG, "Update check failed", e)
        }
    }

    /**
     * The latest release when it is newer than this build, else null; throws when it can't be read.
     * Asked by the user ([byHand]): a release whose bar they hid shows again.
     */
    suspend fun check(byHand: Boolean = false): Release? {
        val latest = withContext(Dispatchers.IO) {
            http.newCall(Request.Builder().url(url).build()).execute().use { manifest ->
                if (!manifest.isSuccessful) throw IOException("Update check: HTTP ${manifest.code}")
                json.decodeFromString(Release.serializer(), manifest.body.string())
            }
        }
        prefs.edit {
            putLong(CHECKED_AT, System.currentTimeMillis())
            putString(LATEST, json.encodeToString(Release.serializer(), latest))
            if (byHand) remove(DISMISSED)
        }
        // A download under way, or one waiting for the installer, keeps its bar.
        if (!downloading.get() && _state.value !is UpdateState.Ready) _state.value = offeredState()
        return latest.takeIf { it.versionCode > installed }
    }

    /** The bar goes until a newer release than this one. */
    fun dismiss(release: Release) {
        prefs.edit { putInt(DISMISSED, release.versionCode) }
        _state.value = UpdateState.None
    }

    /**
     * Downloads the release's APK in the background and checks its size and SHA-256 (one already
     * here from an earlier tap is taken as it is, if it checks out); the state goes [UpdateState.Ready]
     * or back to [UpdateState.Available], failed. A tap while one runs does nothing.
     */
    fun download(release: Release) {
        if (!downloading.compareAndSet(false, true)) return
        _state.value = UpdateState.Downloading(release, 0)
        scope.launch {
            try {
                val apk = withContext(Dispatchers.IO) { fetch(release) }
                _state.value = if (apk != null) UpdateState.Ready(release, apk) else UpdateState.Available(release, failed = true)
            } finally {
                downloading.set(false)
            }
        }
    }

    /**
     * The release's APK in the cache, checked; null when that failed. A download cut short (the
     * app frozen in the background: the request times out) keeps what came and goes on from there
     * next time, as GitHub serves ranges.
     */
    private fun fetch(release: Release): File? {
        val target = File(folder, "mtg-scanner-${release.versionCode}.apk")
        return try {
            folder.mkdirs()
            if (target.isFile && matches(target, release)) return target
            // Another build's download is dead weight; this one's part is kept.
            folder.listFiles()?.filter { it != target }?.forEach { it.delete() }
            val have = if (release.size > 0 && target.isFile && target.length() < release.size) target.length() else 0L
            if (have == 0L) target.delete()
            val address = release.url.toHttpUrlOrNull()?.takeIf { it.isHttps } ?: throw IOException("Not an https address: ${release.url}")
            val request = Request.Builder().url(address).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
            http.newCall(request).execute().use { download ->
                if (!download.isSuccessful) throw IOException("APK download: HTTP ${download.code}")
                // 206: the rest of the file; 200: the server sent it whole.
                val append = have > 0 && download.code == 206
                var done = if (append) have else 0L
                download.body.byteStream().use { input ->
                    FileOutputStream(target, append).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            done += read
                            if (release.size > 0) _state.value = UpdateState.Downloading(release, (done * 100 / release.size).toInt().coerceIn(0, 100))
                        }
                    }
                }
            }
            if (!matches(target, release)) {
                target.delete()
                throw IOException("The download doesn't match the release's checksum")
            }
            target
        } catch (e: IOException) {
            Log.w(TAG, "Update download failed", e)
            null
        }
    }

    /** The installer was opened for the ready APK (or couldn't be): the bar offers it again. */
    fun handedOver() {
        _state.value = offeredState()
    }

    enum class InstallStart { LAUNCHED, NEEDS_PERMISSION, FAILED }

    /**
     * Android's installer for [apk], or the settings page where the user lets this app install
     * apps. [context] is a shown activity's: Android blocks starting either from the background.
     */
    fun install(context: Context, apk: File): InstallStart = try {
        if (!context.packageManager.canRequestPackageInstalls()) {
            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
            InstallStart.NEEDS_PERMISSION
        } else {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, APK_TYPE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            InstallStart.LAUNCHED
        }
    } catch (e: ActivityNotFoundException) {
        Log.w(TAG, "No installer or settings page", e)
        InstallStart.FAILED
    } catch (e: IllegalArgumentException) {
        // The file is outside the folders res/xml/update_paths.xml shares.
        Log.w(TAG, "APK not shareable", e)
        InstallStart.FAILED
    }

    private fun offeredState(): UpdateState = offered()?.let { UpdateState.Available(it) } ?: UpdateState.None

    /** The release last read, when newer than this build and not dismissed. */
    private fun offered(): Release? {
        val latest = prefs.getString(LATEST, null)?.let {
            try {
                json.decodeFromString(Release.serializer(), it)
            } catch (e: SerializationException) {
                null
            } catch (e: IllegalArgumentException) {
                null
            }
        } ?: return null
        return latest.takeIf { it.versionCode > installed && it.versionCode > prefs.getInt(DISMISSED, 0) }
    }

    private fun matches(file: File, release: Release): Boolean =
        (release.size <= 0 || file.length() == release.size) && sha256(file).equals(release.sha256, ignoreCase = true)

    private companion object {
        const val TAG = "Updater"
        const val CHECKED_AT = "checked_at"
        const val LATEST = "latest"
        const val DISMISSED = "dismissed"
        const val CHECK_EVERY_MS = 6 * 3_600_000L
        const val APK_TYPE = "application/vnd.android.package-archive"

        /** Under the cache dir; res/xml/update_paths.xml shares it with the installer. */
        const val UPDATE_DIR = "update"

        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
