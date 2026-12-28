package com.raival.compose.file.explorer.common

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID

/**
 * Migration-safe move of Prism's app data (including the recycle bin) from
 * the legacy shared-storage location (`<shared storage>/.prism`) to
 * app-private storage.
 *
 * Safety rules:
 * - A legacy file is only removed after its replacement in the new
 *   location exists and has been verified (same length; same SHA-256 when
 *   an identical-looking file already occupies the destination).
 * - Same-volume entries are renamed, which is atomic and fast even for a
 *   large recycle bin. When a rename is not possible the file is copied to
 *   a temporary file in the destination directory, fsynced, verified, and
 *   renamed into place before the legacy copy is deleted.
 * - Nothing is ever overwritten. If a different file already exists at the
 *   destination, the incoming file is kept alongside it with a
 *   " (migrated)" suffix. Directories are merged.
 * - Symbolic links are never followed or copied; they are left in the
 *   legacy location and reported, so a planted link cannot pull arbitrary
 *   files into (or out of) the recycle bin.
 * - The migration is idempotent and resumable: entries that fail or are
 *   deferred stay in the legacy location and are retried on the next run,
 *   while already-migrated entries are recognised and skipped. The legacy
 *   directory tree is removed only once it is completely empty.
 *
 * [maxExpensiveBytes] bounds the amount of copying/hashing done in one
 * run (renames are not counted). The app runs a small-budget pass
 * synchronously at startup so small app data (editor symbols, exported
 * preferences) is in place before the UI reads it, then finishes any
 * deferred recycle-bin copying in the background.
 *
 * Pure JVM (java.io / java.nio only) so it can be unit tested.
 */
object AppDataMigration {

    data class Result(
        val movedFiles: Int = 0,
        val copiedFiles: Int = 0,
        val identicalSkipped: Int = 0,
        val collisionsRenamed: Int = 0,
        val deferredFiles: Int = 0,
        val failedFiles: Int = 0,
        val skippedSymlinks: Int = 0,
        val legacyRemoved: Boolean = false,
        val failures: List<String> = emptyList()
    ) {
        val hasWorkRemaining: Boolean
            get() = deferredFiles > 0 || failedFiles > 0 || skippedSymlinks > 0
    }

    private class Counters {
        var movedFiles = 0
        var copiedFiles = 0
        var identicalSkipped = 0
        var collisionsRenamed = 0
        var deferredFiles = 0
        var failedFiles = 0
        var skippedSymlinks = 0
        val failures = mutableListOf<String>()

        fun fail(message: String) {
            failedFiles++
            if (failures.size < 20) failures.add(message)
        }
    }

    /**
     * Picks a destination name that does not collide with [existingNames]:
     * `name.ext`, then `name (migrated).ext`, `name (migrated 2).ext`, ...
     */
    fun collisionFreeName(existingNames: Set<String>, desiredName: String): String {
        if (desiredName !in existingNames) return desiredName
        val dotIndex = desiredName.lastIndexOf('.')
        val base = if (dotIndex > 0) desiredName.substring(0, dotIndex) else desiredName
        val extension = if (dotIndex > 0) desiredName.substring(dotIndex) else ""
        var candidate = "$base (migrated)$extension"
        var counter = 2
        while (candidate in existingNames) {
            candidate = "$base (migrated $counter)$extension"
            counter++
        }
        return candidate
    }

    /**
     * Migrates [legacyRoot] into [newRoot], preserving relative paths.
     *
     * [renameAttempt] is injectable for tests that need to force the
     * copy fallback; production code uses the default.
     */
    fun migrate(
        legacyRoot: File,
        newRoot: File,
        maxExpensiveBytes: Long = Long.MAX_VALUE,
        renameAttempt: (source: File, destination: File) -> Boolean =
            { source, destination -> source.renameTo(destination) }
    ): Result {
        val counters = Counters()
        var remainingBudget = maxExpensiveBytes

        if (!legacyRoot.exists()) return Result()
        if (Files.isSymbolicLink(legacyRoot.toPath()) || !legacyRoot.isDirectory) {
            counters.fail("Legacy app data is not a directory: ${legacyRoot.path}")
            return counters.toResult(legacyRemoved = false)
        }

        val legacyCanonical = legacyRoot.canonicalFile
        val newCanonical = newRoot.canonicalFile
        if (legacyCanonical == newCanonical) return Result()
        if (isInside(newCanonical, legacyCanonical) || isInside(legacyCanonical, newCanonical)) {
            counters.fail(
                "Refusing to migrate between nested locations: " +
                    "${legacyRoot.path} -> ${newRoot.path}"
            )
            return counters.toResult(legacyRemoved = false)
        }

        if (!newRoot.exists() && !newRoot.mkdirs() && !newRoot.exists()) {
            counters.fail("Cannot create app data directory: ${newRoot.path}")
            return counters.toResult(legacyRemoved = false)
        }

        // Migrate small app data before the (potentially huge) recycle bin
        // so a small startup budget still covers it.
        val legacyEntries = legacyRoot.listFiles()
        if (legacyEntries == null) {
            // Typically storage permission not granted yet; leave the
            // legacy data untouched and retry on a later launch.
            counters.fail("Cannot read legacy app data directory: ${legacyRoot.path}")
            return counters.toResult(legacyRemoved = false)
        }
        val topLevel = legacyEntries.sortedWith(
            compareBy<File> { it.name == "bin" }.thenBy { it.name }
        )
        for (entry in topLevel) {
            remainingBudget = migrateEntry(
                source = entry,
                destination = File(newRoot, entry.name),
                remainingBudget = remainingBudget,
                renameAttempt = renameAttempt,
                counters = counters
            )
        }

        val legacyRemoved = removeEmptyDirectories(legacyRoot)
        return counters.toResult(legacyRemoved)
    }

