package com.kitsunescan.restoration

import ai.onnxruntime.OrtException
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import kotlin.math.roundToInt

@OptIn(ExperimentalRestorationApi::class)
@RunWith(AndroidJUnit4::class)
class RestorationContractTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    private fun copyAssetModel(name: String, destName: String): ModelPackage {
        val path = File(inst.targetContext.cacheDir, destName)
        inst.context.assets.open("generated/$name").use { input ->
            path.outputStream().use { input.copyTo(it) }
        }
        val sha = MessageDigest.getInstance("SHA-256")
            .digest(path.readBytes())
            .joinToString("") { "%02x".format(it) }
        return ModelPackage("synthetic", "1", sha, path, 256)
    }

    private fun decodeSource(name: String): Bitmap =
        inst.context.assets.open("generated/$name").use { requireNotNull(BitmapFactory.decodeStream(it)) }

    @Test
    fun allScalesUnconditionallyRestoreExactInputGridDimensions() {
        val source = decodeSource("256-source.png")
        val model = copyAssetModel("strnet2-256.onnx", "contract-scales.onnx")
        try {
            AndroidRestorationEngine().use { engine ->
                for (scale in ProcessingProfile.SUPPORTED_SCALES) {
                    val interpolation = if (scale == 2.0) ScaleInterpolation.LANCZOS4 else ScaleInterpolation.BICUBIC
                    val profile = ProcessingProfile.experimental(
                        scale = scale,
                        interpolation = interpolation,
                        scaleWindow = scale > 1.0
                    )
                    var captured: RestorationDiagnostics? = null
                    val out = engine.restore(
                        model = model,
                        source = source,
                        profile = profile,
                        runtime = RuntimeConfig(threads = 2),
                        experimental = ExperimentalRestorationOptions(),
                        onDiagnostics = { captured = it }
                    )
                    val diag = checkNotNull(captured)
                    try {
                        val expectedInfW = (source.width * scale).roundToInt()
                        val expectedInfH = (source.height * scale).roundToInt()
                        assertEquals("scale=$scale width", source.width, out.bitmap.width)
                        assertEquals("scale=$scale height", source.height, out.bitmap.height)
                        assertEquals(source.width, out.effectiveConfig.inputWidth)
                        assertEquals(source.height, out.effectiveConfig.inputHeight)
                        assertEquals(source.width, out.effectiveConfig.outputWidth)
                        assertEquals(source.height, out.effectiveConfig.outputHeight)
                        assertEquals(expectedInfW, out.effectiveConfig.inferenceWidth)
                        assertEquals(expectedInfH, out.effectiveConfig.inferenceHeight)
                        assertEquals(expectedInfW.toDouble() / source.width, out.effectiveConfig.mapping.inferenceScaleX, 1e-10)
                        assertEquals(expectedInfH.toDouble() / source.height, out.effectiveConfig.mapping.inferenceScaleY, 1e-10)
                        assertEquals(AlignmentSemantics.INPUT_GRID_RESTORED_CONTENT_UNVERIFIED, out.alignment)

                        assertEquals(expectedInfW, diag.inferenceOriginal.width)
                        assertEquals(expectedInfH, diag.inferenceOriginal.height)
                        assertEquals(expectedInfW, diag.inferenceRaw.width)
                        assertEquals(expectedInfH, diag.inferenceRaw.height)
                        assertEquals(expectedInfW, diag.modelInput.width)
                        assertEquals(expectedInfH, diag.score.height)

                        assertNotSame(source, out.bitmap)
                        assertNotSame(source, diag.inferenceOriginal)
                        assertNotSame(out.bitmap, diag.inferenceRaw)
                    } finally {
                        diag.dispose()
                        assertFalse("Disposing diagnostics must not recycle output bitmap", out.bitmap.isRecycled)
                        assertFalse("Disposing diagnostics must not recycle caller source", source.isRecycled)
                        out.bitmap.recycle()
                    }
                }
            }
        } finally {
            model.file.delete()
            source.recycle()
        }
    }

    @Test
    fun lifecycleIdleReleaseCancellationAndReentrancyGuards() {
        val source = decodeSource("256-source.png")
        val model = copyAssetModel("strnet2-256.onnx", "contract-lifecycle.onnx")
        val engine = AndroidRestorationEngine(idleTimeoutMs = 1500)
        val runtime = RuntimeConfig(threads = 2)
        try {
            val cold = engine.restore(model, source, ProcessingProfile(), runtime) { _, _ ->
                try {
                    engine.releaseSession()
                    fail("Reentrant releaseSession must fail")
                } catch (_: IllegalStateException) {}
            }
            assertFalse(cold.execution.sessionHit)
            assertEquals("current_session_first_tile", cold.execution.verificationScope)
            assertTrue(engine.hasCachedSession())
            cold.bitmap.recycle()

            // Session reuses across different ProcessingProfile parameters when model/runtime match.
            val warm = engine.restore(model, source, ProcessingProfile(window = 51, offset = 8), runtime)
            assertTrue(warm.execution.sessionHit)
            assertEquals("cached_session_first_tile", warm.execution.verificationScope)
            warm.bitmap.recycle()

            val deadline = SystemClock.elapsedRealtime() + 5000
            while (engine.hasCachedSession() && SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(25)
            }
            assertFalse("Idle timeout must release cached session", engine.hasCachedSession())

            val afterIdle = engine.restore(model, source, ProcessingProfile(), runtime)
            assertFalse(afterIdle.execution.sessionHit)
            afterIdle.bitmap.recycle()

            engine.signal(LifecycleSignal.MEMORY_PRESSURE)
            assertFalse(engine.hasCachedSession())

            var cancelFlag = false
            try {
                engine.restore(model, source, ProcessingProfile(), runtime, cancelled = { cancelFlag }) { _, _ ->
                    cancelFlag = true
                }
                fail("Cancelled run must throw CancellationException")
            } catch (_: CancellationException) {}
            assertFalse(engine.hasCachedSession())

            val changedThreads = engine.restore(model, source, ProcessingProfile(), runtime.copy(threads = 1))
            assertFalse(changedThreads.execution.sessionHit)
            changedThreads.bitmap.recycle()

            val otherFile = File(model.file.parentFile, "contract-copy.onnx")
            try {
                model.file.copyTo(otherFile, overwrite = true)
                val switched = engine.restore(
                    model.copy(id = "other", file = otherFile),
                    source,
                    ProcessingProfile(),
                    runtime.copy(threads = 1)
                )
                assertFalse(switched.execution.sessionHit)
                switched.bitmap.recycle()
            } finally {
                otherFile.delete()
            }
            assertFalse(source.isRecycled)
        } finally {
            engine.close()
            model.file.delete()
            source.recycle()
        }
    }

    @Test
    fun autoFallbackBeforeProgressAndExplicitOrPostProgressStrictness() {
        val source = decodeSource("256-source.png")
        val model = copyAssetModel("strnet2-256.onnx", "contract-fallback.onnx")
        try {
            // 1. Real AUTO when NPU is absent in nativeLibraryDir -> falls back to CPU with explicit reason.
            AndroidRestorationEngine().use { engine ->
                val out = engine.restore(
                    model = model,
                    source = source,
                    profile = ProcessingProfile(),
                    runtime = RuntimeConfig(selection = BackendSelection.AUTO, threads = 2)
                )
                try {
                    assertEquals(BackendRequest.AUTO, out.execution.requestedBackend)
                    assertEquals(Backend.CPU, out.execution.actualBackend)
                    assertTrue(out.execution.fallbackOccurred)
                    assertNotNull(out.execution.wholeRunFallbackReason)
                    assertTrue(out.execution.actualProviders.containsKey("CPUExecutionProvider"))
                } finally {
                    out.bitmap.recycle()
                }

                // Explicit NPU when absent must fail immediately, never silently run CPU.
                try {
                    engine.restore(
                        model = model,
                        source = source,
                        profile = ProcessingProfile(),
                        runtime = RuntimeConfig(selection = BackendSelection.EXPLICIT, backend = Backend.NPU, threads = 2)
                    )
                    fail("Explicit unavailable NPU must fail")
                } catch (_: IllegalArgumentException) {}
            }

            // 2. AUTO when NPU is advertised available, fails verification before tile progress -> retries on CPU.
            AndroidRestorationEngine(
                idleTimeoutMs = 5_000,
                availableBackendsProvider = { listOf(Backend.CPU, Backend.NPU) },
                rawExecutor = RawExecutor { m, scaled, win, prof, rt, backend, diag, blend, sample, cache, cancel, prog ->
                    if (backend == Backend.NPU) {
                        throw BackendVerificationException("Simulated HTP first-tile verification failure")
                    }
                    Engine.run(m.file, scaled, m.tile, win, prof.offset, rt.threads, cancel, backend, rt.nativeLibraryDir, rt.strict, blend, sample, cache, m.sha256, diag, prog)
                }
            ).use { engine ->
                val out = engine.restore(
                    model = model,
                    source = source,
                    profile = ProcessingProfile(),
                    runtime = RuntimeConfig(selection = BackendSelection.AUTO, threads = 2)
                )
                try {
                    assertEquals(BackendRequest.AUTO, out.execution.requestedBackend)
                    assertEquals(Backend.CPU, out.execution.actualBackend)
                    assertTrue(out.execution.fallbackOccurred)
                    assertTrue(out.execution.wholeRunFallbackReason!!.contains("BackendVerificationException"))
                } finally {
                    out.bitmap.recycle()
                }

                // Explicit NPU with same failure must NOT fall back to CPU.
                try {
                    engine.restore(
                        model = model,
                        source = source,
                        profile = ProcessingProfile(),
                        runtime = RuntimeConfig(selection = BackendSelection.EXPLICIT, backend = Backend.NPU, threads = 2)
                    )
                    fail("Explicit NPU verification failure must not fall back")
                } catch (_: BackendVerificationException) {}
            }

            // 3. AUTO when NPU fails AFTER progress has already been emitted -> must NOT retry whole page.
            AndroidRestorationEngine(
                idleTimeoutMs = 5_000,
                availableBackendsProvider = { listOf(Backend.CPU, Backend.NPU) },
                rawExecutor = RawExecutor { _, _, _, _, _, backend, _, _, _, _, _, prog ->
                    if (backend == Backend.NPU) {
                        prog(1, 4)
                        throw OrtException("Simulated mid-page HTP failure")
                    }
                    throw AssertionError("Must not retry on CPU after progress was emitted")
                }
            ).use { engine ->
                try {
                    engine.restore(
                        model = model,
                        source = source,
                        profile = ProcessingProfile(),
                        runtime = RuntimeConfig(selection = BackendSelection.AUTO, threads = 2)
                    )
                    fail("Mid-page NPU failure must propagate")
                } catch (_: OrtException) {}
            }
        } finally {
            model.file.delete()
            source.recycle()
        }
    }
}
