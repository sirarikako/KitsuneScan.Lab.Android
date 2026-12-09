package com.kitsunescan.restoration

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.sqrt
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalRestorationApi::class)
class P1PostProcessorInstrumentedTest {
    @Test fun ellipticalExpansionMatchesIndependentGridReference() {
        val w = 1031
        val h = 19
        val seeds = listOf(0 to 0, 512 to 9, w-1 to h-1)
        val scores = FloatArray(w*h)
        seeds.forEach { (x,y) -> scores[y*w+x] = 1f }
        for (r in listOf(0, 1, 3, 8)) {
            val policy = QualityComposition(AiOutputMode.HARD_ERASE, 0.5f, expansionMode = AiMaskExpansionMode.MORPHOLOGICAL, dilationRadius = r)
            val evaluation = QualityEvaluation(ByteArray(w*h), IntArray(w*h) { -16777216 }, scores, w, h, policy, { false })
            for (y in 0 until h) for (x in 0 until w) {
                val expected = seeds.any { (sx,sy) ->
                    val dy = y-sy
                    if (r == 0) x == sx && y == sy
                    else kotlin.math.abs(dy) <= r && kotlin.math.abs(x-sx) <= sqrt((r*r-dy*dy).toDouble()).roundToInt()
                }
                assertEquals("radius=$r x=$x y=$y", if (expected) -1 else -16777216, evaluation.composed(y*w+x))
            }
        }
    }

    @Test fun twelveMegapixelSyntheticEvaluationUsesFullGridAndReleasesBitmaps() {
        val w = 4000
        val h = 3000
        val n = w*h
        val binary = ByteArray(n)
        val restored = IntArray(n) { -16777216 }
        val score = FloatArray(n)
        score[0] = 1f
        score[n-1] = 1f
        val policy = QualityComposition(AiOutputMode.HARD_ERASE, expansionMode = AiMaskExpansionMode.MORPHOLOGICAL, dilationRadius = 1)
        val evaluated = QualityEvaluation(binary, restored, score, w,h,policy,{ false })
        val stats = evaluated.statistics()
        assertEquals(6L, stats.actualErasedBlackPixels)
        assertEquals(n.toLong()-6L, stats.remainingBlackPixels)
        val mask = evaluated.render(QualityImage.ACTUAL_ERASED_MASK, 0)
        try {
            assertEquals(w,mask.width); assertEquals(h,mask.height)
            assertEquals(-1,mask.getPixel(0,0))
            assertEquals(-16777216,mask.getPixel(1,1))
            assertEquals(-1,mask.getPixel(w-1,h-1))
        } finally { mask.recycle() }
        assertTrue(mask.isRecycled)
        val preview = evaluated.render(QualityImage.COMPOSED, 1600)
        try { assertEquals(1600,preview.width); assertEquals(1200,preview.height) }
        finally { preview.recycle() }
    }
}
