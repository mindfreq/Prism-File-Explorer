package com.raival.compose.file.explorer.common

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Safety primitives for archive extraction and file operations.
 *
 * Pure JVM (java.io / java.nio / java.util.zip only) so the rules can be unit
 * tested without Android. Every destination that is derived from archive entry
 * names, relative paths or user supplied names must go through the containment
 * checks here before anything is written, moved, renamed or deleted.
 *
 * Residual risk: containment is checked against the canonical path at the
 * moment of the check. A hostile local process swapping a directory for a
 * symlink between the check and the write (TOCTOU) cannot be fully excluded
 * with the java.io API; the checks below re-validate parent directories
 * segment by segment immediately before writing to keep that window minimal.
 */

/** Thrown when a path or archive entry would escape its intended root. */
class UnsafeFileOperationException(message: String) : IOException(message)

/**
 * Generous hard limits for archive handling. They exist to stop zip bombs and
 * runaway extraction, not to restrict legitimate archives: a single entry may
 * expand to 8 GiB, a whole operation to 32 GiB, and an archive may hold
 * 200,000 entries. The compression-ratio check only applies to entries that
 * expand to at least 1 MiB, so small highly-compressible files are unaffected.
 */
object ArchiveSafetyLimits {
    const val MAX_ENTRIES = 200_000
    const val MAX_ENTRY_UNCOMPRESSED_BYTES = 8L * 1024 * 1024 * 1024
    const val MAX_TOTAL_UNCOMPRESSED_BYTES = 32L * 1024 * 1024 * 1024
    const val MAX_PREVIEW_BYTES = 2L * 1024 * 1024 * 1024
    const val MAX_COMPRESSION_RATIO = 1000.0
    const val RATIO_CHECK_MIN_UNCOMPRESSED_BYTES = 1024L * 1024
    const val MAX_ENTRY_PATH_LENGTH = 4096
    const val MAX_ENTRY_PATH_SEGMENTS = 256
}

/** Metadata about one archive entry, independent of the zip library used. */
data class ArchiveEntryMetadata(
    val name: String,
    val compressedSize: Long,
    val uncompressedSize: Long,
    val isDirectory: Boolean,
    val isSymlink: Boolean = false,
    val lastModified: Long = 0L
)

/**
 * True if the unix file type stored in a zip entry's external attributes is a
 * symbolic link (mode 0o120000 in the high 16 bits).
 */
fun isUnixSymlinkExternalAttributes(externalFileAttributes: Long): Boolean {
    val unixMode = (externalFileAttributes ushr 16) and 0xFFFFL
    return (unixMode and 0xF000L) == 0xA000L
}

/**
 * Normalizes an archive entry name into a safe relative path using '/'
 * separators, or throws [UnsafeFileOperationException].
 *
 * Rejects absolute paths ("/x", "\x", "C:\x", "C:/x", UNC "\\host\x"), any
 * ".." segment (including backslash forms such as "..\x" and "a\..\x"), NUL
 * bytes, over-long paths and empty names. Backslashes are treated as
 * separators because Windows-created archives use them and because treating
 * them as ordinary characters is exactly how Zip Slip bypasses happen.
 * "." and empty segments are dropped. A trailing slash (directory marker) is
 * stripped; callers keep directory-ness separately.
 */
fun normalizeArchiveEntryPath(rawName: String): String =
    normalizeRelativeSegments(rawName, treatBackslashAsSeparator = true)
        .joinToString("/")
        .also {
            if (it.isEmpty()) {
                throw UnsafeFileOperationException("Archive entry has an empty name")
            }
        }

/**
 * Normalizes a relative path derived from the local filesystem. Unlike
 * archive names, a backslash inside a local file name is a legal character on
 * Android/Linux and is preserved; only '/' separates segments. Absolute paths
 * and ".." segments are still rejected.
 */
fun normalizeLocalRelativePath(rawPath: String): String =
    normalizeRelativeSegments(rawPath, treatBackslashAsSeparator = false)
        .joinToString("/")

