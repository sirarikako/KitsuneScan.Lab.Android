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
    fun contiguousDeepGrayPreventsConfidentWhiteEvenWithSeventyFivePercentPaper() {
        val result = analyze { x, _ -> gray(if (x < 80) 90 else 250) }
        assertEquals(ImageState.UNCERTAIN, result.state)
        assertEquals(AnalysisConfidence.LOW, result.confidence)
        assertEquals(listOf(AnalysisReason.POSSIBLE_SHADOW), result.reasons)
        assertEquals(LabPreprocessing.NONE, result.recommended)
        val metrics = checkNotNull(result.metrics)
        assertEquals(0.75, metrics.backgroundCoverage, 0.0)
        assertEquals(16, metrics.shadowCandidateTiles)
        assertEquals(16, metrics.largestShadowRegionTiles)
        assertEquals(List(8) { listOf(null, null, 250, 250, 250, 250, 250, 250) }.flatten(), result.tiles)
        assertEquals(16, result.tileExclusions.count { it == TileExclusion.LOW_LUMA })
    }

    @Test
    fun checksShadowContinuityAcrossPositionsAreasAndLuminance() {
        val edge = analyze { _, y -> gray(if (y >= 336) 114 else 250) }
        val corner = analyze { x, y -> gray(if (x >= 240 && y < 96) 45 else 250) }
        val center = analyze { x, y -> gray(if (x in 120..199 && y in 144..239) 80 else 250) }
        for (result in listOf(edge, corner, center)) {
            assertEquals(ImageState.UNCERTAIN, result.state)
            assertEquals(listOf(AnalysisReason.POSSIBLE_SHADOW), result.reasons)
        }
        assertEquals(listOf(8, 4, 4), listOf(edge, corner, center).map { it.metrics?.largestShadowRegionTiles })

        val isolated = analyze { x, y -> gray(if (x / 40 == y / 48) 90 else 250) }
        assertEquals(ImageState.WHITE_BACKGROUND, isolated.state)
        assertEquals(8, isolated.metrics?.shadowCandidateTiles)
        assertEquals(1, isolated.metrics?.largestShadowRegionTiles)

        val gradient = analyze { x, _ -> gray((92 + 200 * x / 319).coerceAtMost(250)) }
        assertEquals(ImageState.RAW_LIKE, gradient.state)
        assertTrue(AnalysisReason.UNEVEN_ILLUMINATION in gradient.reasons)
    }

    @Test
    fun rejectedGraphicsDoNotAutomaticallyEnableEnhancement() {
        val black = analyze { x, y -> gray(if (x < 160 && y < 192) 16 else 250) }
        assertEquals(ImageState.WHITE_BACKGROUND, black.state)
        assertEquals(0, black.metrics?.shadowCandidateTiles)
        val binary = analyze { x, y -> gray(if (x < 160 && y < 192) 0 else 255) }
        assertEquals(ImageState.BINARIZED, binary.state)

        val grayscale = analyze { x, y ->
            gray(if (x < 160 && y < 192) 60 + (x + y) % 41 else 250)
        }
        assertEquals(ImageState.UNCERTAIN, grayscale.state)
        assertEquals(LabPreprocessing.NONE, grayscale.recommended)

        val colored = analyze { x, y -> if (x < 160 && y < 192) rgb(180, 65, 35) else gray(250) }
        assertEquals(ImageState.WHITE_BACKGROUND, colored.state)
        assertEquals(0, colored.metrics?.shadowCandidateTiles)
        assertEquals(16, colored.tileExclusions.count { it == TileExclusion.HIGH_CHROMA })

        val insufficient = analyze { x, _ -> gray(if (x < 240) 90 else 250) }
        assertEquals(listOf(AnalysisReason.INSUFFICIENT_SAMPLES), insufficient.reasons)
        assertEquals(LabPreprocessing.NONE, insufficient.recommended)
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
