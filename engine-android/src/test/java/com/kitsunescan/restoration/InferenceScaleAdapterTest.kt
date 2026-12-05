package com.kitsunescan.restoration

import org.junit.Assert.*
import org.junit.Test
import java.io.File

@OptIn(ExperimentalRestorationApi::class)
class InferenceScaleAdapterTest {
    @Test
    fun plansExplicitSizesAndTileCounts() {
        val sizes = listOf(1073 to 1476, 1610 to 2214, 2146 to 2952, 2683 to 3690)
        val counts = listOf(12, 30, 48, 70)
        InferenceScaleAdapter.FACTORS.forEachIndexed { i, factor ->
            val p = InferenceScaleAdapter.plan(1073, 1476, factor)
            assertEquals(sizes[i], p.width to p.height)
            assertEquals(counts[i], Tiles.count(p.width, p.height, 512))
            assertEquals(1073, p.baseWidth)
            assertEquals(1476, p.baseHeight)
        }
    }

    @Test
    fun rejectsOversizeWithoutChangingRequestedFactor() {
        assertEquals(
            12_000_000L,
            InferenceScaleAdapter.plan(3000, 4000, 1.0).let { it.width.toLong() * it.height }
        )
        try {
            InferenceScaleAdapter.plan(3000, 4000, 1.5)
            fail("must reject oversize inference pixels")
        } catch (_: IllegalArgumentException) {}
    }

    @Test
    fun scaledWindowRemainsOddAndFixedWindowUnchanged() {
        val expected = listOf(101, 153, 203, 253)
        InferenceScaleAdapter.FACTORS.forEachIndexed { i, factor ->
            assertEquals(expected[i], InferenceScaleAdapter.window(101, factor, true))
            assertEquals(101, InferenceScaleAdapter.window(101, factor, false))
        }
    }

    @Test
    fun contractTypesValidateSchemasAndOutputDimensions() {
        val defaultProfile = ProcessingProfile()
        assertEquals(1.0, defaultProfile.scale, 0.0)
        assertEquals("strnet2-l2-default", defaultProfile.profileId)
        val expProfile = ProcessingProfile.experimental(scale = 2.0, interpolation = ScaleInterpolation.LANCZOS4, scaleWindow = true)
        assertEquals(2.0, expProfile.scale, 0.0)
        val cfg = EffectiveConfig(expProfile, RuntimeConfig(), 512, 431, 417, 862, 834, 203)
        assertEquals(431, cfg.outputWidth)
        assertEquals(417, cfg.outputHeight)
        assertEquals(2.0, cfg.mapping.inferenceScaleX, 1e-10)
        assertEquals("half_pixel", cfg.mapping.pixelCenterConvention)
        try {
            ModelPackage("id", "1", "invalid-sha", File("missing.onnx"), 512)
            fail("Must reject invalid SHA-256")
        } catch (_: IllegalArgumentException) {}
    }
}
