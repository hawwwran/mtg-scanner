package com.hawwwran.mtgscanner.vision

import org.opencv.core.Mat

/**
 * Releases the Mats created during one operation. A Mat's pixels live in native memory the
 * garbage collector can't see, so unreleased frames (48 MB each at 12 MP) pile up until a
 * finalizer runs; on the test phone that showed up as 20 s+ native-allocation GC pauses.
 */
class MatScope : AutoCloseable {
    private val mats = mutableListOf<Mat>()

    fun <T : Mat> T.tracked(): T = also { mats += it }

    override fun close() {
        mats.forEach { it.release() }
        mats.clear()
    }
}

inline fun <R> matScope(block: MatScope.() -> R): R = MatScope().use { it.block() }
