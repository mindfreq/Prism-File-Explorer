package com.raival.compose.file.explorer.screen.main.tab.files.misc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NaturalCompareTest {

    @Test
    fun numericRunsCompareByValue() {
        assertTrue(naturalCompare("file2", "file10") < 0)
        assertTrue(naturalCompare("file10", "file2") > 0)
    }

    @Test
    fun comparisonIsCaseInsensitive() {
        assertEquals(0, naturalCompare("ReadMe.txt", "readme.TXT"))
        assertTrue(naturalCompare("apple", "Banana") < 0)
    }

    @Test
    fun shorterPrefixSortsFirst() {
        assertTrue(naturalCompare("file", "file1") < 0)
        assertTrue(naturalCompare("file1", "file") > 0)
    }
}
