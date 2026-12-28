package com.raival.compose.file.explorer.screen.viewer.pdf

import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.util.Size
import com.raival.compose.file.explorer.App.Companion.globalClass
import com.raival.compose.file.explorer.App.Companion.logger
import com.raival.compose.file.explorer.R
import com.raival.compose.file.explorer.common.isNot
import com.raival.compose.file.explorer.common.toFormattedDate
import com.raival.compose.file.explorer.screen.viewer.ViewerInstance
import com.raival.compose.file.explorer.screen.viewer.pdf.misc.PdfMetadata
import com.raival.compose.file.explorer.screen.viewer.pdf.misc.PdfPageHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns the [PdfRenderer] for one document.
 *
 * Opening the descriptor/renderer and querying the provider for the display
 * name used to happen in the constructor / lazy metadata on the main thread,
 * and a revoked grant from another app could throw out of the name query.
 * Everything provider-facing now runs on IO in [prepare], with fallbacks for
 * missing name/size (statSize is -1 for many content:// providers).
 *
 * Rendered page bitmaps are cached under a byte budget instead of being
 * recycled whenever a page leaves the composition; that recycle/re-render
 * cycle was the main scrolling-jitter cause.
 */
class PdfViewerInstance(
    override val uri: Uri,
    override val id: String
) : ViewerInstance {

    private var fileDescriptor: ParcelFileDescriptor? = null
    private var pdfRenderer: PdfRenderer? = null

    val pages = arrayListOf<PdfPageHolder>()

    var defaultPageSize = Size(0, 0)
        private set

    private val scope = CoroutineScope(Dispatchers.IO)
    private val mutex = Mutex()
    private val closed = AtomicBoolean(false)

    @Volatile
    private var metadataCache: PdfMetadata? = null

    val metadata: PdfMetadata
        get() = metadataCache ?: PdfMetadata(
            name = fallbackName(),
            path = uri.toString(),
            size = 0L,
            lastModified = 0L,
            pages = pdfRenderer?.pageCount ?: 0
        )

    private var isReady = false

    // Cache bookkeeping, guarded by cacheLock. Pages currently composed are
    // never evicted (recycling a bitmap on screen causes blank flashes).
    private val cacheLock = Any()
    private val composedPages = mutableSetOf<Int>()
    private val cacheOrder = ArrayDeque<Int>()

    fun prepare(onPrepared: (success: Boolean) -> Unit) {
        if (closed.get()) {
            onPrepared(false)
            return
        }
        if (isReady) {
            onPrepared(true)
            return
        }
        scope.launch {
            val success = try {
                openRenderer()
            } catch (e: Exception) {
                logger.logError(e)
                false
            }
            withContext(Dispatchers.Main) { onPrepared(success) }
        }
    }

    private suspend fun openRenderer(): Boolean = mutex.withLock {
        if (isReady) return@withLock true
        if (closed.get()) return@withLock false

        val descriptor = try {
            globalClass.contentResolver.openFileDescriptor(uri, "r")
        } catch (e: Exception) {
            logger.logError(e)
            null
        } ?: return@withLock false
        fileDescriptor = descriptor

        val renderer = try {
            PdfRenderer(descriptor)
        } catch (e: Exception) {
            logger.logError(e)
            null
        }
        if (renderer == null) {
            descriptor.close()
            fileDescriptor = null
            return@withLock false
        }
        pdfRenderer = renderer

        if (renderer.pageCount <= 0) {
            renderer.close()
            descriptor.close()
            pdfRenderer = null
            fileDescriptor = null
            return@withLock false
        }

        pages.clear()
        for (i in 0 until renderer.pageCount) {
            pages.add(PdfPageHolder(index = i))
        }
        renderer.openPage(0).use { page ->
            defaultPageSize = Size(page.width, page.height)
        }
        metadataCache = resolveMetadata(descriptor, renderer.pageCount)
        isReady = true
        true
    }

    private fun fallbackName(): String =
        uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: globalClass.getString(R.string.unknown)

    private fun resolveMetadata(
        descriptor: ParcelFileDescriptor,
        pageCount: Int
    ): PdfMetadata {
        var name: String? = null
        var size = descriptor.statSize
        var lastModified = 0L
        try {
            if (uri.scheme == "file") {
                uri.path?.let { path ->
                    val file = File(path)
                    name = file.name
                    if (size < 0) size = file.length()
                    lastModified = file.lastModified()
                }
            } else {
                globalClass.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIndex >= 0 && !cursor.isNull(nameIndex)) {
                            name = cursor.getString(nameIndex)
                        }
                        val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (size < 0 && sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                            size = cursor.getLong(sizeIndex)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            // Missing/revoked grant or a provider without these columns:
            // fall back to URI-derived values instead of crashing.
            logger.logError(e)
        }
        return PdfMetadata(
            name = name?.takeIf { it.isNotBlank() } ?: fallbackName(),
            path = uri.toString(),
            size = size.coerceAtLeast(0L),
            lastModified = lastModified,
            pages = pageCount
        )
    }

    fun getInfo(): List<Pair<String, String>> = listOf(
        globalClass.getString(R.string.name) to metadata.name,
        globalClass.getString(R.string.page_count) to metadata.pages.toString(),
        globalClass.getString(R.string.size) to Formatter.formatFileSize(
            globalClass,
            metadata.size
        ),
        globalClass.getString(R.string.path) to metadata.path,
        globalClass.getString(R.string.last_modified) to metadata.lastModified.toFormattedDate()
    )

    fun renderPage(
        page: PdfPageHolder,
        targetWidthPx: Int,
        onFinished: (PdfPageHolder) -> Unit
    ) {
        val renderer = pdfRenderer
        if (renderer == null || closed.get()) {
            onFinished(page)
            return
        }
        page.render(targetWidthPx, scope, mutex, renderer) { success ->
            if (success) {
                synchronized(cacheLock) {
                    cacheOrder.remove(page.index)
                    cacheOrder.addLast(page.index)
                }
                evictCache()
            }
            onFinished(page)
        }
    }

    /** Marks a page as composed; its bitmap must not be evicted. */
    fun onPageComposed(page: PdfPageHolder) {
        synchronized(cacheLock) { composedPages.add(page.index) }
    }

    /**
     * Marks a page as no longer composed. Its bitmap stays cached (that is
     * what makes scrolling back smooth); only a still-pending render is
     * cancelled so off-screen pages do not block the visible one.
     */
    fun onPageDisposed(page: PdfPageHolder) {
        synchronized(cacheLock) { composedPages.remove(page.index) }
        if (page.bitmap == null) page.cancelPendingRender()
        evictCache()
    }

    private fun evictCache() {
        synchronized(cacheLock) {
            var totalBytes = pages.sumOf { it.cachedByteCount }
            if (totalBytes <= MAX_CACHE_BYTES) return
            val evicted = mutableListOf<Int>()
            for (index in cacheOrder) {
                if (totalBytes <= MAX_CACHE_BYTES) break
                if (index in composedPages) continue
                val holder = pages.getOrNull(index) ?: continue
                totalBytes -= holder.cachedByteCount
                holder.recycle()
                evicted.add(index)
            }
            cacheOrder.removeAll(evicted.toSet())
        }
    }

    fun isValid(): Boolean = pdfRenderer isNot null

    override fun onClose() {
        // Called from both the composition's DisposableEffect and
        // ViewerActivity.onDestroy; must be idempotent and must not close
        // the renderer while a render is using it (the old runBlocking
        // version could, and blocked the main thread doing so).
        if (!closed.compareAndSet(false, true)) return
        pages.forEach { it.cancelPendingRender() }
        CoroutineScope(Dispatchers.IO).launch {
            withContext(NonCancellable) {
                mutex.withLock {
                    try {
                        pages.forEach { it.recycle() }
                        pdfRenderer?.close()
                        fileDescriptor?.close()
                    } catch (e: Exception) {
                        logger.logError(e)
                    } finally {
                        pdfRenderer = null
                        fileDescriptor = null
                        scope.cancel()
                    }
                }
            }
        }
    }

    companion object {
        /** Budget for cached page bitmaps (~16 phone-width pages). */
        const val MAX_CACHE_BYTES: Long = 64L * 1024L * 1024L
    }
}