    /**
     * Migrates one file or directory. Returns the remaining expensive-work
     * budget.
     */
    private fun migrateEntry(
        source: File,
        destination: File,
        remainingBudget: Long,
        renameAttempt: (File, File) -> Boolean,
        counters: Counters
    ): Long {
        if (Files.isSymbolicLink(source.toPath())) {
            counters.skippedSymlinks++
            return remainingBudget
        }
        return if (source.isDirectory) {
            migrateDirectory(source, destination, remainingBudget, renameAttempt, counters)
        } else {
            migrateFile(source, destination, remainingBudget, renameAttempt, counters)
        }
    }

    private fun migrateDirectory(
        source: File,
        destination: File,
        remainingBudget: Long,
        renameAttempt: (File, File) -> Boolean,
        counters: Counters
    ): Long {
        var budget = remainingBudget

        if (destination.exists() && !destination.isDirectory) {
            // A file occupies the directory's name: keep both by moving the
            // incoming directory aside under a collision-free name.
            val renamed = File(
                destination.parentFile,
                collisionFreeName(siblingNames(destination), destination.name)
            )
            counters.collisionsRenamed++
            return migrateDirectory(source, renamed, budget, renameAttempt, counters)
        }

        // Fast path: rename the whole subtree when the destination is
        // absent (or an empty directory created ahead of migration). This
        // keeps even a multi-gigabyte recycle bin an O(1) metadata move
        // on the same volume.
        val destinationIsEmptyDir = destination.isDirectory &&
            (destination.listFiles()?.isEmpty() == true)
        // A subtree containing symbolic links is never renamed wholesale:
        // per-entry migration below skips links instead of carrying them
        // into app-private storage.
        if ((!destination.exists() || destinationIsEmptyDir) && !containsSymlink(source)) {
            if (destinationIsEmptyDir) destination.delete()
            if (renameAttempt(source, destination) && destination.isDirectory) {
                counters.movedFiles += countFiles(destination)
                return budget
            }
            // Rename not possible (different volume, permissions, ...):
            // fall through to per-entry migration.
            if (!destination.exists()) destination.mkdirs()
        }

        if (!destination.exists()) destination.mkdirs()
        if (!destination.isDirectory) {
            counters.fail("Cannot create directory: ${destination.path}")
            return budget
        }

        val children = source.listFiles()?.sortedBy { it.name } ?: emptyList()
        for (child in children) {
            budget = migrateEntry(
                source = child,
                destination = File(destination, child.name),
                remainingBudget = budget,
                renameAttempt = renameAttempt,
                counters = counters
            )
        }

        // Preserve the directory timestamp once its contents are in place.
        source.lastModified().takeIf { it > 0L }?.let { destination.setLastModified(it) }
        // Remove the legacy directory only if it is now empty; anything
        // deferred/failed/skipped keeps it (and the retry) alive.
        if (source.listFiles()?.isEmpty() == true) source.delete()
        return budget
    }

