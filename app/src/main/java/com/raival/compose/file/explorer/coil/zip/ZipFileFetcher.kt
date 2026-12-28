package com.raival.compose.file.explorer.coil.zip

import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import com.raival.compose.file.explorer.common.normalizeArchiveEntryPath
import com.raival.compose.file.explorer.common.readArchiveEntryMetadataByPath
import com.raival.compose.file.explorer.common.readStreamLimited
import com.raival.compose.file.explorer.screen.main.tab.files.holder.ZipFileHolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.lingala.zip4j.ZipFile
import okio.Buffer
import okio.FileSystem

class ZipFileFetcher(
    private val data: ZipFileHolder,
    private val options: Options
) : Fetcher {

    override suspend fun fetch(): FetchResult {
        return withContext(Dispatchers.IO) {
            // First check if it's a supported image type
            val mimeType = getMimeTypeFromExtension(data.uniquePath)

            if (mimeType == null || !mimeType.startsWith("image/")) {
                throw IllegalArgumentException("Unsupported file type: ${data.uniquePath}")
            }

            // Only normalized, non-symlink entries are ever read, and the
            // bytes are counted while streaming: a header that understates
            // the real size cannot exhaust memory.
            val entryPath = normalizeArchiveEntryPath(data.uniquePath)
            val metadata = readArchiveEntryMetadataByPath(data.zipTree.source.file)[entryPath]
                ?: throw IllegalArgumentException(
                    "Entry '$entryPath' not found in zip file"
                )
            if (metadata.isDirectory || metadata.isSymlink) {
                throw IllegalArgumentException("Cannot load entry: $entryPath")
            }
            if (metadata.uncompressedSize > MAX_IMAGE_BYTES) {
                throw IllegalArgumentException(
                    "Image file too large: ${metadata.uncompressedSize / (1024 * 1024)}MB (max 10MB)"
                )
            }

            val bytes = ZipFile(data.zipTree.source.file).use { zip ->
                val header = zip.getFileHeader(metadata.name)
                    ?: throw IllegalArgumentException(
                        "Entry '$entryPath' not found in zip file"
                    )
                zip.getInputStream(header).use { inputStream ->
                    readStreamLimited(inputStream, MAX_IMAGE_BYTES)
                }
            }

            SourceFetchResult(
                source = ImageSource(
                    source = Buffer().write(bytes),
                    fileSystem = FileSystem.SYSTEM,
                    metadata = null
                ),
                mimeType = mimeType,
                dataSource = DataSource.DISK
            )
        }
    }

    private fun getMimeTypeFromExtension(path: String): String? {
        val extension = path.substringAfterLast('.', "").lowercase()
        return when (extension) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "bmp" -> "image/bmp"
            "svg" -> "image/svg+xml"
            "tiff" -> "image/tiff"
            "heic" -> "image/heic"
            else -> null
        }
    }

    // Factory for creating ZipFileFetcher instances
    class Factory : Fetcher.Factory<ZipFileHolder> {
        override fun create(
            data: ZipFileHolder,
            options: Options,
            imageLoader: ImageLoader
        ): Fetcher {
            return ZipFileFetcher(data, options)
        }
    }

    private companion object {
        // Limit to 10MB for images to prevent OOM.
        const val MAX_IMAGE_BYTES = 10L * 1024 * 1024
    }
}