private fun normalizeRelativeSegments(
    rawPath: String,
    treatBackslashAsSeparator: Boolean
): List<String> {
    if (rawPath.contains('\u0000')) {
        throw UnsafeFileOperationException("Path contains a NUL byte: $rawPath")
    }
    if (rawPath.length > ArchiveSafetyLimits.MAX_ENTRY_PATH_LENGTH) {
        throw UnsafeFileOperationException(
            "Path is too long (${rawPath.length} characters, " +
                "limit ${ArchiveSafetyLimits.MAX_ENTRY_PATH_LENGTH}): $rawPath"
        )
    }
    val unified = if (treatBackslashAsSeparator) rawPath.replace('\\', '/') else rawPath
    if (unified.startsWith("/")) {
        throw UnsafeFileOperationException("Absolute paths are not allowed here: $rawPath")
    }
    // Windows drive-relative ("C:foo") and drive-absolute ("C:/foo") forms.
    if (unified.length >= 2 && unified[1] == ':' && unified[0].isLetter()) {
        throw UnsafeFileOperationException("Absolute paths are not allowed here: $rawPath")
    }
    val segments = unified.split('/').filter { it.isNotEmpty() && it != "." }
    if (segments.size > ArchiveSafetyLimits.MAX_ENTRY_PATH_SEGMENTS) {
        throw UnsafeFileOperationException(
            "Path is nested too deeply (${segments.size} segments, " +
                "limit ${ArchiveSafetyLimits.MAX_ENTRY_PATH_SEGMENTS}): $rawPath"
        )
    }
    if (segments.any { it == ".." }) {
        throw UnsafeFileOperationException("Path escapes its destination folder: $rawPath")
    }
    return segments
}

/**
 * Validates a single file/folder name (rename target, new file in a folder or
 * archive). The name must be exactly one path segment: no separators, no
 * "." or "..", not blank.
 */
fun validateSingleFileName(name: String): String {
    if (name.isBlank() || name == "." || name == ".." ||
        name.contains('/') || name.contains('\\') || name.contains('\u0000')
    ) {
        throw UnsafeFileOperationException("Invalid file name: \"$name\"")
    }
    if (name.length > ArchiveSafetyLimits.MAX_ENTRY_PATH_LENGTH) {
        throw UnsafeFileOperationException("File name is too long: \"$name\"")
    }
    return name
}

/**
 * Joins a normalized archive directory path ("" for the archive root) with a
 * relative path, validating both. Returns a normalized archive path.
 */
fun joinArchivePath(basePath: String, relativePath: String): String {
    val base = if (basePath.isEmpty()) {
        emptyList()
    } else {
        normalizeRelativeSegments(basePath, treatBackslashAsSeparator = true)
    }
    val relative = normalizeRelativeSegments(relativePath, treatBackslashAsSeparator = true)
    val joined = (base + relative).joinToString("/")
    if (joined.isEmpty()) {
        throw UnsafeFileOperationException("Archive path must not be empty")
    }
    return joined
}

/**
 * Segment-aware containment for archive paths: true if [candidatePath] equals
 * [basePath] or is inside it. Unlike a plain startsWith check, the sibling
 * "base2/file" is not considered inside "base". An empty [basePath] is the
 * archive root and contains every valid entry path.
 */
fun isArchivePathContained(basePath: String, candidatePath: String): Boolean {
    val candidate = try {
        normalizeArchiveEntryPath(candidatePath)
    } catch (_: UnsafeFileOperationException) {
        return false
    }
    if (basePath.isEmpty()) return true
    val base = try {
        normalizeArchiveEntryPath(basePath)
    } catch (_: UnsafeFileOperationException) {
        return false
    }
    return candidate == base || candidate.startsWith("$base/")
}

/** True if [file] exists or is a (possibly broken) symbolic link. */
fun lexists(file: File): Boolean = file.exists() || Files.isSymbolicLink(file.toPath())

fun isSymbolicLink(file: File): Boolean = Files.isSymbolicLink(file.toPath())

/**
 * Canonical, segment-aware containment for real files. Both paths are
 * canonicalized first, so symlinked parents are resolved and a prefix sibling
 * such as "/data/base2" is never treated as inside "/data/base".
 */
fun isFileContained(baseDir: File, candidate: File): Boolean {
    val base = baseDir.canonicalFile
    val target = candidate.canonicalFile
    return target.path == base.path ||
        target.path.startsWith(base.path + File.separator)
}

