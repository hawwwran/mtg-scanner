package com.hawwwran.mtgscanner.recognition

/**
 * One OCR'd text line with its bounding box in upright image pixels. Kept independent of
 * ML Kit types so the parsing and matching logic runs in plain JVM unit tests.
 */
data class OcrLine(val text: String, val box: Box? = null)

data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val height: Int get() = bottom - top
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2

    fun overlapsSideways(other: Box): Boolean = left < other.right && other.left < right
}
