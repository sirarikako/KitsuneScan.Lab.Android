@file:OptIn(com.kitsunescan.restoration.ExperimentalRestorationApi::class)

package com.kitsunescan.lab

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kitsunescan.lab.tools.DiagnosticPng
import com.kitsunescan.restoration.BorderCleanupOptions
import com.kitsunescan.restoration.BorderImage
import com.kitsunescan.restoration.ExperimentalImagePreprocessing
import com.kitsunescan.restoration.PaperBoundaryOptions
import com.kitsunescan.restoration.cleanDocumentEdges
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

@RunWith(AndroidJUnit4::class)
class LabBorderDiagnosticTest {
    @Test fun warmEnhancementAndDeferredContourDiagnosticsShareTheSameGrid() {
        val cacheDir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val w = 1147
        val h = 1554
        val rawPaper = Color.rgb(212, 177, 150)
        val dark = Color.rgb(30, 25, 22)
        val ink = Color.rgb(27, 48, 164)
        val original = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val row = IntArray(w)
        for (y in 0 until h) {
            for (x in 0 until w) row[x] = when {
                y >= h - 12 && x in 45..w - 45 -> dark
                x < 8 && y in 95..h - 95 -> dark
                x >= w - 7 && y in 95..h - 95 -> dark
                y == h - 17 && x in 80..260 -> ink
                else -> rawPaper
            }
            original.setPixels(row, 0, w, 0, y, w, 1)
        }
        val settings = BorderCleanupOptions(boundary = PaperBoundaryOptions(enabled = false))
        val enhanced = ExperimentalImagePreprocessing.enhanceColor(original)
        val snapshot = BorderDiagnostics()
        val before = DiagnosticPng.capture(cacheDir, enhanced)
        try {
            val preview: (Bitmap) -> Bitmap = { bitmap ->
                Bitmap.createScaledBitmap(bitmap, 640, 867, true)
            }
            val eagerStart = SystemClock.elapsedRealtime()
            val eager = cleanDocumentEdges(original, enhanced, settings) { kind, image ->
                if (kind != BorderImage.BEFORE) DiagnosticPng.capture(cacheDir, image).close()
                if (kind == BorderImage.BEFORE || kind == BorderImage.AFTER ||
                    kind == BorderImage.CANDIDATE || kind == BorderImage.REMOVED) preview(image).recycle()
            }
            val eagerElapsed = SystemClock.elapsedRealtime() - eagerStart
            try {
                val start = SystemClock.elapsedRealtime()
                val run = checkNotNull(snapshot.run(original, enhanced, settings, cacheDir, true,
                    { false }, {}, preview, beforePng = before))
                val elapsed = SystemClock.elapsedRealtime() - start
                try {
                    assertEquals("paired_enhanced_white", run.report.borderPaperSource)
                    assertEquals("unreliable_original_shadow_paper", run.report.shadowSkip)
                    assertTrue(run.report.removed > 19_000)
                    assertSame(before, snapshot.files[BorderImage.BEFORE])
                    assertNotNull(snapshot.previews[BorderImage.CANDIDATE])
                    assertNotNull(snapshot.previews[BorderImage.REMOVED])
                    val exportStart = SystemClock.elapsedRealtime()
                    val pngs = snapshot.files.mapValues { (_, image) ->
                        ByteArrayOutputStream().use { bytes -> image.writeTo(bytes); bytes.toByteArray() }
                    }
                    val exportElapsed = SystemClock.elapsedRealtime() - exportStart
                    val removal = pngs.getValue(BorderImage.REMOVED).decode()
                    val outline = pngs.getValue(BorderImage.PROFILE_OVERLAY).decode()
                    try {
                        assertEquals(w to h, removal.width to removal.height)
                        assertEquals(w to h, outline.width to outline.height)
                        assertEquals(Color.WHITE, removal.getPixel(4, 200))
                        assertEquals(Color.BLACK, removal.getPixel(100, h - 17))
                        assertTrue(eager.bitmap.sameAs(run.bitmap))
                        assertEquals(eager.report.removed, run.report.removed)
                    } finally { removal.recycle(); outline.recycle() }
                    Log.i("LabBorderV2Capture", "1147x1554 eager_total=${eagerElapsed}ms eager_capture=${eager.report.diagnosticsMs}ms " +
                        "deferred_total=${elapsed}ms deferred_capture=${run.report.diagnosticsMs}ms export_images=${exportElapsed}ms")
                } finally { if (run.bitmap !== enhanced) run.bitmap.recycle() }
            } finally {
                if (eager.bitmap !== enhanced) eager.bitmap.recycle()
            }
        } finally {
            snapshot.discard()
            before.close()
            enhanced.recycle()
            original.recycle()
        }
    }

    private fun ByteArray.decode() = checkNotNull(BitmapFactory.decodeByteArray(this, 0, size))
}
