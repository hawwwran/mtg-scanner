package com.hawwwran.mtgscanner.ui.photo

import android.Manifest
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hawwwran.mtgscanner.data.MAX_COVER_SIDE
import com.hawwwran.mtgscanner.data.decodeForScan
import com.hawwwran.mtgscanner.ui.inBackground
import com.hawwwran.mtgscanner.ui.rememberContainer
import com.hawwwran.mtgscanner.ui.rememberIsShown
import com.hawwwran.mtgscanner.ui.scan.BackCameraPreview
import com.hawwwran.mtgscanner.ui.scan.CARD_RESOLUTION
import com.hawwwran.mtgscanner.ui.scan.cameraZoom
import com.hawwwran.mtgscanner.ui.scan.hasCameraPermission
import com.hawwwran.mtgscanner.ui.scan.nextZoom
import com.hawwwran.mtgscanner.ui.scan.rotated
import com.hawwwran.mtgscanner.ui.scan.setCameraZoom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resumeWithException

/**
 * A new photo of a scan's card, for when the stored one has a hand on it, or for a card added by
 * name, which has none (a repainted card that isn't recognised). The scanner's zoom, so a
 * scanning box frames the card as it does when scanning. Saved in the background; the screen
 * closes once the picture is taken.
 */
@Composable
fun RetakePhotoScreen(id: Long, onDone: () -> Unit) {
    val context = LocalContext.current
    val container = rememberContainer()
    val scanFlow = remember(id) { container.scans.observe(id) }
    val scan by scanFlow.collectAsStateWithLifecycle(initialValue = null)
    var zoom by remember { mutableFloatStateOf(cameraZoom(context)) }
    ShutterScreen("New photo of ${scan?.name.orEmpty()}", zoom, onZoom = { zoom = it; setCameraZoom(context, it) }, onBack = onDone) { photo ->
        container.inBackground(context, "Couldn't save the photo") { container.scans.replacePhoto(id, photo) }
        onDone()
    }
}

/**
 * A photo of a deck (its box) for the decks list, as the preview shows it, or a picture from the
 * gallery. Starts at 1× and leaves the scanner's zoom alone: that one suits a scanning box over
 * a card. Saved in the background; the screen closes once the picture is taken or picked.
 */
@Composable
fun DeckCoverScreen(deckId: Long, onDone: () -> Unit) {
    val context = LocalContext.current
    val container = rememberContainer()
    val deckFlow = remember(deckId) { container.decks.observe(deckId) }
    val deck by deckFlow.collectAsStateWithLifecycle(initialValue = null)
    var zoom by remember { mutableFloatStateOf(1f) }
    val pickPicture = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val resolver = context.applicationContext.contentResolver
        container.inBackground(context, "Couldn't use that picture") {
            val picture = withContext(Dispatchers.IO) { decodeForScan(ImageDecoder.createSource(resolver, uri), MAX_COVER_SIDE) }
            container.decks.setCover(deckId, picture)
        }
        onDone()
    }
    ShutterScreen(
        "Cover of ${deck?.name.orEmpty()}",
        zoom,
        onZoom = { zoom = it },
        onBack = onDone,
        onGallery = { pickPicture.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
    ) { photo ->
        container.inBackground(context, "Couldn't save the cover") { container.decks.setCover(deckId, photo) }
        onDone()
    }
}

/**
 * The back camera with a torch, a shutter and the 1× / 2× step, and a gallery button when
 * [onGallery] is given; [onPhoto] gets the picture, upright.
 */
@Composable
private fun ShutterScreen(
    title: String,
    zoom: Float,
    onZoom: (Float) -> Unit,
    onBack: () -> Unit,
    onGallery: (() -> Unit)? = null,
    onPhoto: (Bitmap) -> Unit,
) {
    val context = LocalContext.current
    var hasCamera by remember { mutableStateOf(context.hasCameraPermission()) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { hasCamera = it }
    LaunchedEffect(Unit) { if (!hasCamera) permissionLauncher.launch(Manifest.permission.CAMERA) }
    var torch by remember { mutableStateOf(false) }
    var taking by remember { mutableStateOf(false) }
    val capture = remember {
        ImageCapture.Builder()
            .setResolutionSelector(CARD_RESOLUTION)
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()
    }
    val scope = rememberCoroutineScope()
    val isShown = rememberIsShown()

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (hasCamera) {
            BackCameraPreview(listOf(capture), torch, zoom)
        } else {
            Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Camera permission is needed to take the photo.", color = Color.White)
                TextButton(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) { Text("Grant") }
            }
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(
                Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.55f)).padding(end = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White) }
                Text(
                    title,
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.weight(1f))
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                // Either side the same width, so the shutter stays in the middle with or without the gallery.
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceEvenly) {
                    onGallery?.let {
                        FilledTonalIconButton(onClick = it, enabled = !taking) { Icon(Icons.Default.PhotoLibrary, contentDescription = "Pick from gallery") }
                    }
                    FilledTonalIconButton(onClick = { torch = !torch }) {
                        Icon(if (torch) Icons.Default.FlashOn else Icons.Default.FlashOff, contentDescription = "Torch")
                    }
                }
                FilledIconButton(
                    onClick = {
                        taking = true
                        scope.launch {
                            val photo = try {
                                capture.shoot()
                            } catch (e: ImageCaptureException) {
                                Toast.makeText(context, "Couldn't take the photo: ${e.message}", Toast.LENGTH_LONG).show()
                                taking = false
                                return@launch
                            }
                            // Left with Back while the picture was being taken: not wanted.
                            if (isShown()) onPhoto(photo)
                        }
                    },
                    enabled = hasCamera && !taking,
                    modifier = Modifier.size(72.dp),
                ) {
                    if (taking) CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
                    else Icon(Icons.Default.CameraAlt, contentDescription = "Take photo", modifier = Modifier.size(36.dp))
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Button(onClick = { onZoom(nextZoom(zoom)) }, modifier = Modifier.height(40.dp)) { Text(if (zoom > 1f) "2×" else "1×") }
                }
            }
        }
    }
}

/** The picture, upright; decoded off the main thread. */
private suspend fun ImageCapture.shoot(): Bitmap = suspendCancellableCoroutine { cont ->
    takePicture(
        Dispatchers.Default.asExecutor(),
        object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val photo = try {
                    image.use { Result.success(it.toBitmap().rotated(it.imageInfo.rotationDegrees)) }
                } catch (e: RuntimeException) {
                    // Wide: what toBitmap throws for a picture it can't read isn't documented per format.
                    Result.failure(ImageCaptureException(ImageCapture.ERROR_UNKNOWN, "Unreadable picture", e))
                }
                cont.resumeWith(photo)
            }

            override fun onError(exception: ImageCaptureException) = cont.resumeWithException(exception)
        },
    )
}
