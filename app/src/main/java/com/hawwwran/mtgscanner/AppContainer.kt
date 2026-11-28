package com.hawwwran.mtgscanner

import android.app.Application
import android.content.Context
import androidx.room.Room
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.svg.SvgDecoder
import com.hawwwran.mtgscanner.data.Backups
import com.hawwwran.mtgscanner.data.CardRulesRepository
import com.hawwwran.mtgscanner.data.DeckRepository
import com.hawwwran.mtgscanner.data.ExchangeRates
import com.hawwwran.mtgscanner.data.ForgeImport
import com.hawwwran.mtgscanner.data.PriceHistory
import com.hawwwran.mtgscanner.data.Pricing
import com.hawwwran.mtgscanner.data.ScanRepository
import com.hawwwran.mtgscanner.data.Settings
import com.hawwwran.mtgscanner.data.TcgplayerFoils
import com.hawwwran.mtgscanner.data.db.ScanDatabase
import com.hawwwran.mtgscanner.data.scryfall.CardCatalog
import com.hawwwran.mtgscanner.data.scryfall.ScryfallClient
import com.hawwwran.mtgscanner.recognition.CardRecognizer
import com.hawwwran.mtgscanner.recognition.LikelyCards
import com.hawwwran.mtgscanner.update.Updater
import com.hawwwran.mtgscanner.vision.CardCrops
import com.hawwwran.mtgscanner.vision.CardDbUpdater
import com.hawwwran.mtgscanner.vision.VisualDatabase
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import org.opencv.android.OpenCVLoader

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

    // The shared client's interceptor names it to Scryfall; these services are others.
    private val otherHttp: OkHttpClient = http.newBuilder().apply { interceptors().clear() }
        .addInterceptor { chain -> chain.proceed(chain.request().newBuilder().header("User-Agent", "MtgScanner/0.1").build()) }
        .build()

    val scryfall = ScryfallClient(http)
    val catalog = CardCatalog(scryfall, File(app.filesDir, "catalog"))
    val visual = VisualDatabase(File(app.filesDir, "carddb"), app.assets)
    val recognizer = CardRecognizer(catalog, scryfall, visual)
    val crops = CardCrops(visual, appScope)
    val likelyCards = LikelyCards(recognizer)

    private val db = Room.databaseBuilder(app, ScanDatabase::class.java, "scans.db")
        .addMigrations(
            ScanDatabase.MIGRATION_1_2, ScanDatabase.MIGRATION_2_3, ScanDatabase.MIGRATION_3_4, ScanDatabase.MIGRATION_4_5,
            ScanDatabase.MIGRATION_5_6, ScanDatabase.MIGRATION_6_7, ScanDatabase.MIGRATION_7_8, ScanDatabase.MIGRATION_8_9,
            ScanDatabase.MIGRATION_9_10, ScanDatabase.MIGRATION_10_11, ScanDatabase.MIGRATION_11_12, ScanDatabase.MIGRATION_12_13,
        )
        .build()
    private val photoDir = File(app.filesDir, "scans")
    private val tcgplayerFoils = TcgplayerFoils(otherHttp, scryfall::tcgplayerGroup)
    val priceHistory = PriceHistory(db)
    val scans = ScanRepository(db, photoDir, appScope, priceHistory, { catalog.tokenSets.value }, scryfall::freshCards, tcgplayerFoils::prices)
    val decks = DeckRepository(db, app.getSharedPreferences("decks", Context.MODE_PRIVATE), photoDir)
    val cardRules = CardRulesRepository(db, visual.file, visual::awaitInitialized)
    val settings = Settings(app.getSharedPreferences("settings", Context.MODE_PRIVATE))
    val rates = ExchangeRates(otherHttp, File(app.filesDir, "rates.json"))

    val backups = Backups(db, photoDir, app.contentResolver, decks, settings, scans, priceHistory)
    val updater = Updater(otherHttp, app.getSharedPreferences("update", Context.MODE_PRIVATE), app.cacheDir, BuildConfig.UPDATE_URL, BuildConfig.VERSION_CODE, appScope)
    val forgeImport = ForgeImport(app.contentResolver, scryfall, scans)

    /** How every price shows: the chosen currency, converted with the latest rates. */
    val pricing: StateFlow<Pricing> = combine(settings.money, rates.rates) { money, rates -> Pricing(money, rates) }
        .stateIn(appScope, SharingStarted.Eagerly, Pricing(settings.money.value, null))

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
        appScope.launch { rates.keepFresh() }
        appScope.launch { updater.checkIfDue() }
        // Tokens already in decks go to their Tokens part once the token sets are known.
        appScope.launch { catalog.tokenSets.collect { scans.sortTokens() } }
        appScope.launch { scans.backfillColorIdentity() }
        appScope.launch { decks.validateTarget() }
        appScope.launch {
            scans.purgeOldTrash()
            scans.sweepOrphanFiles()
        }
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
