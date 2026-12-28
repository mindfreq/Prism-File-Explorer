package com.raival.compose.file.explorer.screen.textEditor.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchRegexTest {

    @Test
    fun unfinishedPatternsAreInvalid() {
        // Typed character by character, these used to crash the editor
        // searcher and batch-rename preview.
        assertFalse(SearchRegex.isValidPattern("("))
        assertFalse(SearchRegex.isValidPattern("[a-"))
        assertFalse(SearchRegex.isValidPattern("*"))
        assertFalse(SearchRegex.isValidPattern("a{2,1}"))
        assertNull(SearchRegex.compileOrNull("("))
    }

    @Test
    fun validPatternsCompile() {
        assertTrue(SearchRegex.isValidPattern("foo.*bar"))
        assertTrue(SearchRegex.isValidPattern("(a|b)+"))
        assertTrue(SearchRegex.isValidPattern(""))
        assertNotNull(SearchRegex.compileOrNull("\\d+"))
    }

    @Test
    fun canSearchGatesOnlyRegexQueries() {
        assertFalse(SearchRegex.canSearch("", useRegex = false))
        assertFalse(SearchRegex.canSearch("", useRegex = true))
        assertTrue(SearchRegex.canSearch("(", useRegex = false))
        assertFalse(SearchRegex.canSearch("(", useRegex = true))
        assertTrue(SearchRegex.canSearch("(a)", useRegex = true))
    }
}
