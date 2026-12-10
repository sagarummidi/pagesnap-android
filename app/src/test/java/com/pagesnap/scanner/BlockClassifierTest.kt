package com.pagesnap.scanner

import com.pagesnap.scanner.core.ocr.BlockStructureClassifier
import com.pagesnap.scanner.core.ocr.DocumentBlockType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BlockClassifierTest {

    @Test
    fun classifiesHeadingsListsParagraphsAndLowConfidence() {
        assertEquals(
            DocumentBlockType.HEADING,
            BlockStructureClassifier.classify("Chapter 4: Optics", normalizedHeight = 0.045f, lineCount = 1)
        )
        assertEquals(
            DocumentBlockType.LIST_ITEM,
            BlockStructureClassifier.classify("1. Measure focal length", normalizedHeight = 0.022f, lineCount = 1)
        )
        assertEquals(
            DocumentBlockType.LIST_ITEM,
            BlockStructureClassifier.classify("- Keep camera steady", normalizedHeight = 0.022f, lineCount = 1)
        )
        assertEquals(
            DocumentBlockType.PARAGRAPH,
            BlockStructureClassifier.classify("Light bends at the boundary between media.", normalizedHeight = 0.020f, lineCount = 2)
        )
        assertTrue(BlockStructureClassifier.isLowConfidence(0.52f))
        assertFalse(BlockStructureClassifier.isLowConfidence(0.91f))
    }
}
