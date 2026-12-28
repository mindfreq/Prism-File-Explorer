package com.raival.compose.file.explorer.screen.main.tab.files.holder

import android.content.Context
import com.raival.compose.file.explorer.App.Companion.globalClass
import com.raival.compose.file.explorer.App.Companion.logger
import com.raival.compose.file.explorer.R
import com.raival.compose.file.explorer.common.ArchiveExtractionBudget
import com.raival.compose.file.explorer.common.ArchiveSafetyLimits
import com.raival.compose.file.explorer.common.MediaStoreRefresh
import com.raival.compose.file.explorer.common.emptyString
import com.raival.compose.file.explorer.common.ensureParentDirectoriesContained
import com.raival.compose.file.explorer.common.joinArchivePath
import com.raival.compose.file.explorer.common.modifyArchiveAtomically
import com.raival.compose.file.explorer.common.normalizeArchiveEntryPath
import com.raival.compose.file.explorer.common.readArchiveEntryMetadataByPath
import com.raival.compose.file.explorer.common.resolveContained
import com.raival.compose.file.explorer.common.showMsg
import com.raival.compose.file.explorer.common.toFormattedSize
import com.raival.compose.file.explorer.common.validateSingleFileName
import com.raival.compose.file.explorer.common.writeFileAtomically
import com.raival.compose.file.explorer.screen.main.tab.files.FilesTab
import com.raival.compose.file.explorer.screen.main.tab.files.misc.ContentCount
import com.raival.compose.file.explorer.screen.main.tab.files.zip.ZipTree
import com.raival.compose.file.explorer.screen.main.tab.files.zip.model.ZipNode
import kotlinx.coroutines.runBlocking
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import java.io.ByteArrayInputStream

