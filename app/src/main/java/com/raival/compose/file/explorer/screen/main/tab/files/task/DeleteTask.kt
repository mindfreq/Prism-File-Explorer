package com.raival.compose.file.explorer.screen.main.tab.files.task

import com.raival.compose.file.explorer.App.Companion.globalClass
import com.raival.compose.file.explorer.App.Companion.logger
import com.raival.compose.file.explorer.R
import com.raival.compose.file.explorer.common.MediaStoreRefresh
import com.raival.compose.file.explorer.common.deleteTreeNoFollow
import com.raival.compose.file.explorer.common.emptyString
import com.raival.compose.file.explorer.common.isArchivePathContained
import com.raival.compose.file.explorer.common.normalizeArchiveEntryPath
import com.raival.compose.file.explorer.common.rewriteZipAtomically
import com.raival.compose.file.explorer.common.toFormattedDate
import com.raival.compose.file.explorer.common.validateArchiveFile
import com.raival.compose.file.explorer.screen.main.tab.files.holder.ContentHolder
import com.raival.compose.file.explorer.screen.main.tab.files.holder.LocalFileHolder
import com.raival.compose.file.explorer.screen.main.tab.files.holder.ZipFileHolder
import com.raival.compose.file.explorer.screen.main.tab.files.misc.FileMimeType.apkFileType
import java.util.concurrent.CancellationException

class DeleteTask(
    val sourceContent: List<ContentHolder>
) : Task() {
    private var parameters: DeleteTaskParameters? = null
    private var pendingContent = arrayListOf<DeleteContentItem>()

    override val metadata = System.currentTimeMillis().toFormattedDate().let { time ->
        TaskMetadata(
            id = id,
            creationTime = time,
            title = globalClass.resources.getString(R.string.delete),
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
            canMoveToBackground = true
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
        parameters = params as DeleteTaskParameters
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

        if (sourceContent.any { it is ZipFileHolder && it.zipTree.source.extension == apkFileType }) {
            markAsFailed(globalClass.getString(R.string.apk_read_only))
            return
        }

        progressMonitor.apply {
            processName = globalClass.resources.getString(R.string.preparing)
            progress = 0.05f
        }

        if (pendingContent.isEmpty()) {
            sourceContent.forEach { content ->
                pendingContent.add(
                    DeleteContentItem(source = content, status = TaskContentStatus.PENDING)
                )
            }
        }

        progressMonitor.apply {
            totalContent = pendingContent.size
            processName = globalClass.getString(R.string.deleting)
            progress = 0.1f
        }

        // Check source type only once using the first item
        val sampleContent = sourceContent.first()
        when (sampleContent) {
            is LocalFileHolder -> handleLocalFileDeletion()
            is ZipFileHolder -> handleZipFileDeletion()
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
                summary = globalClass.getString(
                    R.string.task_completed
                )
            }
        }
    }

    private suspend fun handleLocalFileDeletion() {
        val changedPaths = mutableListOf<String>()
        pendingContent.forEachIndexed { index, itemToDelete ->
            if (aborted) {
                markAsAborted()
                return
            }

            if (itemToDelete.status == TaskContentStatus.PENDING) {
                val progressPercent = 0.1f + (0.8f * (index.toFloat() / pendingContent.size))

                progressMonitor.apply {
                    contentName = itemToDelete.source.displayName
                    remainingContent = pendingContent.size - (index + 1)
                    progress = progressPercent
                }

                try {
                    val localFile = itemToDelete.source as LocalFileHolder
                    // Never follow symbolic links while deleting: a link is
                    // unlinked itself, its target is left untouched.
                    if (deleteTreeNoFollow(localFile.file)) {
                        itemToDelete.status = TaskContentStatus.SUCCESS
                        changedPaths.add(localFile.file.absolutePath)
                    } else {
                        throw Exception(globalClass.getString(R.string.failed_to_delete_file))
                    }
                } catch (e: Exception) {
                    logger.logError(e)
                    markAsFailed(
                        globalClass.resources.getString(
                            R.string.task_summary_failed,
                            e.message ?: emptyString
                        )
                    )
                    MediaStoreRefresh.refresh(globalClass, changedPaths)
                    return
                }
            }
        }
        MediaStoreRefresh.refresh(globalClass, changedPaths)
    }

    private suspend fun handleZipFileDeletion() {
        val zipFileHolder = sourceContent.first() as ZipFileHolder
        val sourceZipFile = zipFileHolder.zipTree.source.file

        try {
            if (aborted) {
                markAsAborted()
                return
            }

            progressMonitor.apply {
                processName = globalClass.getString(R.string.updating)
                progress = 0.15f
            }

            // Normalized entry paths to delete. Folder deletions match their
            // whole subtree segment by segment, so deleting "a" can never
            // delete the sibling "a2/file".
            val pathsToDelete = pendingContent
                .filter { it.status == TaskContentStatus.PENDING }
                .map { normalizeArchiveEntryPath((it.source as ZipFileHolder).uniquePath) }
                .toSet()

            // Validate the whole archive first (unsafe names, duplicates,
            // symlink entries, size/ratio limits). Any problem aborts the
            // deletion with the original archive untouched.
            val entries = validateArchiveFile(sourceZipFile)
            val symlinkEntries = entries.filter { it.isSymlink }
                .map { normalizeArchiveEntryPath(it.name) }
                .toSet()

            progressMonitor.apply {
                progress = 0.2f
            }

            // Rewrite into a temporary sibling and replace the original by
            // rename only after the new archive is complete. Aborting or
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
                val shouldDelete = pathsToDelete.any { pathToDelete ->
                    isArchivePathContained(pathToDelete, entryName)
                }
                if (shouldDelete) null else entryName
            }

            MediaStoreRefresh.refresh(globalClass, sourceZipFile)

            // The archive was replaced successfully, so every requested
            // deletion (including virtual folders without their own entry)
            // is done.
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
        parameters = params as DeleteTaskParameters
    }

    internal data class DeleteContentItem(
        val source: ContentHolder,
        var status: TaskContentStatus
    )
}