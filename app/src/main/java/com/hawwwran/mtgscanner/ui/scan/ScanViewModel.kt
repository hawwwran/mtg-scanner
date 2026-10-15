package com.hawwwran.mtgscanner.ui.scan

import android.app.Application
import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.common.InputImage
import com.hawwwran.mtgscanner.MtgScannerApp
import com.hawwwran.mtgscanner.data.ScanSource
import com.hawwwran.mtgscanner.data.UpgradeResult
import com.hawwwran.mtgscanner.data.methodEnum
import com.hawwwran.mtgscanner.data.db.ScanEntity
import com.hawwwran.mtgscanner.data.decodeForScan
import com.hawwwran.mtgscanner.data.isIoOrDbFailure
import com.hawwwran.mtgscanner.recognition.DetailsPool
import com.hawwwran.mtgscanner.recognition.FrameReading
import com.hawwwran.mtgscanner.recognition.Method
import com.hawwwran.mtgscanner.recognition.Observation
import com.hawwwran.mtgscanner.recognition.RepeatGuard
import com.hawwwran.mtgscanner.recognition.Resolution
import com.hawwwran.mtgscanner.recognition.ScanVoter
import com.hawwwran.mtgscanner.recognition.StarLine
import com.hawwwran.mtgscanner.recognition.StarTracker
import com.hawwwran.mtgscanner.ui.formatEur
import com.hawwwran.mtgscanner.ui.formatUsd
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

data class LastAdded(val id: Long, val title: String, val detail: String)

data class ScanUiState(
    val catalogReady: Boolean = false,
    /** What the camera reads right now, e.g. "WHO #311 · Sungrass Prairie". */
    val liveReading: String = "",
    val paused: Boolean = false,
    val torch: Boolean = false,
    val zoom: Float = 1f,
    val lastAdded: LastAdded? = null,
    val scanCount: Int = 0,
    val galleryBusy: Boolean = false,
    /** OCR + matching time of the last camera frame; shown so slow devices are obvious. */
    val frameMs: Long = 0,
    /** Entries in the image-hash database; null = not installed (text recognition only). */
    val imageDbSize: Int? = null,
)

sealed interface ScanEvent {
    data object Added : ScanEvent

    /** An earlier add of the same physical card got its exact printing; not a new card. */
    data object Upgraded : ScanEvent
    data class OpenScan(val id: Long) : ScanEvent
    data class Message(val text: String) : ScanEvent
}

class ScanViewModel(app: Application) : AndroidViewModel(app) {

    private val container = (app as MtgScannerApp).container
    private val recognizer = container.recognizer
    private val scans = container.scans

    private val _state = MutableStateFlow(ScanUiState())
    val state: StateFlow<ScanUiState> = _state

    private val _events = MutableSharedFlow<ScanEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<ScanEvent> = _events

    private val voter = ScanVoter()
    private val repeatGuard = RepeatGuard()
    private val detailsPool = DetailsPool()
    private val stars = StarTracker()
    private val addLock = Mutex()
    val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    // An OCR task still in flight when the screen closes completes after onCleared shut the
    // executor down; run its callback inline then, so the frame still gets closed.
    private val callbackExecutor = Executor { command ->
        try {
            analysisExecutor.execute(command)
        } catch (e: RejectedExecutionException) {
            command.run()
        }
    }
    val analyzer = CardAnalyzer(recognizer, voter, callbackExecutor, ::onFrame, ::onAccepted)

    init {
        viewModelScope.launch {
            container.catalog.catalog.collect { cat -> _state.update { it.copy(catalogReady = cat != null) } }
        }
        viewModelScope.launch {
            container.visual.index.collect { index -> _state.update { it.copy(imageDbSize = index?.size) } }
        }
        viewModelScope.launch {
            scans.observeAll().collect { list -> _state.update { it.copy(scanCount = list.size) } }
        }
    }

