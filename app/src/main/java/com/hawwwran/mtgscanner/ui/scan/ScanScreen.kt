package com.hawwwran.mtgscanner.ui.scan

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.util.Size
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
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
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.hawwwran.mtgscanner.ui.compare.ChooseCardDialog
import com.hawwwran.mtgscanner.ui.compare.ScanVsOriginalDialog
import com.hawwwran.mtgscanner.ui.decks.BoardToggle
import com.hawwwran.mtgscanner.ui.decks.DeckPicker
import com.hawwwran.mtgscanner.ui.inBackground
import com.hawwwran.mtgscanner.ui.printing.EditionSheet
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
    // A scan gone from the toolbar (deleted, or moved out of the deck) closes what was open for
    // it; an undo doesn't reopen it.
    val recentIds = remember(state.recent) { state.recent.map { it.id } }
    LaunchedEffect(recentIds) {
        if (editing !in recentIds) editing = null
        if (comparing !in recentIds) comparing = null
    }
    // Adds so far, for the check blink.
    var matched by remember { mutableIntStateOf(0) }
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
                        onDelete = { vm.deleteScan(scan.id) },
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
    if (addingByName) AddByNameDialog(container.decks.target.collectAsStateWithLifecycle().value, onDismiss = { addingByName = false })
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
 * The deck new scans go into (a menu picks another or makes one; scanning holds meanwhile) and,
 * for a deck, its part: main, sideboard or maybe.
 */
@Composable
private fun TargetDeckChip(onOpenChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    val container = rememberContainer()
    val target by container.decks.target.collectAsStateWithLifecycle()
    val board by container.decks.targetBoard.collectAsStateWithLifecycle()
    Row(verticalAlignment = Alignment.CenterVertically) {
        DeckPicker(
            current = target,
            onPick = { container.decks.setTarget(it) },
            onNewDeck = { name ->
                container.inBackground(context, "Couldn't create the deck") { container.decks.setTarget(container.decks.create(name)) }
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
        // Unsorted isn't a deck: no parts.
        if (target != null) {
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
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var camera by remember { mutableStateOf<Camera?>(null) }
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FIT_CENTER
            // TextureView: composes cleanly with overlays and shows up in screenshots.
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            // Tap to focus: close-ups of the collector line sit near the minimum focus distance.
            setOnTouchListener { view, event ->
                if (event.action == MotionEvent.ACTION_UP) {
                    val point = meteringPointFactory.createPoint(event.x, event.y)
                    camera?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(point).build())
                    view.performClick()
                }
                true
            }
        }
    }

    LaunchedEffect(lifecycleOwner) {
        val provider = ProcessCameraProvider.awaitInstance(context)
        // 4:3 at ~1440x1920 upright: enough pixels that the tiny collector line reaches the
        // ~16 px character height ML Kit wants when the card fills most of the frame.
        val resolution = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(
                ResolutionStrategy(Size(1920, 1440), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER),
            )
            .build()
        val preview = Preview.Builder().setResolutionSelector(resolution).build()
            .also { it.setSurfaceProvider(previewView.surfaceProvider) }
        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(resolution)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
            .also { it.setAnalyzer(vm.analysisExecutor, vm.analyzer) }
        provider.unbindAll()
        camera = provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
    }
    DisposableEffect(lifecycleOwner) {
        onDispose { ProcessCameraProvider.getInstance(context).get().unbindAll() }
    }
    // CameraX drops zoom and torch when the lifecycle stops (screen off, another app) and the
    // camera reopens at 1×, so both are set each time it opens, not only when they change.
    DisposableEffect(camera, torch, zoom) {
        val cam = camera ?: return@DisposableEffect onDispose {}
        val cameraState = cam.cameraInfo.cameraState
        val apply = Observer<CameraState> { state ->
            if (state.type == CameraState.Type.OPEN) {
                cam.cameraControl.enableTorch(torch)
                cam.cameraControl.setZoomRatio(zoom)
            }
        }
        cameraState.observe(lifecycleOwner, apply)
        onDispose { cameraState.removeObserver(apply) }
    }

    AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
}

private fun Context.hasCameraPermission() =
    ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
