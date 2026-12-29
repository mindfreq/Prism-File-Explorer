package com.raival.compose.file.explorer.provider

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import androidx.core.content.ContextCompat
import com.raival.compose.file.explorer.R
import java.io.File
import java.io.IOException

/** One storage volume exposed as a DocumentsProvider root / picker start. */
data class StorageRoot(
    val id: String,
    val title: String,
    /** Shown under [title] in the system picker (Root.COLUMN_SUMMARY). */
    val summary: String,
    val dir: File,
    val isPrimary: Boolean,
    val isRemovable: Boolean
)

/**
 * Shared Android-side helpers for [PrismDocumentsProvider] and the
 * GET_CONTENT picker: which volumes exist, whether the app currently has
 * storage access, and extension-based MIME lookup. No new permissions are
 * involved; everything here reads state the app already declares.
 */
object StorageRoots {

    /**
     * True when the app can actually read/write shared storage right now:
     * all-files access (`MANAGE_EXTERNAL_STORAGE`) on API 30+, the legacy
     * read/write runtime permissions below that. Mirrors `BaseActivity`.
     */
    fun hasStorageAccess(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager()
        }
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Internal shared storage first, then each removable volume (SD card,
     * USB) that is currently mounted. Removable roots are derived from
     * `getExternalFilesDirs` (whose per-volume app dir sits four levels
     * below the volume root), the same approach the main UI's storage list
     * uses; this works on every API level from 26 up, unlike
     * `StorageVolume.getDirectory()` (API 30+). Labels/removability come
     * from [StorageManager] when available.
     *
     * This is called on every provider request rather than cached, so a
     * volume mounted/unmounted between calls is picked up and document IDs
     * for a vanished volume simply stop resolving.
     */
    fun roots(context: Context): List<StorageRoot> {
        val result = mutableListOf<StorageRoot>()
        val seenCanonicalPaths = mutableSetOf<String>()

        val primaryDir = Environment.getExternalStorageDirectory()
        result.add(
            StorageRoot(
                id = PRIMARY_ROOT_ID,
                // Named after the app, like other file managers' roots, so
                // users recognise whose root this is in DocumentsUI; the
                // volume itself is the summary line underneath.
                title = context.getString(R.string.app_name),
                summary = context.getString(R.string.internal_storage),
                dir = primaryDir,
                isPrimary = true,
                isRemovable = false
            )
        )
        canonicalPathOrNull(primaryDir)?.let { seenCanonicalPaths.add(it) }

        val storageManager =
            context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
        val removable = mutableListOf<StorageRoot>()
        val externalFilesDirs = try {
            ContextCompat.getExternalFilesDirs(context, null)
        } catch (_: Exception) {
            emptyArray<File?>()
        }
        for (appDir in externalFilesDirs) {
            // <volume>/Android/data/<package>/files -> <volume>
            val volumeDir = appDir?.parentFile?.parentFile?.parentFile?.parentFile
                ?: continue
            if (!volumeDir.isDirectory) continue
            val canonicalPath = canonicalPathOrNull(volumeDir) ?: continue
            if (!seenCanonicalPaths.add(canonicalPath)) continue

            var title = volumeDir.name.ifEmpty { "Storage" }
            var isRemovable = true
            try {
                val volume = storageManager?.getStorageVolume(volumeDir)
                if (volume != null) {
                    volume.getDescription(context)?.takeIf { it.isNotBlank() }
                        ?.let { title = it }
                    isRemovable = volume.isRemovable
                }
            } catch (_: Exception) {
                // Keep the directory-name title; a label lookup must never
                // take the whole root list down.
            }
            removable.add(
                StorageRoot(
                    id = removableRootId(volumeDir.name, canonicalPath),
                    title = title,
                    summary = context.getString(R.string.app_name),
                    dir = volumeDir,
                    isPrimary = false,
                    isRemovable = isRemovable
                )
            )
        }
        result.addAll(removable.sortedBy { it.title.lowercase() })
        return result
    }

    fun primaryRoot(context: Context): StorageRoot = roots(context).first()

    /** MIME type for a file by extension; directories get the SAF dir type. */
    fun mimeTypeForFile(file: File): String {
        if (file.isDirectory) return DocumentsContract.Document.MIME_TYPE_DIR
        val extension = extensionOf(file.name) ?: return OCTET_STREAM_MIME_TYPE
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
            ?: OCTET_STREAM_MIME_TYPE
    }

    /** Preferred extension for a MIME type, or null if unknown/wildcard. */
    fun extensionForMimeType(mimeType: String?): String? {
        val normalized = normalizeMimeType(mimeType) ?: return null
        if (normalized.contains('*')) return null
        if (normalized == OCTET_STREAM_MIME_TYPE) return null
        if (normalized == DocumentsContract.Document.MIME_TYPE_DIR) return null
        return MimeTypeMap.getSingleton().getExtensionFromMimeType(normalized)
    }

    private fun canonicalPathOrNull(file: File): String? = try {
        file.canonicalPath
    } catch (_: IOException) {
        null
    }
}
