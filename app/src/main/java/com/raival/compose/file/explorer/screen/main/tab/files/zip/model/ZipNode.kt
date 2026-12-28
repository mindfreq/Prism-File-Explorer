package com.raival.compose.file.explorer.screen.main.tab.files.zip.model

import com.raival.compose.file.explorer.common.emptyString

/**
 * One node in an archive tree. [path] is always a normalized archive path
 * using '/' separators with no leading slash and no ".." segments (unsafe
 * entries never become nodes), or empty for the archive root.
 */
data class ZipNode(
    val name: String,
    val path: String,
    val size: Long = 0L,
    val isDirectory: Boolean = true,
    val lastModified: Long = 0L,
    val lastAccessed: Long = 0L,
    val compressedSize: Long = 0L,
    val children: MutableList<ZipNode> = mutableListOf()
) {
    val extension: String
        get() {
            if (this.isDirectory) {
                return emptyString
            }

            val dotIndex = this.name.lastIndexOf('.')

            // If a dot exists and it is not the first character in the name,
            // return the substring after the dot.
            return if (dotIndex > 0) {
                this.name.substring(dotIndex + 1).lowercase()
            } else {
                // No extension found (or it's a dotfile like ".gitignore").
                emptyString
            }
        }

    val parentPath: String
        get() {
            // Archive paths always use '/' and never end with it (the root
            // path is empty), so the parent is everything before the last '/'.
            val lastSlashIndex = path.lastIndexOf('/')
            return if (lastSlashIndex == -1) {
                emptyString
            } else {
                path.substring(0, lastSlashIndex)
            }
        }

    fun listFilesAndEmptyDirs(): List<ZipNode> {
        val result = mutableListOf<ZipNode>()

        // A queue of directories to visit. Start with the root.
        val directoryQueue = ArrayDeque<ZipNode>()
        if (isDirectory) {
            directoryQueue.add(this)
        } else {
            // If the starting path is just a file, add it and return.
            result.add(this)
            return result
        }

        while (directoryQueue.isNotEmpty()) {
            val dir = directoryQueue.removeFirst()
            // listFiles() can be null if the directory is not accessible
            val children = dir.children

            if (children.isEmpty()) {
                // This directory is empty, add it to the list.
                result.add(dir)
            } else {
                // Process the contents of the non-empty directory
                for (child in children) {
                    if (child.isDirectory) {
                        directoryQueue.add(child)
                    } else {
                        result.add(child)
                    }
                }
            }
        }

        return result
    }
}
