package com.raival.compose.file.explorer.provider

import java.io.File
import java.io.IOException

/**
 * Pure (JVM-only) document-ID and path-containment logic for
 * [PrismDocumentsProvider]. Kept free of Android types so it can be unit
 * tested on the host JVM.
 *
 * Document ID format: `"<rootId>:<relativePath>"` where [relativePath] uses
 * `/` separators and is empty for the root itself, e.g.
 * `primary:` (internal storage root) or `primary:Download/report.pdf`.
 * Root IDs never contain `:` or `/`, so the first `:` is the separator and
 * file names may freely contain `:` and `\` (both legal on Android storage;
 * only `/` and NUL are not).
 */

const val PRIMARY_ROOT_ID: String = "primary"

data class DecodedDocumentId(
    val rootId: String,
    /** Normalized relative path inside the root; empty for the root itself. */
    val relativePath: String
)

/**
 * Builds a stable root ID for a removable volume. The directory name alone
 * (e.g. `1234-ABCD` for an SD card) is usually unique, but a short hash of
 * the canonical path disambiguates volumes whose names sanitize to the same
 * string. Deterministic for a given mount path, which is what lets the
 * provider resolve IDs by re-enumerating volumes on every call.
 */
fun removableRootId(directoryName: String, canonicalPath: String): String {
    val sanitized = directoryName
        .replace(Regex("[^A-Za-z0-9._-]"), "_")
        .trim('_', '.')
        .ifEmpty { "volume" }
    val hash = canonicalPath.hashCode().toUInt().toString(16)
    return "removable-$sanitized-$hash"
}

/**
 * Normalizes a root-relative path, or returns null if it is not a safe
 * relative path: absolute paths, NUL bytes, and any `..` segment are
 * rejected outright (rather than resolved), while `.` and empty segments
 * (from `//` or a trailing slash) are dropped. Backslashes are preserved:
 * they are legal file-name characters, not separators, on Android storage.
 */
fun normalizeDocumentRelativePath(relativePath: String): String? {
    if (relativePath.contains('\u0000')) return null
    if (relativePath.startsWith("/")) return null
    val segments = mutableListOf<String>()
    for (segment in relativePath.split('/')) {
        when (segment) {
            "", "." -> Unit // dropped
            ".." -> return null
            else -> segments.add(segment)
        }
    }
    return segments.joinToString("/")
}

/**
 * Encodes [rootId] + [relativePath] into a document ID.
 * @throws IllegalArgumentException if the root ID or path is malformed.
 */
fun encodeDocumentId(rootId: String, relativePath: String): String {
    require(rootId.isNotEmpty() && !rootId.contains(':') && !rootId.contains('/') &&
        !rootId.contains('\u0000')) { "Invalid root id: $rootId" }
    val normalized = normalizeDocumentRelativePath(relativePath)
        ?: throw IllegalArgumentException("Invalid relative path: $relativePath")
    return "$rootId:$normalized"
}

/** Decodes a document ID, or returns null if it is malformed or unsafe. */
fun decodeDocumentId(documentId: String): DecodedDocumentId? {
    val separator = documentId.indexOf(':')
    if (separator <= 0) return null
    val rootId = documentId.substring(0, separator)
    if (rootId.contains('/') || rootId.contains('\u0000')) return null
    val relativePath = normalizeDocumentRelativePath(documentId.substring(separator + 1))
        ?: return null
    return DecodedDocumentId(rootId, relativePath)
}

/** Document ID of the parent, or null for a root / malformed ID. */
fun parentDocumentId(documentId: String): String? {
    val decoded = decodeDocumentId(documentId) ?: return null
    if (decoded.relativePath.isEmpty()) return null
    val parentPath = decoded.relativePath.substringBeforeLast('/', "")
    return encodeDocumentId(decoded.rootId, parentPath)
}

/**
 * True if [childDocumentId] is strictly below [parentDocumentId] in the
 * same root. Segment-aware: `primary:Down` is not a parent of
 * `primary:Download/file.txt`.
 */
