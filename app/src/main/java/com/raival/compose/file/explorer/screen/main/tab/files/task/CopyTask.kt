package com.raival.compose.file.explorer.screen.main.tab.files.task

import com.raival.compose.file.explorer.App.Companion.globalClass
import com.raival.compose.file.explorer.App.Companion.logger
import com.raival.compose.file.explorer.R
import com.raival.compose.file.explorer.common.ArchiveEntryMetadata
import com.raival.compose.file.explorer.common.ArchiveExtractionBudget
import com.raival.compose.file.explorer.common.ArchiveSafetyLimits
import com.raival.compose.file.explorer.common.MediaStoreRefresh
import com.raival.compose.file.explorer.common.UnsafeFileOperationException
import com.raival.compose.file.explorer.common.copyFileVerified
import com.raival.compose.file.explorer.common.copyStreamLimited
import com.raival.compose.file.explorer.common.createTempSibling
import com.raival.compose.file.explorer.common.deleteTreeNoFollow
import com.raival.compose.file.explorer.common.emptyString
import com.raival.compose.file.explorer.common.ensureDirectoryContained
import com.raival.compose.file.explorer.common.ensureParentDirectoriesContained
import com.raival.compose.file.explorer.common.isArchivePathContained
import com.raival.compose.file.explorer.common.isFileContained
import com.raival.compose.file.explorer.common.isSymbolicLink
import com.raival.compose.file.explorer.common.joinArchivePath
import com.raival.compose.file.explorer.common.lexists
import com.raival.compose.file.explorer.common.modifyArchiveAtomically
import com.raival.compose.file.explorer.common.moveFileIntoPlace
import com.raival.compose.file.explorer.common.moveFileVerified
import com.raival.compose.file.explorer.common.normalizeArchiveEntryPath
import com.raival.compose.file.explorer.common.normalizeLocalRelativePath
import com.raival.compose.file.explorer.common.readArchiveEntryMetadataByPath
import com.raival.compose.file.explorer.common.resolveContained
import com.raival.compose.file.explorer.common.toFormattedDate
import com.raival.compose.file.explorer.common.toRelativeString
import com.raival.compose.file.explorer.common.validateArchiveEntries
import com.raival.compose.file.explorer.common.writeFileAtomically
import com.raival.compose.file.explorer.common.listFilesAndEmptyDirs
import com.raival.compose.file.explorer.screen.main.tab.files.holder.ContentHolder
import com.raival.compose.file.explorer.screen.main.tab.files.holder.LocalFileHolder
import com.raival.compose.file.explorer.screen.main.tab.files.holder.ZipFileHolder
import com.raival.compose.file.explorer.screen.main.tab.files.misc.FileMimeType.apkFileType
import kotlinx.coroutines.runBlocking
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Copy/move between local folders and archives.
 *
 * Safety rules enforced here:
 * - Every destination is resolved with canonical containment inside the chosen
 *   destination folder/archive folder; archive entry names can never escape
 *   it (Zip Slip, absolute paths, "..", backslashes, prefix siblings and
 *   symlinked parents are all rejected).
 * - Symbolic-link sources and archive symlink entries are refused, and a
 *   destination symlink is replaced itself, never written through.
 * - Extraction is budgeted (entry count, per-entry and total uncompressed
 *   size, compression ratio) on the bytes actually produced.
 * - Files land via a temporary sibling + atomic rename, so a failed copy
 *   never leaves a partial destination or truncates the file it replaces.
 * - Writing into an archive happens on a temporary copy that replaces the
 *   original only after the result validates; conflicts pause with the
 *   temporary copy kept for resume.
 * - On move, a source is deleted only after its destination was verified.
 */