/**
 * Resolves [relativePath] inside [baseDir] and returns the destination file,
 * or throws if the result would escape [baseDir] — including through a
 * symlinked parent directory that already exists on disk.
 *
 * The returned file is built from the canonical base, so writing to it cannot
 * be redirected outside [baseDir] by a pre-existing symlink parent. An empty
 * or "." relative path resolves to [baseDir] itself.
 */
fun resolveContained(
    baseDir: File,
    relativePath: String,
    treatBackslashAsSeparator: Boolean = false
): File {
    val segments = normalizeRelativeSegments(relativePath, treatBackslashAsSeparator)
    val base = baseDir.canonicalFile
    if (segments.isEmpty()) return base
    val target = File(base, segments.joinToString(File.separator)).canonicalFile
    if (target.path != base.path && !target.path.startsWith(base.path + File.separator)) {
        throw UnsafeFileOperationException(
            "Destination escapes its folder: $relativePath"
        )
    }
    return target
}

/**
 * Creates [dir] (which must be [baseDir] or inside it) segment by segment,
 * refusing to traverse or create through a symbolic link. Existing real
 * directories are kept. Throws if a segment exists as a file or symlink.
 */
fun ensureDirectoryContained(baseDir: File, dir: File): File {
    val base = baseDir.canonicalFile
    val target = dir.canonicalFile
    if (target.path != base.path && !target.path.startsWith(base.path + File.separator)) {
        throw UnsafeFileOperationException("Directory escapes its folder: ${dir.path}")
    }
    if (!base.exists()) {
        if (!base.mkdirs() && !base.isDirectory) {
            throw IOException("Cannot create folder: ${base.path}")
        }
    }
    if (isSymbolicLink(base) || !base.isDirectory) {
        throw UnsafeFileOperationException("Destination is not a real folder: ${base.path}")
    }
    if (target.path == base.path) return base

    val relativeSegments = target.path
        .removePrefix(base.path + File.separator)
        .split(File.separator)
    var current = base
    for (segment in relativeSegments) {
        current = File(current, segment)
        if (isSymbolicLink(current)) {
            throw UnsafeFileOperationException(
                "Refusing to write through a symbolic link: ${current.path}"
            )
        }
        if (current.exists()) {
            if (!current.isDirectory) {
                throw IOException("A file already exists where a folder is needed: ${current.path}")
            }
        } else if (!current.mkdir() && !current.isDirectory) {
            throw IOException("Cannot create folder: ${current.path}")
        }
        // Re-check after creation: the segment we just made/kept must still
        // resolve inside the base (guards against a swapped-in symlink).
        if (!isFileContained(base, current)) {
            throw UnsafeFileOperationException(
                "Directory escapes its folder: ${current.path}"
            )
        }
    }
    return target
}

/** Creates the parent directories of [targetFile] inside [baseDir]. */
fun ensureParentDirectoriesContained(baseDir: File, targetFile: File): File {
    val parent = targetFile.parentFile
        ?: throw UnsafeFileOperationException("Destination has no parent folder: ${targetFile.path}")
    return ensureDirectoryContained(baseDir, parent)
}

/**
 * Deletes a file or directory tree without ever following symbolic links: a
 * symlink (including one pointing at a directory) is unlinked itself, its
 * target is never touched. Refuses to delete a filesystem root.
 * Returns true only if nothing remains at [file] afterwards.
 */
fun deleteTreeNoFollow(file: File): Boolean {
    if (file.canonicalFile.parentFile == null) {
        throw UnsafeFileOperationException("Refusing to delete a filesystem root: ${file.path}")
    }
    if (!lexists(file)) return true
    if (isSymbolicLink(file) || !file.isDirectory) {
        file.delete()
        return !lexists(file)
    }
    var success = true
    file.listFiles()?.forEach { child ->
        if (!deleteTreeNoFollow(child)) success = false
    }
    if (!file.delete()) success = false
    return success && !lexists(file)
}

/**
 * Scans a local tree (without following symlinks) and throws if it contains a
 * symbolic link, a name that cannot be represented safely inside an archive
 * (backslash), or more than [maxEntries] entries. Returns the entry count and
 * total size of regular files. Used before compressing or copying a folder
 * into an archive, where the zip library would otherwise follow links and
 * silently archive content from outside the selected folder.
 */
