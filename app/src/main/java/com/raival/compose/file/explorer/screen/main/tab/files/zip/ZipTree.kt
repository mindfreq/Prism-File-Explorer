package com.raival.compose.file.explorer.screen.main.tab.files.zip

import com.raival.compose.file.explorer.App.Companion.globalClass
import com.raival.compose.file.explorer.App.Companion.logger
import com.raival.compose.file.explorer.R
import com.raival.compose.file.explorer.common.ArchiveEntryMetadata
import com.raival.compose.file.explorer.common.ArchiveSafetyLimits
import com.raival.compose.file.explorer.common.emptyString
import com.raival.compose.file.explorer.common.isFileContained
import com.raival.compose.file.explorer.common.isSymbolicLink
import com.raival.compose.file.explorer.common.lexists
import com.raival.compose.file.explorer.common.normalizeArchiveEntryPath
import com.raival.compose.file.explorer.common.readArchiveEntryMetadata
import com.raival.compose.file.explorer.common.resolveContained
import com.raival.compose.file.explorer.common.toUuid
import com.raival.compose.file.explorer.screen.main.tab.files.holder.LocalFileHolder
import com.raival.compose.file.explorer.screen.main.tab.files.holder.ZipFileHolder
import com.raival.compose.file.explorer.screen.main.tab.files.zip.model.ZipNode
import java.io.File

