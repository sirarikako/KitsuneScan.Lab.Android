package com.kitsunescan.lab

import org.junit.Assert.assertEquals
import org.junit.Test

class ComparisonPanTest {
    @Test fun reverseDragMovesImmediatelyAtBothEdges() {
        val viewport = 200f
        val displayed = 800f
        val left = ComparisonPan.clampCenter(-2f, viewport, displayed)
        val right = ComparisonPan.clampCenter(3f, viewport, displayed)
        assertEquals(0.125f, left, 0f)
        assertEquals(0.875f, right, 0f)
        assertEquals(0.135f, ComparisonPan.clampCenter(left+0.01f, viewport, displayed), 1e-6f)
        assertEquals(0.865f, ComparisonPan.clampCenter(right-0.01f, viewport, displayed), 1e-6f)
    }

    @Test fun fittedAxisAndZoomOutResetHiddenPan() {
        assertEquals(0.5f, ComparisonPan.clampCenter(0.9f, 400f, 200f), 0f)
        assertEquals(0.5f, ComparisonPan.clampCenter(0.1f, 400f, 400f), 0f)
        assertEquals(0.75f, ComparisonPan.clampCenter(0.875f, 200f, 400f), 0f)
        assertEquals(0.25f, ComparisonPan.clampCenter(0.125f, 200f, 400f), 0f)
    }
}
