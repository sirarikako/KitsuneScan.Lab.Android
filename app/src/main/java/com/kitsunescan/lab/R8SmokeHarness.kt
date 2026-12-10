package com.kitsunescan.lab

import android.graphics.Bitmap
import com.kitsunescan.restoration.*
import java.io.File

/** Entry point kept for R8 release instrumentation smoke; engine internals remain obfuscated/inlined by R8. */
object R8SmokeHarness {
    fun verifyMinifiedEngine(modelFile: File, sha256: String, source: Bitmap, scale: Double): Bitmap {
        AndroidRestorationEngine().use { engine ->
            val model = ModelPackage("synthetic", "1", sha256, modelFile, 256)
            val out = engine.restore(
                model = model,
                source = source,
                profile = ProcessingProfile(scale = scale, scaleWindow = scale > 1.0),
                runtime = RuntimeConfig(selection = BackendSelection.AUTO, threads = 2)
            )
            check(out.bitmap.width == source.width && out.bitmap.height == source.height)
            check(out.effectiveConfig.outputWidth == source.width && out.effectiveConfig.outputHeight == source.height)
            check(out.execution.actualBackend == Backend.CPU)
            check(out.execution.fallbackOccurred)
            check(out.execution.actualProviders.containsKey("CPUExecutionProvider"))
            try {
                verifyFormalQuality(engine, model, source, scale)
                verifyExperimentalColor(engine, model, source, scale)
                return out.bitmap
            } catch (t: Throwable) {
                out.bitmap.recycle()
                throw t
            }
        }
    }

    private fun verifyFormalQuality(engine: AndroidRestorationEngine, model: ModelPackage, source: Bitmap, scale: Double) {
        val profile = ProcessingProfile(scale = scale)
        val runtime = RuntimeConfig(threads = 2)
        val policy = QualityComposition(AiOutputMode.HYBRID, expansionMode = AiMaskExpansionMode.HYSTERESIS_CONNECTED,
            residualCleanup = ResidualCleanupOptions(enabled = true, maxNeighborDistance = 12),
            noiseCleanup = NoiseCleanupOptions(enabled = true))
        val options = RestorationOptions(MirrorEnhancement.HORIZONTAL_FLIP, policy)
        val one = engine.restore(model, source, profile, runtime, options)
        try {
            val snapshot = engine.restoreRecomposable(model, source, profile, runtime, options)
            try {
                check(one.bitmap.sameAs(snapshot.initialOutput.bitmap))
                engine.releaseSession()
                val adjusted = snapshot.recompose(policy)
                try { check(one.bitmap.sameAs(adjusted.output.bitmap)) } finally { adjusted.output.bitmap.recycle() }
                val preview = snapshot.copyComposedPreview(policy)
                try { check(preview.width > 0 && preview.height > 0) } finally { preview.recycle() }
            } finally { snapshot.close(); snapshot.initialOutput.bitmap.recycle() }
        } finally { one.bitmap.recycle() }

        val rgb = engine.restore(model, source, profile, runtime, options = RestorationOptions(binarizationEnabled = false))
        try {
            check(rgb.bitmap.width == source.width && rgb.bitmap.height == source.height)
            check(rgb.binaryReference == null && rgb.whiteBackground == null)
            check(!rgb.effectiveConfig.binarizationEnabled)
        } finally { rgb.bitmap.recycle() }
    }

    @OptIn(ExperimentalRestorationApi::class)
    private fun verifyExperimentalColor(engine: AndroidRestorationEngine, model: ModelPackage, source: Bitmap, scale: Double) {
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
    }
}