    fun togglePause() {
        val paused = !_state.value.paused
        analyzer.enabled = !paused && holders.isEmpty()
        _state.update { it.copy(paused = paused, liveReading = "") }
    }

    /** Who holds scanning: while the user picks something (a deck, a printing), no card is added. Main thread only. */
    private val holders = mutableSetOf<String>()

    fun holdScanning(holder: String, hold: Boolean) {
        if (hold) holders += holder else holders -= holder
        analyzer.enabled = !_state.value.paused && holders.isEmpty()
    }

    fun toggleTorch() = _state.update { it.copy(torch = !it.torch) }

    fun toggleZoom() = _state.update { it.copy(zoom = if (it.zoom > 1f) 1f else 2f) }

    fun scanFromGallery(uri: Uri) {
        if (_state.value.galleryBusy) return
        _state.update { it.copy(galleryBusy = true) }
        val deckId = container.decks.target.value
        viewModelScope.launch {
            try {
                val resolver = getApplication<Application>().contentResolver
                val bitmap = withContext(Dispatchers.IO) { decodeForScan(ImageDecoder.createSource(resolver, uri)) }
                val reading = recognizer.read(InputImage.fromBitmap(bitmap, 0))
                Log.d(TAG, "Gallery OCR:\n${reading.ocrText}")
                when (val result = recognizer.resolve(reading, photo = bitmap)) {
                    is Resolution.Found -> {
                        val id = scans.add(result, reading, bitmap, ScanSource.GALLERY, deckId = deckId)
                        _events.emit(ScanEvent.OpenScan(id))
                    }
                    is Resolution.NotFound -> _events.emit(ScanEvent.Message(result.reason))
                }
            } catch (e: Exception) {
                if (!e.isScanFailure()) throw e
                Log.w(TAG, "Gallery scan failed", e)
                _events.emit(ScanEvent.Message("Scan failed: ${e.message}"))
            } finally {
                _state.update { it.copy(galleryBusy = false) }
            }
        }
    }

    private fun onFrame(reading: FrameReading, elapsedMs: Long) {
        val epoch = voter.presenceEpoch
        detailsPool.add(reading, epoch)
        reading.collector?.starLine?.let { noteStar(it, epoch) }
        _state.update { it.copy(liveReading = describe(reading), frameMs = elapsedMs) }
    }

    private fun noteStar(line: StarLine, epoch: Int) {
        stars.read(line, epoch).forEach { addStarLines(it, setOf(line)) }
    }

    /** On the app's scope: the line is handed over once, and leaving the scanner mustn't drop it. */
    private fun addStarLines(id: Long, lines: Set<StarLine>) {
        container.appScope.launch {
            try {
                scans.addStarLines(id, lines)
            } catch (e: SQLiteException) {
                Log.w(TAG, "Couldn't note the foil star of scan $id", e)
            }
        }
    }

