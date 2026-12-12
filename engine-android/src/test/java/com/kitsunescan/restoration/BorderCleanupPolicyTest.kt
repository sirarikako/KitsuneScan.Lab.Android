package com.kitsunescan.restoration

import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalRestorationApi::class)
class BorderCleanupPolicyTest {
    @Test fun defaultsAndResolution() {
        val options = BorderCleanupOptions()
        assertTrue(options.removeBorder)
        assertTrue(options.compensateShadow)
        assertEquals(BorderCleanupStrength.BALANCED, options.strength)
        assertEquals(100, options.darkThreshold)
        assertEquals(60, options.searchDepth(3000))
        assertEquals(80, options.searchDepth(4000))
        assertEquals(9, options.transitionWidth(3000))
        assertEquals(1, options.transitionWidth(100))
        assertThrows(IllegalArgumentException::class.java) { options.copy(searchPercent = 0.0) }
        assertThrows(IllegalArgumentException::class.java) { options.copy(darkThreshold = 201) }
    }

    @Test fun connectedBranchAndChromaVetoEvenWithStrongSettings() {
        val depth = IntArray(1000) { if (it in 200 until 800) 12 else 0 }.apply { this[450] = 20 }
        val color = BooleanArray(depth.size).apply { this[600] = true }
        val options = BorderCleanupOptions(strength = BorderCleanupStrength.STRONG, protectStrokes = false, protectColor = false)
        val result = classifyBorderRays(depth, BooleanArray(depth.size) { true }, color,
            BooleanArray(depth.size), options, 1000)
        assertTrue(result.accepted[400])
        assertFalse(result.accepted[0])
        assertTrue(result.veto[450])
        assertTrue(result.veto[600])
        assertFalse(result.accepted[450])
        assertFalse(result.accepted[600])
    }

    @Test fun thinAndShortComponentsStayUnchanged() {
        val depth = IntArray(1000) { if (it in 120..800) 1 else if (it in 900..908) 15 else 0 }
        for (strength in BorderCleanupStrength.entries) {
            val result = classifyBorderRays(depth, BooleanArray(depth.size) { true }, BooleanArray(depth.size),
                BooleanArray(depth.size), BorderCleanupOptions(strength = strength), 1000)
            assertFalse(result.accepted.any { it })
        }
    }

    @Test fun gainRequiresGradualRecoveryOfPaperLuminance() {
        assertTrue(isSmoothShadow(intArrayOf(156, 170, 182, 194, 203, 212, 220, 227, 234, 239, 242), 247))
        assertFalse(isSmoothShadow(intArrayOf(160, 160, 160, 243, 243, 243), 245))
        assertFalse(isSmoothShadow(intArrayOf(240, 241, 241, 242, 242, 242), 245))
        assertFalse(isSmoothShadow(intArrayOf(150, 158, 164, 174, 180, 190), 245))
    }
}
