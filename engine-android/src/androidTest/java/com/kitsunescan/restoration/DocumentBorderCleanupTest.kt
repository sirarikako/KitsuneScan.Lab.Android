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
import kotlin.math.hypot

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalRestorationApi::class)
class DocumentBorderCleanupTest {
    private val borderOnly = BorderCleanupOptions(compensateShadow = false)
    private val paper = gray(247)
    private val dark = gray(26)

    @Test fun regularBorderMasksMatchChangedPixelsAtTwoResolutions() {
        for (scale in listOf(1, 2)) {
            val w = 600 * scale
            val h = 800 * scale
            val b = 8 * scale
            val zone: (Int, Int) -> Boolean = { x, y -> x < b || y < b || x >= w - b || y >= h - b }
            val src = page(w, h) { x, y -> if (zone(x, y)) dark else paper }
            if (scale == 1) {
                val prepared = PreprocessingOptions(mode = PaperMode.NONE, edges = borderOnly).prepare(src) { false }
                assertTrue(prepared.report.edgeChanged)
                val ref = checkNotNull(prepared.report.reference(prepared.bitmap, null, src, ScaleInterpolation.BICUBIC))
                prepared.bitmap.recycle()
                assertEquals(paper, ref.getPixel(1, 400))
                assertEquals(dark, src.getPixel(1, 400))
                ref.recycle()
            }
            val stats = verifyMasks(src, borderOnly, zone)
            assertTrue("regular border recall was ${stats.first}", stats.first >= 0.98)
            assertEquals(0, stats.second)
            src.recycle()
        }
    }

    @Test fun singleSideIrregularRunAndFourDarkCorners() {
        val w = 800
        val h = 1000
        val left: (Int, Int) -> Boolean = { x, y -> y in 55..942 && x < 10 + (y / 15 % 7) }
        val corners: (Int, Int) -> Boolean = { x, y ->
            hypot(minOf(x, w - 1 - x).toDouble(), minOf(y, h - 1 - y).toDouble()) <= 58.0
        }
        val irregular = page(w, h) { x, y -> if (left(x, y)) dark else paper }
        val cornerPage = page(w, h) { x, y -> if (corners(x, y)) dark else paper }
        try {
            val one = cleanDocumentEdges(irregular, irregular, borderOnly)
            assertEquals(listOf("left"), one.report.sides.filter { it.acceptedContact > 0 }.map { it.side })
            one.bitmap.recycle()
            val sideStats = verifyMasks(irregular, borderOnly, left)
            assertTrue("irregular border recall was ${sideStats.first}", sideStats.first >= 0.95)
            assertEquals(0, sideStats.second)
            val cornerStats = verifyMasks(cornerPage, borderOnly.copy(searchPercent = 5.0), corners)
            assertTrue("corner recall was ${cornerStats.first}", cornerStats.first >= 0.20)
            assertEquals(0, cornerStats.second)
            withResult(cornerPage, borderOnly.copy(searchPercent = 5.0)) { edge, _ ->
                for ((x, y) in listOf(32 to 32, w - 33 to 32, 32 to h - 33, w - 33 to h - 33)) {
                    assertEquals(paper, edge.bitmap.getPixel(x, y))
                }
            }
        } finally {
            irregular.recycle()
            cornerPage.recycle()
        }
    }

    @Test fun attachedContentAndEdgeStrokesStayAtTheSameCoordinates() {
        val w = 800
        val h = 900
        fun ink(x: Int, y: Int): Int? = when {
            x in 399..401 && y < 26 -> dark // attached serif/vertical stroke
            x == 401 && y in 26..32 -> dark // attached outside the search band
            x in 520..539 && y in 2..3 -> Color.rgb(165, 24, 32)
            x in 550..568 && y in 3..4 -> Color.rgb(22, 57, 170)
            x in 30..38 && y in 15..25 && (x % 3 == 0 || y % 4 == 0) -> dark
            x == 0 && y in 210..550 -> dark // one-pixel edge rule
            y == 549 && x < 110 -> dark // geometry stroke touches the left edge
            y == h - 1 && x in 100..720 -> dark // table rule on edge
            else -> null
        }
        val src = page(w, h) { x, y -> ink(x, y) ?: if (y < 11) dark else paper }
        try {
            val options = borderOnly.copy(strength = BorderCleanupStrength.STRONG)
            val (recall, collateral) = verifyMasks(src, options) { x, y -> y < 11 && ink(x, y) == null }
            assertTrue("border recall was $recall", recall >= 0.90)
            assertEquals(0, collateral)
            withResult(src, options.copy(protectStrokes = false, protectColor = false)) { result, masks ->
                assertEquals(dark, result.bitmap.getPixel(400, 4))
                assertEquals(Color.rgb(165, 24, 32), result.bitmap.getPixel(526, 2))
                assertEquals(Color.rgb(22, 57, 170), result.bitmap.getPixel(561, 3))
                assertEquals(dark, result.bitmap.getPixel(0, 300))
                assertEquals(dark, result.bitmap.getPixel(5, 549))
                assertEquals(dark, result.bitmap.getPixel(155, h - 1))
                assertEquals(-1, masks.getValue(BorderImage.PROTECTED).getPixel(400, 4))
            }
        } finally { src.recycle() }
    }

