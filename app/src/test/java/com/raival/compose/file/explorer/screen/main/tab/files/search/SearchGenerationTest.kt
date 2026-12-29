package com.raival.compose.file.explorer.screen.main.tab.files.search

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchGenerationTest {

    @Test
    fun restartedSearchSupersedesPreviousRun() {
        val generation = SearchGeneration()
        val first = generation.next()
        assertTrue(generation.isCurrent(first))

        val second = generation.next()
        assertFalse(generation.isCurrent(first))
        assertTrue(generation.isCurrent(second))
    }

    @Test
    fun invalidateStopsCurrentRun() {
        val generation = SearchGeneration()
        val run = generation.next()
        generation.invalidate()
        assertFalse(generation.isCurrent(run))
    }
}
