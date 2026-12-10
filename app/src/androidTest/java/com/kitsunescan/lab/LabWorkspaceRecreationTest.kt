package com.kitsunescan.lab

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import androidx.test.platform.app.InstrumentationRegistry
import com.kitsunescan.restoration.Backend
import com.kitsunescan.restoration.ResidualCleanupOptions
import com.kitsunescan.restoration.NoiseCleanupOptions
import com.kitsunescan.restoration.ExperimentalRestorationApi
import java.io.File
import java.util.zip.ZipFile
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalRestorationApi::class)
@RunWith(AndroidJUnit4::class)
class LabWorkspaceRecreationTest {
    @Test
    fun activityRecreationKeepsViewModelAndConfiguration() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            var original: LabViewModel? = null
            awaitIdle(scenario)
            scenario.onActivity { activity ->
                original = activity.lab
                activity.lab.updateConfig { it.copy(window = "71", maxEdge = 1600, scaleIndex = 2) }
                activity.lab.navigate(2)
            }
            scenario.recreate()
            scenario.onActivity { activity ->
                assertSame(original, activity.lab)
                assertSame(activity.lab, ViewModelProvider(activity)[LabViewModel::class.java])
                assertEquals("71", activity.lab.config.window)
                assertEquals(1600, activity.lab.config.maxEdge)
                assertEquals(2, activity.lab.config.scaleIndex)
                assertEquals(2, activity.lab.page)
            }
        }
    }


    @Test
    fun syntheticResultAndRecompositionSurviveActivityRecreation() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        val modelDir = File(context.filesDir, "models")
        val legacy = File(context.cacheDir, "strnet2.onnx")
        val prefs = context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
        // This is a CI fixture test, not a test that may overwrite a developer's imported model.
        assumeTrue("A clean Lab model store is required", !legacy.exists() && modelDir.listFiles().orEmpty().isEmpty() && !prefs.contains("modelHash"))
        val previousConfig = prefs.getString("labConfigV1", null)
        val previousCompositionV2 = prefs.getString("labCompositionV2", null)
        val previousCompareV2 = prefs.getString("labCompareV2", null)
        val previousMode = prefs.getInt("labMode", 0)
        val previousThreshold = prefs.getInt("labThreshold", 10)
        val previousComparison = prefs.getInt("labCompare", 0)
        prefs.edit().remove("labConfigV1").remove("labMode").remove("labThreshold").remove("labCompare").remove("labCompositionV2").remove("labCompareV2").commit()
        val model = File.createTempFile("workspace-fixture-", ".onnx", context.cacheDir)
        val source = File.createTempFile("workspace-fixture-", ".png", context.cacheDir)
        val png = File.createTempFile("workspace-result-", ".png", context.cacheDir)
        val zip = File.createTempFile("workspace-result-", ".zip", context.cacheDir)
        try {
            inst.context.assets.open("generated/strnet2-256.onnx").use { input ->
                model.outputStream().use { input.copyTo(it) }
            }
            inst.context.assets.open("generated/256-source.png").use { input ->
                source.outputStream().use { input.copyTo(it) }
            }
            val hash = java.security.MessageDigest.getInstance("SHA-256").digest(model.readBytes()).joinToString("") { "%02x".format(it) }
            val installed = File(modelDir, "strnet2-$hash-256.onnx")
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                try {
                    scenario.onActivity { a ->
                        val vm = a.lab
                        vm.resetOptions()
                        vm.selectImage(Uri.fromFile(source))
                    }
                    awaitIdle(scenario)
                    scenario.onActivity { a ->
                        val vm = a.lab
                        vm.updateConfig { it.copy(preprocessing = LabPreprocessing.COLOR_ENHANCEMENT) }
                        assertTrue(vm.canPreprocess)
                        assertFalse(vm.canRun)
                        vm.preprocess()
                    }
                    awaitIdle(scenario)
                    scenario.onActivity { a ->
                        val vm = a.lab
                        assertTrue(vm.status, vm.preprocessingOnly && vm.hasResult && vm.canSave && vm.canExport)
                        assertFalse(vm.hasCache)
                        assertEquals(LabComparison.ORIGINAL_PREPROCESSED.ordinal, vm.compareIndex)
                        assertTrue(vm.pair.first != null && vm.pair.second != null)
                        vm.saveZip(Uri.fromFile(zip))
                    }
                    awaitIdle(scenario)
                    ZipFile(zip).use { archive ->
                        assertTrue(archive.getEntry("original.png") != null)
                        assertTrue(archive.getEntry("preprocessed.png") != null)
                        assertTrue(archive.getEntry("ai_raw.png") == null)
                        val metadata = org.json.JSONObject(archive.getInputStream(archive.getEntry("metadata.json")).bufferedReader().use { it.readText() })
                        assertEquals("COLOR_ENHANCEMENT", metadata.getString("preprocessing_mode"))
                        assertEquals(320, metadata.getJSONObject("color_enhancement").getInt("background_edge"))
                    }
                    scenario.onActivity { a ->
                        val vm = a.lab
                        vm.updateConfig { it.copy(preprocessing = LabPreprocessing.GAUSSIAN_BINARY, importTile = 256,
                            backendIndex = vm.backends.indexOf(Backend.CPU), threads = 2) }
                        assertFalse(vm.hasResult)
                        vm.importModel(Uri.fromFile(model), null)
                    }
                    awaitIdle(scenario)
                    scenario.onActivity { a ->
                        val vm = a.lab
                        assertEquals(vm.status, 256, vm.loadedModelTile)
                        assertTrue(installed.exists())
                        vm.updateConfig { it.copy(importTile = 512) }
                        vm.importModel(Uri.fromFile(model), null)
                    }
                    awaitIdle(scenario)
                    scenario.onActivity { a ->
                        val vm = a.lab
                        assertEquals("Failed import must retain the validated model", 256, vm.loadedModelTile)
                        assertTrue(model.readBytes().contentEquals(installed.readBytes()))
                        vm.selectImage(Uri.fromFile(source))
                    }
                    awaitIdle(scenario)
                    scenario.onActivity { a ->
                        assertTrue(a.lab.status, a.lab.canRun)
                        // The pending 512 selection must not affect the loaded 256 model.
                        assertEquals(512, a.lab.config.importTile)
                        a.lab.start()
                    }
                    awaitIdle(scenario)
                    var retained: LabViewModel? = null
                    var first: Bitmap? = null
                    var second: Bitmap? = null
                    scenario.onActivity { a ->
                        val vm = a.lab
                        assertTrue(vm.status, vm.hasCache && vm.hasResult && vm.canExport)
                        retained = vm
                        first = checkNotNull(vm.pair.first)
                        second = checkNotNull(vm.pair.second)
                        vm.updateViewport(2f, 0.6f, 0.5f)
                        vm.showFullscreen(true)
                    }
                    scenario.recreate()
                    scenario.onActivity { a ->
                        val vm = a.lab
                        assertSame(retained, vm)
                        assertSame(first, vm.pair.first)
                        assertSame(second, vm.pair.second)
                        assertTrue(vm.fullscreen)
                        assertEquals(2f, vm.zoom, 0f)
                        assertFalse(vm.editable)
                        vm.changeMode(1)
                    }
                    awaitIdle(scenario)
                    var committedPreview: Bitmap? = null
                    scenario.onActivity { a ->
                        assertTrue(a.lab.status, a.lab.canSave)
                        a.lab.showFullscreen(false)
                        a.lab.selectComparison(0)
                        committedPreview = checkNotNull(a.lab.pair.second)
                        a.lab.changeThreshold(8)
                        assertFalse(a.lab.canSave)
                        assertFalse(a.lab.canExport)
                    }
                    val dragDeadline = SystemClock.elapsedRealtime() + 15_000L
                    var dragPreview: Bitmap? = null
                    do {
                        scenario.onActivity { a ->
                            a.lab.pair.second?.takeIf { it !== committedPreview }?.let { dragPreview = it }
                        }
                        if (dragPreview != null) break
                        SystemClock.sleep(50)
                    } while (SystemClock.elapsedRealtime() < dragDeadline)
                    assertTrue("Drag preview was not published", dragPreview != null)
                    scenario.onActivity { a ->
                        val preview = checkNotNull(dragPreview)
                        assertSame(preview, a.lab.pair.second)
                        a.lab.finishThreshold()
                        // A commit must not briefly switch back to the old image.
                        assertSame(preview, a.lab.pair.second)
                        assertFalse(a.lab.canSave)
                        assertFalse(a.lab.canExport)
                    }
                    awaitIdle(scenario)
                    scenario.onActivity { a ->
                        assertTrue("Full result must replace the drag preview", a.lab.pair.second !== dragPreview)
                    }
                    // Both sides of comparison 7 are transient masks. Their reference grid
                    // must remain constant when switching from committed to drag previews.
                    var stableGrid: Pair<Int, Int>? = null
                    var oldMasks: Pair<Bitmap?, Bitmap?>? = null
                    scenario.onActivity { a ->
                        val vm = a.lab
                        vm.selectComparison(LabComparison.THRESHOLD_EXPANDED.ordinal)
                        stableGrid = checkNotNull(vm.comparisonGrid)
                        oldMasks = vm.pair
                        vm.changeThreshold(9)
                    }
                    val maskDeadline = SystemClock.elapsedRealtime() + 15_000L
                    var masksUpdated = false
                    do {
                        scenario.onActivity { a ->
                            val vm = a.lab
                            assertEquals(stableGrid, vm.comparisonGrid)
                            masksUpdated = vm.pair.first !== oldMasks?.first && vm.pair.second !== oldMasks?.second
                        }
                        if (masksUpdated) break
                        SystemClock.sleep(50)
                    } while (SystemClock.elapsedRealtime() < maskDeadline)
                    assertTrue("Both visible mask previews must update", masksUpdated)
                    scenario.onActivity { a ->
                        val vm = a.lab
                        vm.selectComparison(LabComparison.INPUT_COMPOSED.ordinal)
                        vm.changeThreshold(8)
                        vm.finishThreshold()
                    }
                    awaitIdle(scenario)
                    scenario.onActivity { a ->
                        val vm = a.lab
                        vm.changeThreshold(7)
                        vm.finishThreshold()
                        vm.cancel()
                    }
                    awaitIdle(scenario)
                    scenario.onActivity { a ->
                        val vm = a.lab
                        assertEquals("重新合成已取消", vm.status)
                        assertEquals(8, vm.thresholdStep)
                        assertTrue(vm.canSave && vm.canExport)
                        assertTrue(vm.lastReport.contains("无模型执行"))
                        vm.savePng(Uri.fromFile(png))
                    }
                    awaitIdle(scenario)
                    val saved = checkNotNull(BitmapFactory.decodeFile(png.absolutePath))
                    val original = checkNotNull(BitmapFactory.decodeFile(source.absolutePath))
                    try {
                        assertEquals(original.width, saved.width)
                        assertEquals(original.height, saved.height)
                    } finally { saved.recycle(); original.recycle() }
                    scenario.onActivity { a -> a.lab.saveZip(Uri.fromFile(zip)) }
                    awaitIdle(scenario)
                    ZipFile(zip).use { archive ->
                        assertTrue(archive.getEntry("result.png") != null)
                        assertTrue(archive.getEntry("composed_inference.png") != null)
                        assertTrue(archive.getEntry("actual_erased_mask.png") != null)
                        assertTrue(archive.getEntry("ai_replacement_mask.png") != null)
                        assertTrue(archive.getEntry("ai_hard_erase_mask.png") == null)
                        assertTrue(archive.getEntry("ai_expanded_mask.png") == null)
                        assertTrue(archive.getEntry("ai_threshold_mask.png") != null)
                        val metadata = org.json.JSONObject(archive.getInputStream(archive.getEntry("metadata.json")).bufferedReader().use { it.readText() })
                        assertEquals(0, metadata.getInt("ai_mask_dilation_radius"))
                        assertEquals(0.0, metadata.getDouble("ai_mask_dilation_approx_input_px"), 0.0)
                        assertEquals(0.0, metadata.getDouble("ai_mask_dilation_approx_input_px_y"), 0.0)
                        assertEquals(192, metadata.getInt("ink_luma_threshold"))
                        assertTrue(archive.getEntry("residual_cleanup_mask.png") == null)
                        assertTrue(archive.getEntry("noise_cleanup_mask.png") == null)
                    }
                    scenario.onActivity { a ->
                        a.lab.changeP2 { it.copy(residualCleanup = it.residualCleanup.copy(enabled = true),
                            noiseCleanup = it.noiseCleanup.copy(enabled = true)) }
                    }
                    awaitIdle(scenario)
                    scenario.onActivity { a ->
                        assertTrue(a.lab.status, a.lab.canExport)
                        a.lab.selectComparison(LabComparison.INPUT_NOISE.ordinal)
                        assertTrue(a.lab.pair.second != null)
                        a.lab.saveZip(Uri.fromFile(zip))
                    }
                    awaitIdle(scenario)
                    ZipFile(zip).use { archive ->
                        assertTrue(archive.getEntry("residual_cleanup_mask.png") != null)
                        assertTrue(archive.getEntry("noise_cleanup_mask.png") != null)
                        val metadata = org.json.JSONObject(archive.getInputStream(archive.getEntry("metadata.json")).bufferedReader().use { it.readText() })
                        assertEquals("p2-v1", metadata.getString("postprocess_algorithm_version"))
                        assertTrue(metadata.has("residual_cleanup_erased_ink_pixels"))
                        assertTrue(metadata.has("noise_cleanup_erased_ink_pixels"))
                    }
                    scenario.onActivity { a ->
                        a.lab.selectComparison(LabComparison.INPUT_COMPOSED.ordinal)
                        a.lab.changeP2 { it.copy(residualCleanup = ResidualCleanupOptions(), noiseCleanup = NoiseCleanupOptions()) }
                    }
                    awaitIdle(scenario)
                    scenario.onActivity { a ->
                        a.lab.navigate(2)
                        a.lab.clearResult(false)
                        assertEquals(2, a.lab.page)
                        assertFalse(a.lab.hasCache)
                        assertTrue(a.lab.editable)
                        a.lab.updateConfig { it.copy(preprocessing = LabPreprocessing.COLOR_ENHANCEMENT, colorEnabled = true) }
                        a.lab.start()
                    }
                    awaitIdle(scenario)
                    scenario.onActivity { a ->
                        val vm = a.lab
                        assertTrue(vm.status, vm.hasCache && vm.canExport)
                        vm.selectComparison(LabComparison.ORIGINAL_PREPROCESSED.ordinal)
                        assertTrue(vm.pair.first != null && vm.pair.second != null)
                        vm.saveZip(Uri.fromFile(zip))
                    }
                    awaitIdle(scenario)
                    ZipFile(zip).use { archive ->
                        assertTrue(archive.getEntry("base_original.png") != null)
                        val metadata = org.json.JSONObject(archive.getInputStream(archive.getEntry("metadata.json")).bufferedReader().use { it.readText() })
                        assertEquals("COLOR_ENHANCEMENT", metadata.getString("preprocessing_mode"))
                        assertFalse(metadata.getBoolean("binarization_enabled"))
                        assertFalse(metadata.getBoolean("color_preerase"))
                        assertEquals("color_enhanced_rgb_uint8_normalized_float01", metadata.getString("model_input_semantics"))
                    }
                } finally {
                    scenario.onActivity { it.lab.cancel() }
                    awaitIdle(scenario)
                }
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                awaitIdle(scenario)
                scenario.onActivity { a ->
                    assertEquals(256, a.lab.loadedModelTile)
                    assertEquals(512, a.lab.config.importTile)
                    assertEquals(1, a.lab.modeIndex)
                    assertEquals(8, a.lab.thresholdStep)
                    assertFalse(a.lab.hasCache)
                    assertTrue(installed.isFile)
                }
            }
        } finally {
            listOf(model, source, png, zip).forEach { it.delete() }
            modelDir.listFiles().orEmpty().forEach { it.delete() }
            prefs.edit().remove("modelHash").remove("modelTile").putString("labConfigV1", previousConfig)
                .putInt("labMode", previousMode).putInt("labThreshold", previousThreshold).putInt("labCompare", previousComparison)
                .putString("labCompositionV2", previousCompositionV2).putString("labCompareV2", previousCompareV2).commit()
        }
    }

    @Test
    fun imageSizeUsesExifOrientedGrid() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("oriented-", ".jpg", context.cacheDir)
        val bitmap = Bitmap.createBitmap(40, 60, Bitmap.Config.ARGB_8888)
        try {
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            android.media.ExifInterface(file.absolutePath).apply {
                setAttribute(android.media.ExifInterface.TAG_ORIENTATION,
                    android.media.ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                awaitIdle(scenario)
                scenario.onActivity { it.lab.selectImage(Uri.fromFile(file)) }
                awaitIdle(scenario)
                scenario.onActivity {
                    assertEquals(it.lab.status, 60 to 40, it.lab.sourceSize)
                    assertEquals(60, it.lab.grid?.sourceWidth)
                    assertEquals(40, it.lab.grid?.sourceHeight)
                }
            }
        } finally {
            bitmap.recycle()
            file.delete()
        }
    }

    private fun awaitIdle(scenario: ActivityScenario<MainActivity>) {
        val deadline = SystemClock.elapsedRealtime() + 90_000L
        var idle = false
        var status = ""
        do {
            scenario.onActivity { a -> idle = a.lab.available; status = a.lab.status }
            if (idle) return
            SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < deadline)
        throw AssertionError("Lab operation did not finish: " + status)
    }
}
