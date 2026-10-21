package com.hawwwran.mtgscanner.ui.scan

import android.Manifest
import android.media.AudioManager
import android.media.ToneGenerator
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.ImageAnalysis
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.hawwwran.mtgscanner.data.DeckKind
import com.hawwwran.mtgscanner.ui.compare.ChooseCardDialog
import com.hawwwran.mtgscanner.ui.compare.ScanVsOriginalDialog
import com.hawwwran.mtgscanner.ui.decks.BoardToggle
import com.hawwwran.mtgscanner.ui.decks.rememberDeck
import com.hawwwran.mtgscanner.ui.decks.DeckPicker
import com.hawwwran.mtgscanner.ui.inBackground
import com.hawwwran.mtgscanner.ui.printing.EditionSheet
import com.hawwwran.mtgscanner.ui.printing.changeLanguage
import com.hawwwran.mtgscanner.ui.printing.changePrinting
import com.hawwwran.mtgscanner.ui.printing.currentPrinting
import com.hawwwran.mtgscanner.ui.rememberContainer
import com.hawwwran.mtgscanner.ui.search.AddByNameDialog
import kotlinx.coroutines.launch

/**
 * [onBack]: to the decks list; [onOpenDeck]: the deck scans go into (null = Unsorted). The view
 * model belongs to the activity, not this screen: each visit is a new back stack entry, and a
 * new view model would forget the card under the camera and add it again.
 */
