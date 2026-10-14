package com.hawwwran.mtgscanner

import android.app.Application
import androidx.room.Room
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.hawwwran.mtgscanner.data.ScanRepository
import com.hawwwran.mtgscanner.data.db.ScanDatabase
import com.hawwwran.mtgscanner.data.scryfall.CardCatalog
import com.hawwwran.mtgscanner.data.scryfall.ScryfallClient
import com.hawwwran.mtgscanner.recognition.CardRecognizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/** Hand-wired singletons; the app is small enough not to need a DI framework. */
class AppContainer(app: Application) {
    val appScope = CoroutineScope(SupervisorJob())

    // Scryfall asks every client, image CDN included, to identify itself.
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().header("User-Agent", ScryfallClient.USER_AGENT).build())
        }
        .build()

    val scryfall = ScryfallClient(http)
    val catalog = CardCatalog(scryfall, File(app.filesDir, "catalog"))
    val recognizer = CardRecognizer(catalog, scryfall)

    private val db = Room.databaseBuilder(app, ScanDatabase::class.java, "scans.db").build()
    val scans = ScanRepository(db.scans(), File(app.filesDir, "scans"))

    init {
        SingletonImageLoader.setSafe { context ->
            ImageLoader.Builder(context)
                .components { add(OkHttpNetworkFetcherFactory(callFactory = { http })) }
                .build()
        }
        appScope.launch { catalog.keepFresh() }
    }
}

class MtgScannerApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
