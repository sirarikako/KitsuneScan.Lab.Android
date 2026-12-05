package com.kitsunescan.lab

import org.junit.Assert.assertEquals
import org.junit.Test

class DecodeTargetSizeTest {
    @Test
    fun labMaxEdgeDownsamplesOnlyAtDecodeStage() {
        assertEquals(3000 to 4000, MainActivity.decodeTargetSize(3000, 4000, 0))
        assertEquals(1800 to 2400, MainActivity.decodeTargetSize(3000, 4000, 2400))
        assertEquals(900 to 1200, MainActivity.decodeTargetSize(3000, 4000, 1200))
        assertEquals(800 to 600, MainActivity.decodeTargetSize(800, 600, 2400))
    }
}