@Composable
fun ScanScreen(
    onBack: () -> Unit,
    onOpenDeck: (Long?) -> Unit,
    onOpenScan: (Long) -> Unit,
    vm: ScanViewModel = viewModel(viewModelStoreOwner = LocalActivity.current as ComponentActivity),
) {
    val context = LocalContext.current
    val container = rememberContainer()
    val state by vm.state.collectAsStateWithLifecycle()
    DisposableEffect(vm) {
        vm.shown()
        onDispose { vm.hidden() }
    }
    val snackbar = remember { SnackbarHostState() }
    val beep by container.settings.beep.collectAsStateWithLifecycle()
    val vibrate by container.settings.vibrate.collectAsStateWithLifecycle()
    val haptics = LocalHapticFeedback.current
    val tone = remember { ToneGenerator(AudioManager.STREAM_MUSIC, 70) }
    DisposableEffect(Unit) { onDispose { tone.release() } }

    var hasCamera by remember { mutableStateOf(context.hasCameraPermission()) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { hasCamera = it }
    LaunchedEffect(Unit) { if (!hasCamera) permissionLauncher.launch(Manifest.permission.CAMERA) }

    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) vm.scanFromGallery(uri)
    }

    val undoHost = remember { SnackbarHostState() }
    val undo = state.undo
    LaunchedEffect(undo?.token) {
        if (undo == null) return@LaunchedEffect
        val result = undoHost.showSnackbar("Deleted ${undo.scan.name}", actionLabel = "Undo", duration = SnackbarDuration.Indefinite)
        if (result == SnackbarResult.ActionPerformed) vm.undoDelete(undo.token)
    }
    // The toolbar's editors open for the scan they were opened on; scanning holds meanwhile, so
    // a new card can't replace the toolbar mid-edit.
    var editing by remember { mutableStateOf<Long?>(null) }
    var comparing by remember { mutableStateOf<Long?>(null) }
    // The likely cards of an unidentified card, by its token.
    var choosing by remember { mutableStateOf<Long?>(null) }
    var addingByName by remember { mutableStateOf(false) }
    LaunchedEffect(addingByName) { vm.holdScanning("add by name", addingByName) }
    LaunchedEffect(editing) { vm.holdScanning("edition sheet", editing != null) }
    LaunchedEffect(comparing) { vm.holdScanning("comparison", comparing != null) }
    LaunchedEffect(choosing) { vm.holdScanning("likely cards", choosing != null) }
    // The Forge import question shows over any screen, this one too.
    val forgeAsked by container.forgeImport.awaiting.collectAsStateWithLifecycle()
    LaunchedEffect(forgeAsked != null) { vm.holdScanning("forge import", forgeAsked != null) }
    // A scan gone from the toolbar (deleted, or moved out of the deck) closes what was open for
    // it; an undo doesn't reopen it.
    val recentIds = remember(state.recent) { state.recent.map { it.id } }
    LaunchedEffect(recentIds) {
        if (editing !in recentIds) editing = null
        if (comparing !in recentIds) comparing = null
    }
    // Adds so far, for the check blink.
    var matched by remember { mutableIntStateOf(0) }
    val target by container.decks.target.collectAsStateWithLifecycle()
    val intoBinder = rememberDeck(target)?.deckKind == DeckKind.BINDER
    val unidentifiedToken = state.unidentified?.token
    LaunchedEffect(unidentifiedToken) { if (choosing != unidentifiedToken) choosing = null }

    LaunchedEffect(Unit) {
        vm.events.collect { event ->
            when (event) {
                ScanEvent.Added -> {
                    if (beep) tone.startTone(ToneGenerator.TONE_PROP_ACK, 150)
                    if (vibrate) haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                    matched++
                }
                // No beep: a second beep for the same card would read as a duplicate.
                ScanEvent.Upgraded -> if (vibrate) haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                is ScanEvent.OpenScan -> onOpenScan(event.id)
                // showSnackbar suspends until dismissed; launched separately so it can't delay
                // the next Added beep. A newer message replaces the one on screen.
                is ScanEvent.Message -> launch {
                    snackbar.currentSnackbarData?.dismiss()
                    snackbar.showSnackbar(event.text)
                }
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (hasCamera) {
            CameraPreview(vm, torch = state.torch, zoom = state.zoom)
        } else {
            Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Camera permission is needed for live scanning.", color = Color.White)
                TextButton(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) { Text("Grant") }
            }
        }

        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            StatusBar(state, onBack)
            TargetDeckChip { vm.holdScanning("deck menu", it) }
            // Up here: the middle of the frame is the overlay icons'.
            SnackbarHost(snackbar)
            Spacer(Modifier.weight(1f))
            // The Undo offer is state: it shows for as long as the view model keeps it open
            // (also after the screen comes back), in its own host, apart from messages.
            SnackbarHost(undoHost)
            val unidentified = state.unidentified
            if (unidentified != null) {
                UnidentifiedBar(
                    likeliest = unidentified.cards.first(),
                    others = unidentified.cards.size - 1,
                    onOpen = { choosing = unidentified.token },
                    onDismiss = { vm.dismissUnidentified(unidentified.token) },
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
            } else if (state.recent.isNotEmpty()) {
                ScanHistory(state.recent, onBrowse = { vm.holdScanning("earlier scan", it) }) { scan ->
                    ScanToolbar(
                        scan,
                        // Nothing to compare for a card added by name: its printing is what to check.
                        onCompare = { if (scan.hasPhoto) comparing = scan.id else editing = scan.id },
                        onEdition = { editing = scan.id },
                        onFinish = { vm.nextFinish(scan) },
                        onLanguage = { container.changeLanguage(context, scan, it) },
                        // Per scan: each page of the history has its own menu.
                        onLanguageMenu = { vm.holdScanning("language ${scan.id}", it) },
                        onDelete = { vm.deleteScan(scan.id) },
                        // Also outside a binder for a scan that has several (moved out of one).
                        showCopies = intoBinder || scan.copies > 1,
                        onCopies = { delta ->
                            container.inBackground(context, "Couldn't change the copies") { container.scans.addCopies(scan.id, delta) }
                        },
                        onCopiesMenu = { vm.holdScanning("copies ${scan.id}", it) },
                    )
                }
            }
            Controls(
                state = state,
                onGallery = { pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                onSearch = { addingByName = true },
                onTorch = vm::toggleTorch,
                onZoom = vm::toggleZoom,
                onPause = vm::togglePause,
                onDeck = { onOpenDeck(container.decks.target.value) },
            )
        }
        if (hasCamera) ScanStateOverlay(state.running, matched, Modifier.align(Alignment.Center))
    }

    state.recent.firstOrNull { it.id == editing }?.let { shown ->
        EditionSheet(shown.currentPrinting, onPick = { card ->
            editing = null
            container.changePrinting(context, shown, card)
        }, onDismiss = { editing = null })
    }
    state.recent.firstOrNull { it.id == comparing }?.let { shown ->
        ScanVsOriginalDialog(
            shown,
            onPick = { card ->
                comparing = null
                container.changePrinting(context, shown, card)
            },
            onNone = {
                comparing = null
                vm.deleteScan(shown.id)
            },
            onDismiss = { comparing = null },
        )
    }
    if (addingByName) AddByNameDialog(target, onDismiss = { addingByName = false })
    val unidentified = state.unidentified
    if (unidentified != null && choosing == unidentified.token) {
        ChooseCardDialog(
            photo = unidentified.crop ?: unidentified.frame,
            photoIsCrop = unidentified.crop != null,
            cards = unidentified.cards,
            onPick = { card ->
                choosing = null
                vm.pickUnidentified(unidentified.token, card)
            },
            onNone = {
                choosing = null
                vm.dismissUnidentified(unidentified.token)
            },
            onDismiss = { choosing = null },
        )
    }
}

/**
 * The deck or binder new scans go into (a menu picks another or makes one; scanning holds
 * meanwhile) and, for a deck, its part: main, sideboard or maybe.
 */
@Composable
private fun TargetDeckChip(onOpenChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    val container = rememberContainer()
    val target by container.decks.target.collectAsStateWithLifecycle()
    val board by container.decks.targetBoard.collectAsStateWithLifecycle()
    val targetDeck = rememberDeck(target)
    Row(verticalAlignment = Alignment.CenterVertically) {
        DeckPicker(
            current = target,
            onPick = { container.decks.setTarget(it) },
            onNewDeck = { name, kind ->
                container.inBackground(context, "Couldn't create the ${kind.noun}") { container.decks.setTarget(container.decks.create(name, kind)) }
            },
            onOpenChange = onOpenChange,
            onDecksLoaded = { decks -> target?.let { id -> if (decks.none { it.id == id }) container.decks.clearTargetIf(id) } },
        ) { name, open ->
            AssistChip(
                onClick = open,
                label = { Text("Into: ${name ?: "..."} ▾") },
                colors = AssistChipDefaults.assistChipColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f)),
                modifier = Modifier.padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            )
        }
        if (targetDeck?.hasParts == true) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                modifier = Modifier.padding(end = 12.dp),
            ) {
                BoardToggle(board, container.decks::setTargetBoard, Modifier.height(36.dp))
            }
        }
    }
}

