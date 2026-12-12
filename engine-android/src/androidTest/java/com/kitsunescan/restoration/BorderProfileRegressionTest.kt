package com.kitsunescan.restoration

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CancellationException

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalRestorationApi::class)
class BorderProfileRegressionTest {
    private val white = Color.rgb(250, 250, 250)
    private val ink = Color.rgb(22, 22, 22)
    // This suite asserts the V2 reference path and its per-detector attribution.
    private val options = BorderCleanupOptions(compensateShadow = false, boundary = PaperBoundaryOptions(enabled = false))

    @Test fun pairedWhitePaperAdmitsWarmAndUnderexposedPagesIndependentlyOfShadow() {
        for (paper in listOf(Color.rgb(210, 178, 155), Color.rgb(173, 130, 105))) {
            val w = 1147
            val h = 1554
            fun border(x: Int, y: Int) = y in 70..h - 22 && (x < 7 || x >= w - 9) ||
                x in 40..w - 40 && y >= h - 13
            fun content(x: Int, y: Int) = (x == 23 && y in 140..440) ||
                (x in 190..207 && y in h - 25..h - 18 && (x % 4 == 0 || y % 3 == 0))
            val original = page(w, h) { x, y -> if (border(x, y) || content(x, y)) ink else paper }
            val enhanced = page(w, h) { x, y -> if (border(x, y) || content(x, y)) ink else white }
            try {
                withMasks(original, enhanced, options.copy(compensateShadow = true)) { run, masks ->
                    assertEquals("paired_enhanced_white", run.report.borderPaperSource)
                    assertEquals("coherent_cast", run.report.originalPaper?.confidence)
                    assertEquals("white", run.report.enhancedPaper?.confidence)
                    assertEquals("unreliable_original_shadow_paper", run.report.shadowSkip)
                    assertNull(run.report.borderSkip)
                    assertTrue(run.report.pairedPaperCoverage!! >= 0.95)
                    assertNull(masks[BorderImage.GAIN])
                    val result = evaluate("warm_${Color.red(paper)}", enhanced, run, masks, ::border, ::content)
                    assertTrue(result.recall >= 0.98)
                    assertTrue(result.precision >= 0.99)
                    assertTrue(result.removal >= 0.97)
                    assertEquals(0, result.collateral)
                    assertEquals(1.0, result.lineRetention, 0.0)
                }
            } finally { original.recycle(); enhanced.recycle() }
        }
    }