    private fun migrateFile(
        source: File,
        destination: File,
        remainingBudget: Long,
        renameAttempt: (File, File) -> Boolean,
        counters: Counters
    ): Long {
        var budget = remainingBudget
        var target = destination

        if (target.exists()) {
            if (target.isDirectory) {
                target = File(
                    target.parentFile,
                    collisionFreeName(siblingNames(target), target.name)
                )
                counters.collisionsRenamed++
            } else if (source.length() == target.length()) {
                // Possibly the same file from an earlier partial run.
                // Verify by content before deleting the legacy copy; if
                // hashing would exceed this run's budget, keep both files
                // under different names instead of guessing.
                if (source.length() <= budget) {
                    budget -= source.length()
                    if (sha256(source) == sha256(target)) {
                        if (source.delete()) {
                            counters.identicalSkipped++
                        } else {
                            counters.fail("Cannot remove migrated legacy file: ${source.path}")
                        }
                        return budget
                    }
                    target = File(
                        target.parentFile,
                        collisionFreeName(siblingNames(target), target.name)
                    )
                    counters.collisionsRenamed++
                } else {
                    target = File(
                        target.parentFile,
                        collisionFreeName(siblingNames(target), target.name)
                    )
                    counters.collisionsRenamed++
                }
            } else {
                target = File(
                    target.parentFile,
                    collisionFreeName(siblingNames(target), target.name)
                )
                counters.collisionsRenamed++
            }
        }

        val sourceLength = source.length()

        // Preferred: atomic same-volume rename.
        if (renameAttempt(source, target)) {
            if (target.isFile && target.length() == sourceLength && !source.exists()) {
                counters.movedFiles++
                return budget
            }
            counters.fail("Rename of ${source.path} could not be verified")
            return budget
        }

        // Copy fallback, bounded by this run's budget so startup is never
        // blocked copying a huge recycle bin across volumes.
        if (source.length() > budget) {
            counters.deferredFiles++
            return budget
        }
        val parent = target.parentFile
        if (parent == null || (!parent.exists() && !parent.mkdirs() && !parent.exists())) {
            counters.fail("Cannot create directory for ${target.path}")
            return budget
        }
        if (parent.usableSpace in 1 until source.length()) {
            counters.fail("Not enough free space to migrate ${source.path}")
            return budget
        }

        val tempFile = File(parent, ".prism-migrate-${UUID.randomUUID()}.tmp")
        try {
            source.inputStream().use { input ->
                FileOutputStream(tempFile).use { output ->
                    input.copyTo(output)
                    output.flush()
                    output.fd.sync()
                }
            }
            if (tempFile.length() != source.length()) {
                throw IOException("Copied file has wrong length: ${source.path}")
            }
            copyPermissionsBestEffort(source, tempFile)
            source.lastModified().takeIf { it > 0L }?.let { tempFile.setLastModified(it) }

            if (!tempFile.renameTo(target)) {
                throw IOException("Cannot move copied file into place: ${target.path}")
            }
            if (!target.isFile || target.length() != source.length()) {
                throw IOException("Migrated file could not be verified: ${target.path}")
            }
            // Only now, with the replacement verified, remove the legacy
            // copy. If removal fails the next run recognises the identical
            // destination and retries the removal.
            if (!source.delete()) {
                counters.fail("Cannot remove migrated legacy file: ${source.path}")
            }
            counters.copiedFiles++
            budget -= sourceLength.coerceAtLeast(0L)
        } catch (e: Exception) {
            tempFile.delete()
            counters.fail("Failed to migrate ${source.path}: ${e.message}")
        }
        return budget
    }

    private fun removeEmptyDirectories(root: File): Boolean {
        if (!root.exists()) return true
        root.listFiles()?.forEach { child ->
            if (child.isDirectory && !Files.isSymbolicLink(child.toPath())) {
                removeEmptyDirectories(child)
            }
        }
        if (root.listFiles()?.isEmpty() == true) root.delete()
        return !root.exists()
    }

    private fun containsSymlink(directory: File): Boolean {
        val children = directory.listFiles() ?: return false
        return children.any { child ->
            Files.isSymbolicLink(child.toPath()) ||
                (child.isDirectory && containsSymlink(child))
        }
    }

    private fun countFiles(directory: File): Int {
        var count = 0
        directory.listFiles()?.forEach { child ->
            count += if (child.isDirectory && !Files.isSymbolicLink(child.toPath())) {
                countFiles(child)
            } else {
                1
            }
        }
        return count
    }

    private fun siblingNames(file: File): Set<String> =
        file.parentFile?.list()?.toSet() ?: emptySet()

    private fun isInside(child: File, parent: File): Boolean {
        var current: File? = child.parentFile
        while (current != null) {
            if (current == parent) return true
            current = current.parentFile
        }
        return false
    }

    private fun sha256(file: File): String? = try {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    } catch (_: Exception) {
        null
    }

    private fun copyPermissionsBestEffort(from: File, to: File) {
        try {
            Files.setPosixFilePermissions(to.toPath(), Files.getPosixFilePermissions(from.toPath()))
            return
        } catch (_: Exception) {
            // Fall through to coarse flags.
        }
        try {
            to.setReadable(from.canRead(), false)
            to.setWritable(from.canWrite(), false)
            to.setExecutable(from.canExecute(), false)
        } catch (_: Exception) {
            // Best effort only.
        }
    }

    private fun Counters.toResult(legacyRemoved: Boolean) = Result(
        movedFiles = movedFiles,
        copiedFiles = copiedFiles,
        identicalSkipped = identicalSkipped,
        collisionsRenamed = collisionsRenamed,
        deferredFiles = deferredFiles,
        failedFiles = failedFiles,
        skippedSymlinks = skippedSymlinks,
        legacyRemoved = legacyRemoved,
        failures = failures.toList()
    )
}
