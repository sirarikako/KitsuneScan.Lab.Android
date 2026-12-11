package com.kitsunescan.lab

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class ImageStateAnalyzerTest {
    private fun rgb(r: Int, g: Int, b: Int) = (255 shl 24) or (r shl 16) or (g shl 8) or b
    private fun gray(value: Int) = rgb(value, value, value)

    private fun analyze(width: Int = 320, height: Int = 384, pixel: (x: Int, y: Int) -> Int) =
        ImageStateAnalyzer.analyze(width, height) { y, row ->
            for (x in row.indices) row[x] = pixel(x, y)
        }

    private fun text(x: Int, y: Int, paper: Int): Int = when {
        x % 12 < 3 && y % 24 < 8 -> gray(20)
        x % 12 == 3 && y % 24 < 8 -> gray(175)
        else -> paper
    }

    @Test
    fun cleanAndPreviouslyEnhancedPagesSkipEnhancement() {
        for (paper in listOf(255, 248)) {
            val result = analyze { x, y -> text(x, y, gray(paper)) }
            assertEquals(ImageState.WHITE_BACKGROUND, result.state)
            assertEquals(paper, result.metrics?.backgroundMedian)
            assertEquals(LabPreprocessing.NONE, result.recommended)
        }
    }

    @Test
    fun grayShadowAndColorCastSelectEnhancement() {
        val gray = analyze { x, y -> text(x, y, gray(215)) }
        assertEquals(listOf(AnalysisReason.BACKGROUND_TOO_DARK), gray.reasons)
        val shadow = analyze { x, y -> text(x, y, gray(182 + 73 * x / 319)) }
        assertTrue(shadow.reasons.toString(), AnalysisReason.UNEVEN_ILLUMINATION in shadow.reasons)
        val yellow = analyze { x, y -> text(x, y, rgb(248, 238, 201)) }
        assertEquals(listOf(AnalysisReason.BACKGROUND_COLOR_CAST), yellow.reasons)
        for (result in listOf(gray, shadow, yellow)) {
            assertEquals(ImageState.RAW_LIKE, result.state)
            assertEquals(LabPreprocessing.COLOR_ENHANCEMENT, result.recommended)
        }
    }

    @Test
    fun strictAndNearBinaryNeedEnoughBlackContent() {
        val strict = analyze { x, y -> gray(if (x % 20 < 4 && y % 20 < 10) 0 else 255) }
        assertEquals(ImageState.BINARIZED, strict.state)
        val near = analyze { x, y ->
            gray(when {
                x % 20 < 4 && y % 20 < 10 -> 7
                x % 20 == 4 && y % 20 < 5 -> 17
                else -> 248
            })
        }
        assertEquals(ImageState.BINARIZED, near.state)
        assertTrue(near.metrics!!.middleGray > 0)
        val blank = analyze { _, _ -> gray(255) }
        assertEquals(ImageState.WHITE_BACKGROUND, blank.state)
    }

    @Test
    fun coloredStrokesAndDenseTableStillHaveWhitePaper() {
        val ink = analyze { x, y ->
            when {
                y in 120..130 -> rgb(185, 12, 12)
                y in 180..185 -> rgb(18, 29, 190)
                else -> text(x, y, gray(255))
            }
        }
        assertEquals(ImageState.WHITE_BACKGROUND, ink.state)
        assertTrue(ink.metrics!!.colored > 0.03)
        val table = analyze { x, y ->
            when {
                y % 18 < 4 || x % 40 < 4 -> gray(5)
                y % 18 < 6 || x % 40 < 7 -> gray(150)
                else -> text(x, y, gray(252))
            }
        }
        assertEquals(ImageState.WHITE_BACKGROUND, table.state)
    }

    @Test
    fun excludesIllustrationsAndRejectsInsufficientBackground() {
        val illustration = rgb(30, 175, 195)
        val partial = analyze { x, y -> if (x < 120) illustration else text(x, y, gray(255)) }
        assertEquals(ImageState.WHITE_BACKGROUND, partial.state)
        assertEquals(0.625, partial.metrics!!.backgroundCoverage, 0.0)
        assertEquals(24, partial.tiles.count { it == null })
        val mostlyIllustration = analyze { x, _ -> if (x < 280) illustration else gray(255) }
        assertEquals(ImageState.UNCERTAIN, mostlyIllustration.state)
        assertEquals(listOf(AnalysisReason.INSUFFICIENT_SAMPLES), mostlyIllustration.reasons)
        val dark = analyze { x, y -> gray((x + y) % 30) }
        assertEquals(ImageState.UNCERTAIN, dark.state)
    }

    @Test
    fun preservesTheUncertainBandAndHandlesSmallAndTransparentInputs() {
        for (paper in listOf(230, 240, 244)) {
            val uncertain = analyze { x, y -> text(x, y, gray(paper)) }
            assertEquals(ImageState.UNCERTAIN, uncertain.state)
            assertEquals(listOf(AnalysisReason.BORDERLINE), uncertain.reasons)
            assertEquals(LabPreprocessing.NONE, uncertain.recommended)
        }
        val small = analyze(8, 8) { _, _ -> gray(255) }
        assertEquals(ImageState.UNCERTAIN, small.state)
        assertEquals(8, small.width)
        val strip = analyze(4096, 12) { _, _ -> gray(255) }
        assertEquals(ImageState.UNCERTAIN, strip.state)
        assertEquals(1024 to 3, strip.width to strip.height)
        val transparent = analyze { x, y -> if (x % 12 < 3 && y % 24 < 8) gray(20) else 0x00000000 }
        assertEquals(ImageState.WHITE_BACKGROUND, transparent.state)
        assertEquals(0.0, transparent.metrics!!.nearBlack, 0.0)
        val darkChromaNoise = analyze { _, _ -> rgb(25, 0, 0) }
        assertEquals(0.0, darkChromaNoise.metrics!!.colored, 0.0)
    }

    @Test
    fun analysisCancelsBetweenRows() {
        var read = 0
        assertThrows(CancellationException::class.java) {
            ImageStateAnalyzer.analyze(3000, 4000, cancelled = { read == 5 }) { _, _ -> read++ }
        }
        assertEquals(5, read)
    }
}