fun scanTreeForArchive(root: File, maxEntries: Int = ArchiveSafetyLimits.MAX_ENTRIES): Pair<Int, Long> {
    var entries = 0
    var totalBytes = 0L
    val stack = ArrayDeque<File>()
    stack.add(root)
    while (stack.isNotEmpty()) {
        val current = stack.removeLast()
        entries++
        if (entries > maxEntries) {
            throw UnsafeFileOperationException(
                "Too many files to archive (limit $maxEntries)"
            )
        }
        if (isSymbolicLink(current)) {
            throw UnsafeFileOperationException(
                "Symbolic links cannot be archived safely: ${current.path}"
            )
        }
        if (current.name.contains('\\')) {
            throw UnsafeFileOperationException(
                "File names containing a backslash cannot be archived safely: ${current.name}"
            )
        }
        if (current.isDirectory) {
            current.listFiles()?.forEach { stack.add(it) }
        } else if (current.isFile) {
            totalBytes += current.length()
            if (totalBytes > ArchiveSafetyLimits.MAX_TOTAL_UNCOMPRESSED_BYTES) {
                throw UnsafeFileOperationException(
                    "Files are too large to archive safely " +
                        "(limit ${ArchiveSafetyLimits.MAX_TOTAL_UNCOMPRESSED_BYTES} bytes)"
                )
            }
        }
    }
    return entries to totalBytes
}

/**
 * Validates archive entry metadata against the safety limits: entry count,
 * safe names, no symlink entries, no duplicate names, per-entry and total
 * uncompressed size, and compression ratio. Sizes of -1 (unknown) skip the
 * header checks; streaming enforcement in [ArchiveExtractionBudget] still
 * applies while the data is actually read.
 */
fun validateArchiveEntries(
    entries: List<ArchiveEntryMetadata>,
    maxEntries: Int = ArchiveSafetyLimits.MAX_ENTRIES,
    maxEntryBytes: Long = ArchiveSafetyLimits.MAX_ENTRY_UNCOMPRESSED_BYTES,
    maxTotalBytes: Long = ArchiveSafetyLimits.MAX_TOTAL_UNCOMPRESSED_BYTES,
    maxCompressionRatio: Double = ArchiveSafetyLimits.MAX_COMPRESSION_RATIO
) {
    if (entries.size > maxEntries) {
        throw UnsafeFileOperationException(
            "Archive has too many entries (${entries.size}, limit $maxEntries)"
        )
    }
    val seenNames = HashSet<String>()
    var totalBytes = 0L
    for (entry in entries) {
        val normalized = normalizeArchiveEntryPath(entry.name)
        if (!seenNames.add(normalized)) {
            throw UnsafeFileOperationException(
                "Archive contains duplicate entries for: $normalized"
            )
        }
        if (entry.isSymlink) {
            throw UnsafeFileOperationException(
                "Archive contains a symbolic link entry, which is not extracted: $normalized"
            )
        }
        if (entry.isDirectory) continue
        checkEntrySizeAndRatio(entry, maxEntryBytes, maxCompressionRatio)
        if (entry.uncompressedSize > 0) {
            totalBytes += entry.uncompressedSize
            if (totalBytes > maxTotalBytes) {
                throw UnsafeFileOperationException(
                    "Archive expands beyond the safe limit of $maxTotalBytes bytes"
                )
            }
        }
    }
}

private fun checkEntrySizeAndRatio(
    entry: ArchiveEntryMetadata,
    maxEntryBytes: Long,
    maxCompressionRatio: Double
) {
    if (entry.uncompressedSize > maxEntryBytes) {
        throw UnsafeFileOperationException(
            "Archive entry is too large when extracted: ${entry.name} " +
                "(${entry.uncompressedSize} bytes, limit $maxEntryBytes)"
        )
    }
    if (entry.compressedSize > 0 &&
        entry.uncompressedSize >= ArchiveSafetyLimits.RATIO_CHECK_MIN_UNCOMPRESSED_BYTES &&
        entry.uncompressedSize.toDouble() / entry.compressedSize.toDouble() > maxCompressionRatio
    ) {
        throw UnsafeFileOperationException(
            "Archive entry has a suspicious compression ratio and was rejected: ${entry.name}"
        )
    }
}

/**
 * Streaming budget for extraction/copying out of an archive. Header sizes can
 * lie, so the actual bytes read are counted and the operation aborts as soon
 * as a per-entry, total or compression-ratio limit is exceeded. Callers write
 * to a temporary file and discard it on failure, so an aborted entry never
 * leaves a partial file at the destination.
 */
