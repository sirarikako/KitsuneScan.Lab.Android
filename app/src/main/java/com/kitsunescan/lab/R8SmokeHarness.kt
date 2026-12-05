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
            return out.bitmap
        }
    }
}
