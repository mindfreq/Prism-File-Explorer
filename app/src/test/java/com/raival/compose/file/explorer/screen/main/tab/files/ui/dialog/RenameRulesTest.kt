package com.raival.compose.file.explorer.screen.main.tab.files.ui.dialog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RenameRulesTest {

    @Test
    fun splitNameTreatsFolderDotAsPartOfName() {
        val parts = RenameRules.splitName("my.folder", isFolder = true)
        assertEquals("my.folder", parts.baseName)
        assertEquals("", parts.extension)
    }

    @Test
    fun splitNameFileUsesLastDotOnly() {
        val parts = RenameRules.splitName("archive.tar.gz", isFolder = false)
        assertEquals("archive.tar", parts.baseName)
        assertEquals("gz", parts.extension)
        assertEquals(".gz", parts.extensionWithDot)
    }

    @Test
    fun splitNameHiddenFileHasNoExtension() {
        val parts = RenameRules.splitName(".gitignore", isFolder = false)
        assertEquals(".gitignore", parts.baseName)
        assertEquals("", parts.extension)
    }

    @Test
    fun renamePreservesExtension() {
        assertEquals(
            "notes.txt",
            RenameRules.resolveSingleRename("old.txt", "notes", isFolder = false)
        )
        // Extension case is preserved, and retyping it does not duplicate it.
        assertEquals(
            "photo.JPG",
            RenameRules.resolveSingleRename("img.JPG", "photo.jpg", isFolder = false)
        )
        // A different typed suffix cannot replace the real extension.
        assertEquals(
            "notes.md.txt",
            RenameRules.resolveSingleRename("old.txt", "notes.md", isFolder = false)
        )
    }

    @Test
    fun renameFolderKeepsFullName() {
        assertEquals(
            "new.name",
            RenameRules.resolveSingleRename("old.name", "new.name", isFolder = true)
        )
        assertEquals(
            "plain",
            RenameRules.resolveSingleRename("old.name", "plain", isFolder = true)
        )
    }

    @Test
    fun renameRejectsInvalidNames() {
        assertNull(RenameRules.resolveSingleRename("old.txt", "  ", isFolder = false))
        assertNull(RenameRules.resolveSingleRename("old.txt", ".txt", isFolder = false))
        assertNull(RenameRules.resolveSingleRename("old", "a/b", isFolder = true))
        assertNull(RenameRules.resolveSingleRename("old", "a\\b", isFolder = true))
        assertNull(RenameRules.resolveSingleRename("old", "..", isFolder = true))
        assertNull(RenameRules.resolveSingleRename("old", "name.", isFolder = true))
        assertNull(RenameRules.resolveSingleRename("old", "name ", isFolder = true)
            ?.takeIf { it.endsWith(" ") })
    }

    @Test
    fun validationCoversReservedControlAndLength() {
        assertFalse(RenameRules.isValidName(""))
        assertFalse(RenameRules.isValidName("."))
        assertFalse(RenameRules.isValidName("CON"))
        assertFalse(RenameRules.isValidName("nul.txt"))
        assertFalse(RenameRules.isValidName("a<b"))
        assertFalse(RenameRules.isValidName("a\nb"))
        assertFalse(RenameRules.isValidName("x".repeat(256)))
        // 128 two-byte characters are 256 UTF-8 bytes: too long.
        assertFalse(RenameRules.isValidName("é".repeat(128)))
        assertTrue(RenameRules.isValidName("é".repeat(127)))
        assertTrue(RenameRules.isValidName("report (final) v2.txt"))
        assertTrue(RenameRules.isValidName(".hidden"))
    }

    @Test
    fun caseOnlyRenameIsNotACollision() {
        val siblings = listOf("Folder", "other.txt")
        assertFalse(
            RenameRules.collidesWithSibling("folder", "Folder", siblings)
        )
        assertFalse(
            RenameRules.collidesWithSibling("Folder", "Folder", siblings)
        )
    }

    @Test
    fun collisionWithDifferentSiblingIsDetected() {
        val siblings = listOf("a.txt", "b.txt")
        assertTrue(RenameRules.collidesWithSibling("b.txt", "a.txt", siblings))
        // Differs only by case from a different sibling: would replace it on
        // case-insensitive storage.
        assertTrue(RenameRules.collidesWithSibling("B.txt", "a.txt", siblings))
        assertFalse(RenameRules.collidesWithSibling("c.txt", "a.txt", siblings))
    }
}
