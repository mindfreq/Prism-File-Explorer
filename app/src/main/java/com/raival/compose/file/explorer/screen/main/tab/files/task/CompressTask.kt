package com.raival.compose.file.explorer.screen.main.tab.files.task

import com.raival.compose.file.explorer.App.Companion.globalClass
import com.raival.compose.file.explorer.App.Companion.logger
import com.raival.compose.file.explorer.R
import com.raival.compose.file.explorer.common.MediaStoreRefresh
import com.raival.compose.file.explorer.common.createTempSibling
import com.raival.compose.file.explorer.common.emptyString
import com.raival.compose.file.explorer.common.isFileContained
import com.raival.compose.file.explorer.common.lexists
import com.raival.compose.file.explorer.common.moveFileIntoPlace
import com.raival.compose.file.explorer.common.readArchiveEntryMetadata
import com.raival.compose.file.explorer.common.scanTreeForArchive
import com.raival.compose.file.explorer.common.toFormattedDate
import com.raival.compose.file.explorer.common.validateArchiveEntries
import com.raival.compose.file.explorer.screen.main.tab.files.holder.ContentHolder
import com.raival.compose.file.explorer.screen.main.tab.files.holder.LocalFileHolder
import net.lingala.zip4j.ZipFile
import java.io.File

class CompressTask(
    val sourceContent: List<ContentHolder>
) : Task() {
    private var parameters: CompressTaskParameters? = null
    private var pendingContent = arrayListOf<TaskContentItem>()

    override val metadata = System.currentTimeMillis().toFormattedDate().let { time ->
        TaskMetadata(
            id = id,
            creationTime = time,
            title = globalClass.resources.getString(R.string.compress),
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
        parameters = params as CompressTaskParameters
        progressMonitor.status = TaskStatus.RUNNING
        protect = false

        if (aborted) {
            markAsAborted()
            return
        }

        if (sourceContent.isEmpty()) {
            markAsFailed(globalClass.resources.getString(R.string.task_summary_no_src))
            return
        }

        progressMonitor.apply {
            processName = globalClass.resources.getString(R.string.preparing)
            progress = 0.05f
        }

        val destinationFile = File(parameters!!.destPath)
        var tempFile: File? = null

        try {
            validateCompressionRequest(destinationFile)

            if (pendingContent.isEmpty()) {
                sourceContent.forEach { content ->
                    pendingContent.add(
                        TaskContentItem(
                            content = content,
                            relativePath = content.displayName,
                            status = TaskContentStatus.PENDING,
                            destinationPath = destinationFile.absolutePath
                        )
                    )
                }
            }

            progressMonitor.apply {
                totalContent = pendingContent.size
                processName = globalClass.getString(R.string.compressing)
                progress = 0.1f
            }

            if (aborted) {
                markAsAborted()
                return
            }

            // Build the archive in a temporary sibling and move it into
            // place only when complete: a failure or abort never leaves a
            // partial archive at the destination, and an existing file is
            // never overwritten or appended to.
            tempFile = createTempSibling(destinationFile)
            // zip4j creates the archive itself; remove the empty placeholder.
            tempFile.delete()

            ZipFile(tempFile).use { zipOut ->
                pendingContent.forEachIndexed { index, itemToCompress ->
                    if (aborted) {
                        markAsAborted()
                        return
                    }

                    if (itemToCompress.status == TaskContentStatus.PENDING) {
                        val progressPercent =
                            0.1f + (0.9f * (index.toFloat() / pendingContent.size))

                        progressMonitor.apply {
                            contentName = itemToCompress.content.displayName
                            remainingContent = pendingContent.size - (index + 1)
                            progress = progressPercent
                        }

                        val sourceFile = (itemToCompress.content as LocalFileHolder).file
                        if (sourceFile.isDirectory) {
                            zipOut.addFolder(sourceFile)
                        } else {
                            zipOut.addFile(sourceFile)
                        }
                        itemToCompress.status = TaskContentStatus.SUCCESS
                    }
                }
            }

            if (aborted) {
                markAsAborted()
                return
            }

            // Verify the finished archive parses and obeys the same safety
            // limits before it becomes the destination file.
            validateArchiveEntries(
                readArchiveEntryMetadata(tempFile),
                maxCompressionRatio = Double.POSITIVE_INFINITY
            )
            moveFileIntoPlace(tempFile, destinationFile, overwrite = false)
            tempFile = null
            MediaStoreRefresh.refresh(globalClass, destinationFile)
        } catch (e: Exception) {
            logger.logError(e)
            if (progressMonitor.status == TaskStatus.RUNNING) {
                markAsFailed(
                    globalClass.resources.getString(
                        R.string.task_summary_failed,
                        e.message ?: emptyString
                    )
                )
            }
            return
        } finally {
            tempFile?.let { if (lexists(it)) it.delete() }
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

    /**
     * Rejects requests that could lose data or archive content from outside
     * the selection: non-local sources, an existing destination, a
     * destination inside a folder being compressed (the archive would try to
     * contain itself), duplicate top-level names, and trees containing
     * symbolic links or an unreasonable number/size of files.
     */
    private fun validateCompressionRequest(destinationFile: File) {
        val destinationParent = destinationFile.absoluteFile.parentFile
            ?: throw IllegalStateException("Destination has no parent folder")
        if (!destinationParent.isDirectory) {
            throw IllegalStateException(
                "Destination folder does not exist: ${destinationParent.path}"
            )
        }
        if (lexists(destinationFile)) {
            throw IllegalStateException(
                "A file with this name already exists: ${destinationFile.name}"
            )
        }

        val topLevelNames = HashSet<String>()
        for (content in sourceContent) {
            val localContent = content as? LocalFileHolder
                ?: throw IllegalStateException(
                    "Only local files can be compressed: ${content.displayName}"
                )
            if (!topLevelNames.add(localContent.displayName)) {
                throw IllegalStateException(
                    "Multiple selected items have the same name: ${localContent.displayName}"
                )
            }
            if (localContent.file.isDirectory &&
                isFileContained(localContent.file, destinationFile)
            ) {
                throw IllegalStateException(
                    "The archive cannot be created inside a folder being compressed"
                )
            }
            if (localContent.file.canonicalPath == destinationFile.canonicalPath) {
                throw IllegalStateException(
                    "The archive cannot overwrite a file being compressed"
                )
            }
            // Also enforces the entry-count and total-size limits and
            // rejects symbolic links anywhere in the tree.
            scanTreeForArchive(localContent.file)
        }
    }

    override fun setParameters(params: TaskParameters) {
        parameters = params as CompressTaskParameters
    }

    override suspend fun continueTask() {
        if (parameters == null) {
            markAsFailed(globalClass.getString(R.string.unable_to_continue_task))
            return
        }
        // Items already added to a discarded temporary archive must be
        // compressed again on resume.
        pendingContent.forEach { it.status = TaskContentStatus.PENDING }
        run(parameters!!)
    }
}
