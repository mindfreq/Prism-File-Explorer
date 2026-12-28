package com.raival.compose.file.explorer.screen.main.tab.files.ui.dialog

/**
 * Pure rename rules, kept free of Android/Compose types so they can be unit tested.
 *
 * Extension semantics: a folder name is a single unit (a dot in "my.folder" is
 * not an extension), a leading-dot name (".gitignore") has no extension, and
 * for a regular file only the suffix after the last dot is the extension
 * ("archive.tar.gz" -> base "archive.tar", extension "gz").
 */
object RenameRules {

    /** Most filesystems cap a single path component at 255 bytes. */
    const val MAX_NAME_BYTES = 255

    private val reservedBaseNames = setOf(
        "CON", "PRN", "AUX", "NUL",
        "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
        "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
    )

    private val forbiddenChars = setOf('/', '\\', '<', '>', ':', '"', '|', '?', '*')

    data class NameParts(val baseName: String, val extension: String) {
        /** Extension including its dot, or empty when there is none. */
        val extensionWithDot: String get() = if (extension.isEmpty()) "" else ".$extension"
    }

    enum class InvalidReason {
        EMPTY, RESERVED, SEPARATOR_OR_FORBIDDEN, CONTROL_CHARACTER,
        TRAILING_DOT_OR_SPACE, TOO_LONG
    }

    fun splitName(displayName: String, isFolder: Boolean): NameParts {
        if (isFolder) return NameParts(displayName, "")
        val dotIndex = displayName.lastIndexOf('.')
        // No dot, a leading dot (hidden file), or a trailing dot: no extension.
        if (dotIndex <= 0 || dotIndex == displayName.lastIndex) {
            return NameParts(displayName, "")
        }
        return NameParts(
            baseName = displayName.substring(0, dotIndex),
            extension = displayName.substring(dotIndex + 1)
        )
    }

    /**
     * Validates a single path component. Returns null when [name] is usable.
     * Trailing dots/spaces are rejected because FUSE/MediaStore-backed storage
     * silently trims them, which made renames look like they failed or changed
     * the name. The same applies to "." and "..".
     */
    fun invalidReason(name: String): InvalidReason? {
        if (name.isBlank()) return InvalidReason.EMPTY
        if (name == "." || name == "..") return InvalidReason.RESERVED
        if (name.any { it in forbiddenChars }) return InvalidReason.SEPARATOR_OR_FORBIDDEN
        if (name.any { it.code < 0x20 || it.code == 0x7F }) return InvalidReason.CONTROL_CHARACTER
        if (name.endsWith('.') || name.endsWith(' ')) return InvalidReason.TRAILING_DOT_OR_SPACE
        val base = name.substringBefore('.').uppercase()
        if (base in reservedBaseNames) return InvalidReason.RESERVED
        if (name.toByteArray(Charsets.UTF_8).size > MAX_NAME_BYTES) return InvalidReason.TOO_LONG
        return null
    }

    fun isValidName(name: String): Boolean = invalidReason(name) == null

    /**
     * Builds the final name for a single-item rename from what the user typed
     * into the base-name field. The original extension is always preserved
     * (including its case) for files; typing it again does not duplicate it.
     * Folders and extension-less files use the typed name as-is.
     * Returns null when the result would be invalid.
     */
    fun resolveSingleRename(
        originalName: String,
        typedName: String,
        isFolder: Boolean
    ): String? {
        val typed = typedName.trim()
        if (typed.isEmpty()) return null
        val parts = splitName(originalName, isFolder)
        val base = if (parts.extension.isNotEmpty() &&
            typed.endsWith(parts.extensionWithDot, ignoreCase = true)
        ) {
            typed.dropLast(parts.extensionWithDot.length)
        } else {
            typed
        }
        if (base.isBlank()) return null
        val resolved = base + parts.extensionWithDot
        return resolved.takeIf { isValidName(it) }
    }

    /**
     * True when [candidate] would collide with an existing sibling. A
     * case-only rename of the item itself is not a collision (the old code
     * asked the filesystem, which on case-insensitive emulated storage finds
     * the item itself and reported "already exists", blocking the rename).
     * A different sibling that differs only by case is treated as a collision
     * because renameTo() would silently replace it on such storage.
     */
    fun collidesWithSibling(
        candidate: String,
        originalName: String,
        siblingNames: Collection<String>
    ): Boolean {
        if (candidate == originalName) return false
        return siblingNames.any { sibling ->
            sibling == candidate ||
                (sibling.equals(candidate, ignoreCase = true) &&
                    !sibling.equals(originalName, ignoreCase = true))
        }
    }
}