class ArchiveExtractionBudget(
    private val maxTotalBytes: Long = ArchiveSafetyLimits.MAX_TOTAL_UNCOMPRESSED_BYTES,
    private val maxEntryBytes: Long = ArchiveSafetyLimits.MAX_ENTRY_UNCOMPRESSED_BYTES,
    private val maxCompressionRatio: Double = ArchiveSafetyLimits.MAX_COMPRESSION_RATIO
) {
    var totalBytesWritten: Long = 0
        private set

    /**
     * Copies one entry, enforcing the limits on the bytes actually produced.
     * [compressedSize] <= 0 disables the ratio check (unknown header value).
     * Returns the number of bytes written for this entry.
     */
    fun copyEntry(
        input: InputStream,
        output: OutputStream,
        entryName: String,
        compressedSize: Long = -1,
        declaredUncompressedSize: Long = -1,
        shouldAbort: () -> Boolean = { false }
    ): Long {
        if (declaredUncompressedSize > maxEntryBytes) {
            throw UnsafeFileOperationException(
                "Archive entry is too large when extracted: $entryName " +
                    "($declaredUncompressedSize bytes, limit $maxEntryBytes)"
            )
        }
        val ratioCap = if (compressedSize > 0) {
            maxOf(
                (compressedSize * maxCompressionRatio).toLong(),
                ArchiveSafetyLimits.RATIO_CHECK_MIN_UNCOMPRESSED_BYTES
            )
        } else {
            Long.MAX_VALUE
        }
        val entryCap = minOf(maxEntryBytes, ratioCap)
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var entryBytes = 0L
        while (true) {
            if (shouldAbort()) throw CancellationException("Operation aborted")
            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            entryBytes += read
            if (entryBytes > entryCap) {
                throw UnsafeFileOperationException(
                    if (entryCap == ratioCap && ratioCap < maxEntryBytes) {
                        "Archive entry has a suspicious compression ratio and was rejected: $entryName"
                    } else {
                        "Archive entry is too large when extracted: $entryName (limit $maxEntryBytes bytes)"
                    }
                )
            }
            if (totalBytesWritten + entryBytes > maxTotalBytes) {
                throw UnsafeFileOperationException(
                    "Archive expands beyond the safe limit of $maxTotalBytes bytes"
                )
            }
            output.write(buffer, 0, read)
        }
        totalBytesWritten += entryBytes
        return entryBytes
    }

    /** Wraps [input] so reads through it obey the same per-entry budget. */
    fun limitedInputStream(
        input: InputStream,
        entryName: String,
        compressedSize: Long = -1,
        declaredUncompressedSize: Long = -1
    ): InputStream {
        if (declaredUncompressedSize > maxEntryBytes) {
            throw UnsafeFileOperationException(
                "Archive entry is too large when extracted: $entryName " +
                    "($declaredUncompressedSize bytes, limit $maxEntryBytes)"
            )
        }
        val ratioCap = if (compressedSize > 0) {
            maxOf(
                (compressedSize * maxCompressionRatio).toLong(),
                ArchiveSafetyLimits.RATIO_CHECK_MIN_UNCOMPRESSED_BYTES
            )
        } else {
            Long.MAX_VALUE
        }
        val entryCap = minOf(maxEntryBytes, ratioCap)
        return object : InputStream() {
            private var entryBytes = 0L
            private var countedInTotal = false

            override fun read(): Int {
                val single = ByteArray(1)
                val read = read(single, 0, 1)
                return if (read < 0) -1 else single[0].toInt() and 0xFF
            }

            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                val read = input.read(bytes, offset, length)
                if (read > 0) {
                    entryBytes += read
                    if (entryBytes > entryCap) {
                        throw UnsafeFileOperationException(
                            "Archive entry exceeds the safe extraction limit: $entryName"
                        )
                    }
                    if (totalBytesWritten + entryBytes > maxTotalBytes) {
                        throw UnsafeFileOperationException(
                            "Archive expands beyond the safe limit of $maxTotalBytes bytes"
                        )
                    }
                } else if (read < 0 && !countedInTotal) {
                    countedInTotal = true
                    totalBytesWritten += entryBytes
                }
                return read
            }

            override fun close() = input.close()
        }
    }
}

