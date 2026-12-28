package com.raival.compose.file.explorer.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files

class AtomicFileWriterTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun writesNewFile() {
        val target = File(temporaryFolder.root, "note.txt")

        AtomicFileWriter.writeText(target, "hello")

        assertEquals("hello", target.readText())
        assertNoLeftovers()
    }

    @Test
    fun replacesExistingFile() {
        val target = File(temporaryFolder.root, "note.txt").apply { writeText("old content") }

        AtomicFileWriter.writeText(target, "new")

        assertEquals("new", target.readText())
        assertNoLeftovers()
    }

    @Test
    fun createsParentDirectories() {
        val target = File(temporaryFolder.root, "a/b/note.txt")

        AtomicFileWriter.writeText(target, "nested")

        assertEquals("nested", target.readText())
    }

    @Test
    fun readOnlyFileFailsAndKeepsOriginalContent() {
        val target = File(temporaryFolder.root, "note.txt").apply {
            writeText("original")
            setReadOnly()
        }
        try {
            AtomicFileWriter.writeText(target, "replacement")
            fail("Expected IOException for read-only file")
        } catch (_: IOException) {
            // Expected.
        }
        assertEquals("original", target.readText())
        assertNoLeftovers()
    }

    @Test
    fun directoryTargetFails() {
        val target = temporaryFolder.newFolder("folder")
        try {
            AtomicFileWriter.writeText(target, "nope")
            fail("Expected IOException for directory target")
        } catch (_: IOException) {
            // Expected.
        }
        assertTrue(target.isDirectory)
    }

    @Test
    fun followsSymlinkToRealFile() {
        val real = File(temporaryFolder.root, "real.txt").apply { writeText("old") }
        val link = File(temporaryFolder.root, "link.txt")
        Files.createSymbolicLink(link.toPath(), real.toPath())

        AtomicFileWriter.writeText(link, "new")

        assertTrue(Files.isSymbolicLink(link.toPath()))
        assertEquals("new", real.readText())
        assertEquals("new", link.readText())
    }

    @Test
    fun preservesPermissionsBestEffort() {
        val target = File(temporaryFolder.root, "script.sh").apply {
            writeText("echo old")
            setExecutable(true, false)
        }

        AtomicFileWriter.writeText(target, "echo new")

        assertTrue(target.canExecute())
        assertEquals("echo new", target.readText())
    }

    @Test
    fun preserveLastModifiedWhenRequested() {
        val target = File(temporaryFolder.root, "note.txt").apply {
            writeText("old")
            setLastModified(1_234_567_000L)
        }

        AtomicFileWriter.writeText(target, "new", preserveLastModified = true)

        assertEquals(1_234_567_000L, target.lastModified())
    }

    @Test
    fun emptyContentReplacesFile() {
        val target = File(temporaryFolder.root, "note.txt").apply { writeText("old") }

        AtomicFileWriter.writeText(target, "")

        assertEquals("", target.readText())
        assertNoLeftovers()
    }

    private fun assertNoLeftovers() {
        val leftovers = temporaryFolder.root.walkTopDown()
            .filter { it.name.startsWith(".prism-tmp-") || it.name.startsWith(".prism-bak-") }
            .toList()
        assertTrue("Temporary/backup files left behind: $leftovers", leftovers.isEmpty())
        assertFalse(temporaryFolder.root.listFiles().isNullOrEmpty())
    }
}
