package com.kitsunescan.restoration

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

@OptIn(ExperimentalRestorationApi::class)
class P1PostProcessorTest {
    private val black = QualityAlgorithms.gray(0)
    private val white = QualityAlgorithms.gray(255)
    private val gray = QualityAlgorithms.gray(130)
    private val noNative: (ByteArray, Int, Int, Int) -> Unit = { _, _, _, _ -> error("fast path called dilation") }

    @Test fun modesBoundariesAndValidation() {
        val hybrid = QualityComposition(AiOutputMode.HYBRID, 0.4f, 0.8f)
        assertEquals(black, QualityAlgorithms.composePixel(black, gray, 0.399f, hybrid))
        assertEquals(gray, QualityAlgorithms.composePixel(black, gray, 0.4f, hybrid))
        assertEquals(gray, QualityAlgorithms.composePixel(black, gray, 0.799f, hybrid))
        assertEquals(white, QualityAlgorithms.composePixel(black, gray, 0.8f, hybrid))
        assertEquals(white, QualityAlgorithms.composePixel(black, gray, 1f, hybrid))
        val hard = QualityComposition(AiOutputMode.HARD_ERASE, 0f)
        assertEquals(-1, QualityAlgorithms.composePixel(black, gray, 0f, hard))
        assertEquals(black, QualityAlgorithms.composePixel(black, gray, 0.999f, hard.copy(handwritingThreshold = 1f)))
        assertEquals(-1, QualityAlgorithms.composePixel(black, gray, 1f, hard.copy(handwritingThreshold = 1f)))
        assertEquals(-1, QualityAlgorithms.composePixel(black, gray, 0.5f, hybrid.copy(handwritingThreshold = 0.5f, hardEraseThreshold = 0.5f)))
        QualityComposition(AiOutputMode.MASKED, 0.9f)
        for (bad in listOf(-0.01f, 1.01f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) { QualityComposition(hardEraseThreshold = bad) }
        }
        assertThrows(IllegalArgumentException::class.java) { QualityComposition(AiOutputMode.HYBRID, 0.9f, 0.8f) }
        assertThrows(IllegalArgumentException::class.java) { QualityComposition(dilationRadius = 9) }
    }

    @Test fun statisticsUseActualLumaAndConserveInk() {
        val binary = byteArrayOf(0, 0, 0, -1, -1)
        val restored = intArrayOf(white, QualityAlgorithms.gray(191), QualityAlgorithms.gray(192), black, white)
        val score = floatArrayOf(0.6f, 0.6f, 0.6f, 0.6f, 0.3f)
        val evaluation = QualityEvaluation(binary, restored, score, 5, 1,
            QualityComposition(AiOutputMode.MASKED), { false }, noNative)
        val s = evaluation.statistics()
        assertEquals(3L, s.originalBlackPixels)
        assertEquals(2L, s.actualErasedBlackPixels)
        assertEquals(1L, s.addedInkPixels)
        assertEquals(2L, s.remainingBlackPixels)
        assertEquals(s.originalBlackPixels - s.actualErasedBlackPixels + s.addedInkPixels, s.remainingBlackPixels)
        assertEquals(4L, s.maskPixels.getValue(QualityImage.THRESHOLD_MASK))
        assertEquals(white, evaluation.pixel(QualityImage.ACTUAL_ERASED_MASK, 2))
        assertEquals(black, evaluation.pixel(QualityImage.ACTUAL_ERASED_MASK, 1))
        assertEquals(white, evaluation.pixel(QualityImage.ADDED_INK_MASK, 3))
        assertEquals(s.copy(expansionMs = 0, statisticsMs = 0), evaluation.statistics().copy(expansionMs = 0, statisticsMs = 0))
    }

