package com.raival.compose.file.explorer.common

import android.content.Context
import android.media.MediaScannerConnection
import java.io.File

/**
 * Asks MediaStore to re-index paths after local file operations, so created,
 * moved, renamed and deleted files show up correctly in other apps. Scanning
 * a path that no longer exists removes its stale MediaStore entry. Best
 * effort only: a scanner failure must never fail the file operation itself.
 */
object MediaStoreRefresh {

    fun refresh(context: Context, paths: Collection<String>) {
        val distinctPaths = paths.filter { it.isNotEmpty() }.distinct()
        if (distinctPaths.isEmpty()) return
        runCatching {
            MediaScannerConnection.scanFile(
                context.applicationContext,
                distinctPaths.toTypedArray(),
                null,
                null
            )
        }
    }

    fun refresh(context: Context, vararg files: File) {
        refresh(context, files.map { it.absolutePath })
    }
}
