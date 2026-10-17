package com.hawwwran.mtgscanner.ui.scan

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.common.InputImage
import com.hawwwran.mtgscanner.MtgScannerApp
import com.hawwwran.mtgscanner.data.Destination
import com.hawwwran.mtgscanner.data.Localized
import com.hawwwran.mtgscanner.data.ScanSource
import com.hawwwran.mtgscanner.data.UpgradeResult
import com.hawwwran.mtgscanner.data.db.ScanEntity
import com.hawwwran.mtgscanner.data.decodeForScan
import com.hawwwran.mtgscanner.data.isIoOrDbFailure
import com.hawwwran.mtgscanner.data.methodEnum
import com.hawwwran.mtgscanner.data.scryfall.ScryfallCard
import com.hawwwran.mtgscanner.recognition.CardChoice
import com.hawwwran.mtgscanner.recognition.CardInView
import com.hawwwran.mtgscanner.recognition.DetailsPool
import com.hawwwran.mtgscanner.recognition.FrameReading
import com.hawwwran.mtgscanner.recognition.Method
import com.hawwwran.mtgscanner.recognition.NameMatch
import com.hawwwran.mtgscanner.recognition.Observation
import com.hawwwran.mtgscanner.recognition.OcrLine
import com.hawwwran.mtgscanner.recognition.RepeatGuard
import com.hawwwran.mtgscanner.recognition.Resolution
import com.hawwwran.mtgscanner.recognition.ScanVoter
import com.hawwwran.mtgscanner.recognition.StallWatch
import com.hawwwran.mtgscanner.recognition.StarLine
import com.hawwwran.mtgscanner.recognition.StarTracker
import com.hawwwran.mtgscanner.ui.printing.localized
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

data class ScanUiState(
    val catalogReady: Boolean = false,
    /** What the camera reads right now, e.g. "WHO #311 · Sungrass Prairie". */
    val liveReading: String = "",
    val paused: Boolean = false,
    val torch: Boolean = false,
    val zoom: Float = 1f,
    /**
     * The target deck's newest scans, oldest first, as stored now (edits show at once): the
     * toolbar shows the last and swipes back through the others.
     */
    val recent: List<ScanEntity> = emptyList(),
    /** Frames are being read: not paused by the user, nothing holding the scanner. */
    val running: Boolean = true,
    /** A toolbar delete that can still be undone. */
    val undo: UndoOffer? = null,
    /** A card in view the scanner couldn't identify; shown instead of the toolbar until picked, dismissed or replaced. */
    val unidentified: Unidentified? = null,
    /** Cards in the deck the scanner adds to. */
    val targetCount: Int = 0,
    val galleryBusy: Boolean = false,
    /** OCR + matching time of the last camera frame; shown so slow devices are obvious. */
    val frameMs: Long = 0,
    /** Entries in the image-hash database; null = not installed (text recognition only). */
    val imageDbSize: Int? = null,
)

data class UndoOffer(val scan: ScanEntity, val token: Long)

/** The likeliest cards for a card the scanner couldn't identify, and the frame it was seen in ([crop]: the card cut out of it). */
class Unidentified(val token: Long, val cards: List<CardChoice>, val frame: Bitmap, val crop: Bitmap?)

sealed interface ScanEvent {
    data object Added : ScanEvent

    /** An earlier add of the same physical card got its exact printing; not a new card. */
    data object Upgraded : ScanEvent
    data class OpenScan(val id: Long) : ScanEvent
    data class Message(val text: String) : ScanEvent
}

@OptIn(ExperimentalCoroutinesApi::class) // flatMapLatest
class ScanViewModel(app: Application) : AndroidViewModel(app) {

    private val container = (app as MtgScannerApp).container
    private val recognizer = container.recognizer
    private val scans = container.scans