/** Copies a stream, aborting (without writing the excess) past [maxBytes]. */
fun copyStreamLimited(
    input: InputStream,
    output: OutputStream,
    maxBytes: Long,
    shouldAbort: () -> Boolean = { false }
): Long {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var total = 0L
    while (true) {
        if (shouldAbort()) throw CancellationException("Operation aborted")
        val read = input.read(buffer)
        if (read < 0) break
        if (read == 0) continue
        total += read
        if (total > maxBytes) {
            throw UnsafeFileOperationException(
                "Data exceeds the safe limit of $maxBytes bytes"
            )
        }
        output.write(buffer, 0, read)
    }
    return total
}

/** Reads a stream fully into memory, aborting past [maxBytes]. */
fun readStreamLimited(input: InputStream, maxBytes: Long): ByteArray {
    val output = ByteArrayOutputStream()
    copyStreamLimited(input, output, maxBytes)
    return output.toByteArray()
}

private const val DEFAULT_BUFFER_SIZE = 64 * 1024
private const val TEMP_FILE_PREFIX = ".prism-tmp-"

/** Creates an unpredictable temporary file next to [target] (same folder). */
fun createTempSibling(target: File): File {
    val parent = target.absoluteFile.parentFile
        ?: throw IOException("File has no parent folder: ${target.path}")
    if (!parent.isDirectory) {
        throw IOException("Parent folder does not exist: ${parent.path}")
    }
    return Files.createTempFile(parent.toPath(), TEMP_FILE_PREFIX, ".tmp").toFile()
}

/**
 * Moves [tempFile] onto [target]. With [overwrite] the replacement is a
 * rename, so an existing destination — including a symbolic link — is
 * replaced itself and never written through. Without [overwrite] an existing
 * destination (or broken symlink) causes a failure and is left untouched.
 */
