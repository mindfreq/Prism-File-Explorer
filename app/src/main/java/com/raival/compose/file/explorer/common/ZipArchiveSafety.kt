package com.raival.compose.file.explorer.common

import net.lingala.zip4j.ZipFile
import java.io.File

/**
 * Reads archive entry metadata (including the unix file type needed to detect
 * symbolic-link entries, which java.util.zip does not expose) through zip4j.
 * Reading metadata never extracts anything.
 */
fun readArchiveEntryMetadata(archive: File): List<ArchiveEntryMetadata> {
    return ZipFile(archive).use { zipFile ->
        zipFile.fileHeaders.map { header ->
            ArchiveEntryMetadata(
                name = header.fileName,
                compressedSize = header.compressedSize,
                uncompressedSize = header.uncompressedSize,
                isDirectory = header.isDirectory,
                isSymlink = isUnixSymlinkExternalAttributes(
                    header.externalFileAttributes.foldIndexed(0L) { index, acc, byte ->
                        acc or ((byte.toLong() and 0xFF) shl (index * 8))
                    }
                ),
                lastModified = header.lastModifiedTimeEpoch
            )
        }
    }
}

/**
 * Metadata keyed by normalized entry path. Entries with unsafe names are
 * omitted, so they can never be selected for extraction or copying; callers
 * that rewrite the whole archive use [validateArchiveFile] instead, which
 * rejects such archives outright.
 */
fun readArchiveEntryMetadataByPath(archive: File): Map<String, ArchiveEntryMetadata> {
    val result = LinkedHashMap<String, ArchiveEntryMetadata>()
    for (entry in readArchiveEntryMetadata(archive)) {
        val normalized = runCatching { normalizeArchiveEntryPath(entry.name) }.getOrNull()
            ?: continue
        if (!result.containsKey(normalized)) {
            result[normalized] = entry
        }
    }
    return result
}

/**
 * Validates a whole archive file against the safety limits and returns its
 * entry metadata. Used before rewriting an archive (rename/delete inside it),
 * where every entry is carried over and a single unsafe, duplicate or symlink
 * entry must abort the operation with the original file untouched.
 */
fun validateArchiveFile(archive: File): List<ArchiveEntryMetadata> {
    val entries = readArchiveEntryMetadata(archive)
    // No compression-ratio cap for rewrites: deleting or renaming entries in
    // a highly compressible archive must stay possible. Count, name,
    // duplicate, symlink, per-entry and total limits still apply.
    validateArchiveEntries(entries, maxCompressionRatio = Double.POSITIVE_INFINITY)
    return entries
}

/** Normalized names of the symbolic-link entries in [archive], if any. */
fun findSymlinkEntryNames(archive: File): Set<String> {
    return readArchiveEntryMetadata(archive)
        .filter { it.isSymlink }
        .mapNotNull { runCatching { normalizeArchiveEntryPath(it.name) }.getOrNull() }
        .toSet()
}