    private val prefs = app.getSharedPreferences(SCANNER_PREFS, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(ScanUiState(zoom = cameraZoom(app)))
    val state: StateFlow<ScanUiState> = _state

    private val _events = MutableSharedFlow<ScanEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<ScanEvent> = _events

    private val voter = ScanVoter()
    private val repeatGuard = RepeatGuard()
    private val detailsPool = DetailsPool()
    private val stars = StarTracker()
    private val stall = StallWatch()

    // Before init: its launch of carryOver() runs at once (Main.immediate).
    private val cardInView = CardInView(PrefsCardStore(prefs))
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
    val analyzer = CardAnalyzer(recognizer, voter, stall, callbackExecutor, ::onFrame, ::onAccepted, ::onStalled)

    init {
        viewModelScope.launch {
            container.catalog.catalog.collect { cat -> _state.update { it.copy(catalogReady = cat != null) } }
        }
        viewModelScope.launch {
            container.visual.index.collect { index -> _state.update { it.copy(imageDbSize = index?.size) } }
        }
        viewModelScope.launch {
            container.decks.target.flatMapLatest { container.decks.observeCount(it) }
                .collect { n -> _state.update { it.copy(targetCount = n) } }
        }
        viewModelScope.launch {
            container.decks.target.flatMapLatest { container.decks.observeNewest(it, RECENT_SCANS) }
                .distinctUntilChanged()
                .collect { list -> _state.update { it.copy(recent = list) } }
        }
        carryOver()
    }

    fun togglePause() {
        val paused = !_state.value.paused
        setScanning(!paused && holders.isEmpty())
        // The card under the camera may be another one by the time scanning goes on.
        stall.reset()
        _state.update { it.copy(paused = paused, liveReading = "") }
    }

    /** Who holds scanning: while the user picks something (a deck, a printing), no card is added. Main thread only. */
    private val holders = mutableSetOf<String>()

    fun holdScanning(holder: String, hold: Boolean) {
        if (hold) holders += holder else holders -= holder
        val enabled = !_state.value.paused && holders.isEmpty()
        // The card the picker was opened over is still under the camera, not a new copy.
        if (enabled && !analyzer.enabled) {
            val now = SystemClock.elapsedRealtime()
            voter.resumed(now)
            stall.resumed(now)
        }
        setScanning(enabled)
    }

    private fun setScanning(enabled: Boolean) {
        analyzer.enabled = enabled
        _state.update { it.copy(running = enabled) }
    }

    /**
     * A fresh start knows nothing of the card under the camera, and added it again: the scan
     * whose card the last run still saw is taken as the card in view (first presence), as if
     * added in this run. Lifting the card and putting it back adds a copy.
     */
    private fun carryOver() {
        val scan = cardInView.carried() ?: return
        val method = Method.entries.firstOrNull { it.name == scan.method } ?: return
        if (voter.presenceEpoch != 0) return
        repeatGuard.recordedEarlier(scan.id, scan.cardId, scan.name, method)
        if (scan.deleted) repeatGuard.deleted(scan.id, scan.name)
        cardInView.added(scan, epoch = 0)
        // Deleted elsewhere since (the deck screen, its deck, an import replacing everything): as
        // deleted here, its card stays out until it leaves.
        if (!scan.deleted) {
            viewModelScope.launch {
                if (scans.get(scan.id) == null) {
                    addLock.withLock { repeatGuard.deleted(scan.id, scan.name) }
                    cardInView.deleted(scan.id, scan.cardId, scan.name)
                }
            }
        }
    }

    /** When the scanner screen last went; null while it is shown. Main thread only. */
    private var hiddenAt: Long? = null

    /**
     * The scanner screen is back. After a short look elsewhere (the deck, a card) the card under
     * the camera is still the one scanned; after longer it may be another copy of it.
     */
    fun shown() {
        // The photo screen may have changed it meanwhile.
        _state.update { it.copy(zoom = cameraZoom(getApplication())) }
        val now = SystemClock.elapsedRealtime()
        val away = hiddenAt?.let { now - it }
        hiddenAt = null
        if (away != null && away > SAME_CARD_AWAY_MS) {
            voter.forget()
            stall.reset()
        } else {
            voter.resumed(now)
            stall.resumed(now)
        }
    }

    /** The scanner screen went: whatever held scanning went with it. */
    fun hidden() {
        hiddenAt = SystemClock.elapsedRealtime()
        holders.clear()
        setScanning(!_state.value.paused)
    }

    fun toggleTorch() = _state.update { it.copy(torch = !it.torch) }

    fun toggleZoom() {
        val zoom = nextZoom(_state.value.zoom)
        setCameraZoom(getApplication(), zoom)
        _state.update { it.copy(zoom = zoom) }
    }

    fun scanFromGallery(uri: Uri) {
        if (_state.value.galleryBusy) return
        _state.update { it.copy(galleryBusy = true) }
        val into = container.decks.destination()
        viewModelScope.launch {
            try {
                val resolver = getApplication<Application>().contentResolver
                val bitmap = withContext(Dispatchers.IO) { decodeForScan(ImageDecoder.createSource(resolver, uri)) }
                val reading = recognizer.read(InputImage.fromBitmap(bitmap, 0))
                Log.d(TAG, "Gallery OCR:\n${reading.ocrText}")
                when (val result = recognizer.resolve(reading, photo = bitmap)) {
                    is Resolution.Found -> {
                        val (found, shown) = result.inEnglish()
                        val id = scans.add(found, reading, bitmap, ScanSource.GALLERY, deckId = into.deckId, board = into.board, shown = shown)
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
        cardInView.frame(voter.identified(SystemClock.elapsedRealtime()), epoch)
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
        val into = container.decks.destination()
        viewModelScope.launch {
            // A failed card stays accepted in the voter, so it isn't retried every frame while
            // in view; taking it out of view and back retries.
            try {
                when (val result = recognizer.resolve(reading, hints, frame)) {
                    is Resolution.NotFound -> onNotFound(reading, obs, frame, into, epoch, result.reason)
                    is Resolution.Found -> {
                        val (found, shown) = result.inEnglish()
                        val card = found.card
                        voter.resolved(obs, card.name, card.set)
                        // Read inside the card's outline when another card was in view: a scan of
                        // this presence (a Skip below) gets it like any frame's.
                        found.starLine?.let { noteStar(it, epoch) }
                        val lines = starLines + stars.linesOf(epoch) + setOfNotNull(found.starLine)
                        // Before the lock: it may take a picture match.
                        val copyOf = anotherCopyOf(card, found.method, epoch, frame)
                        // Locked so two resolutions finishing together can't both decide "Add"
                        // before either is recorded.
                        val (id, upgraded, missedStars) = addLock.withLock {
                            val decided = repeatGuard.decide(card.id, card.name, found.method, epoch)
                            val decision = if (copyOf != null && decided == RepeatGuard.Decision.Upgrade(copyOf)) RepeatGuard.Decision.Add else decided
                            Log.d(TAG, "$obs is ${card.set}/${card.collectorNumber} ${card.name} (${shown.lang}) via ${found.method} (epoch $epoch): $decision")
                            if (decision == RepeatGuard.Decision.Skip) return@launch
                            if (decision == RepeatGuard.Decision.Add && correctedTo(card, epoch)) return@launch
                            val upgradeOf = (decision as? RepeatGuard.Decision.Upgrade)?.scanId
                            val upgrade = upgradeOf?.let { scans.upgrade(it, found, reading, lines, keptLanguage(it, reading, shown)) }
                            // The user's own pick of the printing stands; nothing changed to announce.
                            if (upgrade == UpgradeResult.KEPT_BY_HAND) return@launch
                            val upgradedId = upgradeOf?.takeIf { upgrade == UpgradeResult.UPGRADED }
                            val id = upgradedId ?: scans.add(found, reading, frame, ScanSource.CAMERA, lines, into.deckId, board = into.board, shown = shown)
                            repeatGuard.recorded(id, card.id, card.name, found.method, epoch)
                            cardInView.added(CardInView.Scan(id, card.id, card.name, found.method.name), epoch)
                            val missed = stars.follow(id, lines, epoch)
                            Triple(id, upgradedId != null, missed)
                        }
                        if (missedStars.isNotEmpty()) addStarLines(id, missedStars)
                        // An upgrade keeps its photo: frames of a better read are often close-ups.
                        if (!upgraded) photoWhenSettled(id, epoch)
                        showAdded()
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

    /**
     * The scan this read would upgrade, when [card] is rather another copy of its card
     * ([RepeatGuard.isAnotherCopy]); null to go by the guard's decision.
     */
    private suspend fun anotherCopyOf(card: ScryfallCard, method: Method, epoch: Int, frame: Bitmap): Long? {
        val upgrade = repeatGuard.decide(card.id, card.name, method, epoch) as? RepeatGuard.Decision.Upgrade ?: return null
        val earlier = scans.get(upgrade.scanId) ?: return null
        if (earlier.scryfallId == card.id) return null
        val earlierMethod = earlier.methodEnum ?: return null
        if (!earlierMethod.exactPrinting && !earlierMethod.byPicture) return null // a guess: corrected, no picture needed
        val before = earlier.setCode to earlier.collectorNumber
        val now = card.set to card.collectorNumber
        // The frame first: when it doesn't show other art, the earlier photo needn't be looked at.
        val frameGap = recognizer.pictureGap(frame, card.name, from = before, to = now)
        val photoGap = if (frameGap != null && frameGap > RepeatGuard.OTHER_ART_BITS) {
            val photo = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(earlier.photoPath) }
            photo?.let { recognizer.pictureGap(it, card.name, from = now, to = before) }
        } else {
            null
        }
        val copy = RepeatGuard.isAnotherCopy(earlierMethod, photoGap, frameGap)
        Log.d(TAG, "${now.first}/${now.second} after ${before.first}/${before.second} via $earlierMethod (frame $frameGap, " +
            "earlier photo $photoGap bits): ${if (copy) "another copy" else "a correction"}")
        return upgrade.scanId.takeIf { copy }
    }

    /**
     * The scan last added for the card in view was corrected by hand to [card]: picked as this
     * printing, or as this card in place of the one recognised. A re-read of it is no second card.
     */
    private suspend fun correctedTo(card: ScryfallCard, epoch: Int): Boolean {
        val (scanId, addedAs) = repeatGuard.last(epoch) ?: return false
        val scan = scans.pickedByHand(scanId) ?: return false
        return scan.scryfallId == card.id || (scan.name == card.name && addedAs != card.name)
    }

    /**
     * The match as a scan keeps it ([Localized]): a card read in another language is the English
     * printing (the only one Scryfall prices), with its language and picture kept apart.
     */
    private suspend fun Resolution.Found.inEnglish(): Pair<Resolution.Found, Localized> {
        val shown = container.scryfall.localized(card, card.lang)
        return copy(card = shown.card) to shown
    }

    /**
     * An upgrade from a frame that read no language (no bottom line, or one without it) keeps the
     * scan's: the user may have set it by hand.
     */
    private suspend fun keptLanguage(scanId: Long, reading: FrameReading, shown: Localized): Localized {
        if (reading.collector?.lang != null || shown.lang != "en") return shown
        val lang = scans.get(scanId)?.lang ?: return shown
        return if (lang == shown.lang) shown else container.scryfall.localized(shown.card, lang)
    }

    /** Where an unidentified card came from, to tell whether it is still in view when the user picks. */
    private sealed interface Origin {
        /** Text in view and no card accepted ([StallWatch]). */
        data class Stalled(val presence: Int) : Origin

        /** The voter accepted it and no lookup found a card. */
        data class NotFound(val obs: Observation, val epoch: Int) : Origin
    }

    /** What a pick for the shown [Unidentified] needs besides the cards. Main thread only. */
    private class Unresolved(val token: Long, val reading: FrameReading, val frame: Bitmap, val into: Destination, val origin: Origin)

    private var unresolved: Unresolved? = null
    private var unresolvedTokens = 0L

    /** Adds and upgrades shown so far: likely cards worked out meanwhile mustn't cover a newer add. Main thread only. */
    private var shownAdds = 0

    /** The voter epoch likely cards were last offered in for a card no lookup found. Main thread only. */
    private var notFoundOfferEpoch = -1

    /**
     * Likely cards for an accepted card no lookup found, once while it stays in view: a number
     * misread differently each time wins vote after vote, and a dismissed bar mustn't come back.
     */
    private suspend fun onNotFound(reading: FrameReading, obs: Observation, frame: Bitmap, into: Destination, epoch: Int, reason: String) {
        if (notFoundOfferEpoch == epoch) {
            _events.emit(ScanEvent.Message(reason))
            return
        }
        notFoundOfferEpoch = epoch
        // A title voted on over several frames, which this frame may not have read.
        val voted = obs.name?.takeIf { it != reading.name?.name }?.let { NameMatch(it, 1.0, OcrLine(it, null)) }
        offerLikelyCards(reading, frame, into, listOfNotNull(voted), Origin.NotFound(obs, epoch), reason)
    }

    /** On the analyzer thread, right after the watch fired, so the presence and titles are this card's. */
    private fun onStalled(reading: FrameReading, frame: Bitmap) {
        val origin = Origin.Stalled(stall.presence)
        val titles = stall.titles()
        val into = container.decks.destination()
        viewModelScope.launch { offerLikelyCards(reading, frame, into, titles, origin, "Can't identify this card") }
    }

    /** The likeliest cards for a card the scanner couldn't identify, offered in the bar; without any, [reason] says so. */
    private suspend fun offerLikelyCards(
        reading: FrameReading,
        frame: Bitmap,
        into: Destination,
        titles: List<NameMatch>,
        origin: Origin,
        reason: String,
    ) {
        val adds = shownAdds
        val choices = try {
            recognizer.alternatives(frame, reading, titles = titles, withCrop = true)
        } catch (e: Exception) {
            if (!e.isScanFailure()) throw e
            Log.w(TAG, "Likely cards failed", e)
            _events.emit(ScanEvent.Message("$reason (no likely cards: ${e.message})"))
            return
        }
        // The card was identified after all, or the next one was: that add's toolbar stands. Paused
        // or held meanwhile: the user turned to something else (fixing an earlier scan).
        if (shownAdds != adds || !_state.value.running) return
        if (choices.cards.isEmpty()) {
            _events.emit(ScanEvent.Message(reason))
            return
        }
        val token = ++unresolvedTokens
        unresolved = Unresolved(token, reading, frame, into, origin)
        _state.update { it.copy(unidentified = Unidentified(token, choices.cards, frame, choices.crop)) }
    }

    /**
     * The user picked [card] for the unidentified card: added like a scan, with the frame as its
     * photo. If the card is still in view, the voter and the repeat guard take it as identified,
     * so it isn't added again.
     */
    fun pickUnidentified(token: Long, card: ScryfallCard) {
        val u = unresolved?.takeIf { it.token == token } ?: return
        clearUnidentified()
        viewModelScope.launch {
            try {
                // In the language the bottom line was read in, priced as the English printing.
                val shown = container.scryfall.localized(card, u.reading.collector?.lang ?: card.lang)
                val printing = shown.card
                val nameAgrees = u.reading.name?.let { printing.isNamed(it.name) }
                val id = addLock.withLock {
                    val inView = when (val o = u.origin) {
                        is Origin.Stalled -> stall.isCurrent(o.presence)
                        is Origin.NotFound -> voter.presenceEpoch == o.epoch
                    }
                    val epoch = voter.presenceEpoch
                    val lines = if (inView) stars.linesOf(epoch) else emptySet()
                    val found = Resolution.Found(printing, Method.MANUAL, nameAgrees)
                    val id = scans.add(found, u.reading, u.frame, ScanSource.CAMERA, lines, u.into.deckId, PICKED_NOTE, u.into.board, shown)
                    if (inView) {
                        when (val o = u.origin) {
                            is Origin.Stalled -> voter.adopt(printing.name, printing.set, SystemClock.elapsedRealtime())
                            is Origin.NotFound -> voter.resolved(o.obs, printing.name, printing.set)
                        }
                        repeatGuard.recorded(id, printing.id, printing.name, Method.MANUAL, epoch)
                        cardInView.added(CardInView.Scan(id, printing.id, printing.name, Method.MANUAL.name), epoch)
                        stars.follow(id, lines, epoch).takeIf { it.isNotEmpty() }?.let { addStarLines(id, it) }
                        // The stalled frame is from before the user looked at the bar: the card may sit better now.
                        photoWhenSettled(id, epoch)
                    }
                    id
                }
                showAdded()
                _events.emit(ScanEvent.Added)
            } catch (e: Exception) {
                if (!e.isScanFailure()) throw e
                Log.w(TAG, "Adding the picked ${card.name} failed", e)
                _events.emit(ScanEvent.Message("Couldn't add ${card.name}: ${e.message}"))
            }
        }
    }

    /** None of the likely cards is right: the bar goes, and isn't offered again while the card stays. */
    fun dismissUnidentified(token: Long) {
        if (unresolved?.token == token) clearUnidentified()
    }

    private fun clearUnidentified() {
        unresolved = null
        _state.update { it.copy(unidentified = null) }
    }

    /** The scan's photo taken again from the next frame still showing its card: settled by now. */
    private fun photoWhenSettled(id: Long, epoch: Int) {
        analyzer.requestPhoto(epoch) { frame ->
            container.appScope.launch {
                try {
                    scans.replacePhoto(id, frame)
                } catch (e: Exception) {
                    if (!e.isIoOrDbFailure()) throw e
                    // The first photo stays: it shows the card too, only less settled.
                    Log.w(TAG, "Settled photo of scan $id not saved", e)
                }
            }
        }
    }

    /** A scan was added or upgraded: it shows in the toolbar (through [ScanUiState.recent]) instead of the unidentified bar. */
    private fun showAdded() {
        shownAdds++
        clearUnidentified()
    }

    /** The newest toolbar delete, undoable until [timer] runs out. Main thread only. */
    private class PendingDelete(val scan: ScanEntity, val token: Long, val timer: Job)

    private var pendingDelete: PendingDelete? = null
    private var deleteTokens = 0L

    /**
     * A false match: the scan goes to Recently deleted at once, with an Undo offer for a moment
     * (the bin restores it later). Only the newest delete is offered; a newer one ends the older offer.
     */
    fun deleteScan(id: Long) {
        viewModelScope.launch {
            val removed = try {
                // Under the add lock: a resolution in flight finishes first, and the guard learns
                // of the delete before the next one decides (a card still in view stays deleted).
                addLock.withLock {
                    scans.remove(id)?.also {
                        repeatGuard.deleted(id, it.name)
                        cardInView.deleted(id, it.scryfallId, it.name)
                    }
                }
            } catch (e: SQLiteException) {
                _events.emit(ScanEvent.Message("Couldn't delete: ${e.message}"))
                null
            } ?: return@launch
            pendingDelete?.let(::endOffer)
            val token = ++deleteTokens
            val timer = launch {
                delay(UNDO_MS)
                pendingDelete?.takeIf { it.token == token }?.let(::endOffer)
            }
            offer(PendingDelete(removed, token, timer))
        }
    }

    /** The one place the offer changes: the screen's state follows [pendingDelete]. */
    private fun offer(pending: PendingDelete?) {
        pendingDelete = pending
        _state.update { it.copy(undo = pending?.let { p -> UndoOffer(p.scan, p.token) }) }
    }

    /** The offer ends unused: the scan stays in Recently deleted. */
    private fun endOffer(pending: PendingDelete) {
        if (pendingDelete === pending) offer(null)
        pending.timer.cancel()
    }

    fun undoDelete(token: Long) {
        val pending = pendingDelete?.takeIf { it.token == token }
        if (pending == null) {
            _events.tryEmit(ScanEvent.Message("Too late to undo"))
            return
        }
        offer(null)
        pending.timer.cancel()
        val epoch = voter.presenceEpoch
        container.appScope.launch {
            try {
                // One step for the scanner's decisions: the row is back exactly when it counts again.
                addLock.withLock {
                    scans.restore(pending.scan)
                    repeatGuard.restored(pending.scan.id)
                    cardInView.restored(pending.scan.id)
                }
                // Star lines read while it was gone went nowhere (no row to add them to).
                scans.addStarLines(pending.scan.id, stars.linesOf(epoch))
            } catch (e: SQLiteException) {
                // It stays in Recently deleted, from where it can be restored.
                _events.emit(ScanEvent.Message("Couldn't restore ${pending.scan.name}: ${e.message}"))
            }
        }
    }

    /** The finish chip: the printing's next finish (non-foil, foil, etched as it has them). */
    fun nextFinish(scan: ScanEntity) {
        scans.stepFinish(scan.id) { e -> _events.tryEmit(ScanEvent.Message("Couldn't save: ${e.message}")) }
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

        /** Away from the scanner up to this long, the card in view still counts as the one scanned. */
        const val SAME_CARD_AWAY_MS = 60_000L

        /** Scans the toolbar swipes back through. */
        const val RECENT_SCANS = 30


    }
}

/** Failures a scan can hit at runtime; they become a message instead of crashing the scanner. */
private fun Exception.isScanFailure() = isIoOrDbFailure() || this is MlKitException

/** How long a toolbar delete can be undone. */
private const val UNDO_MS = 8_000L

private const val PICKED_NOTE = "\n--- card picked by hand from the likely cards ---"

/** [CardInView]'s scan, in the scanner's preferences. */
private class PrefsCardStore(private val prefs: SharedPreferences) : CardInView.Store {
    override fun read(): Pair<CardInView.Scan, Long>? {
        val id = prefs.getLong(SCAN, -1)
        val cardId = prefs.getString(CARD, null)
        val name = prefs.getString(NAME, null)
        val method = prefs.getString(METHOD, null)
        if (id < 0 || cardId == null || name == null || method == null) return null
        return CardInView.Scan(id, cardId, name, method, prefs.getBoolean(DELETED, false)) to prefs.getLong(SEEN, 0)
    }

    override fun write(scan: CardInView.Scan, seenAt: Long) = prefs.edit {
        putLong(SCAN, scan.id).putString(CARD, scan.cardId).putString(NAME, scan.name).putString(METHOD, scan.method)
            .putBoolean(DELETED, scan.deleted).putLong(SEEN, seenAt)
    }

    override fun clear() = prefs.edit { listOf(SCAN, CARD, NAME, METHOD, DELETED, SEEN).forEach(::remove) }

    private companion object {
        const val SCAN = "in_view_scan"
        const val CARD = "in_view_card"
        const val NAME = "in_view_name"
        const val METHOD = "in_view_method"
        const val DELETED = "in_view_deleted"
        const val SEEN = "in_view_seen_at"
    }
}