    @Test fun highScoreAloneSeedsRepairFringeButNotHardErase() {
        val policy = QualityComposition(AiOutputMode.HYBRID, 0.5f, 0.8f,
            AiMaskExpansionMode.MORPHOLOGICAL, 1)
        val scores = floatArrayOf(0f, 0f, 0.9f, 0f, 0f)
        val binary = ByteArray(5)
        val raw = IntArray(5) { gray }
        val dilate: (ByteArray, Int, Int, Int) -> Unit = { data, width, _, radius ->
            val copy = data.copyOf()
            for (i in data.indices) if ((maxOf(0, i-radius)..minOf(width-1, i+radius)).any { copy[it] != 0.toByte() }) data[i] = -1
        }
        val expanded = QualityEvaluation(binary, raw, scores, 5, 1, policy, { false }, dilate)
        assertArrayEquals(intArrayOf(black, gray, white, gray, black), IntArray(5) { expanded.composed(it) })
        assertArrayEquals(intArrayOf(black, white, black, white, black), IntArray(5) { expanded.pixel(QualityImage.REPLACEMENT_MASK, it) })
        assertArrayEquals(intArrayOf(black, black, white, black, black), IntArray(5) { expanded.pixel(QualityImage.HARD_ERASE_MASK, it) })
        val unexpanded = QualityEvaluation(binary, raw, scores, 5, 1,
            policy.copy(expansionMode = AiMaskExpansionMode.NONE), { false }, noNative)
        assertArrayEquals(intArrayOf(black, black, white, black, black), IntArray(5) { unexpanded.composed(it) })
        assertEquals(0, policy.copy(expansionMode = AiMaskExpansionMode.NONE).effectiveDilationRadius)
        assertEquals(0, policy.copy(mode = AiOutputMode.FULL).effectiveDilationRadius)
        assertEquals(0, policy.copy(dilationRadius = 0).effectiveDilationRadius)
        assertEquals(1, policy.effectiveDilationRadius)
    }

    @Test fun independentTargetsAndPriority() {
        val binary = ByteArray(7)
        val raw = IntArray(7) { gray }
        val scores = floatArrayOf(0f, 0.5f, 0f, 0.9f, 0f, 0f, 0f)
        val policy = QualityComposition(AiOutputMode.HYBRID, 0.5f, 0.8f,
            AiMaskExpansionMode.MORPHOLOGICAL, 1)
        // Radius-one ellipse on a single row is exactly the horizontal 3-pixel neighborhood.
        val dilate: (ByteArray, Int, Int, Int) -> Unit = { data, width, _, radius ->
            val copy = data.copyOf()
            for (i in data.indices) if ((maxOf(0, i-radius)..minOf(width-1, i+radius)).any { copy[it] != 0.toByte() }) data[i] = -1
        }
        fun evaluate(target: AiMaskExpansionTarget) = QualityEvaluation(binary, raw, scores, 7, 1,
            policy.copy(expansionTarget = target), { false }, dilate)
        val replacement = evaluate(AiMaskExpansionTarget.REPLACEMENT_ONLY)
        assertArrayEquals(intArrayOf(gray, gray, gray, white, gray, black, black), IntArray(7) { replacement.composed(it) })
        assertEquals(white, replacement.pixel(QualityImage.REPLACEMENT_MASK, 4))
        assertEquals(black, replacement.pixel(QualityImage.HARD_ERASE_MASK, 4))
        assertEquals(black, replacement.pixel(QualityImage.REPLACEMENT_MASK, 3))
        assertEquals(white, replacement.pixel(QualityImage.HARD_ERASE_MASK, 3))
        assertEquals(black, replacement.pixel(QualityImage.HARD_ERASE_MASK, 2))
        val both = evaluate(AiMaskExpansionTarget.BOTH)
        assertArrayEquals(intArrayOf(gray, gray, white, white, white, black, black), IntArray(7) { both.composed(it) })
        assertEquals(black, both.pixel(QualityImage.REPLACEMENT_MASK, 2))
        val hard = evaluate(AiMaskExpansionTarget.HARD_ERASE_ONLY)
        assertArrayEquals(intArrayOf(black, gray, white, white, white, black, black), IntArray(7) { hard.composed(it) })
        val full = QualityEvaluation(binary, raw, scores, 7, 1, policy.copy(mode = AiOutputMode.FULL), { false }, noNative)
        assertTrue((0..6).all { full.composed(it) == gray })
        assertThrows(CancellationException::class.java) {
            QualityEvaluation(binary, raw, scores, 7, 1, policy, { true }, dilate)
        }
    }
}
