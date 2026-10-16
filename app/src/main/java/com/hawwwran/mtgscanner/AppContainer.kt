package com.hawwwran.mtgscanner

import android.app.Application
import android.content.Context
import androidx.room.Room
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.svg.SvgDecoder
import com.hawwwran.mtgscanner.data.DeckRepository
import com.hawwwran.mtgscanner.data.ScanRepository
import com.hawwwran.mtgscanner.data.db.ScanDatabase
import com.hawwwran.mtgscanner.data.scryfall.CardCatalog
import com.hawwwran.mtgscanner.data.scryfall.ScryfallClient
import com.hawwwran.mtgscanner.recognition.CardRecognizer
import com.hawwwran.mtgscanner.recognition.LikelyCards
import com.hawwwran.mtgscanner.vision.CardCrops
import com.hawwwran.mtgscanner.vision.CardDbUpdater
import com.hawwwran.mtgscanner.vision.VisualDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import org.opencv.android.OpenCVLoader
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
    val visual = VisualDatabase(File(app.filesDir, "carddb"), app.assets)
    val recognizer = CardRecognizer(catalog, scryfall, visual)
    val crops = CardCrops(visual, appScope)
    val likelyCards = LikelyCards(recognizer)

    private val db = Room.databaseBuilder(app, ScanDatabase::class.java, "scans.db")
        .addMigrations(ScanDatabase.MIGRATION_1_2, ScanDatabase.MIGRATION_2_3)
        // In development the scans are disposable (the user's call, until they keep real data):
        // a schema change without a migration wipes them instead of crashing.
        .fallbackToDestructiveMigration(dropAllTables = true)
        .build()
    val scans = ScanRepository(db, File(app.filesDir, "scans"), appScope, scryfall::freshCards)
    val decks = DeckRepository(db, app.getSharedPreferences("decks", Context.MODE_PRIVATE))

    init {
        check(OpenCVLoader.initLocal()) { "OpenCV native library failed to load" }
        SingletonImageLoader.setSafe { context ->
            ImageLoader.Builder(context)
                .components {
                    add(OkHttpNetworkFetcherFactory(callFactory = { http }))
                    add(SvgDecoder.Factory()) // set symbols
                }
                .build()
        }
        appScope.launch { catalog.keepFresh() }
        appScope.launch { scans.backfillColorIdentity() }
        appScope.launch { decks.validateTarget() }
        appScope.launch { scans.sweepOrphanFiles() }
        appScope.launch {
            visual.initialize()
            CardDbUpdater(http, visual, BuildConfig.CARDDB_URL).update()
        }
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
