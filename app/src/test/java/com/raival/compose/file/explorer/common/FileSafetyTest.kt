package com.raival.compose.file.explorer.common

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class FileSafetyTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("prism-file-safety-test").toFile()
    }

    @After
    fun tearDown() {
        deleteTreeNoFollow(tempDir)
    }

    private fun assertUnsafe(block: () -> Unit) {
        try {
            block()
            fail("Expected UnsafeFileOperationException")
        } catch (_: UnsafeFileOperationException) {
            // Expected.
        }
    }

    private fun assertIOException(block: () -> Unit) {
        try {
            block()
            fail("Expected IOException")
        } catch (_: IOException) {
            // Expected.
        }
    }

    private fun createSymlink(link: File, target: File) {
        try {
            Files.createSymbolicLink(link.toPath(), target.toPath())
        } catch (e: Exception) {
            assumeTrue("Symbolic links not supported here: ${e.message}", false)
        }
    }

    // Path normalization

    @Test
    fun normalizeArchiveEntryPathAcceptsNormalPaths() {
        assertEquals("a/b/c.txt", normalizeArchiveEntryPath("a/b/c.txt"))
        assertEquals("a/b.txt", normalizeArchiveEntryPath("a/./b.txt"))
        assertEquals("a/b.txt", normalizeArchiveEntryPath("a//b.txt"))
        assertEquals("a/b", normalizeArchiveEntryPath("a/b/"))
        // Backslashes are separators in archive names.
        assertEquals("a/b.txt", normalizeArchiveEntryPath("a\\b.txt"))
    }

    @Test
    fun normalizeArchiveEntryPathRejectsTraversalAndAbsolutePaths() {
        val malicious = listOf(
            "../evil.txt",
            "..\\evil.txt",
            "a/../../evil.txt",
            "a\\..\\..\\evil.txt",
            "a/../b.txt",
            "/etc/passwd",
            "\\windows\\system32\\evil.dll",
            "C:\\evil.txt",
            "C:/evil.txt",
            "C:evil.txt",
            "//server/share/evil.txt",
            "\\\\server\\share\\evil.txt",
            "",
            "/",
            "a\u0000b.txt"
        )
        for (name in malicious) {
            assertUnsafe { normalizeArchiveEntryPath(name) }
        }
    }

    @Test
    fun normalizeLocalRelativePathPreservesBackslashInFileNames() {
        assertEquals("a\\b.txt", normalizeLocalRelativePath("a\\b.txt"))
        assertEquals("dir/a\\b.txt", normalizeLocalRelativePath("dir/a\\b.txt"))
        assertUnsafe { normalizeLocalRelativePath("../evil.txt") }
        assertUnsafe { normalizeLocalRelativePath("/etc/passwd") }
    }

    @Test
    fun validateSingleFileNameRejectsSeparatorsAndDotNames() {
        assertEquals("file.txt", validateSingleFileName("file.txt"))
        for (name in listOf("", " ", ".", "..", "a/b", "a\\b", "../evil", "a\u0000b")) {
            assertUnsafe { validateSingleFileName(name) }
        }
    }

    @Test
    fun archivePathContainmentIsSegmentAware() {
        assertTrue(isArchivePathContained("base", "base"))
        assertTrue(isArchivePathContained("base", "base/file.txt"))
        assertTrue(isArchivePathContained("", "anything/file.txt"))
        // Prefix siblings must not count as contained.
        assertFalse(isArchivePathContained("base", "base2/file.txt"))
        assertFalse(isArchivePathContained("base", "base2"))
        assertFalse(isArchivePathContained("base", "../base/file.txt"))
        assertEquals("a/b/c.txt", joinArchivePath("a/b", "c.txt"))
        assertEquals("c.txt", joinArchivePath("", "c.txt"))
        assertUnsafe { joinArchivePath("a", "../evil.txt") }
        assertUnsafe { joinArchivePath("../a", "b.txt") }
    }

    // Containment on disk

    @Test
    fun resolveContainedRejectsEscapesAndPrefixSiblings() {
        val base = File(tempDir, "base").apply { mkdirs() }
        val sibling = File(tempDir, "base2").apply { mkdirs() }

        assertEquals(
            File(base, "a/b.txt").canonicalPath,
            resolveContained(base, "a/b.txt").path
        )
        assertUnsafe { resolveContained(base, "../base2/evil.txt") }
        assertUnsafe { resolveContained(base, "..\\base2\\evil.txt", true) }
        assertUnsafe { resolveContained(base, "/etc/passwd") }
        assertFalse(isFileContained(base, File(sibling, "evil.txt")))
        assertTrue(isFileContained(base, File(base, "file.txt")))
        assertTrue(isFileContained(base, base))
    }

    @Test
    fun resolveContainedRejectsSymlinkedParentEscapingBase() {
        val base = File(tempDir, "base").apply { mkdirs() }
        val outside = File(tempDir, "outside").apply { mkdirs() }
        createSymlink(File(base, "link"), outside)

        assertUnsafe { resolveContained(base, "link/evil.txt") }
        assertUnsafe { ensureDirectoryContained(base, File(base, "link/sub")) }
        assertFalse(File(outside, "sub").exists())
    }

    @Test
    fun ensureDirectoryContainedCreatesNestedFolders() {
        val base = File(tempDir, "base").apply { mkdirs() }
        val target = resolveContained(base, "a/b/c")
        ensureDirectoryContained(base, target)
        assertTrue(target.isDirectory)

        // A file where a folder is needed is a clear failure.
        File(base, "file.txt").writeText("x")
        assertIOException {
            ensureDirectoryContained(base, resolveContained(base, "file.txt/sub"))
        }
    }

    // Archive metadata limits

    private fun metadata(
        name: String,
        compressed: Long = 100,
        uncompressed: Long = 100,
        isDirectory: Boolean = false,
        isSymlink: Boolean = false
    ) = ArchiveEntryMetadata(name, compressed, uncompressed, isDirectory, isSymlink)

    @Test
    fun validateArchiveEntriesEnforcesLimits() {
        // Normal archive passes.
        validateArchiveEntries(listOf(metadata("a.txt"), metadata("dir/b.txt")))

        // Entry count.
        assertUnsafe {
            validateArchiveEntries(
                listOf(metadata("a"), metadata("b"), metadata("c")),
                maxEntries = 2
            )
        }
        // Per-entry size.
        assertUnsafe {
            validateArchiveEntries(
                listOf(metadata("big", uncompressed = 10_000)),
                maxEntryBytes = 1_000
            )
        }
        // Total size.
        assertUnsafe {
            validateArchiveEntries(
                listOf(
                    metadata("a", uncompressed = 600),
                    metadata("b", uncompressed = 600)
                ),
                maxTotalBytes = 1_000
            )
        }
        // Compression ratio (only for entries expanding past the threshold).
        assertUnsafe {
            validateArchiveEntries(
                listOf(
                    metadata(
                        "bomb",
                        compressed = 1_000,
                        uncompressed = 2L * 1024 * 1024
                    )
                )
            )
        }
        // Symlink entries, unsafe names and duplicates.
        assertUnsafe { validateArchiveEntries(listOf(metadata("link", isSymlink = true))) }
        assertUnsafe { validateArchiveEntries(listOf(metadata("../evil"))) }
        assertUnsafe {
            validateArchiveEntries(listOf(metadata("a.txt"), metadata("./a.txt")))
        }
    }

    @Test
    fun unixSymlinkExternalAttributesDetection() {
        val symlinkAttrs = 0xA1FFL shl 16 // 0o120777
        val regularAttrs = 0x81A4L shl 16 // 0o100644
        val directoryAttrs = 0x41EDL shl 16 // 0o040755
        assertTrue(isUnixSymlinkExternalAttributes(symlinkAttrs))
        assertFalse(isUnixSymlinkExternalAttributes(regularAttrs))
        assertFalse(isUnixSymlinkExternalAttributes(directoryAttrs))
        assertFalse(isUnixSymlinkExternalAttributes(0))
    }

    @Test
    fun extractionBudgetStopsLyingHeaders() {
        val data = ByteArray(10_000) { 1 }

        // Per-entry cap, even though the header claimed a small size.
        assertUnsafe {
            ArchiveExtractionBudget(maxEntryBytes = 1_000).copyEntry(
                ByteArrayInputStream(data),
                ByteArrayOutputStream(),
                "entry",
                compressedSize = 10_000,
                declaredUncompressedSize = 10
            )
        }

        // Total cap across entries.
        val budget = ArchiveExtractionBudget(maxTotalBytes = 15_000)
        budget.copyEntry(
            ByteArrayInputStream(data), ByteArrayOutputStream(), "a",
            compressedSize = 10_000, declaredUncompressedSize = 10_000
        )
        assertUnsafe {
            budget.copyEntry(
                ByteArrayInputStream(data), ByteArrayOutputStream(), "b",
                compressedSize = 10_000, declaredUncompressedSize = 10_000
            )
        }

        // Ratio cap while streaming.
        assertUnsafe {
            ArchiveExtractionBudget().copyEntry(
                ByteArrayInputStream(ByteArray(2 * 1024 * 1024)),
                ByteArrayOutputStream(),
                "bomb",
                compressedSize = 100,
                declaredUncompressedSize = -1
            )
        }
    }

    @Test
    fun readStreamLimitedAbortsPastLimit() {
        assertEquals(
            5,
            readStreamLimited(ByteArrayInputStream(ByteArray(5)), 10).size
        )
        assertUnsafe {
            readStreamLimited(ByteArrayInputStream(ByteArray(100)), 10)
        }
    }

    // Atomic writes and verified copy/move

    @Test
    fun writeFileAtomicallyPreservesDestinationOnFailure() {
        val destination = File(tempDir, "file.txt").apply { writeText("original") }

        assertIOException {
            writeFileAtomically(destination, overwrite = true) { output ->
                output.write("partial".toByteArray())
                throw IOException("simulated failure")
            }
        }
        assertEquals("original", destination.readText())
        // No temporary files left behind.
        assertEquals(listOf("file.txt"), tempDir.list()!!.sorted())
    }

    @Test
    fun writeFileAtomicallyRefusesToOverwriteWithoutPermission() {
        val destination = File(tempDir, "file.txt").apply { writeText("original") }
        assertIOException {
            writeFileAtomically(destination, overwrite = false) { output ->
                output.write("new".toByteArray())
                3L
            }
        }
        assertEquals("original", destination.readText())
    }

    @Test
    fun copyFileVerifiedConflictAndOverwrite() {
        val source = File(tempDir, "source.txt").apply { writeText("source data") }
        val destination = File(tempDir, "dest.txt").apply { writeText("old data") }

        // Without overwrite the destination is untouched.
        assertIOException { copyFileVerified(source, destination, overwrite = false) }
        assertEquals("old data", destination.readText())
        assertEquals("source data", source.readText())

        // With overwrite the content is replaced completely.
        copyFileVerified(source, destination, overwrite = true)
        assertEquals("source data", destination.readText())

        // Copying a file onto itself is rejected.
        assertUnsafe { copyFileVerified(source, source, overwrite = true) }
    }

    @Test
    fun copyFileVerifiedReplacesSymlinkInsteadOfWritingThroughIt() {
        val target = File(tempDir, "target.txt").apply { writeText("target data") }
        val destinationLink = File(tempDir, "link.txt")
        createSymlink(destinationLink, target)
        val source = File(tempDir, "source.txt").apply { writeText("source data") }

        copyFileVerified(source, destinationLink, overwrite = true)

        // The link target was not modified; the link itself became a file.
        assertEquals("target data", target.readText())
        assertFalse(isSymbolicLink(destinationLink))
        assertEquals("source data", destinationLink.readText())
    }

    @Test
    fun copyAndMoveRejectSymlinkSources() {
        val target = File(tempDir, "target.txt").apply { writeText("data") }
        val link = File(tempDir, "link.txt")
        createSymlink(link, target)
        val destination = File(tempDir, "dest.txt")

        assertUnsafe { copyFileVerified(link, destination, overwrite = false) }
        assertUnsafe { moveFileVerified(link, destination, overwrite = false) }
        assertFalse(destination.exists())
        assertEquals("data", target.readText())
    }

    @Test
    fun moveFileVerifiedKeepsSourceOnConflict() {
        val source = File(tempDir, "source.txt").apply { writeText("source data") }
        val destination = File(tempDir, "dest.txt").apply { writeText("old data") }

        assertIOException { moveFileVerified(source, destination, overwrite = false) }
        assertEquals("source data", source.readText())
        assertEquals("old data", destination.readText())

        moveFileVerified(source, destination, overwrite = true)
        assertFalse(source.exists())
        assertEquals("source data", destination.readText())
    }

    @Test
    fun renameFileNoOverwriteNeverClobbers() {
        val source = File(tempDir, "a.txt").apply { writeText("a") }
        val existing = File(tempDir, "b.txt").apply { writeText("b") }

        assertIOException { renameFileNoOverwrite(source, existing) }
        assertEquals("a", source.readText())
        assertEquals("b", existing.readText())

        val renamed = File(tempDir, "c.txt")
        renameFileNoOverwrite(source, renamed)
        assertFalse(source.exists())
        assertEquals("a", renamed.readText())
    }

    @Test
    fun deleteTreeNoFollowDoesNotTouchSymlinkTargets() {
        val outside = File(tempDir, "outside").apply { mkdirs() }
        val precious = File(outside, "precious.txt").apply { writeText("keep me") }
        val tree = File(tempDir, "tree").apply { mkdirs() }
        File(tree, "file.txt").writeText("delete me")
        createSymlink(File(tree, "link"), outside)

        assertTrue(deleteTreeNoFollow(tree))
        assertFalse(tree.exists())
        assertEquals("keep me", precious.readText())
    }

    @Test
    fun scanTreeForArchiveRejectsSymlinks() {
        val tree = File(tempDir, "tree").apply { mkdirs() }
        File(tree, "file.txt").writeText("data")
        val (entries, bytes) = scanTreeForArchive(tree)
        assertEquals(2, entries)
        assertEquals(4L, bytes)

        createSymlink(File(tree, "link"), File(tree, "file.txt"))
        assertUnsafe { scanTreeForArchive(tree) }
    }

    // Archive rewriting

    private fun createZip(file: File, entries: Map<String, String>) {
        ZipOutputStream(FileOutputStream(file)).use { zipOut ->
            for ((name, content) in entries) {
                zipOut.putNextEntry(ZipEntry(name))
                zipOut.write(content.toByteArray())
                zipOut.closeEntry()
            }
        }
    }

    private fun readZip(file: File): Map<String, String> {
        return ZipFile(file).use { zip ->
            zip.entries().toList().associate { entry ->
                entry.name to zip.getInputStream(entry).readBytes().decodeToString()
            }
        }
    }

    @Test
    fun rewriteZipAtomicallyRenamesAndDeletes() {
        val archive = File(tempDir, "test.zip")
        createZip(archive, mapOf("a.txt" to "a", "dir/b.txt" to "b", "c.txt" to "c"))

        rewriteZipAtomically(archive) { entryName, _ ->
            when (entryName) {
                "a.txt" -> "renamed.txt"
                "c.txt" -> null
                else -> entryName
            }
        }

        assertEquals(
            mapOf("renamed.txt" to "a", "dir/b.txt" to "b"),
            readZip(archive)
        )
    }

    @Test
    fun rewriteZipAtomicallyKeepsOriginalOnFailure() {
        val archive = File(tempDir, "test.zip")
        createZip(archive, mapOf("a.txt" to "a", "b.txt" to "b"))
        val originalBytes = archive.readBytes()

        // Duplicate results are rejected before writing.
        assertUnsafe {
            rewriteZipAtomically(archive) { _, _ -> "same.txt" }
        }
        assertTrue(originalBytes.contentEquals(archive.readBytes()))

        // A transform that blows up mid-rewrite leaves the original intact.
        assertIOException {
            rewriteZipAtomically(archive) { entryName, _ ->
                if (entryName == "b.txt") throw IOException("simulated failure")
                entryName
            }
        }
        assertTrue(originalBytes.contentEquals(archive.readBytes()))
        assertEquals(listOf("test.zip"), tempDir.list()!!.sorted())
    }

    @Test
    fun rewriteZipAtomicallyRejectsUnsafeExistingEntries() {
        val archive = File(tempDir, "evil.zip")
        createZip(archive, mapOf("../evil.txt" to "evil", "ok.txt" to "ok"))
        val originalBytes = archive.readBytes()

        assertUnsafe {
            rewriteZipAtomically(archive) { entryName, _ -> entryName }
        }
        assertTrue(originalBytes.contentEquals(archive.readBytes()))
    }

    @Test
    fun modifyArchiveAtomicallyKeepsOriginalOnFailure() {
        val archive = File(tempDir, "test.zip")
        createZip(archive, mapOf("a.txt" to "a"))
        val originalBytes = archive.readBytes()

        assertIOException {
            modifyArchiveAtomically(archive) { tempArchive ->
                tempArchive.writeText("corrupted")
                throw IOException("simulated failure")
            }
        }
        assertTrue(originalBytes.contentEquals(archive.readBytes()))
        assertEquals(listOf("test.zip"), tempDir.list()!!.sorted())
    }
}
