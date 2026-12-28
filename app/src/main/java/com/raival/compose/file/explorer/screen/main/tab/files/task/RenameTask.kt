package com.raival.compose.file.explorer.screen.main.tab.files.task

import com.raival.compose.file.explorer.App.Companion.globalClass
import com.raival.compose.file.explorer.App.Companion.logger
import com.raival.compose.file.explorer.R
import com.raival.compose.file.explorer.common.MediaStoreRefresh
import com.raival.compose.file.explorer.common.emptyString
import com.raival.compose.file.explorer.common.isArchivePathContained
import com.raival.compose.file.explorer.common.joinArchivePath
import com.raival.compose.file.explorer.common.lexists
import com.raival.compose.file.explorer.common.normalizeArchiveEntryPath
import com.raival.compose.file.explorer.common.renameFileNoOverwrite
import com.raival.compose.file.explorer.common.rewriteZipAtomically
import com.raival.compose.file.explorer.common.toFormattedDate
import com.raival.compose.file.explorer.common.validateArchiveFile
import com.raival.compose.file.explorer.common.validateSingleFileName
import com.raival.compose.file.explorer.screen.main.tab.files.holder.ContentHolder
import com.raival.compose.file.explorer.screen.main.tab.files.holder.LocalFileHolder
import com.raival.compose.file.explorer.screen.main.tab.files.holder.ZipFileHolder
import com.raival.compose.file.explorer.screen.main.tab.files.misc.FileMimeType.apkFileType
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CancellationException

class RenameTask(val sourceContent: List<ContentHolder>) : Task() {
    private var parameters: RenameTaskParameters? = null
    private var pendingContent = arrayListOf<RenameContentItem>()

    override val metadata = System.currentTimeMillis().toFormattedDate().let { time ->
        TaskMetadata(
            id = id,
            creationTime = time,
            title = globalClass.resources.getString(R.string.rename),
            subtitle = globalClass.resources.getString(R.string.task_subtitle, sourceContent.size),
            displayDetails = sourceContent.joinToString(", ") { it.displayName },
            fullDetails = buildString {
                sourceContent.forEachIndexed { index, source ->
                    append(source.displayName)
                    append("\n")
                }
                append("\n")
                append(time)
            },
            isCancellable = true,
            canMoveToBackground = false
        )
    }

    override val progressMonitor = TaskProgressMonitor(
        status = TaskStatus.PENDING,
        taskTitle = metadata.title,
    )

    override fun getCurrentStatus() = progressMonitor.status

    override suspend fun validate() = sourceContent.find { !it.isValid() } == null

    private fun markAsFailed(info: String) {
        progressMonitor.apply {
            status = TaskStatus.FAILED
            summary = info
            progress = 0f
        }
    }

    private fun markAsAborted() {
        progressMonitor.apply {
            status = TaskStatus.PAUSED
            summary = globalClass.getString(R.string.task_aborted)
        }
    }

    override suspend fun run() {
        if (parameters == null) {
            markAsFailed(globalClass.getString(R.string.unable_to_continue_task))
            return
        }
        run(parameters!!)
    }

