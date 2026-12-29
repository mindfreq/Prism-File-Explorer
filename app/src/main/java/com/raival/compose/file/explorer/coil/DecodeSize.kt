package com.raival.compose.file.explorer.coil

import coil3.request.Options
import coil3.size.Dimension

/**
 * Largest pixel dimension the request asked for, or [fallback] when the
 * request size is undefined. Custom decoders must honor this instead of
 * decoding full-size bitmaps for ~46dp list thumbnails.
 */
internal fun Options.requestedPx(fallback: Int): Int {
    val width = (size.width as? Dimension.Pixels)?.px ?: 0
    val height = (size.height as? Dimension.Pixels)?.px ?: 0
    return maxOf(width, height).takeIf { it > 0 } ?: fallback
}
