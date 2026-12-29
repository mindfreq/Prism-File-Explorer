package com.raival.compose.file.explorer.screen.main.tab.files.coil

import com.raival.compose.file.explorer.screen.main.tab.files.holder.ContentHolder
import com.raival.compose.file.explorer.screen.main.tab.files.misc.FileMimeType.apkFileType
import com.raival.compose.file.explorer.screen.main.tab.files.misc.FileMimeType.audioFileType
import com.raival.compose.file.explorer.screen.main.tab.files.misc.FileMimeType.imageFileType
import com.raival.compose.file.explorer.screen.main.tab.files.misc.FileMimeType.pdfFileType
import com.raival.compose.file.explorer.screen.main.tab.files.misc.FileMimeType.videoFileType

fun canUseCoil(contentHolder: ContentHolder): Boolean {
    return (contentHolder.isFile()
            && imageFileType.contains(contentHolder.extension)
            || videoFileType.contains(contentHolder.extension)
            || audioFileType.contains(contentHolder.extension)
            || contentHolder.extension == apkFileType
            || contentHolder.extension == pdfFileType)
}
/**
 * Negative cache for thumbnail failures. Without it, a file Coil cannot
 * decode (corrupt image, no album art, unreadable PDF) re-runs the
 * retriever/renderer every time it scrolls back into view. Keyed by
 * path+mtime so a replaced file is retried. Bounded to avoid
 * unbounded growth in huge folders.
 */
object ThumbnailFailures {
    private const val MAX_ENTRIES = 512
    private val failures = LinkedHashSet<String>()

    private fun key(holder: ContentHolder): String =
        "${holder.uniquePath}:${holder.lastModified}"

    @Synchronized
    fun isKnownFailure(holder: ContentHolder): Boolean = key(holder) in failures

    @Synchronized
    fun record(holder: ContentHolder) {
        if (failures.size >= MAX_ENTRIES) {
            failures.iterator().let { if (it.hasNext()) { it.next(); it.remove() } }
        }
        failures.add(key(holder))
    }
}