@Composable
private fun StatusBar(state: ScanUiState, onBack: () -> Unit) {
    val text = when {
        state.paused -> "Paused"
        state.liveReading.isNotEmpty() -> state.liveReading
        else -> "Point at a card: whole card, or close up on the bottom-left line"
    }
    Row(
        Modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = 0.55f))
            .padding(end = 16.dp, top = 4.dp, bottom = 10.dp),
    ) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Decks", tint = Color.White) }
        Column(Modifier.padding(top = 6.dp)) {
            Text(text, color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 2)
            if (!state.catalogReady) {
                Text(
                    "Card list not loaded yet (offline?): bottom-line scanning only",
                    color = Color(0xFFFFC107),
                    style = MaterialTheme.typography.labelMedium,
                )
        }
        val db = state.imageDbSize?.let { "image DB ${"%,d".format(it)} cards" } ?: "no image DB"
        val timing = if (state.frameMs > 0) "${state.frameMs} ms/frame · " else ""
        Text("$timing$db", color = Color.White.copy(alpha = 0.6f), style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun Controls(
    state: ScanUiState,
    onGallery: () -> Unit,
    onSearch: () -> Unit,
    onTorch: () -> Unit,
    onZoom: () -> Unit,
    onPause: () -> Unit,
    onDeck: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(12.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilledTonalIconButton(onClick = onSearch) { Icon(Icons.Default.Search, contentDescription = "Add by name") }
        FilledTonalIconButton(onClick = onGallery, enabled = !state.galleryBusy) {
            if (state.galleryBusy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else Icon(Icons.Default.PhotoLibrary, contentDescription = "Scan photo from gallery")
        }
        FilledTonalIconButton(onClick = onTorch) {
            Icon(if (state.torch) Icons.Default.FlashOn else Icons.Default.FlashOff, contentDescription = "Torch")
        }
        Button(onClick = onZoom, modifier = Modifier.height(40.dp)) { Text(if (state.zoom > 1f) "2×" else "1×") }
        FilledTonalIconButton(onClick = onPause) {
            Icon(
                if (state.paused) Icons.Default.PlayArrow else Icons.Default.Pause,
                contentDescription = if (state.paused) "Resume scanning" else "Pause scanning",
            )
        }
        BadgedBox(badge = { if (state.targetCount > 0) Badge { Text("${state.targetCount}") } }) {
            FilledTonalIconButton(onClick = onDeck) {
                Icon(Icons.AutoMirrored.Filled.List, contentDescription = "Cards in this deck")
            }
        }
    }
}

@Composable
private fun CameraPreview(vm: ScanViewModel, torch: Boolean, zoom: Float) {
    val analysis = remember(vm) {
        ImageAnalysis.Builder()
            .setResolutionSelector(CARD_RESOLUTION)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
            .also { it.setAnalyzer(vm.analysisExecutor, vm.analyzer) }
    }
    BackCameraPreview(listOf(analysis), torch, zoom)
}
