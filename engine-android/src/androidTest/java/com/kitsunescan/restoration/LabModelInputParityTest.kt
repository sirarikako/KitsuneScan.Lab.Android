package com.kitsunescan.restoration

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalRestorationApi::class)
@RunWith(AndroidJUnit4::class)
class LabModelInputParityTest {
    @Test fun sixCombinationsMatchFullModelInputAtOneX() = verifyMatrix(1.0)
    @Test fun sixCombinationsMatchFullModelInputAfterScaling() = verifyMatrix(1.5)

    @Test
    fun cancellationAndColorCoverageFailureAllowRetryWithoutRecyclingSource() {
        val source = Bitmap.createBitmap(72, 64, Bitmap.Config.ARGB_8888)
        source.eraseColor(Color.RED)
        try {
            val profile = ProcessingProfile.experimental(scale = 1.5)
            val color = ColorPreeraseOptions(enabled = true, colors = InkColors.RED, method = InkDetection.RGB)
            var checks = 0
            assertThrows(CancellationException::class.java) {
                ExperimentalImagePreprocessing.prepare(source, profile, false, color) { ++checks > 3 }
            }
            assertThrows(IllegalArgumentException::class.java) {
                ExperimentalImagePreprocessing.prepare(source, profile, false, color)
            }
            ExperimentalImagePreprocessing.prepare(source, profile, false, color.copy(enabled = false)).use {
                assertEquals(Color.RED, it.modelInput.getPixel(20, 20))
            }
            assertFalse(source.isRecycled)
        } finally { source.recycle() }
    }

    private fun verifyMatrix(scale: Double) {
        val inst = InstrumentationRegistry.getInstrumentation()
        val modelFile = File.createTempFile("lab-model-input-", ".onnx", inst.targetContext.cacheDir)
        val width = 112
        val height = 91
        val redX = 31
        val redY = 31
        val source = Bitmap.createBitmap(IntArray(width * height) { i ->
            val x = i % width
            val y = i / width
            when {
                x in 29..33 && y in 16..53 -> Color.rgb(201, 36, 39)
                y == 61 && x in 20..90 -> Color.rgb(130, 127, 111)
                else -> Color.rgb(245 - x / 6, 233 - x / 6, 216 - x / 6)
            }
        }, width, height, Bitmap.Config.ARGB_8888)
        try {
            inst.context.assets.open("generated/strnet2-256.onnx").use { sourceStream ->
                modelFile.outputStream().use { sourceStream.copyTo(it) }
            }
            val hash = MessageDigest.getInstance("SHA-256").digest(modelFile.readBytes()).joinToString("") { "%02x".format(it) }
            val model = ModelPackage("synthetic", "1", hash, modelFile, 256)
            val profile = ProcessingProfile.experimental(window = 71, offset = 12, scale = scale,
                interpolation = ScaleInterpolation.LANCZOS4, scaleWindow = true)
            val runtime = RuntimeConfig(threads = 2)
            AndroidRestorationEngine().use { engine ->
                for (mode in listOf("none", "gaussian", "enhanced")) {
                    val enhanced = if (mode == "enhanced") ExperimentalImagePreprocessing.enhanceColor(source) else null
                    val base = enhanced ?: source
                    try {
                        for (colorEnabled in listOf(false, true)) {
                            val gaussian = mode == "gaussian"
                            val color = ColorPreeraseOptions(colorEnabled, InkColors.RED, InkDetection.HSV, 60, 1)
                            val label = "$mode color=$colorEnabled scale=$scale"
                            ExperimentalImagePreprocessing.prepare(base, profile, gaussian, color).use { preview ->
                                var diagnostics: RestorationDiagnostics? = null
                                val out = engine.restore(model, base, profile, runtime,
                                    experimental = ExperimentalRestorationOptions(quality = QualityInferenceOptions(
                                        color = color, binarizationEnabled = gaussian)),
                                    onDiagnostics = { diagnostics = it })
                                try {
                                    val actual = checkNotNull(diagnostics)
                                    assertEquals(label, InferenceScaleAdapter.plan(width, height, scale).width, preview.modelInput.width)
                                    assertEquals(label, InferenceScaleAdapter.plan(width, height, scale).height, preview.modelInput.height)
                                    assertTrue(label, preview.modelInput.sameAs(actual.modelInput))
                                    assertTrue(label, preview.inferenceOriginal.sameAs(actual.inferenceOriginal))
                                    if (colorEnabled) {
                                        val mask = checkNotNull(preview.colorMask)
                                        val repaired = checkNotNull(preview.colorResult)
                                        assertTrue(label, mask.sameAs(checkNotNull(actual.colorMask)))
                                        assertTrue(label, repaired.sameAs(checkNotNull(actual.colorResult)))
                                        val x = (redX * scale).toInt()
                                        val y = (redY * scale).toInt()
                                        assertEquals(label, Color.WHITE, mask.getPixel(x, y))
                                        assertNotEquals(label, preview.inferenceOriginal.getPixel(x, y), repaired.getPixel(x, y))
                                        assertNotNull(actual.colorPreeraseMs)
                                        if (gaussian) {
                                            // At 1x on the repaired inference grid, threshold using the effective window.
                                            val referenceProfile = ProcessingProfile.experimental(
                                                window = preview.effectiveWindow, offset = profile.offset)
                                            ExperimentalImagePreprocessing.prepare(repaired, referenceProfile, true,
                                                color.copy(enabled = false)).use { afterColor ->
                                                assertTrue(label, afterColor.modelInput.sameAs(preview.modelInput))
                                            }
                                            ExperimentalImagePreprocessing.prepare(base, profile, true,
                                                color.copy(enabled = false)).use { withoutColor ->
                                                assertNotEquals(label, withoutColor.modelInput.getPixel(x, y),
                                                    preview.modelInput.getPixel(x, y))
                                            }
                                        } else {
                                            assertTrue(label, repaired.sameAs(preview.modelInput))
                                            if (enhanced != null) assertNotEquals(label, source.getPixel(10, 10), base.getPixel(10, 10))
                                        }
                                    } else {
                                        assertNull(actual.colorResult)
                                        assertNull(actual.colorMask)
                                        if (!gaussian) assertTrue(label, preview.inferenceOriginal.sameAs(preview.modelInput))
                                    }
                                } finally {
                                    diagnostics?.dispose()
                                    out.bitmap.recycle()
                                }
                            }
                        }
                    } finally { enhanced?.recycle() }
                }
            }
        } finally {
            source.recycle()
            modelFile.delete()
        }
    }
}