fun isChildDocumentId(parentDocumentId: String, childDocumentId: String): Boolean {
    val parent = decodeDocumentId(parentDocumentId) ?: return false
    val child = decodeDocumentId(childDocumentId) ?: return false
    if (parent.rootId != child.rootId) return false
    if (child.relativePath.isEmpty()) return false
    if (parent.relativePath.isEmpty()) return true
    return child.relativePath.startsWith(parent.relativePath + "/")
}

/**
 * Segment-aware containment check on canonical paths, so a prefix sibling
 * such as `/storage/emulated/0-backup` is not "inside"
 * `/storage/emulated/0`.
 */
fun isCanonicalPathContained(rootCanonicalPath: String, candidateCanonicalPath: String): Boolean {
    if (rootCanonicalPath == "/") return candidateCanonicalPath.startsWith("/")
    val root = rootCanonicalPath.trimEnd('/')
    if (root.isEmpty()) return false
    return candidateCanonicalPath == root ||
        candidateCanonicalPath.startsWith("$root/")
}

/**
 * Resolves [relativePath] inside [root], or returns null if the path is
 * malformed or escapes the root. Containment is checked on canonical
 * paths, so a symlinked component pointing outside the root (including a
 * symlinked leaf) is rejected, while a symlink pointing elsewhere inside
 * the root is allowed.
 *
 * The returned [File] is the non-canonical `File(root, relativePath)` so
 * that delete/rename act on a symlink itself rather than its target.
 * Note the usual TOCTOU caveat: a path swapped for a symlink between this
 * check and the subsequent file operation is not defended against.
 */
fun resolveWithinRoot(root: File, relativePath: String): File? {
    val normalized = normalizeDocumentRelativePath(relativePath) ?: return null
    val rootCanonicalPath = try {
        root.canonicalPath
    } catch (_: IOException) {
        return null
    }
    val candidate = if (normalized.isEmpty()) root else File(root, normalized)
    val candidateCanonicalPath = try {
        candidate.canonicalPath
    } catch (_: IOException) {
        return null
    }
    return if (isCanonicalPathContained(rootCanonicalPath, candidateCanonicalPath)) {
        candidate
    } else {
        null
    }
}

/**
 * Validates a single display name for create/rename: must be one path
 * segment, not `.`/`..`, no `/` or NUL. Returns the trimmed name or null.
 */
fun validateDocumentDisplayName(displayName: String?): String? {
    val name = displayName?.trim().orEmpty()
    if (name.isEmpty() || name == "." || name == "..") return null
    if (name.contains('/') || name.contains('\u0000')) return null
    return name
}

/**
 * Returns [desiredName] if free, otherwise `name (1).ext`, `name (2).ext`,
 * ... Comparison is case-insensitive because removable volumes are usually
 * FAT/exFAT, where `FILE.txt` and `file.txt` are the same file. A leading
 * dot (`.gitignore`) does not count as an extension separator.
 */
fun uniqueDocumentName(existingNames: Set<String>, desiredName: String): String {
    val taken = existingNames.mapTo(HashSet()) { it.lowercase() }
    if (desiredName.lowercase() !in taken) return desiredName
    val lastDot = desiredName.lastIndexOf('.')
    val base = if (lastDot > 0) desiredName.substring(0, lastDot) else desiredName
    val extension = if (lastDot > 0) desiredName.substring(lastDot) else ""
    var index = 1
    while (true) {
        val candidate = "$base ($index)$extension"
        if (candidate.lowercase() !in taken) return candidate
        index++
    }
}

/**
 * Appends `.<extension>` when [displayName] has no extension of its own.
 * SAF clients creating e.g. `application/pdf` with display name `report`
 * expect the provider to produce `report.pdf`.
 */
fun appendExtensionIfMissing(displayName: String, extension: String?): String {
    val ext = extension?.trim()?.trimStart('.')?.lowercase().orEmpty()
    if (ext.isEmpty()) return displayName
    return if (extensionOf(displayName) == null) "$displayName.$ext" else displayName
}
