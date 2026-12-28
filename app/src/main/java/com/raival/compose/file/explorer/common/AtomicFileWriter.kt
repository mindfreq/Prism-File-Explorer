package com.raival.compose.file.explorer.common

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.Charset
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * Crash-safe replacement of a file's contents.
 *
 * The new content is written to a temporary file in the same directory,
 * flushed and fsynced, and only then renamed over the target. The original
 * file is therefore never truncated or partially overwritten: at every
 * point it holds either the complete old content or the complete new
 * content. Before the rename, the previous content is also copied to a
 * short-lived backup file so a failure mid-replacement can be rolled back;
 * the backup is removed once the replacement is durable.
 *
 * Permissions of an existing target are copied to the replacement on a
 * best-effort basis. The modification time is intentionally *not*
 * preserved by default (a save is a modification, and callers rely on
 * [File.lastModified] for change detection); pass
 * [preserveLastModified] = true for restore/migration style writes.
 *
 * If the target is a symbolic link, the link is followed and the real
 * file is replaced, matching the behaviour of [File.writeText]. Note that
 * rename-based replacement necessarily breaks hard links to the target:
 * other hard-linked names keep the old content.
 *
 * This object is pure JVM (java.io / java.nio only) so it can be unit
 * tested without Android.
 */
object AtomicFileWriter {

    private const val TEMP_PREFIX = ".prism-tmp-"
    private const val BACKUP_PREFIX = ".prism-bak-"

    @Throws(IOException::class)
    fun writeText(
        target: File,
        text: String,
        charset: Charset = Charsets.UTF_8,
        preserveLastModified: Boolean = false
    ) {
        writeBytes(target, text.toByteArray(charset), preserveLastModified)
    }

    @Throws(IOException::class)
    fun writeBytes(
        target: File,
        bytes: ByteArray,
        preserveLastModified: Boolean = false
    ) {
        // Follow symlinks so editing a linked file updates the real file
        // instead of replacing the link itself with a regular file.
        val realTarget = if (Files.isSymbolicLink(target.toPath())) {
            target.canonicalFile
        } else {
            target.absoluteFile
        }

        if (realTarget.isDirectory) {
            throw IOException("Cannot write to a directory: ${realTarget.path}")
        }
        // Preserve File.writeText semantics: a read-only file must fail
        // instead of being silently replaced via a writable directory.
        if (realTarget.exists() && !realTarget.canWrite()) {
            throw IOException("File is not writable: ${realTarget.path}")
        }

        val parent = realTarget.parentFile
            ?: throw IOException("File has no parent directory: ${realTarget.path}")
        if (!parent.exists() && !parent.mkdirs() && !parent.exists()) {
            throw IOException("Cannot create directory: ${parent.path}")
        }
        if (!parent.isDirectory) {
            throw IOException("Parent is not a directory: ${parent.path}")
        }

        val previousLastModified = if (realTarget.exists()) realTarget.lastModified() else 0L
        val tempFile = createSiblingFile(parent, TEMP_PREFIX, realTarget.name)
        var backupFile: File? = null
        try {
            FileOutputStream(tempFile).use { output ->
                output.write(bytes)
                output.flush()
                output.fd.sync()
            }
            copyPermissionsBestEffort(from = realTarget, to = tempFile)
            if (preserveLastModified && previousLastModified > 0L) {
                tempFile.setLastModified(previousLastModified)
            }

            if (realTarget.exists()) {
                backupFile = createSiblingFile(parent, BACKUP_PREFIX, realTarget.name)
                copyFileAndSync(from = realTarget, to = backupFile)
                copyPermissionsBestEffort(from = realTarget, to = backupFile)
            }

            replaceFile(tempFile, realTarget, backupFile)
            syncDirectoryBestEffort(parent)
        } catch (e: IOException) {
            tempFile.delete()
            // The target still holds the old content here (replacement is
            // rename-based), so the backup is no longer needed. If the
            // rollback inside replaceFile also failed, keep the backup so
            // the previous content remains recoverable.
            if (realTarget.exists()) backupFile?.delete()
            throw e
        } catch (e: RuntimeException) {
            tempFile.delete()
            if (realTarget.exists()) backupFile?.delete()
            throw e
        }
        backupFile?.delete()
    }

    /**
     * Renames [tempFile] over [target]. Tries an atomic move first, then a
     * plain replacing move (still a single rename on POSIX filesystems),
     * and only as a last resort moves the target aside, moves the temp
     * file in, and rolls back on failure.
     */
    @Throws(IOException::class)
    private fun replaceFile(tempFile: File, target: File, backupFile: File?) {
        try {
            Files.move(
                tempFile.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
            return
        } catch (_: AtomicMoveNotSupportedException) {
            // Fall through to a non-atomic replacing move.
        } catch (_: UnsupportedOperationException) {
            // Fall through to a non-atomic replacing move.
        }

        try {
            Files.move(
                tempFile.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
            return
        } catch (_: IOException) {
            // Some filesystems (e.g. FUSE-backed shared storage) refuse to
            // rename over an existing file. Use the backup as the rollback
            // path: move the target aside, move the temp file in.
            if (!target.exists()) throw IOException(
                "Cannot move ${tempFile.path} to ${target.path}"
            )
        }

        val aside = backupFile ?: throw IOException(
            "Cannot replace ${target.path} and no backup is available"
        )
        // The backup currently holds a copy of the target; replace it with
        // the target itself so rollback restores the exact original file.
        aside.delete()
        if (!target.renameTo(aside)) {
            throw IOException("Cannot move ${target.path} aside for replacement")
        }
        if (!tempFile.renameTo(target)) {
            // Roll back: restore the original file.
            aside.renameTo(target)
            throw IOException("Cannot move ${tempFile.path} to ${target.path}")
        }
    }

    @Throws(IOException::class)
    private fun createSiblingFile(parent: File, prefix: String, targetName: String): File {
        repeat(16) {
            val candidate = File(parent, "$prefix${UUID.randomUUID()}-$targetName")
            if (candidate.createNewFile()) return candidate
        }
        throw IOException("Cannot create temporary file in ${parent.path}")
    }

    @Throws(IOException::class)
    private fun copyFileAndSync(from: File, to: File) {
        from.inputStream().use { input ->
            FileOutputStream(to).use { output ->
                input.copyTo(output)
                output.flush()
                output.fd.sync()
            }
        }
        if (to.length() != from.length()) {
            throw IOException("Backup copy of ${from.path} is incomplete")
        }
    }

    private fun copyPermissionsBestEffort(from: File, to: File) {
        if (!from.exists()) return
        try {
            val permissions = Files.getPosixFilePermissions(from.toPath())
            Files.setPosixFilePermissions(to.toPath(), permissions)
            return
        } catch (_: Exception) {
            // POSIX permissions are not available on every filesystem
            // (notably FUSE-backed shared storage); fall back to the
            // coarse readable/writable/executable flags.
        }
        try {
            to.setReadable(from.canRead(), false)
            to.setWritable(from.canWrite(), false)
            to.setExecutable(from.canExecute(), false)
        } catch (_: Exception) {
            // Best effort only.
        }
    }

    private fun syncDirectoryBestEffort(directory: File) {
        try {
            java.io.FileInputStream(directory).use { it.fd.sync() }
        } catch (_: Exception) {
            // Directory fsync is not supported everywhere; the rename has
            // already happened, this only hardens crash durability.
        }
    }
}
