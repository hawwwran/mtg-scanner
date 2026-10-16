package com.hawwwran.mtgscanner.ui.scan

import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mlkit.vision.common.InputImage
import com.hawwwran.mtgscanner.recognition.CardRecognizer
import com.hawwwran.mtgscanner.recognition.FrameReading
import com.hawwwran.mtgscanner.recognition.Observation
import com.hawwwran.mtgscanner.recognition.ScanVoter
import com.hawwwran.mtgscanner.recognition.StallWatch
import com.hawwwran.mtgscanner.recognition.toOcrLines
import java.util.concurrent.Executor

/**
 * Continuous-scan frame handler. With `STRATEGY_KEEP_ONLY_LATEST` CameraX withholds the next
 * frame until this one's [ImageProxy] is closed, so closing only after OCR finishes is what
 * throttles the pipeline to ML Kit's speed instead of queueing frames. [onStalled]: a card has
 * stayed in view unidentified for a while ([StallWatch]).
 */
class CardAnalyzer(
    private val recognizer: CardRecognizer,
    private val voter: ScanVoter,
    private val stall: StallWatch,
    private val callbackExecutor: Executor,
    private val onFrame: (FrameReading, elapsedMs: Long) -> Unit,
    private val onAccepted: (FrameReading, Observation, Bitmap) -> Unit,
    private val onStalled: (FrameReading, Bitmap) -> Unit,
) : ImageAnalysis.Analyzer {

    @Volatile
    var enabled = true

    /** A photo asked for by [requestPhoto]: delivered from the next frame still showing that card. */
    private class PhotoRequest(val epoch: Int, val deliver: (Bitmap) -> Unit)

    @Volatile
    private var photoRequest: PhotoRequest? = null

    /**
     * Asks for the next frame that still shows the card accepted in presence [epoch], as a photo:
     * by the time a card is added (the beep) it has settled, while the frame it was recognised on
     * often still had the hand on it. Dropped when the card leaves first; a newer request
     * replaces it.
     */
    fun requestPhoto(epoch: Int, deliver: (Bitmap) -> Unit) {
        photoRequest = PhotoRequest(epoch, deliver)
    }

    @OptIn(ExperimentalGetImage::class)
    override fun analyze(image: ImageProxy) {
        val media = image.image
        if (!enabled || media == null) {
            image.close()
            return
        }
        val rotation = image.imageInfo.rotationDegrees
        val started = SystemClock.elapsedRealtime()
        recognizer.textRecognizer.process(InputImage.fromMediaImage(media, rotation))
            .addOnCompleteListener(callbackExecutor) { task ->
                try {
                    if (task.isSuccessful && enabled) {
                        val reading = recognizer.interpret(task.result.toOcrLines())
                        val now = SystemClock.elapsedRealtime()
                        onFrame(reading, now - started)
                        val accepted = voter.offer(reading.observation, now, reading.collector?.setCode, reading.readsText)
                        if (accepted != null) {
                            onAccepted(reading, accepted, image.toBitmap().rotated(rotation))
                        } else if (stall.offer(reading, voter.identified(now), now)) {
                            onStalled(reading, image.toBitmap().rotated(rotation))
                        }
                        photoRequest?.let { request ->
                            when {
                                voter.presenceEpoch != request.epoch -> photoRequest = null
                                voter.identified(now) -> {
                                    photoRequest = null
                                    request.deliver(image.toBitmap().rotated(rotation))
                                }
                            }
                        }
                    }
                } finally {
                    image.close()
                }
            }
    }
}

fun Bitmap.rotated(degrees: Int): Bitmap {
    if (degrees == 0) return this
    val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
    return Bitmap.createBitmap(this, 0, 0, width, height, matrix, true)
}
