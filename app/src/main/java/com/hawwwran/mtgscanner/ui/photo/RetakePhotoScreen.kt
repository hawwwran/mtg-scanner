package com.hawwwran.mtgscanner.ui.photo

import android.Manifest
import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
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
import com.hawwwran.mtgscanner.ui.inBackground
import com.hawwwran.mtgscanner.ui.rememberContainer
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
    var hasCamera by remember { mutableStateOf(context.hasCameraPermission()) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { hasCamera = it }
    LaunchedEffect(Unit) { if (!hasCamera) permissionLauncher.launch(Manifest.permission.CAMERA) }
    var torch by remember { mutableStateOf(false) }
    var zoom by remember { mutableFloatStateOf(cameraZoom(context)) }
    var taking by remember { mutableStateOf(false) }
    val capture = remember {
        ImageCapture.Builder()
            .setResolutionSelector(CARD_RESOLUTION)
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()
    }
    val scope = rememberCoroutineScope()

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
                IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White) }
                Text(
                    "New photo of ${scan?.name.orEmpty()}",
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.weight(1f))
            Row(
                Modifier.fillMaxWidth().padding(16.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledTonalIconButton(onClick = { torch = !torch }) {
                    Icon(if (torch) Icons.Default.FlashOn else Icons.Default.FlashOff, contentDescription = "Torch")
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
                            container.inBackground(context, "Couldn't save the photo") { container.scans.replacePhoto(id, photo) }
                            onDone()
                        }
                    },
                    enabled = hasCamera && !taking,
                    modifier = Modifier.size(72.dp),
                ) {
                    if (taking) CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
                    else Icon(Icons.Default.CameraAlt, contentDescription = "Take photo", modifier = Modifier.size(36.dp))
                }
                Button(onClick = {
                    zoom = nextZoom(zoom)
                    setCameraZoom(context, zoom)
                }, modifier = Modifier.height(40.dp)) { Text(if (zoom > 1f) "2×" else "1×") }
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