    override suspend fun run(params: TaskParameters) {
        parameters = params as RenameTaskParameters
        progressMonitor.status = TaskStatus.RUNNING
        protect = false

        // Check abortion early
        if (aborted) {
            markAsAborted()
            return
        }

        if (sourceContent.isEmpty()) {
            markAsFailed(globalClass.resources.getString(R.string.task_summary_no_src))
            return
        }

        // Validate the regular expression
        try {
            if (parameters!!.toFind.isNotEmpty() && parameters!!.useRegex) {
                parameters!!.toFind.toRegex()
            }
        } catch (e: Exception) {
            logger.logError(e)
            markAsFailed(
                globalClass.resources.getString(
                    R.string.task_summary_failed,
                    e.message ?: emptyString
                )
            )
            return
        }

        if (sourceContent.any { it is ZipFileHolder && it.zipTree.source.extension == apkFileType }) {
            markAsFailed(globalClass.getString(R.string.apk_read_only))
            return
        }

        progressMonitor.apply {
            processName = globalClass.resources.getString(R.string.preparing)
            progress = 0.05f
        }

        if (pendingContent.isEmpty()) {
            sourceContent.forEachIndexed { index, content ->
                pendingContent.add(
                    RenameContentItem(
                        source = content,
                        newPath = getNewPath(
                            content = content,
                            newName = parameters!!.newName,
                            index = index,
                        ),
                        status = TaskContentStatus.PENDING
                    )
                )
            }
        }

        progressMonitor.apply {
            totalContent = pendingContent.size
            processName = globalClass.getString(R.string.renaming)
            progress = 0.1f
        }

        // Check source type only once using the first item
        val sampleContent = sourceContent.first()
        when (sampleContent) {
            is ZipFileHolder -> handleZipFileRenaming()
            is LocalFileHolder -> try {
                handleLocalFileRenaming()
            } catch (e: Exception) {
                logger.logError(e)
                markAsFailed(
                    globalClass.resources.getString(
                        R.string.task_summary_failed,
                        e.message ?: emptyString
                    )
                )
            }
            else -> {
                markAsFailed(globalClass.getString(R.string.unsupported_source_type))
                return
            }
        }

        if (progressMonitor.status == TaskStatus.RUNNING) {
            progressMonitor.apply {
                status = TaskStatus.SUCCESS
                progress = 1.0f
                processName = globalClass.getString(R.string.completed)
                summary = globalClass.getString(R.string.task_completed)
            }
        }
    }

    private suspend fun handleLocalFileRenaming() {
        // Validate the whole batch before renaming anything: every new name
        // must be a single segment inside the same folder, destinations must
        // be distinct, and no destination may already exist. A rename never
        // overwrites another file.
        val planned = pendingContent
            .filter { it.status == TaskContentStatus.PENDING }
            .map { item ->
                val localFile = item.source as LocalFileHolder
                val newFile = File(item.newPath)
                val parent = localFile.file.absoluteFile.parentFile
                require(parent != null && newFile.absoluteFile.parentFile?.canonicalPath ==
                        parent.canonicalPath) {
                    "Renamed file would leave its folder: ${item.newPath}"
                }
                validateSingleFileName(newFile.name)
                item to newFile
            }
        val destinationPaths = planned.map { it.second.absolutePath }
        require(destinationPaths.size == destinationPaths.toSet().size) {
            "Multiple files would be renamed to the same name"
        }
        for ((item, newFile) in planned) {
            val sourceFile = (item.source as LocalFileHolder).file
            if (lexists(newFile) && sourceFile.canonicalPath != newFile.canonicalPath) {
                throw IllegalStateException(
                    "A file with the new name already exists: ${newFile.name}"
                )
            }
        }

        val changedPaths = mutableListOf<String>()
        try {
            planned.forEachIndexed { index, (itemToRename, newFile) ->
                if (aborted) {
                    markAsAborted()
                    return
                }

                val progressPercent = 0.1f + (0.8f * (index.toFloat() / planned.size))
                progressMonitor.apply {
                    contentName = itemToRename.source.displayName
                    remainingContent = planned.size - (index + 1)
                    progress = progressPercent
                }

                val localFile = itemToRename.source as LocalFileHolder
                renameFileNoOverwrite(localFile.file, newFile)
                itemToRename.status = TaskContentStatus.SUCCESS
                changedPaths.add(localFile.file.absolutePath)
                changedPaths.add(newFile.absolutePath)
            }
        } catch (e: Exception) {
            logger.logError(e)
            markAsFailed(
                globalClass.resources.getString(
                    R.string.task_summary_failed,
                    e.message ?: emptyString
                )
            )
        } finally {
            MediaStoreRefresh.refresh(globalClass, changedPaths)
        }
    }

