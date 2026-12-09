package com.kitsunescan.lab

import android.graphics.Bitmap
import com.kitsunescan.restoration.*
import java.io.File

/** Entry point kept for R8 release instrumentation smoke; engine internals remain obfuscated/inlined by R8. */
@OptIn(ExperimentalRestorationApi::class)
object R8SmokeHarness {
    fun verifyMinifiedEngine(modelFile: File, sha256: String, source: Bitmap, scale: Double): Bitmap {
        AndroidRestorationEngine().use { engine ->
            val model = ModelPackage("synthetic", "1", sha256, modelFile, 256)
            val out = engine.restore(
                model = model,
                source = source,
                profile = ProcessingProfile.experimental(scale = scale, scaleWindow = scale > 1.0),
                runtime = RuntimeConfig(selection = BackendSelection.AUTO, threads = 2)
            )
            check(out.bitmap.width == source.width && out.bitmap.height == source.height)
            check(out.effectiveConfig.outputWidth == source.width && out.effectiveConfig.outputHeight == source.height)
            check(out.execution.actualBackend == Backend.CPU)
            check(out.execution.fallbackOccurred)
            check(out.execution.actualProviders.containsKey("CPUExecutionProvider"))
            val colorSource = checkNotNull(source.copy(Bitmap.Config.ARGB_8888, true))
            colorSource.setPixel(5, 5, android.graphics.Color.RED)
            val retained = try { engine.restoreRecomposable(
                model, colorSource, ProcessingProfile.experimental(scale = scale),
                RuntimeConfig(threads = 2), ExperimentalRestorationOptions(
                    quality = QualityInferenceOptions(MirrorEnhancement.HORIZONTAL_FLIP,
                        ColorPreeraseOptions(enabled = true, method = InkDetection.HSV))
                )
            ) } finally { colorSource.recycle() }
            try {
                engine.releaseSession()
                val policy = QualityComposition(AiOutputMode.HYBRID, 0.5f, 0.8f,
                    AiMaskExpansionMode.HYSTERESIS_CONNECTED, 1, AiMaskExpansionTarget.BOTH,
                    residualCleanup = ResidualCleanupOptions(enabled = true),
                    noiseCleanup = NoiseCleanupOptions(enabled = true))
                val adjusted = retained.recompose(policy).output
                try {
                    check(adjusted.bitmap.width == source.width && adjusted.bitmap.height == source.height)
                    check(adjusted.execution.modelRunCount == 2 * adjusted.execution.tileCount)
                    val mask = retained.copyPreviewImage(QualityImage.ACTUAL_ERASED_MASK, policy)
                    try { check(mask.width > 0 && mask.height > 0) } finally { mask.recycle() }
                } finally { adjusted.bitmap.recycle() }
            } finally { retained.close(); retained.initialOutput.bitmap.recycle() }
            return out.bitmap
        }
    }
}
