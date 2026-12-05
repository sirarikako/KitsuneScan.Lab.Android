package com.kitsunescan.restoration

import org.junit.Assert.*
import org.junit.Test

class InferenceScaleAdapterTest {
    @Test fun plansExplicitSizesAndTileCounts() {
        val sizes=listOf(1073 to 1476,1610 to 2214,2146 to 2952,2683 to 3690)
        val counts=listOf(12,30,48,70)
        InferenceScaleAdapter.FACTORS.forEachIndexed { i,factor ->
            val p=InferenceScaleAdapter.plan(1073,1476,0,factor)
            assertEquals(sizes[i],p.width to p.height)
            assertEquals(counts[i],Tiles.count(p.width,p.height,512))
            assertEquals(1073,p.baseWidth); assertEquals(1476,p.baseHeight)
        }
        assertEquals(ScalePlan(1800,2400,1800,2400),InferenceScaleAdapter.plan(3000,4000,2400,1.0))
        assertEquals(ScalePlan(900,1200,1800,2400),InferenceScaleAdapter.plan(3000,4000,1200,2.0))
    }

    @Test fun rejectsOversizeWithoutChangingRequestedFactor() {
        assertEquals(12_000_000L,InferenceScaleAdapter.plan(3000,4000,0,1.0).let { it.width.toLong()*it.height })
        try { InferenceScaleAdapter.plan(3000,4000,0,1.5); fail("must reject") }
        catch(_:IllegalArgumentException) {}
    }

    @Test fun scaledWindowRemainsOddAndFixedWindowUnchanged() {
        val expected=listOf(101,153,203,253)
        InferenceScaleAdapter.FACTORS.forEachIndexed { i,factor ->
            assertEquals(expected[i],InferenceScaleAdapter.window(101,factor,true))
            assertEquals(101,InferenceScaleAdapter.window(101,factor,false))
        }
    }
}