    private suspend fun handleZipFileRenaming() {
        val zipFileHolder = sourceContent.first() as ZipFileHolder
        val sourceZipFile = zipFileHolder.zipTree.source.file

        try {
            if (aborted) {
                markAsAborted()
                return
            }

            progressMonitor.apply {
                progress = 0.15f
            }

            // Map of normalized old entry path -> normalized new entry path.
            // The new name must be a single segment in the same archive
            // folder, so a rename can never move an entry elsewhere in (or
            // out of) the archive.
            val renameMap = mutableMapOf<String, String>()
            pendingContent.filter { it.status == TaskContentStatus.PENDING }.forEach { item ->
                val zipHolder = item.source as ZipFileHolder
                val oldPath = normalizeArchiveEntryPath(zipHolder.uniquePath)
                // The computed new path must stay in the same archive folder;
                // a name containing separators is rejected, not truncated.
                val requestedParent = item.newPath.trimEnd('/')
                    .substringBeforeLast('/', emptyString)
                require(requestedParent == oldPath.substringBeforeLast('/', emptyString)) {
                    "Renamed entry would leave its folder: ${item.newPath}"
                }
                val newName = validateSingleFileName(
                    item.newPath.trimEnd('/').substringAfterLast('/')
                )
                val parentPath = oldPath.substringBeforeLast('/', emptyString)
                val newPath = joinArchivePath(parentPath, newName)
                require(newPath !in renameMap.values) {
                    "Multiple entries would be renamed to the same name: $newPath"
                }
                renameMap[oldPath] = newPath
            }

            // Validate the whole archive first (unsafe names, duplicates,
            // symlink entries, size/ratio limits) and refuse to rename onto
            // an entry that already exists and is not itself being renamed.
            val entries = validateArchiveFile(sourceZipFile)
            val existingPaths = entries
                .map { normalizeArchiveEntryPath(it.name) }
                .toSet()
            for ((oldPath, newPath) in renameMap) {
                if (newPath != oldPath && newPath in existingPaths &&
                    newPath !in renameMap.keys
                ) {
                    throw IllegalStateException(
                        "An entry with the new name already exists in the archive: $newPath"
                    )
                }
                // Renaming a folder onto/into itself or a descendant would
                // corrupt the tree structure.
                if (newPath != oldPath && isArchivePathContained(oldPath, newPath)) {
                    throw IllegalStateException(
                        "Cannot rename a folder into itself: $oldPath"
                    )
                }
            }
            val symlinkEntries = entries.filter { it.isSymlink }
                .map { normalizeArchiveEntryPath(it.name) }
                .toSet()

            progressMonitor.apply {
                progress = 0.2f
            }

            // Rewrite into a temporary sibling and replace the original by
            // rename only after the new archive is complete. Duplicate
            // results are rejected by the rewrite itself. Aborting or
            // failing leaves the original byte-for-byte intact.
            rewriteZipAtomically(
                archive = sourceZipFile,
                symlinkEntryNames = symlinkEntries,
                shouldAbort = { aborted },
                onEntryProcessed = { processed, total, entryName ->
                    progressMonitor.apply {
                        contentName = entryName
                        progress = 0.2f + (0.7f * (processed.toFloat() / total))
                    }
                }
            ) { entryName, _ ->
                renameMap[entryName] ?: run {
                    // Entry inside a renamed folder: rewrite its prefix
                    // segment by segment (never a plain string prefix, so
                    // renaming "a" cannot affect "a2/file").
                    val folderPath = renameMap.keys
                        .filter { entryName.startsWith("$it/") }
                        .maxByOrNull { it.length }
                    if (folderPath == null) {
                        entryName
                    } else {
                        renameMap.getValue(folderPath) +
                            entryName.removePrefix(folderPath)
                    }
                }
            }

            MediaStoreRefresh.refresh(globalClass, sourceZipFile)

            pendingContent.filter { it.status == TaskContentStatus.PENDING }.forEach { item ->
                item.status = TaskContentStatus.SUCCESS
            }
        } catch (_: CancellationException) {
            markAsAborted()
        } catch (e: Exception) {
            logger.logError(e)
            markAsFailed(
                globalClass.resources.getString(
                    R.string.task_summary_failed,
                    e.message ?: emptyString
                )
            )
        }
    }

