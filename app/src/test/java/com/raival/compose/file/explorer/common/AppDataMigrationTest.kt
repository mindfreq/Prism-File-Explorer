package com.raival.compose.file.explorer.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class AppDataMigrationTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun legacyRoot(): File = File(temporaryFolder.root, ".prism")
    private fun newRoot(): File = File(temporaryFolder.root, "private/prism")

    private fun write(file: File, content: String): File {
        file.parentFile?.mkdirs()
        file.writeText(content)
        return file
    }

    @Test
    fun migratesRecycleBinAndAppDataAndRemovesLegacy() {
        write(File(legacyRoot(), "bin/1700000000000/photo.jpg"), "jpeg-bytes")
        write(File(legacyRoot(), "bin/1700000000000/nested/doc.txt"), "doc")
        write(File(legacyRoot(), "textEditor/symbols.txt"), "[]")
        write(File(legacyRoot(), "preferences.prismPrefs"), "[]")

        val result = AppDataMigration.migrate(legacyRoot(), newRoot())

        assertEquals("jpeg-bytes", File(newRoot(), "bin/1700000000000/photo.jpg").readText())
        assertEquals("doc", File(newRoot(), "bin/1700000000000/nested/doc.txt").readText())
        assertEquals("[]", File(newRoot(), "textEditor/symbols.txt").readText())
        assertEquals("[]", File(newRoot(), "preferences.prismPrefs").readText())
        assertTrue(result.legacyRemoved)
        assertFalse(legacyRoot().exists())
        assertEquals(0, result.failedFiles)
    }

    @Test
    fun missingLegacyDirectoryIsNoOp() {
        val result = AppDataMigration.migrate(legacyRoot(), newRoot())

        assertEquals(0, result.movedFiles)
        assertEquals(0, result.failedFiles)
    }

    @Test
    fun collisionWithDifferentContentKeepsBothFiles() {
        write(File(legacyRoot(), "textEditor/symbols.txt"), "legacy symbols")
        write(File(newRoot(), "textEditor/symbols.txt"), "current symbols")

        val result = AppDataMigration.migrate(legacyRoot(), newRoot())

        assertEquals("current symbols", File(newRoot(), "textEditor/symbols.txt").readText())
        assertEquals(
            "legacy symbols",
            File(newRoot(), "textEditor/symbols (migrated).txt").readText()
        )
        assertEquals(1, result.collisionsRenamed)
        assertTrue(result.legacyRemoved)
    }

    @Test
    fun identicalDestinationIsVerifiedAndLegacyCopyRemoved() {
        write(File(legacyRoot(), "bin/1/file.txt"), "same content")
        write(File(newRoot(), "bin/1/file.txt"), "same content")

        val result = AppDataMigration.migrate(legacyRoot(), newRoot())

        assertEquals(1, result.identicalSkipped)
        assertEquals("same content", File(newRoot(), "bin/1/file.txt").readText())
        assertTrue(result.legacyRemoved)
    }

    @Test
    fun sameSizeDifferentContentIsNotTreatedAsIdentical() {
        write(File(legacyRoot(), "bin/1/file.txt"), "aaaa")
        write(File(newRoot(), "bin/1/file.txt"), "bbbb")

        val result = AppDataMigration.migrate(legacyRoot(), newRoot())

        assertEquals(0, result.identicalSkipped)
        assertEquals("bbbb", File(newRoot(), "bin/1/file.txt").readText())
        assertEquals("aaaa", File(newRoot(), "bin/1/file (migrated).txt").readText())
    }

    @Test
    fun copyFallbackWhenRenameFails() {
        val source = write(File(legacyRoot(), "bin/1/big.bin"), "x".repeat(1024))
        source.setLastModified(1_234_567_000L)

        val result = AppDataMigration.migrate(
            legacyRoot(),
            newRoot(),
            renameAttempt = { _, _ -> false }
        )

        val migrated = File(newRoot(), "bin/1/big.bin")
        assertEquals(1024, migrated.length())
        assertEquals(1_234_567_000L, migrated.lastModified())
        assertEquals(1, result.copiedFiles)
        assertTrue(result.legacyRemoved)
        // No temporary copy files are left behind.
        assertTrue(
            newRoot().walkTopDown().none { it.name.startsWith(".prism-migrate-") }
        )
    }

    @Test
    fun deferredCopyStaysInLegacyAndCompletesOnNextRun() {
        write(File(legacyRoot(), "bin/1/big.bin"), "x".repeat(1024))
        write(File(legacyRoot(), "textEditor/symbols.txt"), "[]")

        // Zero copy budget and renames forced to fail: everything defers,
        // nothing is deleted.
        val first = AppDataMigration.migrate(
            legacyRoot(),
            newRoot(),
            maxExpensiveBytes = 0,
            renameAttempt = { _, _ -> false }
        )
        assertTrue(first.deferredFiles > 0)
        assertTrue(File(legacyRoot(), "bin/1/big.bin").exists())
        assertFalse(first.legacyRemoved)

        // A later run with a real budget finishes the job (idempotent
        // resume after a partial migration).
        val second = AppDataMigration.migrate(
            legacyRoot(),
            newRoot(),
            renameAttempt = { _, _ -> false }
        )
        assertEquals(1024, File(newRoot(), "bin/1/big.bin").length())
        assertEquals("[]", File(newRoot(), "textEditor/symbols.txt").readText())
        assertTrue(second.legacyRemoved)
    }

    @Test
    fun symlinksAreSkippedAndLeftInLegacy() {
        val outside = write(File(temporaryFolder.root, "outside.txt"), "secret")
        write(File(legacyRoot(), "bin/1/real.txt"), "real")
        val link = File(legacyRoot(), "bin/1/link.txt")
        Files.createSymbolicLink(link.toPath(), outside.toPath())

        val result = AppDataMigration.migrate(legacyRoot(), newRoot())

        assertEquals(1, result.skippedSymlinks)
        assertEquals("real", File(newRoot(), "bin/1/real.txt").readText())
        assertFalse(File(newRoot(), "bin/1/link.txt").exists())
        // The link and its target are untouched, so legacy remains.
        assertTrue(Files.isSymbolicLink(link.toPath()))
        assertEquals("secret", outside.readText())
        assertFalse(result.legacyRemoved)
    }

    @Test
    fun fileVersusDirectoryCollisionKeepsBoth() {
        write(File(legacyRoot(), "bin"), "i am a file")
        write(File(newRoot(), "bin/1/kept.txt"), "kept")

        val result = AppDataMigration.migrate(legacyRoot(), newRoot())

        assertEquals("kept", File(newRoot(), "bin/1/kept.txt").readText())
        assertEquals("i am a file", File(newRoot(), "bin (migrated)").readText())
        assertEquals(0, result.failedFiles)
    }

    @Test
    fun emptyLegacyDirectoriesAreRemoved() {
        File(legacyRoot(), "bin/empty").mkdirs()

        val result = AppDataMigration.migrate(legacyRoot(), newRoot())

        assertTrue(result.legacyRemoved)
        assertFalse(legacyRoot().exists())
    }

    @Test
    fun refusesNestedLocations() {
        write(File(legacyRoot(), "bin/file.txt"), "data")

        val result = AppDataMigration.migrate(
            legacyRoot(),
            File(legacyRoot(), "inner")
        )

        assertTrue(result.failedFiles > 0)
        assertEquals("data", File(legacyRoot(), "bin/file.txt").readText())
    }

    @Test
    fun collisionFreeName() {
        assertEquals("a.txt", AppDataMigration.collisionFreeName(emptySet(), "a.txt"))
        assertEquals(
            "a (migrated).txt",
            AppDataMigration.collisionFreeName(setOf("a.txt"), "a.txt")
        )
        assertEquals(
            "a (migrated 2).txt",
            AppDataMigration.collisionFreeName(
                setOf("a.txt", "a (migrated).txt"),
                "a.txt"
            )
        )
        assertEquals(
            "bin (migrated)",
            AppDataMigration.collisionFreeName(setOf("bin"), "bin")
        )
        assertEquals(
            ".hidden (migrated)",
            AppDataMigration.collisionFreeName(setOf(".hidden"), ".hidden")
        )
    }
}
