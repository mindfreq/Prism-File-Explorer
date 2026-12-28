package com.raival.compose.file.explorer.screen.viewer.pdf.misc

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure sizing for rendered PDF page bitmaps.
 *
 * Pages used to be rendered at a fixed 2x of their size in PDF points,
 * capped only at 2048x6144, regardless of how wide they are actually shown.
 * On a phone that produced multi-megabyte bitmaps (a US-Letter page became
 * 1224x1584, ~7.8 MB) that then had to be scaled down for display on every
 * scroll frame, and re-rendered from scratch whenever a page left the
 * composition. Sizing to the displayed width (with modest oversampling for
 * pinch zoom) plus a hard pixel budget keeps both render time and memory
 * bounded.
 */
object PdfRenderSize {

    /** Oversampling over the displayed width, for pinch-zoom sharpness. */
    const val OVERSAMPLE = 1.5f

    /** Hard cap on bitmap pixels (ARGB_8888 => 4 bytes per pixel). */
    const val MAX_PIXELS = 4_000_000

    const val MAX_DIMENSION = 4096

    data class Dimensions(val width: Int, val height: Int) {
        val pixelCount: Long get() = width.toLong() * height.toLong()
        val byteCount: Long get() = pixelCount * 4L
    }

    /**
     * Bitmap size for a page of [pageWidth]x[pageHeight] PDF points shown
     * [targetWidthPx] pixels wide. Falls back to [fallbackScale] when the
     * target width is not known yet. Always at least 1x1 and never above
     * [MAX_PIXELS]/[MAX_DIMENSION], preserving aspect ratio.
     */
    fun compute(
        pageWidth: Int,
        pageHeight: Int,
        targetWidthPx: Int,
        fallbackScale: Float = 2f
    ): Dimensions {
        val safePageWidth = max(1, pageWidth)
        val safePageHeight = max(1, pageHeight)
        var scale = if (targetWidthPx > 0) {
            targetWidthPx * OVERSAMPLE / safePageWidth
        } else {
            fallbackScale
        }
        if (!scale.isFinite() || scale <= 0f) scale = fallbackScale

        var width = max(1, (safePageWidth * scale).roundToInt())
        var height = max(1, (safePageHeight * scale).roundToInt())

        val dimensionScale = min(
            MAX_DIMENSION.toFloat() / width,
            MAX_DIMENSION.toFloat() / height
        )
        if (dimensionScale < 1f) {
            width = max(1, (width * dimensionScale).roundToInt())
            height = max(1, (height * dimensionScale).roundToInt())
        }

        val pixels = width.toLong() * height.toLong()
        if (pixels > MAX_PIXELS) {
            val pixelScale = sqrt(MAX_PIXELS.toDouble() / pixels.toDouble()).toFloat()
            width = max(1, (width * pixelScale).roundToInt())
            height = max(1, (height * pixelScale).roundToInt())
            // Rounding can land a hair over the budget; trim to guarantee it.
            while (width.toLong() * height.toLong() > MAX_PIXELS) {
                if (width >= height && width > 1) width-- else if (height > 1) height-- else break
            }
        }

        return Dimensions(width, height)
    }
}