class CopyTask(
    val sourceFiles: List<ContentHolder>,
    val deleteSourceFiles: Boolean
) : Task() {
    private var parameters: CopyTaskParameters? = null
    private val pendingFiles: ArrayList<TaskContentItem> = arrayListOf()

    /** Temporary working copy of a destination archive, until committed. */
    private var zipDestinationTempFile: File? = null
    private var zipDestinationModified = false

    /** Metadata of the source archive, keyed by normalized entry path. */
    private var sourceArchiveMetadata: Map<String, ArchiveEntryMetadata> = emptyMap()

    /** Budget for data landing uncompressed on disk (extraction). */
    private val extractionBudget = ArchiveExtractionBudget()

    /** Budget for archive-to-archive copies (recompressed, so no ratio cap). */
    private val zipCopyBudget =
        ArchiveExtractionBudget(maxCompressionRatio = Double.POSITIVE_INFINITY)

    private val mediaPathsToRefresh = mutableSetOf<String>()
    private var destinationMetadataCache: Pair<String, Map<String, ArchiveEntryMetadata>>? =
        null
    private var taskFailureMessage: String? = null

    override val metadata = createTaskMetadata()
    override val progressMonitor = TaskProgressMonitor(
        status = TaskStatus.PENDING,
        taskTitle = metadata.title,
    )

    override fun getCurrentStatus() = progressMonitor.status
    override suspend fun validate() = sourceFiles.all { it.isValid() && it.canRead }

    override suspend fun run() {
        if (parameters == null) {
            markAsFailed(globalClass.getString(R.string.unable_to_continue_task))
            return
        }
        run(parameters!!)
    }

    override suspend fun run(params: TaskParameters) {
        parameters = params as? CopyTaskParameters

        if (!initializeTask()) return

        val destHolder = parameters?.destHolder
        if (destHolder is ZipFileHolder && destHolder.zipTree.source.extension == apkFileType) {
            markAsFailed(globalClass.getString(R.string.apk_read_only))
            return
        }

        try {
            executeTaskBasedOnSourceType()
            if (progressMonitor.status == TaskStatus.RUNNING) {
                // Commit a destination archive before deleting any source,
                // so a failed commit leaves every source untouched.
                commitZipDestination()
            }
            if (deleteSourceFiles && progressMonitor.status == TaskStatus.RUNNING) {
                performSourceDeletion()
            }
            finalizeTask()
        } catch (e: Exception) {
            discardZipDestinationTemp()
            handleTaskError(e)
        } finally {
            MediaStoreRefresh.refresh(globalClass, mediaPathsToRefresh)
            mediaPathsToRefresh.clear()
        }
    }

    override suspend fun continueTask() {
        parameters?.let { run(it) } ?: run {
            markAsFailed(globalClass.resources.getString(R.string.task_summary_missing_destination))
        }
    }

    override fun setParameters(params: TaskParameters) {
        parameters = params as? CopyTaskParameters
    }

    // Private helper methods

    private fun createTaskMetadata(): TaskMetadata {
        val time = System.currentTimeMillis().toFormattedDate()
        return TaskMetadata(
            id = id,
            creationTime = time,
            title = globalClass.resources.getString(
                if (deleteSourceFiles) R.string.move else R.string.copy
            ),
            subtitle = globalClass.resources.getString(R.string.task_subtitle, sourceFiles.size),
            displayDetails = sourceFiles.joinToString(", ") { it.displayName },
            fullDetails = buildString {
                sourceFiles.forEach { source ->
                    appendLine(source.displayName)
                }
                appendLine()
                append(time)
            },
            isCancellable = true,
            canMoveToBackground = true
        )
    }

    private fun initializeTask(): Boolean {
        progressMonitor.status = TaskStatus.RUNNING
        aborted = false
        protect = false

        if (sourceFiles.isEmpty()) {
            markAsFailed(globalClass.resources.getString(R.string.task_summary_no_src))
            return false
        }

        parameters?.let { params ->
            if (!validateDestination(params.destHolder)) {
                return false
            }
        } ?: run {
            markAsFailed(globalClass.resources.getString(R.string.task_summary_missing_destination))
            return false
        }

        return true
    }

    private fun failValidation(message: String): Boolean {
        markAsFailed(message)
        return false
    }

    private fun validateDestination(destHolder: ContentHolder): Boolean {
        val firstSource = sourceFiles.first()
        val invalidDest =
            globalClass.resources.getString(R.string.task_summary_invalid_dest)

        if (destHolder !is LocalFileHolder && destHolder !is ZipFileHolder) {
            return failValidation(
                globalClass.getString(R.string.unsupported_source_destination_combination)
            )
        }
        // All sources must be of one kind and come from one folder, otherwise
        // relative destination paths would be ambiguous.
        when (firstSource) {
            is LocalFileHolder -> {
                if (sourceFiles.any { it !is LocalFileHolder }) {
                    return failValidation(invalidDest)
                }
                val parentPaths = sourceFiles
                    .map { (it as LocalFileHolder).file.absoluteFile.parentFile?.canonicalPath }
                    .toSet()
                if (parentPaths.size != 1 || parentPaths.first() == null) {
                    return failValidation(invalidDest)
                }
            }

            is ZipFileHolder -> {
                if (sourceFiles.any { it !is ZipFileHolder }) {
                    return failValidation(invalidDest)
                }
                if (sourceFiles.any { (it as ZipFileHolder).node.path.isEmpty() }) {
                    return failValidation(invalidDest)
                }
                val archivePaths = sourceFiles
                    .map { (it as ZipFileHolder).zipTree.source.file.canonicalPath }
                    .toSet()
                val parentPaths = sourceFiles
                    .map { (it as ZipFileHolder).node.parentPath }
                    .toSet()
                if (archivePaths.size != 1 || parentPaths.size != 1) {
                    return failValidation(invalidDest)
                }
            }

            else -> return failValidation(
                globalClass.getString(R.string.unsupported_source_destination_combination)
            )
        }

        if (destHolder is LocalFileHolder && !destHolder.file.isDirectory) {
            return failValidation(invalidDest)
        }
        if (destHolder is ZipFileHolder) {
            if (!destHolder.zipTree.source.file.isFile || !destHolder.node.isDirectory) {
                return failValidation(invalidDest)
            }
            if (destHolder.node.path.isNotEmpty() &&
                runCatching { normalizeArchiveEntryPath(destHolder.node.path) }.isFailure
            ) {
                return failValidation(invalidDest)
            }
        }

        // Local sources into a local folder: never into the source folder
        // itself (same-folder copy) or into a source folder's subtree.
        if (firstSource is LocalFileHolder && destHolder is LocalFileHolder) {
            val destPath = destHolder.file.canonicalPath
            for (source in sourceFiles) {
                val sourceFile = (source as LocalFileHolder).file
                if (sourceFile.absoluteFile.parentFile?.canonicalPath == destPath) {
                    return failValidation(invalidDest)
                }
                if (sourceFile.isDirectory && !isSymbolicLink(sourceFile) &&
                    isFileContained(sourceFile, destHolder.file)
                ) {
                    return failValidation(invalidDest)
                }
            }
        }

        // Local sources into an archive: the archive itself must not be one
        // of the sources or live inside a source folder.
        if (firstSource is LocalFileHolder && destHolder is ZipFileHolder) {
            val archiveFile = destHolder.zipTree.source.file
            for (source in sourceFiles) {
                val sourceFile = (source as LocalFileHolder).file
                if (sourceFile.canonicalPath == archiveFile.canonicalPath) {
                    return failValidation(invalidDest)
                }
                if (sourceFile.isDirectory && !isSymbolicLink(sourceFile) &&
                    isFileContained(sourceFile, archiveFile)
                ) {
                    return failValidation(invalidDest)
                }
            }
        }

        // Archive sources into the same archive: never into the source folder
        // itself or into a source folder's subtree.
        if (firstSource is ZipFileHolder && destHolder is ZipFileHolder &&
            firstSource.zipTree.source.file.canonicalPath ==
            destHolder.zipTree.source.file.canonicalPath
        ) {
            val destPath = destHolder.node.path
            for (source in sourceFiles) {
                val sourceNode = (source as ZipFileHolder).node
                if (sourceNode.parentPath == destPath) {
                    return failValidation(invalidDest)
                }
                if (sourceNode.isDirectory &&
                    isArchivePathContained(sourceNode.path, destPath)
                ) {
                    return failValidation(invalidDest)
                }
            }
        }

        return true
    }

    private fun executeTaskBasedOnSourceType() {
        val sample = sourceFiles.first()
        val destHolder = parameters!!.destHolder
        val sourcePath = runBlocking { sample.getParent()?.uniquePath ?: emptyString }

        when {
            sample is LocalFileHolder && destHolder is LocalFileHolder ->
                copyLocalFiles(sourcePath, destHolder)

            sample is LocalFileHolder && destHolder is ZipFileHolder ->
                copyLocalFilesToZip(sourcePath, destHolder)

            sample is ZipFileHolder && destHolder is LocalFileHolder ->
                copyZipFilesToLocal(sourcePath, destHolder)

            sample is ZipFileHolder && destHolder is ZipFileHolder ->
                copyZipFilesToZip(sourcePath, destHolder)

            else ->
                throw IllegalStateException(globalClass.getString(R.string.unsupported_source_destination_combination))
        }
    }

    private fun markAsFailed(info: String) {
        progressMonitor.apply {
            status = TaskStatus.FAILED
            summary = info
        }
    }

    private fun handleTaskError(e: Exception) {
        logger.logError(e)
        markAsFailed(
            globalClass.resources.getString(
                R.string.task_summary_failed,
                e.message ?: globalClass.getString(R.string.unknown_error)
            )
        )
    }

    private fun finalizeTask() {
        if (progressMonitor.status != TaskStatus.RUNNING) return

        val summaryText = buildString {
            pendingFiles.forEach { content ->
                append(content.content.displayName)
                append(" -> ")
                append(content.status.name)
                content.failureMessage?.let { append(": ").append(it) }
                append("\n")
            }
            taskFailureMessage?.let { append(it).append("\n") }
        }
        val hasFailures = pendingFiles.any { it.status == TaskContentStatus.FAILED } ||
            taskFailureMessage != null

        // A leftover temporary archive at this point was never committed;
        // discard it so no partial archive remains next to the destination.
        discardZipDestinationTemp()

        progressMonitor.apply {
            status = if (hasFailures) TaskStatus.FAILED else TaskStatus.SUCCESS
            if (!hasFailures) progress = 1.0f
            summary = summaryText.ifEmpty { globalClass.getString(R.string.task_completed) }
        }
    }

    /**
     * Builds the pending item list once, validating every relative path and,
     * for archive sources, the selected entries against the safety limits
     * before anything is written.
     */
    private fun preparePendingFiles(sourcePath: String) {
        if (pendingFiles.isNotEmpty()) return

        val destHolder = parameters!!.destHolder
        val involvesArchive = sourceFiles.first() is ZipFileHolder ||
            destHolder is ZipFileHolder

        sourceFiles.forEach { source ->
            pendingFiles.addAll(listFilesWithRelativePath(sourcePath, source))
        }

        if (involvesArchive && pendingFiles.size > ArchiveSafetyLimits.MAX_ENTRIES) {
            throw UnsafeFileOperationException(
                "Too many entries to process (${pendingFiles.size}, " +
                    "limit ${ArchiveSafetyLimits.MAX_ENTRIES})"
            )
        }

        val relativePaths = pendingFiles.map { it.relativePath }
        if (relativePaths.size != relativePaths.toSet().size) {
            throw UnsafeFileOperationException(
                "Selected items would be copied to the same destination"
            )
        }

        if (sourceFiles.first() is ZipFileHolder) {
            val sourceArchive = (sourceFiles.first() as ZipFileHolder).zipTree.source.file
            sourceArchiveMetadata = readArchiveEntryMetadataByPath(sourceArchive)
            val selectedMetadata = pendingFiles
                .filter { it.content.isFile() }
                .map { item ->
                    val entryPath = (item.content as ZipFileHolder).node.path
                    sourceArchiveMetadata[entryPath]
                        ?: throw UnsafeFileOperationException(
                            "Entry not found in archive: $entryPath"
                        )
                }
            // Extraction to disk gets the full limits including compression
            // ratio; archive-to-archive copies are recompressed, so the
            // ratio cap does not apply there.
            validateArchiveEntries(
                selectedMetadata,
                maxCompressionRatio = if (destHolder is ZipFileHolder) {
                    Double.POSITIVE_INFINITY
                } else {
                    ArchiveSafetyLimits.MAX_COMPRESSION_RATIO
                }
            )
        }

        if (sourceFiles.first() is LocalFileHolder && destHolder is ZipFileHolder) {
            val totalBytes = pendingFiles
                .filter { it.content.isFile() }
                .sumOf { (it.content as LocalFileHolder).file.length() }
            if (totalBytes > ArchiveSafetyLimits.MAX_TOTAL_UNCOMPRESSED_BYTES) {
                throw UnsafeFileOperationException(
                    "Files are too large to archive safely " +
                        "(limit ${ArchiveSafetyLimits.MAX_TOTAL_UNCOMPRESSED_BYTES} bytes)"
                )
            }
        }
    }

    private fun updateProgress(index: Int, itemName: String) {
        progressMonitor.apply {
            contentName = itemName
            remainingContent = pendingFiles.size - (index + 1)
            progress = (index + 1f) / pendingFiles.size
        }
    }

    private fun handleConflict(item: TaskContentItem): Boolean {
        return when (commonConflictResolution) {
            TaskContentStatus.SKIP -> {
                item.status = TaskContentStatus.SKIP
                true
            }

            TaskContentStatus.ASK -> {
                item.status = TaskContentStatus.CONFLICT
                progressMonitor.status = TaskStatus.CONFLICT
                globalClass.taskManager.taskInterceptor.interceptTask(item, this)
                false // Pause execution
            }

            TaskContentStatus.REPLACE -> {
                item.status = TaskContentStatus.REPLACE
                true
            }

            else -> true
        }
    }

    private fun isItemActionable(item: TaskContentItem): Boolean {
        return item.status == TaskContentStatus.PENDING ||
            item.status == TaskContentStatus.REPLACE ||
            item.status == TaskContentStatus.CONFLICT
    }

    private fun markItemFailed(item: TaskContentItem, e: Exception) {
        logger.logError(e)
        item.status = TaskContentStatus.FAILED
        item.failureMessage = e.message ?: globalClass.getString(R.string.unknown_error)
    }

    // Destination archive handling

    /**
     * Returns the temporary working copy of the destination archive, creating
     * it from the current archive on first use. It is kept across conflict
     * pauses so already-applied items are not lost, and only replaces the
     * real archive in [commitZipDestination].
     */
    private fun ensureZipDestinationTemp(destinationHolder: ZipFileHolder): File {
        zipDestinationTempFile?.let { tempFile ->
            if (tempFile.isFile) return tempFile
            if (pendingFiles.any { it.status == TaskContentStatus.SUCCESS }) {
                throw IllegalStateException(
                    "Temporary archive was lost; the task cannot resume safely"
                )
            }
            zipDestinationTempFile = null
        }
        val archiveFile = destinationHolder.zipTree.source.file
        val tempFile = createTempSibling(archiveFile)
        try {
            FileInputStream(archiveFile).use { input ->
                FileOutputStream(tempFile).use { output ->
                    copyStreamLimited(input, output, Long.MAX_VALUE)
                    output.flush()
                    runCatching { output.fd.sync() }
                }
            }
        } catch (e: Exception) {
            tempFile.delete()
            throw e
        }
        zipDestinationTempFile = tempFile
        return tempFile
    }

    private fun discardZipDestinationTemp() {
        zipDestinationTempFile?.let { tempFile ->
            if (lexists(tempFile)) tempFile.delete()
        }
        zipDestinationTempFile = null
        zipDestinationModified = false
    }

    /**
     * Validates the temporary destination archive and replaces the real one
     * with it. If nothing was actually written, the temporary copy is simply
     * discarded and the archive is left untouched. Any validation failure
     * throws, leaving the original archive intact and sources undeleted.
     */
    private fun commitZipDestination() {
        val tempFile = zipDestinationTempFile ?: return
        val destinationHolder = parameters!!.destHolder as? ZipFileHolder
        if (destinationHolder == null || !zipDestinationModified) {
            discardZipDestinationTemp()
            return
        }

        val archiveFile = destinationHolder.zipTree.source.file
        val committedMetadata = readArchiveEntryMetadataByPath(tempFile)
        // Every item reported as copied must really be present, complete, in
        // the archive that is about to replace the original.
        for (item in pendingFiles.filter { it.status == TaskContentStatus.SUCCESS }) {
            val targetPath = item.destinationPath
                ?: throw IllegalStateException(
                    "Copied entry has no destination: ${item.content.displayName}"
                )
            if (item.content.isFile()) {
                val expectedSize = when (val content = item.content) {
                    is LocalFileHolder -> content.file.length()
                    is ZipFileHolder -> content.node.size
                    else -> -1L
                }
                val actualSize = committedMetadata[targetPath]?.uncompressedSize
                if (actualSize == null || (expectedSize >= 0 && actualSize != expectedSize)) {
                    throw IllegalStateException(
                        "Copied entry could not be verified in the archive: $targetPath"
                    )
                }
            } else {
                val present = committedMetadata.keys.any { entryPath ->
                    isArchivePathContained(targetPath, entryPath)
                }
                if (!present) {
                    throw IllegalStateException(
                        "Copied folder could not be verified in the archive: $targetPath"
                    )
                }
            }
        }

        moveFileIntoPlace(tempFile, archiveFile, overwrite = true)
        zipDestinationTempFile = null
        zipDestinationModified = false
        mediaPathsToRefresh.add(archiveFile.absolutePath)
    }

    // Source deletion (move)

    private fun performSourceDeletion() {
        if (!deleteSourceFiles) return
        if (progressMonitor.status != TaskStatus.RUNNING) return

        progressMonitor.processName =
            globalClass.resources.getString(R.string.deleting_source_files)

        when (val sample = sourceFiles.first()) {
            is LocalFileHolder -> deleteLocalSources()
            is ZipFileHolder -> deleteZipSources(sample)
        }
    }

    /** True only if the item's destination exists with the expected size. */
    private fun verifyDestination(item: TaskContentItem): Boolean {
        val destHolder = parameters!!.destHolder
        val destinationPath = item.destinationPath ?: return false
        return try {
            when (destHolder) {
                is LocalFileHolder -> {
                    val destinationFile = File(destinationPath)
                    if (item.content.isFile()) {
                        val expectedSize = when (val content = item.content) {
                            is LocalFileHolder ->
                                if (lexists(content.file)) content.file.length() else -1L
                            is ZipFileHolder -> content.node.size
                            else -> -1L
                        }
                        destinationFile.isFile && !isSymbolicLink(destinationFile) &&
                            (expectedSize < 0 || destinationFile.length() == expectedSize)
                    } else {
                        destinationFile.isDirectory && !isSymbolicLink(destinationFile)
                    }
                }

                is ZipFileHolder -> {
                    val archiveFile = destHolder.zipTree.source.file
                    val cacheKey = "${archiveFile.absolutePath}:${archiveFile.length()}:" +
                        archiveFile.lastModified()
                    val metadata = destinationMetadataCache
                        ?.takeIf { it.first == cacheKey }?.second
                        ?: readArchiveEntryMetadataByPath(archiveFile).also {
                            destinationMetadataCache = cacheKey to it
                        }
                    if (item.content.isFile()) {
                        val expectedSize = when (val content = item.content) {
                            is LocalFileHolder -> content.file.length()
                            is ZipFileHolder -> content.node.size
                            else -> -1L
                        }
                        val actualSize = metadata[destinationPath]?.uncompressedSize
                        actualSize != null &&
                            (expectedSize < 0 || actualSize == expectedSize)
                    } else {
                        metadata.keys.any { entryPath ->
                            isArchivePathContained(destinationPath, entryPath)
                        }
                    }
                }

                else -> false
            }
        } catch (e: Exception) {
            logger.logError(e)
            false
        }
    }

    private fun deleteLocalSources() {
        val successfulItems = pendingFiles.filter { it.status == TaskContentStatus.SUCCESS }

        successfulItems.forEachIndexed { index, item ->
            if (aborted) {
                progressMonitor.status = TaskStatus.PAUSED
                return
            }

            progressMonitor.apply {
                remainingContent = successfulItems.size - (index + 1)
                contentName = item.content.displayName
                progress = (index + 1f) / successfulItems.size
            }

            val sourceFile = (item.content as LocalFileHolder).file
            if (!lexists(sourceFile)) {
                // Already moved atomically during the copy phase.
                mediaPathsToRefresh.add(sourceFile.absolutePath)
                return@forEachIndexed
            }
            if (!verifyDestination(item)) {
                item.status = TaskContentStatus.FAILED
                item.failureMessage =
                    "Destination could not be verified, source kept: ${sourceFile.name}"
                return@forEachIndexed
            }
            if (deleteTreeNoFollow(sourceFile)) {
                mediaPathsToRefresh.add(sourceFile.absolutePath)
            } else {
                item.status = TaskContentStatus.FAILED
                item.failureMessage =
                    "Copied, but the source could not be deleted: ${sourceFile.name}"
            }
        }

        // Clean up source folders that are now empty, but only when every
        // item inside them was moved successfully. A skipped or failed item
        // keeps its folder (and everything in it) in place.
        sourceFiles.forEach { content ->
            val file = (content as LocalFileHolder).file
            if (!file.isDirectory || isSymbolicLink(file)) return@forEach
            val topName = content.displayName
            val allMoved = pendingFiles
                .filter {
                    it.relativePath == topName || it.relativePath.startsWith("$topName/")
                }
                .all { it.status == TaskContentStatus.SUCCESS }
            if (allMoved && containsOnlyDirectories(file)) {
                if (deleteTreeNoFollow(file)) {
                    mediaPathsToRefresh.add(file.absolutePath)
                }
            }
        }
    }

    private fun containsOnlyDirectories(root: File): Boolean {
        val stack = ArrayDeque<File>()
        stack.add(root)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            if (isSymbolicLink(current) || !current.isDirectory) return false
            current.listFiles()?.forEach { stack.add(it) }
        }
        return true
    }

    private fun deleteZipSources(sample: ZipFileHolder) {
        val successfulItems = pendingFiles.filter { it.status == TaskContentStatus.SUCCESS }
        val pathsToRemove = mutableListOf<String>()

        for (item in successfulItems) {
            val entryPath = (item.content as ZipFileHolder).node.path
            if (!verifyDestination(item)) {
                item.status = TaskContentStatus.FAILED
                item.failureMessage =
                    "Destination could not be verified, source kept: ${item.content.displayName}"
            } else {
                pathsToRemove.add(entryPath)
            }
        }

        // Also remove the directory entries of source folders whose whole
        // contents moved successfully.
        for (source in sourceFiles) {
            val zipSource = source as ZipFileHolder
            if (!zipSource.node.isDirectory) continue
            val folderItems = pendingFiles.filter {
                it.relativePath == zipSource.displayName ||
                    it.relativePath.startsWith("${zipSource.displayName}/")
            }
            val allMoved = folderItems.isNotEmpty() &&
                folderItems.all { it.status == TaskContentStatus.SUCCESS }
            // Only remove the folder entry if every real entry under it is
            // already scheduled for removal, so an unselected or failed
            // entry can never be deleted along with the folder.
            val remainingEntries = sourceArchiveMetadata.keys.filter { entryPath ->
                entryPath != zipSource.node.path &&
                    isArchivePathContained(zipSource.node.path, entryPath) &&
                    entryPath !in pathsToRemove
            }
            if (allMoved && remainingEntries.isEmpty() &&
                zipSource.node.path !in pathsToRemove
            ) {
                pathsToRemove.add(zipSource.node.path)
            }
        }

        if (pathsToRemove.isEmpty()) return

        progressMonitor.apply {
            totalContent = pathsToRemove.size
            remainingContent = 0
            contentName = emptyString
            progress = -1f
        }

        try {
            // Remove entries from a temporary copy and replace the archive
            // atomically, so a failure cannot corrupt the source archive.
            modifyArchiveAtomically(sample.zipTree.source.file) { tempArchive ->
                ZipFile(tempArchive).use { zipFile ->
                    zipFile.removeFiles(pathsToRemove)
                }
            }
            mediaPathsToRefresh.add(sample.zipTree.source.file.absolutePath)
        } catch (e: Exception) {
            logger.logError(e)
            // The copies exist; only the source cleanup failed. Say so
            // clearly instead of silently leaving duplicates behind.
            taskFailureMessage =
                "Files were copied, but the source entries could not be " +
                    "removed from the archive: ${e.message}"
        }
    }

    // Local -> local

    private fun copyLocalFiles(sourcePath: String, destinationHolder: LocalFileHolder) {
        progressMonitor.processName = globalClass.resources.getString(R.string.counting_files)
        preparePendingFiles(sourcePath)

        progressMonitor.apply {
            totalContent = pendingFiles.size
            processName = if (deleteSourceFiles)
                globalClass.resources.getString(R.string.moving)
            else globalClass.resources.getString(R.string.copying)
        }

        pendingFiles.forEachIndexed { index, item ->
            if (aborted) {
                progressMonitor.status = TaskStatus.PAUSED
                return
            }
            if (!isItemActionable(item)) return@forEachIndexed

            val sourceFile = (item.content as LocalFileHolder).file
            updateProgress(index, sourceFile.name)

            try {
                val destinationFile = resolveContained(
                    destinationHolder.file,
                    item.relativePath
                )
                item.destinationPath = destinationFile.absolutePath

                if (item.status == TaskContentStatus.CONFLICT && !handleConflict(item)) {
                    return
                }
                if (item.status == TaskContentStatus.PENDING &&
                    hasLocalConflict(item, destinationFile) &&
                    !handleConflict(item)
                ) {
                    return
                }

                if (item.status == TaskContentStatus.PENDING ||
                    item.status == TaskContentStatus.REPLACE
                ) {
                    copyLocalItem(
                        item = item,
                        sourceFile = sourceFile,
                        destinationBase = destinationHolder.file,
                        destinationFile = destinationFile,
                        overwrite = item.status == TaskContentStatus.REPLACE
                    )
                    item.status = TaskContentStatus.SUCCESS
                    item.failureMessage = null
                }
            } catch (e: Exception) {
                if (aborted) {
                    item.status = TaskContentStatus.PENDING
                    progressMonitor.status = TaskStatus.PAUSED
                    return
                }
                markItemFailed(item, e)
            }
        }
    }

    /** A folder merging into an existing real folder is not a conflict. */
    private fun hasLocalConflict(item: TaskContentItem, destinationFile: File): Boolean {
        if (!lexists(destinationFile)) return false
        if (!item.content.isFile() &&
            destinationFile.isDirectory && !isSymbolicLink(destinationFile)
        ) {
            return false
        }
        return true
    }

    private fun copyLocalItem(
        item: TaskContentItem,
        sourceFile: File,
        destinationBase: File,
        destinationFile: File,
        overwrite: Boolean
    ) {
        if (isSymbolicLink(sourceFile)) {
            throw UnsafeFileOperationException(
                "Symbolic links are not copied: ${sourceFile.name}"
            )
        }
        if (!item.content.isFile()) {
            // Empty folder (non-empty folders are represented by their files).
            if (lexists(destinationFile) &&
                !(destinationFile.isDirectory && !isSymbolicLink(destinationFile))
            ) {
                if (!overwrite || !deleteTreeNoFollow(destinationFile)) {
                    throw IllegalStateException(
                        "Destination already exists: ${destinationFile.name}"
                    )
                }
            }
            ensureDirectoryContained(destinationBase, destinationFile)
            mediaPathsToRefresh.add(destinationFile.absolutePath)
            return
        }

        ensureParentDirectoriesContained(destinationBase, destinationFile)
        if (destinationFile.isDirectory && !isSymbolicLink(destinationFile)) {
            // Replacing a folder with a file is only allowed when the folder
            // is empty; a non-empty folder is never deleted implicitly.
            val children = destinationFile.listFiles()
            if (!overwrite || children == null || children.isNotEmpty() ||
                !destinationFile.delete()
            ) {
                throw IllegalStateException(
                    "Destination is a non-empty folder: ${destinationFile.name}"
                )
            }
        }
        if (deleteSourceFiles) {
            moveFileVerified(sourceFile, destinationFile, overwrite)
            mediaPathsToRefresh.add(sourceFile.absolutePath)
        } else {
            copyFileVerified(sourceFile, destinationFile, overwrite)
        }
        mediaPathsToRefresh.add(destinationFile.absolutePath)
    }

    // Local -> archive

    private fun copyLocalFilesToZip(sourcePath: String, destinationHolder: ZipFileHolder) {
        progressMonitor.processName = globalClass.resources.getString(R.string.counting_files)
        preparePendingFiles(sourcePath)

        progressMonitor.apply {
            totalContent = pendingFiles.size
            processName = if (deleteSourceFiles)
                globalClass.resources.getString(R.string.moving)
            else globalClass.resources.getString(R.string.copying)
        }

        val tempArchive = ensureZipDestinationTemp(destinationHolder)
        ZipFile(tempArchive).use { targetZipFile ->
            pendingFiles.forEachIndexed { index, item ->
                if (aborted) {
                    progressMonitor.status = TaskStatus.PAUSED
                    return
                }
                if (!isItemActionable(item)) return@forEachIndexed

                updateProgress(index, item.content.displayName)

                try {
                    if (item.relativePath.contains('\\')) {
                        throw UnsafeFileOperationException(
                            "File names containing a backslash cannot be " +
                                "archived safely: ${item.content.displayName}"
                        )
                    }
                    val targetPath = joinArchivePath(
                        destinationHolder.node.path,
                        item.relativePath
                    )
                    item.destinationPath = targetPath

                    if (item.status == TaskContentStatus.CONFLICT &&
                        !handleConflict(item)
                    ) {
                        return
                    }
                    if (item.status == TaskContentStatus.PENDING &&
                        hasZipConflict(targetZipFile, item, targetPath) &&
                        !handleConflict(item)
                    ) {
                        return
                    }

                    if (item.status == TaskContentStatus.PENDING ||
                        item.status == TaskContentStatus.REPLACE
                    ) {
                        addLocalFileToZip(
                            targetZipFile,
                            item,
                            targetPath,
                            item.status == TaskContentStatus.REPLACE
                        )
                        item.status = TaskContentStatus.SUCCESS
                        item.failureMessage = null
                    }
                } catch (e: Exception) {
                    if (aborted) {
                        item.status = TaskContentStatus.PENDING
                        progressMonitor.status = TaskStatus.PAUSED
                        return
                    }
                    markItemFailed(item, e)
                }
            }
        }
    }

    private fun hasZipConflict(zipFile: ZipFile, item: TaskContentItem, targetPath: String): Boolean {
        val fileHeader = zipFile.getFileHeader(targetPath)
        val dirHeader = zipFile.getFileHeader("$targetPath/")
        if (fileHeader == null && dirHeader == null) return false
        // A folder merging into an existing archive folder is not a conflict.
        if (!item.content.isFile() && fileHeader == null && dirHeader != null) {
            return false
        }
        return true
    }

    private fun addLocalFileToZip(
        zipFile: ZipFile,
        item: TaskContentItem,
        targetPath: String,
        overwrite: Boolean
    ) {
        val sourceFile = (item.content as LocalFileHolder).file
        if (isSymbolicLink(sourceFile)) {
            throw UnsafeFileOperationException(
                "Symbolic links are not archived: ${sourceFile.name}"
            )
        }

        if (!item.content.isFile()) {
            // Empty folder: add just its directory entry instead of letting
            // the library recurse into whatever is in the folder by now.
            if (zipFile.getFileHeader("$targetPath/") != null) return
            if (zipFile.getFileHeader(targetPath) != null) {
                if (!overwrite) {
                    throw IllegalStateException("Entry already exists in archive: $targetPath")
                }
                zipFile.removeFile(targetPath)
            }
            val params = ZipParameters().apply {
                fileNameInZip = "$targetPath/"
                isOverrideExistingFilesInZip = false
            }
            zipFile.addStream(ByteArrayInputStream(ByteArray(0)), params)
            zipDestinationModified = true
            return
        }

        if (!sourceFile.isFile) {
            throw IllegalStateException("Source is not a file: ${sourceFile.name}")
        }
        val dirHeader = zipFile.getFileHeader("$targetPath/")
        if (dirHeader != null) {
            if (!overwrite) {
                throw IllegalStateException("Entry already exists in archive: $targetPath")
            }
            zipFile.removeFile(dirHeader.fileName)
        }
        val params = ZipParameters().apply {
            fileNameInZip = targetPath
            isOverrideExistingFilesInZip = overwrite
        }
        zipFile.addFile(sourceFile, params)
        zipDestinationModified = true

        val addedHeader = zipFile.getFileHeader(targetPath)
        if (addedHeader == null || addedHeader.uncompressedSize != sourceFile.length()) {
            throw IllegalStateException(
                "Entry could not be verified in the archive: $targetPath"
            )
        }
    }

    // Archive -> local (extraction)

    private fun copyZipFilesToLocal(sourcePath: String, destinationHolder: LocalFileHolder) {
        progressMonitor.processName = globalClass.resources.getString(R.string.counting_files)
        preparePendingFiles(sourcePath)

        progressMonitor.apply {
            totalContent = pendingFiles.size
            processName = globalClass.resources.getString(R.string.extracting)
        }

        val sourceZipFile = (sourceFiles.first() as ZipFileHolder).zipTree.source.file
        ZipFile(sourceZipFile).use { sourceZip ->
            pendingFiles.forEachIndexed { index, item ->
                if (aborted) {
                    progressMonitor.status = TaskStatus.PAUSED
                    return
                }
                if (!isItemActionable(item)) return@forEachIndexed

                val sourceHolder = item.content as ZipFileHolder
                updateProgress(index, sourceHolder.displayName)

                try {
                    val destinationFile = resolveContained(
                        destinationHolder.file,
                        item.relativePath,
                        treatBackslashAsSeparator = true
                    )
                    item.destinationPath = destinationFile.absolutePath

                    if (item.status == TaskContentStatus.CONFLICT &&
                        !handleConflict(item)
                    ) {
                        return
                    }
                    if (item.status == TaskContentStatus.PENDING &&
                        hasLocalConflict(item, destinationFile) &&
                        !handleConflict(item)
                    ) {
                        return
                    }

                    if (item.status == TaskContentStatus.PENDING ||
                        item.status == TaskContentStatus.REPLACE
                    ) {
                        extractZipEntry(
                            sourceZip = sourceZip,
                            item = item,
                            destinationBase = destinationHolder.file,
                            destinationFile = destinationFile,
                            overwrite = item.status == TaskContentStatus.REPLACE
                        )
                        item.status = TaskContentStatus.SUCCESS
                        item.failureMessage = null
                    }
                } catch (e: Exception) {
                    if (aborted) {
                        item.status = TaskContentStatus.PENDING
                        progressMonitor.status = TaskStatus.PAUSED
                        return
                    }
                    markItemFailed(item, e)
                }
            }
        }
    }

    private fun extractZipEntry(
        sourceZip: ZipFile,
        item: TaskContentItem,
        destinationBase: File,
        destinationFile: File,
        overwrite: Boolean
    ) {
        val sourceHolder = item.content as ZipFileHolder
        if (!item.content.isFile()) {
            if (lexists(destinationFile) &&
                !(destinationFile.isDirectory && !isSymbolicLink(destinationFile))
            ) {
                if (!overwrite || !deleteTreeNoFollow(destinationFile)) {
                    throw IllegalStateException(
                        "Destination already exists: ${destinationFile.name}"
                    )
                }
            }
            ensureDirectoryContained(destinationBase, destinationFile)
            mediaPathsToRefresh.add(destinationFile.absolutePath)
            return
        }

        val metadata = sourceArchiveMetadata[sourceHolder.node.path]
            ?: throw IllegalStateException(
                "Entry not found in archive: ${sourceHolder.node.path}"
            )
        if (metadata.isSymlink) {
            throw UnsafeFileOperationException(
                "Symbolic link entries are not extracted: ${sourceHolder.node.path}"
            )
        }

        ensureParentDirectoriesContained(destinationBase, destinationFile)
        if (destinationFile.isDirectory && !isSymbolicLink(destinationFile)) {
            val children = destinationFile.listFiles()
            if (!overwrite || children == null || children.isNotEmpty() ||
                !destinationFile.delete()
            ) {
                throw IllegalStateException(
                    "Destination is a non-empty folder: ${destinationFile.name}"
                )
            }
        }

        val header = sourceZip.getFileHeader(metadata.name)
            ?: throw IllegalStateException(
                "Entry not found in archive: ${sourceHolder.node.path}"
            )
        sourceZip.getInputStream(header).use { input ->
            writeFileAtomically(
                destination = destinationFile,
                overwrite = overwrite,
                expectedSize = metadata.uncompressedSize.takeIf { it >= 0 }
            ) { output ->
                extractionBudget.copyEntry(
                    input = input,
                    output = output,
                    entryName = sourceHolder.node.path,
                    compressedSize = metadata.compressedSize,
                    declaredUncompressedSize = metadata.uncompressedSize,
                    shouldAbort = { aborted }
                )
            }
        }
        mediaPathsToRefresh.add(destinationFile.absolutePath)
    }

    // Archive -> archive

    private fun copyZipFilesToZip(sourcePath: String, destinationHolder: ZipFileHolder) {
        progressMonitor.processName = globalClass.resources.getString(R.string.counting_files)
        preparePendingFiles(sourcePath)

        progressMonitor.apply {
            totalContent = pendingFiles.size
            processName = if (deleteSourceFiles)
                globalClass.resources.getString(R.string.moving)
            else globalClass.resources.getString(R.string.copying)
        }

        val sourceFile = (sourceFiles.first() as ZipFileHolder).zipTree.source.file
        val tempArchive = ensureZipDestinationTemp(destinationHolder)

        ZipFile(sourceFile).use { sourceZip ->
            ZipFile(tempArchive).use { destZip ->
                pendingFiles.forEachIndexed { index, item ->
                    if (aborted) {
                        progressMonitor.status = TaskStatus.PAUSED
                        return
                    }
                    if (!isItemActionable(item)) return@forEachIndexed

                    updateProgress(index, item.content.displayName)

                    try {
                        val targetPath = joinArchivePath(
                            destinationHolder.node.path,
                            item.relativePath
                        )
                        item.destinationPath = targetPath

                        if (item.status == TaskContentStatus.CONFLICT &&
                            !handleConflict(item)
                        ) {
                            return
                        }
                        if (item.status == TaskContentStatus.PENDING &&
                            hasZipConflict(destZip, item, targetPath) &&
                            !handleConflict(item)
                        ) {
                            return
                        }

                        if (item.status == TaskContentStatus.PENDING ||
                            item.status == TaskContentStatus.REPLACE
                        ) {
                            copyZipEntry(
                                sourceZip,
                                destZip,
                                item,
                                targetPath,
                                item.status == TaskContentStatus.REPLACE
                            )
                            item.status = TaskContentStatus.SUCCESS
                            item.failureMessage = null
                        }
                    } catch (e: Exception) {
                        if (aborted) {
                            item.status = TaskContentStatus.PENDING
                            progressMonitor.status = TaskStatus.PAUSED
                            return
                        }
                        markItemFailed(item, e)
                    }
                }
            }
        }
    }

    private fun copyZipEntry(
        sourceZip: ZipFile,
        destZip: ZipFile,
        item: TaskContentItem,
        targetPath: String,
        overwrite: Boolean
    ) {
        val sourceHolder = item.content as ZipFileHolder

        if (!item.content.isFile()) {
            if (destZip.getFileHeader("$targetPath/") != null) return
            if (destZip.getFileHeader(targetPath) != null) {
                if (!overwrite) {
                    throw IllegalStateException("Entry already exists in archive: $targetPath")
                }
                destZip.removeFile(targetPath)
            }
            val params = ZipParameters().apply {
                fileNameInZip = "$targetPath/"
                isOverrideExistingFilesInZip = false
            }
            destZip.addStream(ByteArrayInputStream(ByteArray(0)), params)
            zipDestinationModified = true
            return
        }

        val metadata = sourceArchiveMetadata[sourceHolder.node.path]
            ?: throw IllegalStateException(
                "Entry not found in archive: ${sourceHolder.node.path}"
            )
        if (metadata.isSymlink) {
            throw UnsafeFileOperationException(
                "Symbolic link entries are not copied: ${sourceHolder.node.path}"
            )
        }

        // Remove an existing destination entry (file or folder) first, on
        // the temporary archive, so replacement cannot half-apply.
        val existingFileHeader = destZip.getFileHeader(targetPath)
        val existingDirHeader = destZip.getFileHeader("$targetPath/")
        if (existingFileHeader != null || existingDirHeader != null) {
            if (!overwrite) {
                throw IllegalStateException("Entry already exists in archive: $targetPath")
            }
            existingFileHeader?.let { destZip.removeFile(it.fileName) }
            existingDirHeader?.let { destZip.removeFile(it.fileName) }
        }

        val sourceHeader = sourceZip.getFileHeader(metadata.name)
            ?: throw IllegalStateException(
                "Entry not found in archive: ${sourceHolder.node.path}"
            )
        val params = ZipParameters().apply {
            fileNameInZip = targetPath
            isOverrideExistingFilesInZip = false
        }
        sourceZip.getInputStream(sourceHeader).use { input ->
            destZip.addStream(
                zipCopyBudget.limitedInputStream(
                    input = input,
                    entryName = sourceHolder.node.path,
                    compressedSize = metadata.compressedSize,
                    declaredUncompressedSize = metadata.uncompressedSize
                ),
                params
            )
        }
        zipDestinationModified = true

        val addedHeader = destZip.getFileHeader(targetPath)
        if (addedHeader == null ||
            (metadata.uncompressedSize >= 0 &&
                addedHeader.uncompressedSize != metadata.uncompressedSize)
        ) {
            throw IllegalStateException(
                "Entry could not be verified in the archive: $targetPath"
            )
        }
    }

    private fun listFilesWithRelativePath(
        basePath: String,
        startFile: ContentHolder
    ): List<TaskContentItem> {
        if (startFile.isFile()) {
            val relativePath = when (startFile) {
                is ZipFileHolder -> normalizeArchiveEntryPath(startFile.displayName)
                else -> normalizeLocalRelativePath(startFile.displayName)
            }
            return listOf(
                TaskContentItem(
                    content = startFile,
                    relativePath = relativePath,
                    status = TaskContentStatus.PENDING
                )
            )
        }

        return when (startFile) {
            is LocalFileHolder -> {
                startFile.file.listFilesAndEmptyDirs().map { file ->
                    val relativePath = normalizeLocalRelativePath(
                        file.toRelativeString(File(basePath))
                            .ifEmpty { startFile.displayName }
                    )
                    TaskContentItem(
                        content = LocalFileHolder(file),
                        relativePath = relativePath,
                        status = TaskContentStatus.PENDING
                    )
                }
            }

            is ZipFileHolder -> {
                startFile.node.listFilesAndEmptyDirs().map { node ->
                    val relativePath = when {
                        node.path == startFile.node.path -> startFile.displayName
                        basePath.isEmpty() -> node.path
                        isArchivePathContained(basePath, node.path) ->
                            node.path.removePrefix("$basePath/")
                        else -> throw UnsafeFileOperationException(
                            "Archive entry escapes its folder: ${node.path}"
                        )
                    }
                    TaskContentItem(
                        content = ZipFileHolder(startFile.zipTree, node),
                        relativePath = normalizeArchiveEntryPath(relativePath),
                        status = TaskContentStatus.PENDING
                    )
                }
            }

            else -> emptyList()
        }
    }
}