    private fun onAccepted(reading: FrameReading, obs: Observation, frame: Bitmap) {
        val epoch = voter.presenceEpoch
        // Read now, on the analyzer thread: once this card has left, the pool is the next one's.
        val hints = obs.name?.let { detailsPool.hintsFor(it, epoch) }
        // Now: a slow lookup can outlast the two presences the tracker keeps.
        val starLines = stars.linesOf(epoch)
        // The deck it was accepted into, not whatever the user picks while it resolves.
        val deckId = container.decks.target.value
        viewModelScope.launch {
            // A failed card stays accepted in the voter, so it isn't retried every frame while
            // in view; taking it out of view and back retries.
            try {
                when (val result = recognizer.resolve(reading, hints, frame)) {
                    is Resolution.NotFound -> _events.emit(ScanEvent.Message(result.reason))
                    is Resolution.Found -> {
                        val card = result.card
                        voter.resolved(obs, card.name)
                        // Read inside the card's outline when another card was in view: a scan of
                        // this presence (a Skip below) gets it like any frame's.
                        result.starLine?.let { noteStar(it, epoch) }
                        val lines = starLines + stars.linesOf(epoch) + setOfNotNull(result.starLine)
                        // Locked so two resolutions finishing together can't both decide "Add"
                        // before either is recorded.
                        val (id, upgraded, missedStars) = addLock.withLock {
                            val decision = repeatGuard.decide(card.id, card.name, result.method, epoch)
                            if (decision == RepeatGuard.Decision.Skip) return@launch
                            // The user picked exactly this printing by hand meanwhile: a re-read of it is no second card.
                            if (decision == RepeatGuard.Decision.Add &&
                                repeatGuard.previous(card.name, epoch)?.let { scans.pickedByHand(it) } == card.id
                            ) {
                                return@launch
                            }
                            val upgradeOf = (decision as? RepeatGuard.Decision.Upgrade)?.scanId
                            val upgrade = upgradeOf?.let { scans.upgrade(it, result, reading, lines) }
                            // The user's own pick of the printing stands; nothing changed to announce.
                            if (upgrade == UpgradeResult.KEPT_BY_HAND) return@launch
                            val upgradedId = upgradeOf?.takeIf { upgrade == UpgradeResult.UPGRADED }
                            val id = upgradedId ?: scans.add(result, reading, frame, ScanSource.CAMERA, lines, deckId)
                            repeatGuard.recorded(id, card.id, card.name, result.method, epoch)
                            val missed = stars.follow(id, lines, epoch)
                            Triple(id, upgradedId != null, missed)
                        }
                        if (missedStars.isNotEmpty()) addStarLines(id, missedStars)
                        val verb = if (upgraded) "Updated" else "Added"
                        showLastAdded(id, "$verb: ${card.name}")
                        _events.emit(if (upgraded) ScanEvent.Upgraded else ScanEvent.Added)
                    }
                }
            } catch (e: Exception) {
                if (!e.isScanFailure()) throw e
                Log.w(TAG, "Resolving ${obs.collectorKey ?: obs.name} failed", e)
                _events.emit(ScanEvent.Message("Lookup failed (${e.message}). Show the card again to retry."))
            }
        }
    }

    private var lastAddedWatch: Job? = null

    /** Follows the scan, so a printing changed on its detail screen shows here too. */
    private fun showLastAdded(id: Long, title: String) {
        lastAddedWatch?.cancel()
        lastAddedWatch = viewModelScope.launch {
            scans.observe(id).collect { scan ->
                _state.update { it.copy(lastAdded = scan?.let { s -> LastAdded(id, title, summary(s)) }) }
            }
        }
    }

    private fun summary(scan: ScanEntity): String {
        val method = scan.methodEnum
        val price = scan.priceEurOwned?.let(::formatEur) ?: scan.priceUsdOwned?.let(::formatUsd) ?: "no price"
        val printing = "${scan.setCode.uppercase()} #${scan.collectorNumber}" + when {
            method?.byHand == true -> " (chosen by hand)"
            method?.exactPrinting == true -> ""
            method?.byPicture == true -> " (matched by picture)"
            else -> " (printing unverified)"
        }
        return listOfNotNull(printing, scan.finish.tag, price).joinToString(" · ")
    }

    private fun describe(reading: FrameReading): String = listOfNotNull(
        reading.collector?.let { c ->
            listOfNotNull(c.setCode.uppercase(), c.collectorNumber?.let { "#$it" }, c.lang?.uppercase()).joinToString(" ")
        },
        reading.name?.name,
    ).joinToString(" · ")

    override fun onCleared() {
        analyzer.enabled = false
        analysisExecutor.shutdown()
    }

    private companion object {
        const val TAG = "ScanViewModel"
    }
}

/** Failures a scan can hit at runtime; they become a message instead of crashing the scanner. */
private fun Exception.isScanFailure() = isIoOrDbFailure() || this is MlKitException