    @Test fun gradientRaisesBackgroundAndPreservesTinyInkAndRgb() {
        val src = page(800, 900) { x, y ->
            when {
                x in 200..250 && (y == 3 || y == 8) -> gray(if (y == 3) 43 else 82)
                x in 300..350 && y == 5 -> Color.rgb(178, 20, 44)
                y < 17 -> gray(158 + y * 5)
                else -> paper
            }
        }
        try {
            withResult(src, BorderCleanupOptions(removeBorder = false)) { result, images ->
                assertTrue(result.report.shadowPixels > 0)
                assertNull(result.report.shadowSkip)
                assertNull(images[BorderImage.CANDIDATE])
                assertEquals(src.getPixel(225, 3), result.bitmap.getPixel(225, 3))
                assertEquals(src.getPixel(225, 8), result.bitmap.getPixel(225, 8))
                assertEquals(src.getPixel(314, 5), result.bitmap.getPixel(314, 5))
                assertTrue(Color.red(result.bitmap.getPixel(400, 4)) - Color.red(src.getPixel(400, 4)) >= 25)
                val rawContrast = Color.red(src.getPixel(199, 8)) - Color.red(src.getPixel(200, 8))
                val correctedContrast = Color.red(result.bitmap.getPixel(199, 8)) - Color.red(result.bitmap.getPixel(200, 8))
                assertTrue(correctedContrast >= rawContrast)
                assertTrue(Color.red(images.getValue(BorderImage.GAIN).getPixel(400, 4)) > 0)
                assertEquals(Color.BLACK, images.getValue(BorderImage.GAIN).getPixel(225, 3))
                assertTrue(result.bitmap.sameAs(images.getValue(BorderImage.SHADOW)))
                assertEquals(src.getPixel(400, 19), result.bitmap.getPixel(400, 19))
            }
        } finally { src.recycle() }
    }

    @Test fun whiteDarkInvertedTinyAndDisabledCasesArePixelIdentical() {
        val samples = listOf(
            page(180, 210) { _, _ -> Color.WHITE },
            page(180, 210) { _, _ -> Color.BLACK },
            page(180, 210) { x, y -> if (x in 45..119 && y in 83..97) Color.WHITE else gray(35) },
            page(180, 210) { x, y -> if (x in 45..119 && y in 83..97) Color.BLACK else Color.WHITE },
            page(7, 9) { x, _ -> if (x == 0) dark else paper }
        )
        try {
            samples.forEach { src ->
                withResult(src, BorderCleanupOptions()) { result, images ->
                    assertSame(src, result.bitmap)
                    assertEquals(0, result.report.removed)
                    assertEquals(0, result.report.shadowPixels)
                    if (BorderImage.REMOVED in images) {
                        assertEquals(Color.BLACK, images.getValue(BorderImage.REMOVED).getPixel(0, 0))
                    }
                }
            }
            withResult(samples.first(), BorderCleanupOptions(removeBorder = false, compensateShadow = false)) { result, images ->
                assertSame(samples.first(), result.bitmap)
                assertTrue(images.isEmpty())
                assertEquals("disabled", result.report.borderSkip)
            }
        } finally { samples.forEach { it.recycle() } }
    }

    @Test fun cancellationDuringApplicationReleasesTheRunAndNextImageIsIndependent() {
        val src = page(800, 1000) { x, _ -> if (x < 12) dark else paper }
        val white = page(240, 360) { _, _ -> paper }
        try {
            var remaining = Int.MAX_VALUE
            assertThrows(CancellationException::class.java) {
                cleanDocumentEdges(src, src, borderOnly, cancelled = { --remaining == 0 },
                    progress = { if (it.contains("高置信度")) remaining = 50 })
            }
            assertFalse(src.isRecycled)
            val retry = cleanDocumentEdges(src, src, borderOnly)
            assertEquals(12000, retry.report.removed)
            retry.bitmap.recycle()
            val next = cleanDocumentEdges(white, white, borderOnly)
            assertEquals(0, next.report.candidates)
            assertSame(white, next.bitmap)
        } finally {
            src.recycle()
            white.recycle()
        }
    }

