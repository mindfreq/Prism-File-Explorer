package com.raival.compose.file.explorer.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StorageRootsLogicTest {

    @Test
    fun canonicalContainmentIsSegmentAware() {
        assertTrue(isCanonicalPathContained("/storage/emulated/0", "/storage/emulated/0"))
        assertTrue(
            isCanonicalPathContained("/storage/emulated/0", "/storage/emulated/0/Download/a.txt")
        )
        assertFalse(
            isCanonicalPathContained("/storage/emulated/0", "/storage/emulated/0-backup/a.txt")
        )
        assertFalse(isCanonicalPathContained("/storage/emulated/0", "/storage/emulated"))
    }

    @Test
    fun displayNameValidation() {
        assertEquals("report.pdf", validateDocumentDisplayName(" report.pdf "))
        assertNull(validateDocumentDisplayName(""))
        assertNull(validateDocumentDisplayName(".."))
        assertNull(validateDocumentDisplayName("a/b.txt"))
    }
}
