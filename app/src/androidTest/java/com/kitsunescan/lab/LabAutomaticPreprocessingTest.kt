@file:OptIn(com.kitsunescan.restoration.ExperimentalRestorationApi::class)

package com.kitsunescan.lab

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.zip.ZipFile
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LabAutomaticPreprocessingTest {
    @Test
    fun importRunsAnalysisAndOnlyPreprocessUsesIndependentDecisionsAtTheSameUri() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
        val oldConfig = preferences.getString("labConfigV1", null)
        val source = File.createTempFile("auto-input", ".png", context.cacheDir)
        val zip = File.createTempFile("auto-result", ".zip", context.cacheDir)
        val other = File.createTempFile("auto-other", ".png", context.cacheDir)
        try {
            page(source, 214)
            page(other, 255)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                await(scenario) { !it.busy }
                scenario.onActivity { a ->
                    a.lab.resetOptions()
                    a.lab.selectImage(Uri.fromFile(source))
                }
                await(scenario) { it.imageAnalysis?.state == ImageState.RAW_LIKE }
                var first: ImageStateAnalysis? = null
                scenario.onActivity { a ->
                    val vm = a.lab
                    first = vm.imageAnalysis
                    assertEquals(LabPreprocessing.GAUSSIAN_BINARY, vm.config.preprocessing)
                    vm.updateConfig { it.copy(preprocessing = LabPreprocessing.AUTO, colorEnabled = true, threads = 2) }
                    assertSame(first, vm.imageAnalysis)
                    vm.preprocess()
                }
                await(scenario) { !it.busy }
                scenario.onActivity { a ->
                    val vm = a.lab
                    assertTrue(vm.status, vm.preprocessingOnly && vm.canExport)
                    assertSame(first, vm.imageAnalysis)
                    vm.saveZip(Uri.fromFile(zip))
                }
                await(scenario) { !it.busy }
                checkZip(zip, ImageState.RAW_LIKE, LabPreprocessing.COLOR_ENHANCEMENT)

                // Update the encoded file without reselecting its URI. Run-time validation must
                // resolve AUTO against these pixels even if the UI still has the previous result.
                page(source, 255)
                scenario.onActivity { a -> a.lab.preprocess() }
                await(scenario) { !it.busy }
                scenario.onActivity { a ->
                    val vm = a.lab
                    assertTrue(vm.status, vm.preprocessingOnly && vm.canExport)
                    assertEquals(ImageState.WHITE_BACKGROUND, vm.imageAnalysis?.state)
                    assertNotSame(first, vm.imageAnalysis)
                    vm.saveZip(Uri.fromFile(zip))
                }
                await(scenario) { !it.busy }
                checkZip(zip, ImageState.WHITE_BACKGROUND, LabPreprocessing.NONE)

                scenario.onActivity { a ->
                    val vm = a.lab
                    val priorPreview = vm.pair.second
                    vm.updateConfig { it.copy(enhancement = it.enhancement.copy(gamma = 1.9)) }
                    assertTrue(vm.preprocessingOnly)
                    assertSame(priorPreview, vm.pair.second)
                    vm.updateConfig { it.copy(preprocessing = LabPreprocessing.GAUSSIAN_BINARY) }
                    assertEquals(ImageState.WHITE_BACKGROUND, vm.imageAnalysis?.state)
                    vm.preprocess()
                    vm.cancel()
                }
                await(scenario) { !it.busy }
                scenario.onActivity { a ->
                    val vm = a.lab
                    assertFalse(vm.hasResult)
                    vm.updateViewport(2f, 0.4f, 0.6f)
                    vm.updateConfig { it.copy(maxEdge = 1200) }
                    vm.updateConfig { it.copy(maxEdge = 1600) }
                }
                await(scenario) { it.imageAnalysis?.state == ImageState.WHITE_BACKGROUND && !it.analyzingImage }
                scenario.onActivity { a ->
                    val vm = a.lab
                    assertEquals(LabPreprocessing.GAUSSIAN_BINARY, vm.config.preprocessing)
                    assertEquals(2f, vm.zoom, 0f)
                    assertEquals(0.4f, vm.centerX, 0f)
                    assertEquals(0.6f, vm.centerY, 0f)
                    vm.preprocess()
                }
                await(scenario) { !it.busy }
                scenario.onActivity { a -> a.lab.saveZip(Uri.fromFile(zip)) }
                await(scenario) { !it.busy }
                checkZip(zip, ImageState.WHITE_BACKGROUND, LabPreprocessing.GAUSSIAN_BINARY,
                    requested = LabPreprocessing.GAUSSIAN_BINARY)

                page(source, 212)
                scenario.onActivity { it.lab.selectImage(Uri.fromFile(source)) }
                await(scenario) { !it.busy }
                scenario.onActivity { it.lab.selectImage(Uri.fromFile(other)) }
                await(scenario) { !it.busy && !it.analyzingImage }
                scenario.onActivity { assertEquals(ImageState.WHITE_BACKGROUND, it.lab.imageAnalysis?.state) }
            }
        } finally {
            preferences.edit().putString("labConfigV1", oldConfig).commit()
            source.delete()
            zip.delete()
            other.delete()
        }
    }

    @Test
    fun jpegCompressionAndTransparentPngAreHandledOnTheBitmapPath() {
        val binary = Bitmap.createBitmap(320, 384, Bitmap.Config.ARGB_8888)
        try {
            binary.eraseColor(Color.WHITE)
            val canvas = Canvas(binary)
            val paint = Paint().apply { color = Color.BLACK }
            for (y in 18 until 368 step 48) {
                for (x in 18 until 304 step 48) {
                    canvas.drawRect(x.toFloat(), y.toFloat(), (x + 16).toFloat(), (y + 16).toFloat(), paint)
                }
            }
            val bytes = java.io.ByteArrayOutputStream().use {
                assertTrue(binary.compress(Bitmap.CompressFormat.JPEG, 75, it))
                it.toByteArray()
            }
            val jpeg = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            try {
                val analysis = analyzeBitmap(jpeg) { false }
                assertEquals(ImageState.BINARIZED, analysis.state)
                assertTrue("Unaligned glyph edges should introduce some JPEG gray pixels", analysis.metrics!!.middleGray > 0)
            } finally {
                jpeg.recycle()
            }

            binary.eraseColor(Color.TRANSPARENT)
            canvas.drawRect(40f, 40f, 125f, 150f, Paint().apply { color = Color.DKGRAY })
            val pngBytes = java.io.ByteArrayOutputStream().use {
                assertTrue(binary.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
            val png = checkNotNull(BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size))
            try {
                val analysis = analyzeBitmap(png) { false }
                assertEquals(ImageState.WHITE_BACKGROUND, analysis.state)
                assertEquals(0.0, analysis.metrics!!.nearBlack, 0.0)
                assertEquals(Color.TRANSPARENT, png.getPixel(0, 0))
            } finally { png.recycle() }
        } finally {
            binary.recycle()
        }
    }

    @Test
    fun measuresAnalysisOnTwelveMegapixelBitmap() {
        val image = Bitmap.createBitmap(3000, 4000, Bitmap.Config.ARGB_8888)
        try {
            image.eraseColor(Color.rgb(219, 218, 214))
            val javaBefore = Debug.getRuntimeStat("art.gc.bytes-allocated")?.toLongOrNull()
            val nativeBefore = Debug.getNativeHeapAllocatedSize()
            val analysis = analyzeBitmap(image) { false }
            val nativeDelta = Debug.getNativeHeapAllocatedSize() - nativeBefore
            val javaDelta = javaBefore?.let { before -> Debug.getRuntimeStat("art.gc.bytes-allocated")?.toLongOrNull()?.minus(before) }
            Log.i("LabImageAnalysis", "3000x4000: ${analysis.durationMs} ms, " +
                "ART allocated delta=$javaDelta bytes, native end delta=$nativeDelta bytes; bitmap=${image.allocationByteCount} bytes excluded")
            assertEquals(768 to 1024, analysis.width to analysis.height)
            assertEquals(ImageState.RAW_LIKE, analysis.state)
        } finally {
            image.recycle()
        }
    }

    private fun page(file: File, shade: Int) {
        val bitmap = Bitmap.createBitmap(320, 384, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.rgb(shade, shade, shade))
            val canvas = Canvas(bitmap)
            val paint = Paint().apply { color = Color.rgb(190, 20, 30) }
            canvas.drawRect(32f, 64f, 240f, 74f, paint)
            paint.color = Color.rgb(30, 44, 190)
            canvas.drawRect(32f, 264f, 240f, 274f, paint)
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }

    private fun checkZip(file: File, state: ImageState, effective: LabPreprocessing,
                         requested: LabPreprocessing = LabPreprocessing.AUTO) {
        ZipFile(file).use { archive ->
            val metadata = JSONObject(archive.getInputStream(archive.getEntry("metadata.json")).bufferedReader().use { it.readText() })
            val analysis = metadata.getJSONObject("image_state_analysis")
            assertEquals(state.name, analysis.getString("state"))
            assertEquals(requested.name, analysis.getString("requested_preprocessing"))
            assertEquals(effective.name, analysis.getString("effective_preprocessing"))
            assertEquals(effective.name, metadata.getString("preprocessing_mode"))
            assertEquals(effective == LabPreprocessing.GAUSSIAN_BINARY, metadata.getBoolean("binarization_enabled"))
            assertTrue(metadata.getBoolean("color_preerase"))
            assertNotNull(archive.getEntry("color_mask.png"))
            assertNotNull(archive.getEntry("color_result.png"))
            assertNotNull(archive.getEntry("input_background_analysis.png"))
            assertEquals(effective == LabPreprocessing.COLOR_ENHANCEMENT, archive.getEntry("base_preprocessed.png") != null)
            assertTrue(analysis.getJSONObject("metrics").getDouble("background_coverage") >= 0.5)
            assertEquals(245, analysis.getJSONObject("thresholds").getInt("near_white"))

            val final = archive.getInputStream(archive.getEntry("preprocessed.png")).use { checkNotNull(BitmapFactory.decodeStream(it)) }
            try {
                assertTrue(Color.red(final.getPixel(5, 5)) >= 245)
                val repaired = final.getPixel(100, 68)
                assertTrue("Color preerase must reach the model input", Color.red(repaired) - Color.green(repaired) < 20)
            } finally {
                final.recycle()
            }
        }
    }

    private fun await(scenario: ActivityScenario<MainActivity>, ready: (LabViewModel) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 30_000
        var status = ""
        do {
            var done = false
            scenario.onActivity {
                status = it.lab.status
                done = ready(it.lab)
            }
            if (done) return
            SystemClock.sleep(30)
        } while (SystemClock.elapsedRealtime() < deadline)
        fail("Timed out: $status")
    }
}
