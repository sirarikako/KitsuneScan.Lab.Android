package com.kitsunescan.restoration

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CancellationException

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalRestorationApi::class)
class PaperBoundaryRegressionTest {
    private val warm = Color.rgb(209, 183, 153)
    private val white = Color.WHITE
    private val black = Color.rgb(20, 20, 20)
    private val red = Color.rgb(192, 30, 40)
    private val blue = Color.rgb(26, 54, 158)
    private val options = BorderCleanupOptions(boundary = PaperBoundaryOptions(connected = false),
        profile = BorderProfileOptions(enabled = false))

    @Test fun texturedExteriorBeyondLegacyBandBecomesWhiteWhileInkRemainsIdentical() {
        for (w in listOf(640, 1280)) {
            val h = w * 5 / 4
            fun edge(y: Int) = if (y in h * 2 / 3..h * 4 / 5) 3 else 7 + (h - y) * w / (h * 33)
            fun exterior(x: Int, y: Int) = w - 1 - x < edge(y)
            fun mark(x: Int, y: Int): Int? {
                val d = w - 1 - x
                val bracket = h * 7 / 10
                return when {
                    y in bracket..bracket + 18 && d == 7 + (if (y == bracket || y == bracket + 18) 2 else 0) -> red
                    y == bracket + 23 && d in 8..24 -> blue
                    y in h / 2..h / 2 + 2 && d in edge(y) - 2..edge(y) + 26 -> black
                    y in h * 3 / 4..h * 3 / 4 + 14 && d == 18 + (y % 3) -> black
                    else -> null
                }
            }
            val original = page(w, h) { x, y ->
                mark(x, y) ?: if (exterior(x, y)) {
                    val grain = (y * 23 + x * 11) % 31
                    Color.rgb(122 + grain, 77 + grain, 43 + grain)
                } else warm
            }
            val enhanced = page(w, h) { x, y ->
                mark(x, y) ?: if (exterior(x, y)) {
                    val grain = (y * 19 + x * 7) % 39
                    if ((w - 1 - x) % 7 == 2) Color.rgb(229, 219, 189)
                    else Color.rgb(40 + grain, 10 + grain, grain / 3)
                } else if (w - 1 - x == edge(y) && edge(y) >= 5) Color.rgb(255, 255, 237) else white
            }
            try {
                withResult(original, enhanced, options) { run, masks ->
                    val right = run.report.sides.single { it.side == "right" }
                    assertTrue(right.maximumBoundaryWidth!! > options.searchDepth(w))
                    assertTrue(run.report.exteriorRemoved > 0)
                    assertTrue(run.report.residualRemoved > 0)
                    assertEquals("paired_enhanced_white", run.report.shadowPaperSource)
                    assertPixels(enhanced, run, masks, { x, y -> exterior(x, y) && mark(x, y) == null },
                        { x, y -> mark(x, y) != null }, 0.94)
                    val exteriorMask = masks.getValue(BorderImage.EXTERIOR).bitmap()
                    try {
                        assertEquals(Color.WHITE, exteriorMask.getPixel(w - 2, h / 3))
                        assertEquals(Color.BLACK, exteriorMask.getPixel(w - 8, h * 7 / 10 + 4))
                    } finally { exteriorMask.recycle() }
                }
            } finally { original.recycle(); enhanced.recycle() }
        }
    }

    @Test fun insetTwoLayerWedgeAndCornerKeepInterveningPaperAndTypography() {
        val w = 800
        val h = 1000
        fun sourceBorder(x: Int, y: Int) =
            (y in 20..470 && w - 1 - x in (y / 100) until (19 - y / 32)) ||
                (y >= h - 14 && x <= 355) || (x < 12 && y >= 670)
        fun marked(x: Int, y: Int) = (y == 19 && x in 130..530) ||
            (y in 29..36 && x in 95..120 && (x % 4 == 0 || y % 5 == 0)) ||
            (y in 540..620 && x == w - 4)
        val raw = page(w, h) { x, y -> if (sourceBorder(x, y) || marked(x, y)) black else Color.rgb(238, 236, 230) }
        val current = page(w, h) { x, y ->
            if (marked(x, y)) black else if (sourceBorder(x, y)) {
                if ((x + y) % 11 == 0) Color.rgb(224, 224, 224) else black
            } else white
        }
        try {
            withResult(raw, current, options) { run, masks ->
                assertPixels(current, run, masks, { x, y -> sourceBorder(x, y) && !marked(x, y) }, ::marked, 0.89)
                assertEquals(white, run.bitmap.getPixel(0, h - 1))
                assertEquals(black, run.bitmap.getPixel(w - 4, 600))
                assertTrue(BorderImage.PAPER_BOUNDARY in masks)
            }
        } finally { raw.recycle(); current.recycle() }
    }

    @Test fun castMatchedShadowRunsWithSeparateInkProtection() {
        val w = 640
        val h = 820
        fun marked(x: Int, y: Int) = y in 4..12 && (x in 191..201 || x in 260..263)
        val raw = page(w, h) { x, y ->
            if (marked(x, y)) red else {
                val shade = (29 - 2 * y).coerceAtLeast(0)
                Color.rgb(211 - shade, 185 - shade, 155 - shade)
            }
        }
        val current = page(w, h) { x, y ->
            if (marked(x, y)) red else {
                val value = (209 + 3 * y).coerceAtMost(255)
                Color.rgb(value, value, value)
            }
        }
        try {
            withResult(raw, current, options) { run, masks ->
                assertEquals(0, run.report.exteriorRemoved)
                assertEquals("paired_enhanced_white", run.report.shadowPaperSource)
                assertTrue(run.report.shadowPixels > 0)
                assertTrue(run.bitmap.getPixel(30, 3) != current.getPixel(30, 3))
                assertEquals(red, run.bitmap.getPixel(196, 6))
                assertTrue(BorderImage.GAIN in masks)
            }
        } finally { raw.recycle(); current.recycle() }
    }

