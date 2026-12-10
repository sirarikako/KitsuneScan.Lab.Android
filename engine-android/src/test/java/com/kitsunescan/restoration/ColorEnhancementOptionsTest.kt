package com.kitsunescan.restoration

import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalRestorationApi::class)
class ColorEnhancementOptionsTest {
    @Test
    fun gammaLutUsesTheSpecifiedClipsAndRoundsToEightBits() {
        val lut = ColorEnhancementOptions().toneTable().map { it.toInt() and 255 }
        assertEquals(256, lut.size)
        assertEquals(0, lut[40])
        assertEquals(1, lut[46])
        assertEquals(85, lut[139])
        assertEquals(255, lut[233])
        assertTrue(lut.zipWithNext().all { (a, b) -> a <= b })
    }
}
