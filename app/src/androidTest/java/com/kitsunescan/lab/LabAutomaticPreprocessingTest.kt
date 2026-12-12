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
    fun deepGrayShadowKeepsTheExistingHeatmapAndAddsExclusionDiagnosticsToTheZip() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
        val oldConfig = preferences.getString("labConfigV1", null)
        val input = File.createTempFile("analysis-shadow", ".png", context.cacheDir)
        val output = File.createTempFile("analysis-shadow", ".zip", context.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(320, 384, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.rgb(250, 250, 250))
                Canvas(bitmap).drawRect(0f, 0f, 80f, 384f, Paint().apply { color = Color.rgb(90, 90, 90) })
                input.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                await(scenario) { !it.busy }
                scenario.onActivity {
                    it.lab.resetOptions()
                    it.lab.updateConfig { config -> config.copy(preprocessing = LabPreprocessing.AUTO) }
                    it.lab.selectImage(Uri.fromFile(input))
                }
                await(scenario) { !it.busy && !it.analyzingImage }
                scenario.onActivity { it.lab.preprocess() }
                await(scenario) { !it.busy }
                scenario.onActivity {
                    assertTrue(it.lab.status, it.lab.preprocessingOnly)
                    it.lab.saveZip(Uri.fromFile(output))
                }
                await(scenario) { !it.busy }
            }
            ZipFile(output).use { archive ->
                val metadata = JSONObject(archive.getInputStream(archive.getEntry("metadata.json")).bufferedReader().use { it.readText() })
                val analysis = metadata.getJSONObject("image_state_analysis")
                assertEquals(ImageStateAnalyzer.VERSION, analysis.getInt("algorithm_version"))
                assertEquals("UNCERTAIN", analysis.getString("state"))
                assertEquals("POSSIBLE_SHADOW", analysis.getJSONArray("reason_codes").getString(0))
                assertEquals("NONE", analysis.getString("effective_preprocessing"))
                assertEquals(16, analysis.getJSONObject("metrics").getInt("shadow_candidate_tiles"))
                assertEquals(16, analysis.getJSONObject("metrics").getInt("largest_shadow_region_tiles"))
                assertTrue(analysis.getJSONArray("background_tile_luma").isNull(0))
                assertEquals(250, analysis.getJSONArray("background_tile_luma").getInt(2))
                assertEquals("LOW_LUMA", analysis.getJSONArray("background_tile_exclusions").getString(0))
                assertTrue(analysis.getJSONArray("background_tile_exclusions").isNull(2))
                val heatmap = archive.getInputStream(archive.getEntry("input_background_analysis.png")).use {
                    checkNotNull(BitmapFactory.decodeStream(it))
                }
                try {
                    assertEquals(Color.MAGENTA, heatmap.getPixel(0, 0))
                    assertEquals(Color.rgb(250, 250, 250), heatmap.getPixel(32, 0))
                } finally {
                    heatmap.recycle()
                }
            }
        } finally {
            preferences.edit().putString("labConfigV1", oldConfig).commit()
            input.delete()
            output.delete()
        }
    }

    @Test
    fun edgeSettingsInvalidateTheGaussianPreviewAndReachTheExportedModelInput() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
        val oldConfig = preferences.getString("labConfigV1", null)
        val source = File.createTempFile("edge-input", ".png", context.cacheDir)
        val zip = File.createTempFile("edge-output", ".zip", context.cacheDir)
        try {
            val image = Bitmap.createBitmap(320, 384, Bitmap.Config.ARGB_8888)
            try {
                image.eraseColor(Color.WHITE)
                val canvas = Canvas(image)
                val paint = Paint()
                for (y in 0..6) {
                    val shade = 158 + y * 14
                    paint.color = Color.rgb(shade, shade, shade)
                    canvas.drawRect(0f, y.toFloat(), 320f, y + 1f, paint)
                }
                paint.color = Color.BLACK
                canvas.drawRect(0f, 30f, 5f, 384f, paint)
                canvas.drawRect(15f, 75f, 16f, 200f, paint)
                source.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { image.recycle() }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                await(scenario) { !it.busy }
                scenario.onActivity {
                    it.lab.resetOptions()
                    it.lab.selectImage(Uri.fromFile(source))
                }
                await(scenario) { !it.busy && !it.analyzingImage }
                for (enabled in listOf(false, true)) {
                    scenario.onActivity { a ->
                        val lab = a.lab
                        lab.updateConfig { c ->
                            c.copy(border = c.border.copy(removeBorder = enabled, compensateShadow = enabled))
                        }
                        assertFalse(lab.hasResult)
                        lab.preprocess()
                    }
                    await(scenario) { !it.busy }
                    scenario.onActivity {
                        assertTrue(it.lab.status, it.lab.preprocessingOnly && it.lab.canExport)
                        it.lab.saveZip(Uri.fromFile(zip))
                    }
                    await(scenario) { !it.busy }
                    ZipFile(zip).use { archive ->
                        val metadata = JSONObject(archive.getInputStream(archive.getEntry("metadata.json"))
                            .bufferedReader().use { it.readText() })
                        val model = archive.getInputStream(archive.getEntry("preprocessed.png")).use {
                            checkNotNull(BitmapFactory.decodeStream(it))
                        }
                        try {
                            assertTrue(metadata.getBoolean("binarization_enabled"))
                            assertEquals(320 to 384, model.width to model.height)
                            assertEquals(if (enabled) Color.WHITE else Color.BLACK, model.getPixel(2, 100))
                            assertEquals(Color.BLACK, model.getPixel(15, 100))
                            assertEquals(enabled, archive.getEntry("border_cleanup_mask.png") != null)
                            assertEquals(enabled, archive.getEntry("edge_shadow_gain_map.png") != null)
                            assertEquals(enabled, archive.getEntry("background_estimation.png") != null)
                            assertEquals(enabled, archive.getEntry("edge_shadow_compensated.png") != null)
                            if (enabled) {
                                val stages = metadata.getJSONArray("preprocessing_stages").toString()
                                assertTrue(stages.indexOf("edge_shadow_compensation") < stages.indexOf("gaussian_adaptive_threshold"))
                            }
                        } finally { model.recycle() }
                    }
                }
            }
        } finally {
            preferences.edit().putString("labConfigV1", oldConfig).commit()
            source.delete()
            zip.delete()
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
                assertEquals(ImageState.UNCERTAIN, analysis.state)
                assertEquals(listOf(AnalysisReason.POSSIBLE_SHADOW), analysis.reasons)
                assertEquals(LabPreprocessing.NONE, analysis.recommended)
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
