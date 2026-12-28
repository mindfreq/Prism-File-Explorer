package com.raival.compose.file.explorer.screen.viewer.pdf.misc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfRenderSizeTest {

    @Test
    fun sizesToDisplayedWidthWithOversampling() {
        // US Letter at 1080px display width: 1.5x oversampling, aspect kept.
        val size = PdfRenderSize.compute(
            pageWidth = 612,
            pageHeight = 792,
            targetWidthPx = 1080
        )
        assertEquals(1620, size.width)
        assertEquals(2096, size.height)
    }

    @Test
    fun pixelBudgetIsEnforced() {
        val size = PdfRenderSize.compute(
            pageWidth = 612,
            pageHeight = 792,
            targetWidthPx = 4000
        )
        assertTrue(size.pixelCount <= PdfRenderSize.MAX_PIXELS)
        assertTrue(size.width <= PdfRenderSize.MAX_DIMENSION)
        assertTrue(size.height <= PdfRenderSize.MAX_DIMENSION)
    }

    @Test
    fun hugePageIsCapped() {
        val size = PdfRenderSize.compute(
            pageWidth = 10000,
            pageHeight = 10000,
            targetWidthPx = 1080
        )
        assertTrue(size.pixelCount <= PdfRenderSize.MAX_PIXELS)
    }

    @Test
    fun unknownTargetWidthFallsBackToScale() {
        val size = PdfRenderSize.compute(
            pageWidth = 612,
            pageHeight = 792,
            targetWidthPx = 0
        )
        assertEquals(1224, size.width)
        assertEquals(1584, size.height)
    }

    @Test
    fun degeneratePageStillProducesBitmapSize() {
        val size = PdfRenderSize.compute(
            pageWidth = 0,
            pageHeight = 0,
            targetWidthPx = 1080
        )
        assertTrue(size.width >= 1)
        assertTrue(size.height >= 1)
    }
}
