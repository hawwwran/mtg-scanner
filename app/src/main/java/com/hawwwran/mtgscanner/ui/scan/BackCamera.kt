package com.hawwwran.mtgscanner.ui.scan

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.util.Size
import android.view.MotionEvent
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner

/**
 * 4:3 at ~1440x1920 upright: enough pixels that the tiny collector line reaches the ~16 px
 * character height ML Kit wants when the card fills most of the frame.
 */
val CARD_RESOLUTION: ResolutionSelector = ResolutionSelector.Builder()
    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
    .setResolutionStrategy(ResolutionStrategy(Size(1920, 1440), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
    .build()

/**
 * The back camera's preview, with [useCases] (the scanner's analysis, the photo screen's capture)
 * bound alongside it for as long as the screen is shown. Tap to focus.
 */
@Composable
fun BackCameraPreview(useCases: List<UseCase>, torch: Boolean, zoom: Float) {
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
        val preview = Preview.Builder().setResolutionSelector(CARD_RESOLUTION).build()
            .also { it.setSurfaceProvider(previewView.surfaceProvider) }
        provider.unbindAll()
        camera = provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, *useCases.toTypedArray())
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

/** The scanner's preferences (its zoom, the card in view). */
const val SCANNER_PREFS = "scanner"
private const val ZOOM_KEY = "zoom"

/**
 * The zoom suits whatever holds the phone over the card (a scanning box), so it stays as left;
 * the scanner and the photo screen share it.
 */
fun cameraZoom(context: Context): Float = context.getSharedPreferences(SCANNER_PREFS, Context.MODE_PRIVATE).getFloat(ZOOM_KEY, 1f)

fun setCameraZoom(context: Context, zoom: Float) =
    context.getSharedPreferences(SCANNER_PREFS, Context.MODE_PRIVATE).edit { putFloat(ZOOM_KEY, zoom) }

/** The scanner's 1× / 2× step. */
fun nextZoom(zoom: Float): Float = if (zoom > 1f) 1f else 2f

fun Context.hasCameraPermission() =
    ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