    @Test fun shortNeutralRampStaysOnShadowPathBeforeBinarization() {
        val source = page(320, 384) { x, y ->
            when {
                y < 7 -> Color.rgb(158 + y * 14, 158 + y * 14, 158 + y * 14)
                x < 5 && y >= 30 -> black
                x == 15 && y in 75..199 -> black
                else -> white
            }
        }
        try {
            withResult(source, source, BorderCleanupOptions()) { run, masks ->
                assertTrue(run.report.shadowPixels > 0)
                assertTrue(BorderImage.GAIN in masks)
                val exterior = masks.getValue(BorderImage.EXTERIOR).bitmap()
                try {
                    assertEquals(Color.BLACK, exterior.getPixel(120, 2))
                    assertEquals(black, run.bitmap.getPixel(15, 100))
                } finally { exterior.recycle() }
            }
        } finally { source.recycle() }
    }

    @Test fun disconnectedPrintAndNoiseExperimentPreservePixels() {
        val w = 550
        val h = 700
        val image = page(w, h) { x, y ->
            if ((y == 1 && x in 90..170) || (y in 0..4 && x in 41..49) ||
                (y in h - 3 until h && x in 135..428)) black else white
        }
        try {
            val diagnose = options.copy(removeBorder = false, compensateShadow = false,
                boundary = options.boundary.copy(diagnoseNoise = true))
            withResult(image, image, diagnose) { run, masks ->
                assertSame(image, run.bitmap)
                assertTrue(run.report.noiseCandidates > 0)
                assertTrue(BorderImage.NOISE_CANDIDATE in masks)
                assertEquals(0, run.report.removed)
            }
            val disabled = cleanDocumentEdges(image, image, options.copy(removeBorder = false, compensateShadow = false))
            assertSame(image, disabled.bitmap)
            assertEquals("disabled", disabled.report.borderSkip)
            assertThrows(CancellationException::class.java) {
                var checks = 0
                cleanDocumentEdges(image, image, options, cancelled = { ++checks > 95 })
            }
            val unchanged = cleanDocumentEdges(image, image, options)
            assertEquals(0, unchanged.report.removed)
            assertSame(image, unchanged.bitmap)
        } finally { image.recycle() }
    }

    private fun assertPixels(
        source: Bitmap, run: BorderCleanupResult, masks: Map<BorderImage, BorderDiagnosticRaster>,
        exterior: (Int, Int) -> Boolean, content: (Int, Int) -> Boolean, minimumRecall: Double
    ) {
        assertEquals(source.width to source.height, run.bitmap.width to run.bitmap.height)
        val removal = masks.getValue(BorderImage.REMOVED).bitmap()
        val detected = masks.getValue(BorderImage.EXTERIOR).bitmap()
        val a = IntArray(source.width)
        val b = IntArray(source.width)
        val m = IntArray(source.width)
        val d = IntArray(source.width)
        var detectedTruth = 0
        var truth = 0
        var cleared = 0
        var changed = 0
        try {
            for (y in 0 until source.height) {
                source.getPixels(a, 0, a.size, 0, y, a.size, 1)
                run.bitmap.getPixels(b, 0, b.size, 0, y, b.size, 1)
                removal.getPixels(m, 0, m.size, 0, y, m.size, 1)
                detected.getPixels(d, 0, d.size, 0, y, d.size, 1)
                for (x in a.indices) {
                    val edited = a[x] != b[x]
                    if (content(x, y) && edited) fail("Changed marked content at $x,$y")
                    if (edited != (m[x] == white)) fail("Mask disagrees at $x,$y")
                    if (edited) changed++
                    if (exterior(x, y)) {
                        truth++
                        if (d[x] == white) detectedTruth++
                        if (b[x] == white) cleared++
                    }
                }
            }
        } finally { removal.recycle(); detected.recycle() }
        val recall = detectedTruth.toDouble() / truth
        val removalRate = cleared.toDouble() / truth
        Log.i("LabPaperBoundary", "${source.width}x${source.height} recall=$recall clearance=$removalRate changed=$changed " +
            "protected_content_changes=0 boundary_ms=${run.report.boundaryMs} cleanup_ms=${run.report.cleanupMs}")
        assertTrue("Recall $recall", recall >= minimumRecall)
        assertTrue("Clearance $removalRate", removalRate >= minimumRecall)
        assertEquals(changed, run.report.removed)
        assertEquals(changed, run.report.exteriorRemoved + run.report.residualRemoved +
            run.report.connectedRemoved + run.report.profileRemoved)
    }

    private fun withResult(
        original: Bitmap, enhanced: Bitmap, opts: BorderCleanupOptions,
        block: (BorderCleanupResult, Map<BorderImage, BorderDiagnosticRaster>) -> Unit
    ) {
        val masks = mutableMapOf<BorderImage, BorderDiagnosticRaster>()
        val run = cleanDocumentEdgesWithRasters(original, enhanced, opts, { false }, {},
            { kind, image -> masks[kind] = image }, null)
        try { block(run, masks) } finally { if (run.bitmap !== enhanced) run.bitmap.recycle() }
    }

    private fun page(w: Int, h: Int, color: (Int, Int) -> Int): Bitmap {
        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val row = IntArray(w)
        for (y in 0 until h) {
            for (x in 0 until w) row[x] = color(x, y)
            result.setPixels(row, 0, w, 0, y, w, 1)
        }
        return result
    }
}
