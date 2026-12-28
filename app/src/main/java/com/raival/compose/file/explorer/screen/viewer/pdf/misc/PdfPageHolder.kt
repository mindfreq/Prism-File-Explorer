package com.raival.compose.file.explorer.screen.viewer.pdf.misc

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY
import android.util.Size
import androidx.core.graphics.createBitmap
import com.raival.compose.file.explorer.App.Companion.logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * One PDF page and its rendered bitmap.
 *
 * Scrolling used to jitter because every page that left the composition had
 * its bitmap recycled and was re-rendered from scratch when it came back,
 * at a fixed 2x of the page's point size regardless of the displayed width.
 * The bitmap is now kept as a cache entry (the instance evicts old pages
 * under a byte budget) and sized to the displayed width via [PdfRenderSize].
 * Callbacks are always delivered on the main thread, including failures:
 * previously a failed render never called back and the page spun forever.
 */
class PdfPageHolder(val index: Int) {

    var size: Size = Size(0, 0)
        private set

    @Volatile
    var bitmap: Bitmap? = null
        private set

    @Volatile
    var isLoading: Boolean = false
        private set

    /** Width the cached bitmap was rendered for; 0 when not rendered. */
    @Volatile
    var renderedForWidthPx: Int = 0
        private set

    private var job: Job? = null

    // A page can leave and re-enter the composition while its render is in
    // flight; every waiter must be notified, not just the first caller.
    private val pendingCallbacks = mutableListOf<(Boolean) -> Unit>()

    val cachedByteCount: Long
        get() = bitmap?.let { it.width.toLong() * it.height.toLong() * 4L } ?: 0L

    fun render(
        targetWidthPx: Int,
        scope: CoroutineScope,
        mutex: Mutex,
        pdfRenderer: PdfRenderer,
        onFinished: (success: Boolean) -> Unit
    ) {
        if (bitmap != null && renderedForWidthPx == targetWidthPx) {
            onFinished(true)
            return
        }
        synchronized(pendingCallbacks) { pendingCallbacks.add(onFinished) }
        if (job?.isActive == true) return

        isLoading = true
        job = scope.launch {
            var success = false
            try {
                // PdfRenderer is not thread-safe and only one page may be
                // open at a time; waiting for the mutex is cancellable, so
                // pages scrolled past do not block the visible page for
                // long. A render already in progress cannot be interrupted,
                // which is why bitmaps are kept small (PdfRenderSize).
                mutex.withLock {
                    currentCoroutineContext().ensureActive()
                    pdfRenderer.openPage(index).use { page ->
                        size = Size(page.width, page.height)
                        val dimensions = PdfRenderSize.compute(
                            pageWidth = page.width,
                            pageHeight = page.height,
                            targetWidthPx = targetWidthPx
                        )
                        val newBitmap = createBitmap(dimensions.width, dimensions.height)
                        try {
                            newBitmap.eraseColor(Color.WHITE)
                            page.render(newBitmap, null, null, RENDER_MODE_FOR_DISPLAY)
                        } catch (e: Exception) {
                            newBitmap.recycle()
                            throw e
                        }
                        // Publish only if this job was not cancelled (page
                        // evicted/closed) while rendering; the old code
                        // recycled the holder's bitmap field instead of the
                        // freshly rendered one, leaking it.
                        if (currentCoroutineContext()[Job]?.isCancelled == true) {
                            newBitmap.recycle()
                        } else {
                            val previous = bitmap
                            bitmap = newBitmap
                            renderedForWidthPx = targetWidthPx
                            previous?.recycle()
                            success = true
                        }
                    }
                }
            } catch (_: CancellationException) {
                // Page left the cache or the viewer closed; nothing to report.
                isLoading = false
                return@launch
            } catch (e: Exception) {
                logger.logError(e)
            }
            isLoading = false
            val callbacks = synchronized(pendingCallbacks) {
                pendingCallbacks.toList().also { pendingCallbacks.clear() }
            }
            withContext(Dispatchers.Main) { callbacks.forEach { it(success) } }
        }
    }

    /** Cancels a pending render but keeps the cached bitmap. */
    fun cancelPendingRender() {
        synchronized(pendingCallbacks) { pendingCallbacks.clear() }
        job?.cancel()
        job = null
        isLoading = false
    }

    fun recycle() {
        cancelPendingRender()
        bitmap?.recycle()
        bitmap = null
        renderedForWidthPx = 0
    }
}
