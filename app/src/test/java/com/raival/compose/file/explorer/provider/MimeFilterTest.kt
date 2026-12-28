package com.raival.compose.file.explorer.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MimeFilterTest {

    @Test
    fun extensionExtraction() {
        assertEquals("pdf", extensionOf("report.pdf"))
        assertEquals("pdf", extensionOf("REPORT.PDF"))
        assertEquals("gz", extensionOf("archive.tar.gz"))
        assertEquals("txt", extensionOf("Download/notes.txt"))
        assertNull(extensionOf("README"))
        assertNull(extensionOf(".gitignore"))
        assertNull(extensionOf("file."))
        assertNull(extensionOf(""))
    }

    @Test
    fun normalizeMimeTypeCases() {
        assertEquals("image/png", normalizeMimeType("image/png"))
        assertEquals("image/png", normalizeMimeType(" Image/PNG "))
        assertEquals("text/plain", normalizeMimeType("text/plain; charset=utf-8"))
        assertEquals("*/*", normalizeMimeType("*/*"))
        assertEquals("*/*", normalizeMimeType("*"))
        assertEquals("image/*", normalizeMimeType("image/*"))
        assertNull(normalizeMimeType(null))
        assertNull(normalizeMimeType(""))
        assertNull(normalizeMimeType("   "))
        assertNull(normalizeMimeType("image"))
        assertNull(normalizeMimeType("/png"))
        assertNull(normalizeMimeType("image/"))
        assertNull(normalizeMimeType("image/png/extra"))
    }

    @Test
    fun exactFilterMatching() {
        assertTrue(mimeMatchesFilter("image/png", "image/png"))
        assertTrue(mimeMatchesFilter("IMAGE/PNG", "image/png"))
        assertTrue(mimeMatchesFilter("text/plain; charset=utf-8", "text/plain"))
        assertFalse(mimeMatchesFilter("image/jpeg", "image/png"))
        assertFalse(mimeMatchesFilter("application/pdf", "image/png"))
    }

    @Test
    fun wildcardSubtypeMatching() {
        assertTrue(mimeMatchesFilter("image/png", "image/*"))
        assertTrue(mimeMatchesFilter("image/jpeg", "image/*"))
        assertFalse(mimeMatchesFilter("video/mp4", "image/*"))
        assertFalse(mimeMatchesFilter("application/pdf", "image/*"))
        // A wildcard candidate does not satisfy a specific filter.
        assertFalse(mimeMatchesFilter("image/*", "image/png"))
    }

    @Test
    fun matchAllFilter() {
        assertTrue(mimeMatchesFilter("image/png", "*/*"))
        assertTrue(mimeMatchesFilter("application/octet-stream", "*/*"))
        assertTrue(mimeMatchesFilter(null, "*/*"))
        assertTrue(mimeMatchesFilter("image/png", "*"))
    }

    @Test
    fun malformedFilterAndUnknownCandidateMatchNothingSpecific() {
        assertFalse(mimeMatchesFilter("image/png", "image"))
        assertFalse(mimeMatchesFilter("image/png", ""))
        assertFalse(mimeMatchesFilter("image/png", null))
        assertFalse(mimeMatchesFilter(null, "image/*"))
        assertFalse(mimeMatchesFilter(null, "image/png"))
        assertFalse(mimeMatchesFilter("", "image/*"))
    }

    @Test
    fun anyFilterListMatching() {
        val filters = listOf("image/*", "application/pdf")
        assertTrue(mimeMatchesAnyFilter("image/png", filters))
        assertTrue(mimeMatchesAnyFilter("application/pdf", filters))
        assertFalse(mimeMatchesAnyFilter("text/plain", filters))
        assertFalse(mimeMatchesAnyFilter("video/mp4", filters))

        // No restriction: null, empty, or all-blank filter lists match all.
        assertTrue(mimeMatchesAnyFilter("text/plain", null))
        assertTrue(mimeMatchesAnyFilter("text/plain", emptyList()))
        assertTrue(mimeMatchesAnyFilter("text/plain", listOf(null, " ")))
        assertTrue(mimeMatchesAnyFilter(null, emptyList()))
    }

    @Test
    fun effectiveFiltersPreferExtraMimeTypes() {
        // EXTRA_MIME_TYPES present: it wins over the (usually */*) type.
        assertEquals(
            listOf("image/*", "application/pdf"),
            effectiveMimeFilters("*/*", arrayOf("image/*", "application/pdf"))
        )
        assertEquals(
            listOf("image/png"),
            effectiveMimeFilters("image/*", arrayOf("image/png"))
        )
        // No extras: fall back to the intent type.
        assertEquals(
            listOf("image/*"),
            effectiveMimeFilters("image/*", null)
        )
        assertEquals(
            listOf("image/*"),
            effectiveMimeFilters("image/*", emptyArray())
        )
        // Extras that are all malformed do not mask a valid type.
        assertEquals(
            listOf("image/*"),
            effectiveMimeFilters("image/*", arrayOf("", "bogus"))
        )
        // Nothing specified: unrestricted.
        assertEquals(emptyList<String>(), effectiveMimeFilters(null, null))
        assertEquals(listOf("*/*"), effectiveMimeFilters("*/*", null))
        // Normalization applies to both sources.
        assertEquals(
            listOf("image/png"),
            effectiveMimeFilters(null, arrayOf(" Image/PNG "))
        )
    }
}