    @Test fun variableThinDisconnectedAndInsetBrownContoursImproveWithLegacyThresholds() {
        for ((w, h) in listOf(760 to 1000, 1800 to 2400)) {
            fun top(x: Int, y: Int) = x in 20..w - 25 && x % 37 < 33 && y < 1 + (x / 20 % 3)
            fun right(x: Int, y: Int) = y in 78..h - 80 && y % 39 < 35 &&
                (w - 1 - x) in (y / 30 % 3) until ((y / 30 % 3) + 2 + (y / 30 % 3))
            fun brown(x: Int, y: Int) = y in 120..h / 2 && y % 60 < 56 && x in 1..(4 + y / 28 % 3)
            fun border(x: Int, y: Int) = top(x, y) || right(x, y) || brown(x, y)
            fun attached(x: Int, y: Int) = x in 267..268 && y in 0..19
            fun content(x: Int, y: Int) = attached(x, y) || y == h - 1 && x in 80..w - 80 ||
                x == 12 && y in 140..h - 120 || y == 11 && x in 166..211 ||
                (y in 11..16 && x in 220..229 && (x % 3 == 0 || y % 4 == 0))
            val original = page(w, h) { x, y ->
                when {
                    attached(x, y) -> ink
                    brown(x, y) -> Color.rgb(128, 99, 73)
                    x == 0 && y in 120..h / 2 -> Color.rgb(221, 218, 216)
                    right(x, y) -> Color.rgb(133, 133, 133)
                    x >= w - 2 && y in 78..h - 80 -> Color.rgb(225, 225, 225)
                    top(x, y) -> Color.rgb(59, 59, 59)
                    y == 11 && x in 166..211 -> Color.rgb(26, 49, 170)
                    content(x, y) -> ink
                    else -> white
                }
            }
            try {
                val legacyOptions = options.copy(profile = options.profile.copy(enabled = false))
                val legacy = cleanDocumentEdges(original, original, legacyOptions)
                assertEquals(0, legacy.report.profileCandidates)
                assertEquals(0, legacy.report.removed)
                assertSame(original, legacy.bitmap)
                withMasks(original, original, options) { run, masks ->
                    val result = evaluate("profile_${w}x$h", original, run, masks, ::border, ::content)
                    assertTrue("recall ${result.recall}", result.recall >= 0.88)
                    assertTrue("precision ${result.precision}", result.precision >= 0.85)
                    assertTrue("removal ${result.removal}", result.removal >= 0.76)
                    assertEquals(0, result.collateral)
                    assertEquals(1.0, result.lineRetention, 0.0)
                    assertTrue(run.report.sides.first { it.side == "top" }.acceptedProfileLength > w / 2)
                    assertTrue(run.report.sides.first { it.side == "right" }.acceptedProfileLength > h / 2)
                    assertTrue(run.report.sides.first { it.side == "left" }.acceptedProfileLength > h / 4)
                    assertEquals(0, run.report.connectedRemoved)
                    assertEquals(run.report.removed, run.report.profileRemoved)
                    assertTrue(BorderImage.PROFILE_OVERLAY in masks && BorderImage.PROFILE_CONFIDENCE in masks)
                }
            } finally { original.recycle() }
        }
    }

    @Test fun mechanicallyStraightThinTableRulesDoNotBecomeEdgeProfiles() {
        val source = page(1800, 2050) { x, y ->
            if (x in 160..1640 && (y < 4 || y in 2047..2048)) ink else white
        }
        try {
            withMasks(source, source, options.copy(strength = BorderCleanupStrength.STRONG)) { run, _ ->
                assertSame(source, run.bitmap)
                assertTrue(run.report.profileCandidates > 0)
                assertEquals(0, run.report.removed)
                assertTrue(run.report.rejected > 0)
            }
        } finally { source.recycle() }
    }

    @Test fun brightEnhancedLookAlikeDoesNotOverrideDarkInvertedOrTexturedInput() {
        val w = 400
        val h = 480
        val enhanced = page(w, h) { x, _ -> if (x < 6) ink else white }
        val cases = listOf(
            page(w, h) { x, y -> if (x in 70..330 && y % 22 < 3) white else ink },
            page(w, h) { x, y -> Color.rgb((x * 31 + y * 11) % 256, (x * 14 + y * 27) % 256, (x * 9 + y * 37) % 256) }
        )
        try {
            for (src in cases) withMasks(src, enhanced, options.copy(compensateShadow = true)) { run, masks ->
                assertSame(enhanced, run.bitmap)
                assertEquals("unreliable_light_paper", run.report.borderSkip)
                assertEquals("unreliable_original_shadow_paper", run.report.shadowSkip)
                assertTrue(masks.isEmpty())
            }
        } finally { enhanced.recycle(); cases.forEach { it.recycle() } }
    }

    @Test fun weakBorderCandidatesDoNotBlockShadowAndRastersOutliveTheRun() {
        val w = 520
        val h = 700
        val source = page(w, h) { x, y ->
            if (y > 80 && x < 9) ink else if (y < 14) {
                val value = (150 + y * 7).coerceAtMost(250)
                Color.rgb(value, value, value)
            } else white
        }
        val images = mutableMapOf<BorderImage, BorderDiagnosticRaster>()
        try {
            var cancel = false
            assertThrows(CancellationException::class.java) {
                cleanDocumentEdgesWithRasters(source, source, options, { cancel }, {}, { _, _ -> cancel = true }, null)
            }
            val run = cleanDocumentEdgesWithRasters(source, source, options.copy(compensateShadow = true),
                { false }, {}, { kind, raster -> images[kind] = raster }, null)
            assertTrue(run.report.shadowPixels > 0)
            assertTrue(run.report.removed > 0)
            run.bitmap.recycle()
        } finally { source.recycle() }
        val mask = images.getValue(BorderImage.REMOVED).bitmap()
        try {
            assertEquals(Color.WHITE, mask.getPixel(2, 500))
            assertEquals(Color.BLACK, mask.getPixel(499, 500))
        } finally { mask.recycle() }
    }

