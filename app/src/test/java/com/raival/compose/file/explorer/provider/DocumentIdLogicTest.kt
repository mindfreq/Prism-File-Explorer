package com.raival.compose.file.explorer.provider

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DocumentIdLogicTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("prism-documents-test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun createSymlink(link: File, target: File) {
        try {
            Files.createSymbolicLink(link.toPath(), target.toPath())
        } catch (e: Exception) {
            assumeTrue("Symbolic links not supported here: ${e.message}", false)
        }
    }

    // ------------------------------------------------------- encode / decode

    @Test
    fun encodeDecodeRoundTrip() {
        assertEquals("primary:", encodeDocumentId(PRIMARY_ROOT_ID, ""))
        assertEquals(
            DecodedDocumentId("primary", ""),
            decodeDocumentId("primary:")
        )
        assertEquals(
            DecodedDocumentId("primary", "Download/report.pdf"),
            decodeDocumentId(encodeDocumentId("primary", "Download/report.pdf"))
        )
        // Normalization on encode: dot and empty segments are dropped.
        assertEquals(
            "primary:Download/report.pdf",
            encodeDocumentId("primary", "Download/./report.pdf")
        )
        assertEquals(
            "primary:Download/report.pdf",
            encodeDocumentId("primary", "Download//report.pdf/")
        )
    }

    @Test
    fun encodeDecodePreservesLegalSpecialCharactersInNames() {
        // ':' and '\' are legal in Android file names and must survive.
        val id = encodeDocumentId("primary", "Download/a:b\\c d.txt")
        assertEquals("primary:Download/a:b\\c d.txt", id)
        assertEquals(
            DecodedDocumentId("primary", "Download/a:b\\c d.txt"),
            decodeDocumentId(id)
        )
        val unicode = encodeDocumentId("primary", "صور/ملف ١.txt")
        assertEquals(
            DecodedDocumentId("primary", "صور/ملف ١.txt"),
            decodeDocumentId(unicode)
        )
    }

    @Test
    fun decodeRejectsMalformedAndUnsafeIds() {
        val invalid = listOf(
            "",
            "primary", // no separator
            ":Download/file.txt", // empty root id
            "pri/mary:file.txt", // slash in root id
            "primary:/etc/passwd", // absolute path
            "primary://etc/passwd",
            "primary:../secret.txt", // traversal
            "primary:Download/../../secret.txt",
            "primary:Download/../secret.txt",
            "primary:..",
            "primary:a\u0000b.txt"
        )
        for (id in invalid) {
            assertNull("Expected null for <$id>", decodeDocumentId(id))
        }
    }

    @Test
    fun encodeRejectsUnsafeInput() {
        for ((rootId, path) in listOf(
            "" to "file.txt",
            "a:b" to "file.txt",
            "a/b" to "file.txt",
            "primary" to "../evil.txt",
            "primary" to "/etc/passwd"
        )) {
            try {
                encodeDocumentId(rootId, path)
                fail("Expected IllegalArgumentException for <$rootId> <$path>")
            } catch (_: IllegalArgumentException) {
                // Expected.
            }
        }
    }

    @Test
    fun removableRootIdIsStableSanitizedAndColonFree() {
        val id = removableRootId("1234-ABCD", "/storage/1234-ABCD")
        assertEquals(id, removableRootId("1234-ABCD", "/storage/1234-ABCD"))
        assertTrue(id.startsWith("removable-1234-ABCD-"))
        assertFalse(id.contains(':'))
        assertFalse(id.contains('/'))
        // Same display name, different mount path -> different root id.
        assertTrue(
            removableRootId("USB", "/storage/usb1") !=
                removableRootId("USB", "/storage/usb2")
        )
        // Names that sanitize away still produce a usable id.
        assertTrue(removableRootId("***", "/storage/x").startsWith("removable-volume-"))
        // And it round-trips through encode/decode.
        assertEquals(
            DecodedDocumentId(id, "file.txt"),
            decodeDocumentId(encodeDocumentId(id, "file.txt"))
        )
    }

    // ------------------------------------------------------------ containment

    @Test
    fun normalizeRelativePathCases() {
        assertEquals("", normalizeDocumentRelativePath(""))
        assertEquals("a/b.txt", normalizeDocumentRelativePath("a/b.txt"))
        assertEquals("a/b.txt", normalizeDocumentRelativePath("a/./b.txt"))
        assertEquals("a/b", normalizeDocumentRelativePath("a//b/"))
        assertEquals(".hidden/file", normalizeDocumentRelativePath(".hidden/file"))
        assertEquals("a\\b.txt", normalizeDocumentRelativePath("a\\b.txt"))
        assertNull(normalizeDocumentRelativePath("../evil"))
        assertNull(normalizeDocumentRelativePath("a/../../evil"))
        assertNull(normalizeDocumentRelativePath("/absolute"))
        assertNull(normalizeDocumentRelativePath("a\u0000b"))
    }

    @Test
    fun canonicalContainmentIsSegmentAware() {
        assertTrue(isCanonicalPathContained("/storage/emulated/0", "/storage/emulated/0"))
        assertTrue(
            isCanonicalPathContained(
                "/storage/emulated/0",
                "/storage/emulated/0/Download/file.txt"
            )
        )
        // Prefix siblings are not contained.
        assertFalse(
            isCanonicalPathContained("/storage/emulated/0", "/storage/emulated/0-backup")
        )
        assertFalse(
            isCanonicalPathContained(
                "/storage/emulated/0",
                "/storage/emulated/0-backup/file.txt"
            )
        )
        assertFalse(isCanonicalPathContained("/storage/emulated/0", "/storage/emulated"))
        assertTrue(isCanonicalPathContained("/", "/anything"))
    }

    @Test
    fun resolveWithinRootAcceptsInsideAndRejectsEscapes() {
        val root = File(tempDir, "root").apply { mkdirs() }
        File(root, "Download").mkdirs()
        File(tempDir, "root-backup").mkdirs()

        assertEquals(root.path, resolveWithinRoot(root, "")?.path)
        assertEquals(
            File(root, "Download/file.txt").path,
            resolveWithinRoot(root, "Download/file.txt")?.path
        )
        assertNull(resolveWithinRoot(root, "../root-backup/evil.txt"))
        assertNull(resolveWithinRoot(root, "Download/../../root-backup/evil.txt"))
        assertNull(resolveWithinRoot(root, "/etc/passwd"))
    }

    @Test
    fun resolveWithinRootRejectsSymlinkEscapesButAllowsInternalLinks() {
        val root = File(tempDir, "root").apply { mkdirs() }
        val outside = File(tempDir, "outside").apply { mkdirs() }
        File(outside, "secret.txt").writeText("secret")
        val inside = File(root, "real").apply { mkdirs() }
        File(inside, "file.txt").writeText("data")

        // Symlinked directory pointing outside the root.
        createSymlink(File(root, "escape-dir"), outside)
        assertNull(resolveWithinRoot(root, "escape-dir/secret.txt"))
        assertNull(resolveWithinRoot(root, "escape-dir"))

        // Symlinked file pointing outside the root.
        createSymlink(File(root, "escape-file.txt"), File(outside, "secret.txt"))
        assertNull(resolveWithinRoot(root, "escape-file.txt"))

        // Symlink pointing elsewhere inside the root is fine, and the
        // returned file is the link path itself (so delete/rename act on
        // the link, not the target).
        createSymlink(File(root, "link-dir"), inside)
        assertEquals(
            File(root, "link-dir/file.txt").path,
            resolveWithinRoot(root, "link-dir/file.txt")?.path
        )
    }

    // --------------------------------------------------------- parent / child

    @Test
    fun parentAndChildRelationships() {
        assertNull(parentDocumentId("primary:"))
        assertEquals("primary:", parentDocumentId("primary:Download"))
        assertEquals(
            "primary:Download",
            parentDocumentId("primary:Download/report.pdf")
        )
        assertNull(parentDocumentId("not-a-document-id"))

        assertTrue(isChildDocumentId("primary:", "primary:Download"))
        assertTrue(isChildDocumentId("primary:", "primary:Download/report.pdf"))
        assertTrue(
            isChildDocumentId("primary:Download", "primary:Download/report.pdf")
        )
        assertFalse(isChildDocumentId("primary:Download", "primary:Download"))
        assertFalse(isChildDocumentId("primary:", "primary:"))
        assertFalse(
            isChildDocumentId("primary:Download/report.pdf", "primary:Download")
        )
        // Segment-aware: "Down" is not an ancestor of "Download/...".
        assertFalse(isChildDocumentId("primary:Down", "primary:Download/report.pdf"))
        // Different roots are never parent/child.
        assertFalse(isChildDocumentId("primary:", "removable-x-1:file.txt"))
        assertFalse(isChildDocumentId("garbage", "primary:file.txt"))
    }

    // ------------------------------------------------------------ naming

    @Test
    fun validateDisplayNameCases() {
        assertEquals("report.pdf", validateDocumentDisplayName("report.pdf"))
        assertEquals("report.pdf", validateDocumentDisplayName("  report.pdf  "))
        assertEquals("a:b\\c.txt", validateDocumentDisplayName("a:b\\c.txt"))
        assertNull(validateDocumentDisplayName(null))
        assertNull(validateDocumentDisplayName(""))
        assertNull(validateDocumentDisplayName("   "))
        assertNull(validateDocumentDisplayName("."))
        assertNull(validateDocumentDisplayName(".."))
        assertNull(validateDocumentDisplayName("a/b.txt"))
        assertNull(validateDocumentDisplayName("../evil.txt"))
        assertNull(validateDocumentDisplayName("/etc/passwd"))
        assertNull(validateDocumentDisplayName("a\u0000b"))
    }

    @Test
    fun uniqueDocumentNameAvoidsOverwrites() {
        assertEquals("file.txt", uniqueDocumentName(emptySet(), "file.txt"))
        assertEquals(
            "file (1).txt",
            uniqueDocumentName(setOf("file.txt"), "file.txt")
        )
        assertEquals(
            "file (2).txt",
            uniqueDocumentName(setOf("file.txt", "file (1).txt"), "file.txt")
        )
        // No extension.
        assertEquals("folder (1)", uniqueDocumentName(setOf("folder"), "folder"))
        // Hidden file: leading dot is not an extension.
        assertEquals(
            ".gitignore (1)",
            uniqueDocumentName(setOf(".gitignore"), ".gitignore")
        )
        // Multi-dot name keeps only the last extension separate.
        assertEquals(
            "archive.tar (1).gz",
            uniqueDocumentName(setOf("archive.tar.gz"), "archive.tar.gz")
        )
        // FAT/exFAT volumes are case-insensitive.
        assertEquals(
            "FILE (1).txt",
            uniqueDocumentName(setOf("file.txt"), "FILE.txt")
        )
    }

    @Test
    fun appendExtensionOnlyWhenMissing() {
        assertEquals("report.pdf", appendExtensionIfMissing("report", "pdf"))
        assertEquals("report.pdf", appendExtensionIfMissing("report", ".pdf"))
        assertEquals("report.pdf", appendExtensionIfMissing("report.pdf", "pdf"))
        assertEquals("report.txt", appendExtensionIfMissing("report.txt", "pdf"))
        assertEquals("report", appendExtensionIfMissing("report", null))
        assertEquals("report", appendExtensionIfMissing("report", ""))
        assertEquals(".gitignore.pdf", appendExtensionIfMissing(".gitignore", "pdf"))
    }
}
