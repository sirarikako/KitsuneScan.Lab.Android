package com.kitsunescan.lab

import android.graphics.Bitmap
import com.kitsunescan.restoration.BlendMode
import com.kitsunescan.restoration.Engine
import com.kitsunescan.restoration.InferenceScaleAdapter
import com.kitsunescan.restoration.ScaleInterpolation
import com.kitsunescan.restoration.SessionCache
import java.io.File

/** Entry point kept for R8 release instrumentation smoke; engine internals remain obfuscated/inlined by R8. */
object R8SmokeHarness {
    fun verifyMinifiedEngine(model: File, identity: String, source: Bitmap, tile: Int): Bitmap {
        SessionCache().use { cache ->
            val plan = InferenceScaleAdapter.plan(source.width, source.height, 0, 1.5)
            val scaled = InferenceScaleAdapter.resize(source, plan, ScaleInterpolation.BICUBIC)
            try {
                val cold = Engine.run(
                    model = model,
                    source = scaled,
                    tile = tile,
                    window = 153,
                    offset = 10,
                    threads = 2,
                    cancelled = { false },
                    blendMode = BlendMode.NATIVE,
                    sessionCache = cache,
                    modelIdentity = identity
                ) { _, _ -> }
                check(!cold.sessionHit && cold.log.contains("CPUExecutionProvider"))
                cold.preprocessed.recycle()
                cold.score.recycle()
                val warm = Engine.run(
                    model = model,
                    source = scaled,
                    tile = tile,
                    window = 153,
                    offset = 10,
                    threads = 2,
                    cancelled = { false },
                    blendMode = BlendMode.NATIVE,
                    sessionCache = cache,
                    modelIdentity = identity
                ) { _, _ -> }
                check(warm.sessionHit)
                cold.result.recycle()
                warm.preprocessed.recycle()
                warm.score.recycle()
                return warm.result
            } finally {
                if (scaled !== source) scaled.recycle()
            }
        }
    }
}