fun moveFileIntoPlace(tempFile: File, target: File, overwrite: Boolean) {
    if (!overwrite && lexists(target)) {
        throw FileAlreadyExistsException(target.path)
    }
    if (target.isDirectory && !isSymbolicLink(target)) {
        throw IOException("Destination is a folder: ${target.path}")
    }
    try {
        if (overwrite) {
            Files.move(
                tempFile.toPath(), target.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING
            )
        } else {
            Files.move(tempFile.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        }
    } catch (_: AtomicMoveNotSupportedException) {
        if (overwrite) {
            Files.move(
                tempFile.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING
            )
        } else {
            Files.move(tempFile.toPath(), target.toPath())
        }
    }
}

/**
 * Writes a file via a temporary sibling and an atomic rename. The destination
 * is never truncated or partially written: on any failure the previous
 * destination (if any) is intact and the temporary file is removed.
 * [writer] must return the number of bytes it wrote; when [expectedSize] is
 * given the result is verified against it before the rename.
 */
fun writeFileAtomically(
    destination: File,
    overwrite: Boolean,
    expectedSize: Long? = null,
    writer: (OutputStream) -> Long
): Long {
    if (!overwrite && lexists(destination)) {
        throw FileAlreadyExistsException(destination.path)
    }
    if (destination.isDirectory && !isSymbolicLink(destination)) {
        throw IOException("Destination is a folder: ${destination.path}")
    }
    val tempFile = createTempSibling(destination)
    try {
        val written = FileOutputStream(tempFile).use { output ->
            val count = writer(output)
            output.flush()
            runCatching { output.fd.sync() }
            count
        }
        if (written != tempFile.length()) {
            throw IOException("Written data is incomplete for: ${destination.path}")
        }
        if (expectedSize != null && written != expectedSize) {
            throw IOException(
                "Written data has the wrong size for ${destination.path} " +
                    "($written bytes, expected $expectedSize)"
            )
        }
        moveFileIntoPlace(tempFile, destination, overwrite)
        return written
    } finally {
        if (lexists(tempFile)) tempFile.delete()
    }
}

/**
 * Copies a regular file with verification: the destination is written
 * atomically (see [writeFileAtomically]), exactly the source size snapshot
 * must be produced, and a symbolic-link source is rejected instead of being
 * followed. An existing destination is only replaced when [overwrite] is
 * true, and then by rename — never by writing through it.
 */
fun copyFileVerified(source: File, destination: File, overwrite: Boolean): Long {
    if (isSymbolicLink(source)) {
        throw UnsafeFileOperationException(
            "Symbolic links are not copied: ${source.path}"
        )
    }
    if (!source.isFile) {
        throw IOException("Source is not a file: ${source.path}")
    }
    if (lexists(destination) &&
        source.canonicalPath == destination.canonicalPath
    ) {
        throw UnsafeFileOperationException(
            "Source and destination are the same file: ${source.path}"
        )
    }
    val expectedSize = source.length()
    val lastModified = source.lastModified()
    val written = writeFileAtomically(destination, overwrite, expectedSize) { output ->
        FileInputStream(source).use { input ->
            copyStreamLimited(input, output, expectedSize)
        }
    }
    if (lastModified > 0) destination.setLastModified(lastModified)
    return written
}

/**
 * Moves a regular file without risking the source: an atomic rename is tried
 * first; if the filesystem cannot do that, the file is copied with
 * verification and the source is deleted only after the destination exists
 * with the expected size. If deleting the source then fails, an exception
 * reports that both copies exist — the data is never lost silently.
 */
fun moveFileVerified(source: File, destination: File, overwrite: Boolean): Long {
    if (isSymbolicLink(source)) {
        throw UnsafeFileOperationException(
            "Symbolic links are not moved: ${source.path}"
        )
    }
    if (!source.isFile) {
        throw IOException("Source is not a file: ${source.path}")
    }
    if (!overwrite && lexists(destination)) {
        throw FileAlreadyExistsException(destination.path)
    }
    if (lexists(destination) && source.canonicalPath == destination.canonicalPath) {
        throw UnsafeFileOperationException(
            "Source and destination are the same file: ${source.path}"
        )
    }
    val expectedSize = source.length()
    try {
        moveFileIntoPlace(source, destination, overwrite)
        if (!destination.isFile || destination.length() != expectedSize) {
            throw IOException("Moved file could not be verified: ${destination.path}")
        }
        return expectedSize
    } catch (_: AtomicMoveNotSupportedException) {
        // Cross-filesystem move: fall through to copy + verified delete.
    } catch (e: IOException) {
        // A failed rename leaves the source in place; only fall back when the
        // source is still there and the destination was not produced.
        if (!source.isFile || lexists(destination) && !overwrite) throw e
        if (lexists(destination) && destination.length() == expectedSize &&
            !lexists(source)
        ) {
            return expectedSize
        }
        if (!source.isFile) throw e
    }
    copyFileVerified(source, destination, overwrite)
    if (!destination.isFile || destination.length() != expectedSize) {
        throw IOException(
            "Copy could not be verified, source kept: ${source.path}"
        )
    }
    if (!source.delete() && lexists(source)) {
        throw IOException(
            "File was copied to ${destination.path} but the source could not " +
                "be deleted: ${source.path}"
        )
    }
    return expectedSize
}

/**
 * Renames a file or folder without ever overwriting an existing destination.
 * Renaming a symbolic link renames the link itself.
 */
fun renameFileNoOverwrite(source: File, destination: File) {
    if (!lexists(source)) {
        throw IOException("Source does not exist: ${source.path}")
    }
    if (lexists(destination)) {
        if (source.canonicalPath == destination.canonicalPath &&
            !isSymbolicLink(source)
        ) {
            return // Renaming onto itself is a no-op.
        }
        throw FileAlreadyExistsException(destination.path)
    }
    moveFileIntoPlace(source, destination, overwrite = false)
}

/**
 * Modifies an archive file atomically: [block] edits a temporary copy next to
 * the archive, and the original is replaced by rename only after [block]
 * succeeds and the result is non-empty. On failure the original archive is
 * byte-for-byte intact and the temporary copy is removed.
 */
fun modifyArchiveAtomically(archive: File, block: (File) -> Unit) {
    if (!archive.isFile || isSymbolicLink(archive)) {
        throw IOException("Archive is not a regular file: ${archive.path}")
    }
    val tempFile = createTempSibling(archive)
    try {
        // Start from an exact copy so the editing library sees a valid zip.
        FileInputStream(archive).use { input ->
            FileOutputStream(tempFile).use { output ->
                copyStreamLimited(input, output, Long.MAX_VALUE)
                output.flush()
                runCatching { output.fd.sync() }
            }
        }
        block(tempFile)
        if (!tempFile.isFile || tempFile.length() == 0L) {
            throw IOException("Modified archive is empty, original kept: ${archive.path}")
        }
        moveFileIntoPlace(tempFile, archive, overwrite = true)
    } finally {
        if (lexists(tempFile)) tempFile.delete()
    }
}

/**
 * Rewrites a zip archive atomically (rename/delete entries). [transform]
 * returns the new entry name, or null to drop the entry. All existing and
 * resulting names are validated, duplicate results are rejected, symlink
 * entries named in [symlinkEntryNames] abort the rewrite, and the uncompressed
 * bytes copied are budgeted. The original file is replaced only after the new
 * archive has been written completely; on failure or abort it is intact.
 */
fun rewriteZipAtomically(
    archive: File,
    symlinkEntryNames: Set<String> = emptySet(),
    shouldAbort: () -> Boolean = { false },
    onEntryProcessed: (processed: Int, total: Int, entryName: String) -> Unit = { _, _, _ -> },
    transform: (entryName: String, isDirectory: Boolean) -> String?
) {
    if (!archive.isFile || isSymbolicLink(archive)) {
        throw IOException("Archive is not a regular file: ${archive.path}")
    }
    // No compression-ratio cap here: entries are recompressed into the new
    // archive, so the per-entry and total uncompressed caps are what bound
    // the work. (Ratio limits apply where data lands uncompressed on disk.)
    val budget = ArchiveExtractionBudget(maxCompressionRatio = Double.POSITIVE_INFINITY)
    val tempFile = createTempSibling(archive)
    try {
        ZipFile(archive).use { sourceZip ->
            val entries = sourceZip.entries().toList()
            if (entries.size > ArchiveSafetyLimits.MAX_ENTRIES) {
                throw UnsafeFileOperationException(
                    "Archive has too many entries (${entries.size}, " +
                        "limit ${ArchiveSafetyLimits.MAX_ENTRIES})"
                )
            }
            // Validate everything before writing a single byte, so a hostile
            // or conflicting archive fails without touching the original.
            val plannedNames = HashSet<String>()
            val plan = entries.map { entry ->
                val normalized = normalizeArchiveEntryPath(entry.name)
                if (normalized in symlinkEntryNames) {
                    throw UnsafeFileOperationException(
                        "Archive contains a symbolic link entry and cannot be " +
                            "modified safely: $normalized"
                    )
                }
                val newName = transform(normalized, entry.isDirectory)
                    ?.let { normalizeArchiveEntryPath(it) }
                if (newName != null && !plannedNames.add(newName)) {
                    throw UnsafeFileOperationException(
                        "Operation would create duplicate archive entries for: $newName"
                    )
                }
                entry to newName
            }

            ZipOutputStream(FileOutputStream(tempFile)).use { zipOut ->
                plan.forEachIndexed { index, (entry, newName) ->
                    if (shouldAbort()) throw CancellationException("Operation aborted")
                    if (newName != null) {
                        val newEntry = ZipEntry(
                            if (entry.isDirectory) "$newName/" else newName
                        ).apply {
                            time = entry.time
                            if (!entry.isDirectory) {
                                method = entry.method
                                if (entry.method == ZipEntry.STORED) {
                                    size = entry.size
                                    crc = entry.crc
                                }
                            }
                        }
                        zipOut.putNextEntry(newEntry)
                        if (!entry.isDirectory) {
                            sourceZip.getInputStream(entry).use { input ->
                                budget.copyEntry(
                                    input = input,
                                    output = zipOut,
                                    entryName = entry.name,
                                    compressedSize = entry.compressedSize,
                                    declaredUncompressedSize = entry.size,
                                    shouldAbort = shouldAbort
                                )
                            }
                        }
                        zipOut.closeEntry()
                    }
                    onEntryProcessed(index + 1, plan.size, newName ?: entry.name)
                }
            }
        }
        if (shouldAbort()) throw CancellationException("Operation aborted")
        if (!tempFile.isFile || tempFile.length() == 0L) {
            throw IOException("Rewritten archive is empty, original kept: ${archive.path}")
        }
        moveFileIntoPlace(tempFile, archive, overwrite = true)
    } finally {
        if (lexists(tempFile)) tempFile.delete()
    }
}