    override suspend fun continueTask() {
        if (parameters == null) {
            markAsFailed(globalClass.getString(R.string.unable_to_continue_task))
            return
        }
        run(parameters!!)
    }

    override fun setParameters(params: TaskParameters) {
        parameters = params as RenameTaskParameters
    }

    private fun getNewPath(
        content: ContentHolder,
        newName: String,
        index: Int,
    ): String {
        val file = File(content.uniquePath)

        // 1. Deconstruct the original path and file name
        val parentPath = file.parent?.let { "$it/" } ?: emptyString
        val originalFileName = file.name

        if (sourceContent.size == 1) return parentPath + newName + if (content.uniquePath.endsWith(
                File.separator
            )
        ) File.separator else emptyString

        val newFileName = originalFileName.transformFileName(
            newName = newName,
            index = index,
            textToFind = parameters!!.toFind,
            replaceText = parameters!!.toReplace,
            useRegex = parameters!!.useRegex,
            onLastModified = { content.lastModified }
        )

        // 2. Reconstruct the full path
        // Also, preserve the trailing slash if the original path was a directory
        return parentPath + newFileName + if (content.uniquePath.endsWith(File.separatorChar) && !newFileName.endsWith(
                File.separator
            )
        ) File.separator else emptyString
    }

    companion object {
        /**
         * Pattern Syntax:
         * - {p} -> file name without extension (e.g., "document" from "document.txt")
         * - {s} -> file extension (e.g., "txt" from "document.txt")
         * - {e} -> file extension with a dot (e.g., ".txt" from "document.txt")
         * - {t} -> file's last modified time (formatted as "yyyyMMdd_HHmmss")
         * - {n} -> number increment (e.g., {0} -> 0, 1, 2...; {1} -> 1, 2, 3...)
         * - {zn} -> zero-padded number increment (e.g., {z0} -> 0, 1...; {zz0} -> 00, 01...; {zzz1} -> 001, 002...)
         */
        fun String.transformFileName(
            newName: String,
            index: Int,
            textToFind: String,
            replaceText: String,
            useRegex: Boolean,
            onLastModified: () -> Long
        ): String {
            val nameWithoutExtension = substringBeforeLast('.', missingDelimiterValue = this)
            val extension = substringAfterLast('.', missingDelimiterValue = emptyString)
            val lastModifiedTime by lazy {
                val sdf = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                sdf.format(Date(onLastModified()))
            }
            val placeholderRegex = Regex("""\{([^{}]+)\}""")
            val zeroPaddedRegex = Regex("""^(z+)(\d+)$""")
            var newFileName = newName.replace(placeholderRegex) { matchResult ->
                val token = matchResult.groupValues[1]
                val zMatch = zeroPaddedRegex.matchEntire(token)
                when {
                    token == "p" -> nameWithoutExtension
                    token == "s" -> extension
                    token == "e" -> if (extension.isEmpty()) emptyString else ".${extension}"
                    token == "t" -> lastModifiedTime
                    zMatch != null -> {
                        val zPart = zMatch.groupValues[1]
                        val numberPart = zMatch.groupValues[2]
                        val paddingWidth = zPart.length
                        val startNumber = numberPart.toInt()
                        (startNumber + index).toString().padStart(paddingWidth, '0')
                    }

                    token.toIntOrNull() != null -> {
                        val startNumber = token.toInt()
                        (startNumber + index).toString()
                    }

                    else -> matchResult.value
                }
            }

            if (textToFind.isNotEmpty()) {
                newFileName = when (useRegex) {
                    true -> newFileName.replace(textToFind.toRegex(), replaceText)
                    false -> newFileName.replace(textToFind, replaceText)
                }
            }

            return newFileName
        }
    }

    internal data class RenameContentItem(
        val source: ContentHolder,
        val newPath: String,
        var status: TaskContentStatus
    )
}