    @Test fun reportTimeAndNativeHeapForRepeatedTwelveMegapixelRuns() {
        val src = page(3000, 4000) { x, y ->
            if (x < 40) dark else if (y < 60) gray(162 + y * 82 / 60) else paper
        }
        try {
            repeat(3) { round ->
                val baseline = Debug.getNativeHeapAllocatedSize()
                val result = cleanDocumentEdges(src, src, BorderCleanupOptions())
                assertEquals(3000 to 4000, result.bitmap.width to result.bitmap.height)
                assertTrue(result.report.removed > 150_000)
                assertTrue(result.report.shadowPixels > 100_000)
                result.bitmap.recycle()
                val end = Debug.getNativeHeapAllocatedSize()
                val msg = "3000×4000 round ${round + 1}: ${result.report.processingMs} ms, " +
                    "sampled native delta=${result.report.sampledNativeBytes - baseline} bytes, " +
                    "post-recycle native delta=${end - baseline} bytes"
                Log.i("LabBorderCleanup", msg)
                println(msg)
            }
        } finally { src.recycle() }
    }

    private fun verifyMasks(src: Bitmap, options: BorderCleanupOptions, expectedBorder: (Int, Int) -> Boolean): Pair<Double, Int> {
        var border = 0
        var removed = 0
        var collateral = 0
        withResult(src, options) { result, images ->
            val actual = images.getValue(BorderImage.REMOVED)
            val candidate = images.getValue(BorderImage.CANDIDATE)
            val protected = images.getValue(BorderImage.PROTECTED)
            assertEquals(src.width to src.height, result.bitmap.width to result.bitmap.height)
            assertEquals(src.width to src.height, actual.width to actual.height)
            var maskTotal = 0
            var protectionTotal = 0
            var candidateTotal = 0
            val a = IntArray(src.width)
            val b = IntArray(src.width)
            val removal = IntArray(src.width)
            val detection = IntArray(src.width)
            val protection = IntArray(src.width)
            fun read(bitmap: Bitmap, y: Int, row: IntArray) = bitmap.getPixels(row, 0, src.width, 0, y, src.width, 1)
            for (y in 0 until src.height) {
                read(src, y, a)
                read(result.bitmap, y, b)
                read(actual, y, removal)
                read(candidate, y, detection)
                read(protected, y, protection)
                for (x in 0 until src.width) {
                    val changed = a[x] != b[x]
                    if (changed != (removal[x] == Color.WHITE)) fail("Removal mask mismatch at $x,$y")
                    if (detection[x] == Color.WHITE) candidateTotal++
                    if (protection[x] == Color.WHITE) {
                        if (changed || detection[x] != Color.WHITE) fail("Protection mask mismatch at $x,$y")
                        protectionTotal++
                    }
                    if (changed) {
                        if (detection[x] != Color.WHITE) fail("Removal outside candidate at $x,$y")
                        maskTotal++
                    }
                    if (expectedBorder(x, y)) {
                        border++
                        if (changed && Color.red(b[x]) >= 225) removed++
                    } else if (changed) collateral++
                }
            }
            assertEquals(maskTotal, result.report.removed)
            assertEquals(candidateTotal, result.report.candidates)
            assertEquals(protectionTotal, result.report.protected)
        }
        return removed.toDouble() / border to collateral
    }

    private fun withResult(
        src: Bitmap, options: BorderCleanupOptions,
        block: (BorderCleanupResult, Map<BorderImage, Bitmap>) -> Unit
    ) {
        val images = mutableMapOf<BorderImage, Bitmap>()
        var result: BorderCleanupResult? = null
        try {
            result = cleanDocumentEdges(src, src, options) { kind, image ->
                images[kind] = image.copy(Bitmap.Config.ARGB_8888, false)
            }
            block(result, images)
        } finally {
            result?.bitmap?.takeIf { it !== src }?.recycle()
            images.values.forEach { it.recycle() }
        }
    }

    private fun page(w: Int, h: Int, color: (Int, Int) -> Int): Bitmap {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val row = IntArray(w)
        for (y in 0 until h) {
            for (x in 0 until w) row[x] = color(x, y)
            bitmap.setPixels(row, 0, w, 0, y, w, 1)
        }
        return bitmap
    }

    private fun gray(level: Int) = Color.rgb(level, level, level)
}