class ZipFileHolder(
    val zipTree: ZipTree,
    val node: ZipNode,
) : ContentHolder() {
    override val uniquePath = node.path
    override val displayName = node.name
    var details = emptyString

    override val isFolder = node.isDirectory
    override val lastModified = node.lastModified
    override val size = node.size
    override val extension = node.extension
    override val canRead = true
    override val canWrite = true
    override val canAddNewContent = true

    private var filesCount = 0
    private var foldersCount = 0

    private var contentListCount = ContentCount()

    override suspend fun getDetails(): String {
        if (details.isNotEmpty()) return details

        return createDetails().also {
            details = it
        }
    }

    override suspend fun listContent(): ArrayList<ZipFileHolder> {
        filesCount = 0
        foldersCount = 0

        if (!zipTree.isReady) {
            zipTree.prepare()
        }

        // In case the tab reloaded with new content, the `node` linked to this holder will have the
        // old data, so we need to make sure that the content is up-to-date.
        // This also somewhat apply to the LocalFileHolder, but that get the information of a 'File'
        // which will show latest changes (except the cached stuff).
        val newNode = zipTree.findNodeByPath(uniquePath)

        if (newNode == null) return arrayListOf()

        return newNode.children
            .map {
                ZipFileHolder(zipTree, it).also {
                    if (it.node.isDirectory) foldersCount++ else filesCount++
                }
            }
            .toCollection(arrayListOf<ZipFileHolder>()).also {
                contentListCount = ContentCount(filesCount, foldersCount)
            }
    }

    override suspend fun getParent(): ContentHolder? {
        if (!node.path.contains('/') && node.path.isNotEmpty()) {
            return ZipFileHolder(zipTree, zipTree.getRootNode())
        }

        var parentPath = node.parentPath

        while (parentPath.isNotEmpty()) {
            val parentNode = zipTree.findNodeByPath(parentPath)

            if (parentNode != null) {
                return ZipFileHolder(zipTree, parentNode)
            }

            parentPath = ZipNode(emptyString, parentPath).parentPath
        }

        return zipTree.source.getParent()
    }

    override suspend fun createSubFile(name: String, onCreated: (ContentHolder?) -> Unit) {
        createSubEntry(name, isFolder = false, onCreated)
    }

    override suspend fun createSubFolder(name: String, onCreated: (ContentHolder?) -> Unit) {
        createSubEntry(name, isFolder = true, onCreated)
    }

    /**
     * Creates an empty file/folder entry inside the archive. The name must be
     * a single path segment (it can never escape this folder inside the
     * archive), an existing entry is never overwritten, and the archive file
     * is replaced atomically so a failure cannot corrupt it.
     */
    private fun createSubEntry(
        name: String,
        isFolder: Boolean,
        onCreated: (ContentHolder?) -> Unit
    ) {
        try {
            validateSingleFileName(name)
            val path = joinArchivePath(uniquePath, name)
            val entryName = if (isFolder) "$path/" else path

            modifyArchiveAtomically(zipTree.source.file) { tempArchive ->
                ZipFile(tempArchive).use { zipFile ->
                    if (zipFile.getFileHeader(path) != null ||
                        zipFile.getFileHeader(entryName) != null
                    ) {
                        throw IllegalStateException("Entry already exists in archive: $path")
                    }
                    val params = ZipParameters().apply {
                        fileNameInZip = entryName
                        isOverrideExistingFilesInZip = false
                    }
                    zipFile.addStream(ByteArrayInputStream(ByteArray(0)), params)
                }
            }
            MediaStoreRefresh.refresh(globalClass, zipTree.source.file)

            zipTree.prepare()
            zipTree.findNodeByPath(path)?.let {
                onCreated(ZipFileHolder(zipTree, it))
            } ?: onCreated(null)
        } catch (e: Exception) {
            logger.logError(e)
            onCreated(null)
        }
    }

    override suspend fun getContentCount() = contentListCount

    override suspend fun findFile(name: String) = node.children.find { it.name == name }?.let {
        ZipFileHolder(zipTree, it)
    }

    override suspend fun isValid() = if (zipTree.isReady) {
        (zipTree.source.isValid() && zipTree.findNodeByPath(uniquePath) != null).also { isValid ->
            if (!isValid) globalClass.zipManager.validateArchiveTrees()
        }
    } else {
        zipTree.source.isValid().also { isValid ->
            if (!isValid) globalClass.zipManager.validateArchiveTrees()
        }
    }

    override fun open(
        context: Context,
        anonymous: Boolean,
        skipSupportedExtensions: Boolean,
        customMimeType: String?
    ) {
        val file = zipTree.getExtractionDestinationFile(node)

        if (file != null) {
            file.open(context, anonymous, skipSupportedExtensions, customMimeType)
        } else {
            (globalClass.mainActivityManager.getActiveTab() as? FilesTab)?.extractZipHolderForPreview(
                this
            ) { extractedDirPath ->
                // An empty path means extraction failed; never fall back to
                // opening a stale preview file in that case.
                val file = if (extractedDirPath.isEmpty()) {
                    null
                } else {
                    zipTree.getExtractionDestinationFile(node)
                }
                if (file != null) {
                    zipTree.addExtractedFile(node, file)
                    file.open(context, anonymous, skipSupportedExtensions, customMimeType)
                } else {
                    showMsg(R.string.failed_to_extract_file)
                }
            }
        }
    }

    /**
     * Extracts this entry into the preview folder and returns that folder's
     * path, or an empty string on failure. The destination is containment
     * checked, symbolic-link entries are refused, the extracted size is
     * budgeted while streaming, and the file is written atomically so a
     * failed extraction never leaves a partial preview behind.
     */
    suspend fun extractForPreview(): String {
        return try {
            val entryPath = normalizeArchiveEntryPath(node.path)
            val metadata = readArchiveEntryMetadataByPath(zipTree.source.file)[entryPath]
                ?: throw IllegalStateException("Entry not found in archive: $entryPath")
            if (metadata.isDirectory || metadata.isSymlink) {
                throw IllegalStateException("Entry cannot be previewed: $entryPath")
            }

            val destinationDir = zipTree.createExtractionDestinationDirFor(node)
            val destinationFile = resolveContained(
                zipTree.cleanOnExitDir.file,
                entryPath,
                treatBackslashAsSeparator = true
            )
            ensureParentDirectoriesContained(zipTree.cleanOnExitDir.file, destinationFile)

            val budget = ArchiveExtractionBudget(
                maxTotalBytes = ArchiveSafetyLimits.MAX_PREVIEW_BYTES,
                maxEntryBytes = ArchiveSafetyLimits.MAX_PREVIEW_BYTES
            )
            ZipFile(zipTree.source.file).use { zipFile ->
                val header = zipFile.getFileHeader(metadata.name)
                    ?: throw IllegalStateException("Entry not found in archive: $entryPath")
                zipFile.getInputStream(header).use { input ->
                    writeFileAtomically(
                        destination = destinationFile,
                        overwrite = true,
                        expectedSize = metadata.uncompressedSize
                            .takeIf { it >= 0 }
                    ) { output ->
                        budget.copyEntry(
                            input = input,
                            output = output,
                            entryName = entryPath,
                            compressedSize = metadata.compressedSize,
                            declaredUncompressedSize = metadata.uncompressedSize
                        )
                    }
                }
            }
            destinationDir.absolutePath
        } catch (e: Exception) {
            logger.logError(e)
            emptyString
        }
    }

    private suspend fun createDetails(): String {
        val separator = " | "
        return buildString {
            append(getLastModifiedDate())
            if (node.isDirectory) {
                if (globalClass.preferencesManager.showFolderContentCount) {
                    append(separator)
                    append(getFormattedFileCount())
                }
            } else {
                append(separator)
                append(node.size.toFormattedSize())
                append(separator)
                append(node.extension)
            }
        }
    }

    private suspend fun getFormattedFileCount(): String {
        if (filesCount == 0 && foldersCount == 0) {
            runBlocking {
                listContent().forEach {
                    if (it.node.isDirectory) foldersCount++
                    else filesCount++
                }
            }
        }

        return getFormattedFileCount(
            filesCount,
            foldersCount
        )
    }
}