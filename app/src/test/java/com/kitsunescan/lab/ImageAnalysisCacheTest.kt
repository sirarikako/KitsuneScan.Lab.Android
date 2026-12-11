@file:OptIn(com.kitsunescan.restoration.ExperimentalRestorationApi::class)

package com.kitsunescan.lab

import org.junit.Assert.*
import org.junit.Test

class ImageAnalysisCacheTest {
    private fun analyze(shade: Int): ImageStateAnalysis =
        ImageStateAnalyzer.analyze(64, 64) { _, row -> row.fill(0xff000000.toInt() or (shade * 0x010101)) }

    @Test
    fun decisionsArePerInputAndNeverOverwriteTheRequestedConfig() {
        val auto = LabConfig(preprocessing = LabPreprocessing.AUTO, colorEnabled = true)
        val raw = analyze(210)
        val white = analyze(255)
        val decisions = listOf(raw, white, ImageStateAnalysis.failure(1)).map {
            PreprocessingDecision(auto.preprocessing, it, auto.colorOptions())
        }
        assertEquals(listOf(LabPreprocessing.COLOR_ENHANCEMENT, LabPreprocessing.NONE, LabPreprocessing.NONE),
            decisions.map { it.effective })
        assertTrue(decisions.all { it.color.enabled && !it.binarize && it.requested == LabPreprocessing.AUTO })
        for (mode in LabPreprocessing.entries.filter { it != LabPreprocessing.AUTO }) {
            for (analysis in listOf(raw, white)) {
                val decision = PreprocessingDecision(mode, analysis, auto.colorOptions())
                assertEquals(mode, decision.effective)
                assertEquals(mode == LabPreprocessing.GAUSSIAN_BINARY, decision.binarize)
                assertTrue(decision.color.enabled)
            }
        }
        assertEquals(LabPreprocessing.AUTO, auto.preprocessing)
        assertEquals(LabPreprocessing.GAUSSIAN_BINARY, LabConfig().preprocessing)
    }

    @Test
    fun cacheUsesContentGridAndVersionBoundsEntriesAndRetriesFailures() {
        val cache = ImageAnalysisCache()
        val key = ImageAnalysisKey("original", 0)
        val white = analyze(255)
        val raw = analyze(210)
        assertSame(white, cache.getOrAnalyze(key) { white })
        assertSame(white, cache.getOrAnalyze(key.copy()) { error("expected cache hit") })
        for (newKey in listOf(key.copy(contentSha256 = "edited"), key.copy(maxEdge = 1200), key.copy(version = ImageStateAnalyzer.VERSION + 1))) {
            assertSame(raw, cache.getOrAnalyze(newKey) { raw })
        }
        repeat(12) { i -> cache.getOrAnalyze(key.copy(contentSha256 = "other-$i")) { raw } }
        assertSame(raw, cache.getOrAnalyze(key) { raw })
        val failedKey = key.copy(contentSha256 = "retry")
        assertTrue(cache.getOrAnalyze(failedKey) { ImageStateAnalysis.failure(1) }.failed)
        assertSame(white, cache.getOrAnalyze(failedKey) { white })
    }
}
