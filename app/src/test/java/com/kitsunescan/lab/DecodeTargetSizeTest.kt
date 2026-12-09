package com.kitsunescan.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class DecodeTargetSizeTest {
    @Test
    fun labMaxEdgeDownsamplesOnlyAtDecodeStage() {
        assertEquals(3000 to 4000, MainActivity.decodeTargetSize(3000, 4000, 0))
        assertEquals(1800 to 2400, MainActivity.decodeTargetSize(3000, 4000, 2400))
        assertEquals(900 to 1200, MainActivity.decodeTargetSize(3000, 4000, 1200))
        assertEquals(800 to 600, MainActivity.decodeTargetSize(800, 600, 2400))
    }

    @Test
    fun previewGridMatchesDecodeAndRejectsOverflowBeforeRun() {
        val full = labGrid(3000, 4000, 0, 1.0)
        assertEquals(12_000_000L, full.pixels)
        assertTrue(full.valid)
        assertFalse(labGrid(3000, 4000, 0, 1.5).valid)
        val portrait = labGrid(3001, 4000, 2400, 2.0)
        val landscape = labGrid(4000, 3001, 2400, 2.0)
        assertEquals(portrait.baseWidth, landscape.baseHeight)
        assertEquals(portrait.inferenceWidth, landscape.inferenceHeight)
        assertEquals(portrait.valid, landscape.valid)
        assertEquals(MainActivity.decodeTargetSize(3001, 4000, 2400),
            portrait.baseWidth to portrait.baseHeight)
    }
}
