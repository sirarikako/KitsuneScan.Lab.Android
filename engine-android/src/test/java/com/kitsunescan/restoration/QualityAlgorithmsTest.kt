package com.kitsunescan.restoration

import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalRestorationApi::class)
class QualityAlgorithmsTest {
    @Test fun thresholdInclusiveMonotonicAndFullIndependent() {
        val scores = floatArrayOf(0f, 0.4999f, 0.5f, 0.5001f, 1f)
        val binary = QualityAlgorithms.gray(0)
        val raw = QualityAlgorithms.gray(255)
        for (threshold in listOf(0f, 0.5f, 1f)) {
            assertTrue(scores.all { QualityAlgorithms.composePixel(binary, raw, it, QualityComposition(AiOutputMode.FULL, threshold)) == raw })
        }
        val selected = { threshold: Float -> scores.indices.filter {
            QualityAlgorithms.composePixel(binary, raw, scores[it], QualityComposition(AiOutputMode.MASKED, threshold)) == raw
        }.toSet() }
        assertEquals(setOf(2, 3, 4), selected(0.5f))
        assertTrue(selected(0f).containsAll(selected(0.5f)))
        assertTrue(selected(0.5f).containsAll(selected(1f)))
        for (bad in listOf(-0.01f, 1.01f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) { QualityComposition(handwritingThreshold = bad) }
        }
    }

    @Test fun fusedFloatScoreUsesWeightBeforeThreshold() {
        val band = FloatArray((Tiles.MARGIN + 1) * 5)
        val b = Tiles.MARGIN * 5
        band[b + 3] = 0.4999f * 2f
        band[b + 4] = 2f
        val result = FloatArray(1)
        QualityAlgorithms.captureBandScores(band, result, 1, 0, 0, 1)
        assertEquals(0.4999f, result[0], 0f)
        assertEquals(0, QualityAlgorithms.composePixel(0, 1, result[0], QualityComposition(AiOutputMode.MASKED, 0.5f)))
    }

    @Test fun mirrorRoundTripAndAveragesBothOutputsOnOddNonSquareGrid() {
        val width = 3
        val height = 2
        val area = width * height
        val source = FloatArray(3 * area) { it.toFloat() / 20 }
        val flipped = source.copyOf()
        QualityAlgorithms.flipHorizontal(flipped, width, height)
        assertEquals(source[2], flipped[0], 0f)
        assertEquals(source[5], flipped[3], 0f)
        QualityAlgorithms.flipHorizontal(flipped, width, height)
        assertArrayEquals(source, flipped, 0f)
        val rgb = source.copyOf()
        val flipRgb = FloatArray(3 * area) { source[it] * 0.5f }
        val scores = FloatArray(3 * area) { (it % area).toFloat() / 10 }
        val flippedScores = FloatArray(3 * area) { (it % area).toFloat() / 20 }
        QualityAlgorithms.flipHorizontal(flipRgb, width, height)
        QualityAlgorithms.flipHorizontal(flippedScores, width, height)
        QualityAlgorithms.mergeMirrored(rgb, scores, flipRgb, flippedScores, width, height)
        for (i in rgb.indices) {
            assertEquals(source[i] * 0.75f, rgb[i], 1e-6f)
            assertEquals((i % area) * 0.075f, scores[i], 1e-6f)
        }
    }
}