class ZipTree(
    val source: LocalFileHolder,
) {
    var timeStamp = source.lastModified
    val cleanOnExitDir = LocalFileHolder(
        file = File(globalClass.cleanOnExitDir.file, source.uniquePath.toUuid().toString()).apply {
            // The preview folder must be a real directory we control. If a
            // symlink was planted at this predictable path, remove the link
            // itself instead of extracting through it.
            if (isSymbolicLink(this)) {
                delete()
            }
            if (!exists()) {
                mkdirs()
            }
        }
    )
    val extractedFiles = hashMapOf<String, LocalFileHolder>()
    private val nodes = hashMapOf<String, ZipNode>()

    // Entry metadata captured during build(). Thumbnail fetches and preview
    // extraction used to re-open the archive and map every header per item.
    @Volatile
    private var metadataByPath: Map<String, ArchiveEntryMetadata>? = null

    fun metadataFor(normalizedPath: String): ArchiveEntryMetadata? {
        metadataByPath?.let { return it[normalizedPath] }
        val loaded = com.raival.compose.file.explorer.common
            .readArchiveEntryMetadataByPath(source.file)
        metadataByPath = loaded
        return loaded[normalizedPath]
    }

    private val root = ZipNode(
        name = source.displayName,
        path = emptyString,
        isDirectory = true,
        lastModified = 0,
        lastAccessed = 0,
        size = 0
    )

    var isReady = false
        private set

    fun getRelatedNode(extractedFile: LocalFileHolder): ZipNode? {
        // Canonical, segment-aware containment: a sibling folder whose name
        // merely starts with the preview folder's name must not match, and a
        // symlinked preview file must not map back into the archive.
        if (isSymbolicLink(extractedFile.file)) return null
        if (!isFileContained(cleanOnExitDir.file, extractedFile.file)) return null
        val basePath = cleanOnExitDir.file.canonicalPath
        val filePath = extractedFile.file.canonicalPath
        if (filePath == basePath) return null
        val relativePath = filePath.removePrefix(basePath + File.separator)
            .replace(File.separatorChar, '/')
        val normalized = runCatching { normalizeArchiveEntryPath(relativePath) }
            .getOrNull() ?: return null
        return findNodeByPath(normalized)
    }

    /**
     * Folder a preview extraction of [node] would be written into. Always
     * inside [cleanOnExitDir]; throws if the node path would escape it.
     */
    fun createExtractionDestinationDirFor(node: ZipNode): File {
        return if (node.parentPath.isEmpty()) {
            cleanOnExitDir.file
        } else {
            resolveContained(
                cleanOnExitDir.file,
                node.parentPath,
                treatBackslashAsSeparator = true
            )
        }
    }

    /**
     * The already-extracted preview file for [node], or null if there is
     * none. A planted symlink, a directory, or a stale file whose size no
     * longer matches the archive entry is not handed out for opening.
     */
    fun getExtractionDestinationFile(node: ZipNode): LocalFileHolder? {
        val file = runCatching {
            resolveContained(
                cleanOnExitDir.file,
                node.path,
                treatBackslashAsSeparator = true
            )
        }.getOrNull() ?: return null

        if (isSymbolicLink(file) || !file.isFile) return null
        if (!node.isDirectory && node.size >= 0 && file.length() != node.size) {
            return null
        }

        return LocalFileHolder(file)
    }

    fun getRootNode() = root

    fun createRootContentHolder() = ZipFileHolder(this, root)

    fun findNodeByPath(path: String) = nodes[path]

    fun reset() {
        isReady = false
        metadataByPath = null
        timeStamp = source.lastModified
    }

    fun prepare() {
        build()
    }

    private fun build() {
        isReady = false
        metadataByPath = null
        nodes.clear()
        nodes[emptyString] = root.apply { children.clear() }

        val entries = try {
            readArchiveEntryMetadata(source.file)
        } catch (e: Exception) {
            logger.logError(e)
            globalClass.showMsg(R.string.invalid_zip)
            isReady = true
            return
        }

        if (entries.size > ArchiveSafetyLimits.MAX_ENTRIES) {
            // Refuse to build a tree for an archive with an unreasonable
            // entry count instead of exhausting memory.
            logger.logError(
                IllegalStateException(
                    "Archive has too many entries (${entries.size}, " +
                        "limit ${ArchiveSafetyLimits.MAX_ENTRIES}): ${source.uniquePath}"
                )
            )
            globalClass.showMsg(R.string.invalid_zip)
            isReady = true
            return
        }

        metadataByPath = entries.mapNotNull { entry ->
            runCatching { normalizeArchiveEntryPath(entry.name) }.getOrNull()
                ?.let { it to entry }
        }.toMap()
        buildTree(entries)
        isReady = true
    }

    private fun buildTree(entries: List<ArchiveEntryMetadata>) {
        val seenPaths = HashSet<String>()
        val filePaths = HashSet<String>()
        var skippedEntries = 0

        for (entry in entries) {
            // Unsafe names (absolute paths, "..", backslash traversal) and
            // symbolic-link entries never become nodes, so they can never be
            // opened, extracted or copied out of the archive.
            val normalizedPath = runCatching {
                normalizeArchiveEntryPath(entry.name)
            }.getOrNull()
            if (normalizedPath == null || entry.isSymlink) {
                skippedEntries++
                continue
            }
            if (!seenPaths.add(normalizedPath)) {
                // Duplicate entry names are ambiguous (which copy would be
                // extracted?); keep the first and ignore the rest.
                skippedEntries++
                continue
            }
            // An entry below a file entry ("a" is a file, "a/b" exists) or a
            // file entry where a folder already has children cannot be
            // represented or extracted safely.
            val segments = normalizedPath.split('/')
            val hasFileAncestor = (1 until segments.size).any { length ->
                segments.subList(0, length).joinToString("/") in filePaths
            }
            val existingNode = nodes[normalizedPath]
            if (hasFileAncestor ||
                (!entry.isDirectory && existingNode != null && existingNode.children.isNotEmpty())
            ) {
                skippedEntries++
                continue
            }
            if (!entry.isDirectory) {
                filePaths.add(normalizedPath)
            }

            var currentNode = root
            var currentPath = root.path
            for ((index, segment) in segments.withIndex()) {
                val isLastSegment = index == segments.lastIndex
                currentPath = if (currentPath.isEmpty()) segment else "$currentPath/$segment"
                // Map lookup, not children.find: a flat folder with tens of
                // thousands of entries made tree building quadratic.
                val childNode = nodes[currentPath]
                if (childNode == null) {
                    val newNode = ZipNode(
                        name = segment,
                        path = currentPath,
                        isDirectory = if (isLastSegment) entry.isDirectory else true,
                        lastModified = if (isLastSegment) entry.lastModified else 0,
                        lastAccessed = 0,
                        size = if (isLastSegment && !entry.isDirectory) {
                            entry.uncompressedSize.coerceAtLeast(0)
                        } else {
                            0
                        },
                        compressedSize = if (isLastSegment) {
                            entry.compressedSize.coerceAtLeast(0)
                        } else {
                            0
                        }
                    )
                    currentNode.children.add(newNode)
                    nodes[currentPath] = newNode
                    currentNode = newNode
                } else {
                    currentNode = childNode
                }
            }
        }

        if (skippedEntries > 0) {
            logger.logWarning(
                "Skipped $skippedEntries unsafe, duplicate or symbolic-link " +
                    "entries in archive: ${source.uniquePath}"
            )
        }
    }

    fun checkExtractedFiles(): ArrayList<LocalFileHolder> {
        val result = arrayListOf<LocalFileHolder>()
        extractedFiles.forEach { item ->
            val file = item.value
            if (file.hasSourceChanged() && lexists(file.file) && !isSymbolicLink(file.file)) {
                result.add(file)
            }
        }
        return result
    }

    fun addExtractedFile(node: ZipNode, file: LocalFileHolder) {
        // Only track preview files that really live inside the preview
        // folder; anything else must not be written back into the archive.
        if (isSymbolicLink(file.file)) return
        if (!isFileContained(cleanOnExitDir.file, file.file)) return
        extractedFiles[node.path] = file
    }
}