    private data class Metrics(val recall: Double, val precision: Double, val removal: Double,
        val collateral: Int, val lineRetention: Double)

    private fun evaluate(
        name: String, source: Bitmap, run: BorderCleanupResult, masks: Map<BorderImage, BorderDiagnosticRaster>,
        border: (Int, Int) -> Boolean, content: (Int, Int) -> Boolean
    ): Metrics {
        assertEquals(source.width to source.height, run.bitmap.width to run.bitmap.height)
        val candidate = masks.getValue(BorderImage.CANDIDATE).bitmap()
        val removed = masks.getValue(BorderImage.REMOVED).bitmap()
        val rows = Array(4) { IntArray(source.width) }
        var truth = 0
        var guesses = 0
        var truePositive = 0
        var filled = 0
        var inkPixels = 0
        var inkChanges = 0
        var collateral = 0
        var changes = 0
        try {
            for (y in 0 until source.height) {
                listOf(source, run.bitmap, candidate, removed).forEachIndexed { i, image ->
                    image.getPixels(rows[i], 0, source.width, 0, y, source.width, 1)
                }
                for (x in 0 until source.width) {
                    val known = border(x, y) && !content(x, y)
                    val change = rows[0][x] != rows[1][x]
                    val detected = rows[2][x] == Color.WHITE
                    assertEquals(change, rows[3][x] == Color.WHITE)
                    if (known) truth++
                    if (detected) guesses++
                    if (known && detected) truePositive++
                    if (known && change && Color.red(rows[1][x]) >= 225) filled++
                    if (content(x, y)) {
                        inkPixels++
                        if (change) inkChanges++
                    }
                    if (change) {
                        changes++
                        if (!known) collateral++
                    }
                }
            }
            assertEquals(changes, run.report.removed)
            val metrics = Metrics(truePositive.toDouble() / truth, truePositive.toDouble() / guesses,
                filled.toDouble() / truth, collateral, 1.0 - inkChanges.toDouble() / inkPixels)
            Log.i("LabBorderProfile", "$name $metrics ink_error_rate=${inkChanges.toDouble() / inkPixels} " +
                "paper=${run.report.paperAnalysisMs}ms edge=${run.report.edgeAnalysisMs}ms " +
                "cleanup=${run.report.cleanupMs}ms capture=${run.report.diagnosticsMs}ms")
            return metrics
        } finally { candidate.recycle(); removed.recycle() }
    }

    private fun withMasks(
        original: Bitmap, enhanced: Bitmap, options: BorderCleanupOptions,
        checked: (BorderCleanupResult, Map<BorderImage, BorderDiagnosticRaster>) -> Unit
    ) {
        val masks = mutableMapOf<BorderImage, BorderDiagnosticRaster>()
        val baseline = Debug.getNativeHeapAllocatedSize()
        val run = cleanDocumentEdgesWithRasters(original, enhanced, options, { false }, {},
            { kind, raster -> masks[kind] = raster }, null)
        try {
            checked(run, masks)
            Log.i("LabBorderProfile", "sampled_native_delta=${run.report.sampledNativeBytes - baseline}")
        } finally { if (run.bitmap !== enhanced) run.bitmap.recycle() }
    }

    private fun page(w: Int, h: Int, pixel: (Int, Int) -> Int): Bitmap {
        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val row = IntArray(w)
        for (y in 0 until h) {
            for (x in 0 until w) row[x] = pixel(x, y)
            result.setPixels(row, 0, w, 0, y, w, 1)
        }
        return result
    }
}
