package com.kitsunescan.restoration

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CancellationException
import kotlin.math.abs

@OptIn(ExperimentalRestorationApi::class)
@RunWith(AndroidJUnit4::class)
class EngineInternalParityTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private fun asset(name: String) = inst.context.assets.open("generated/$name")
    private fun bitmap(name: String) = asset(name).use { requireNotNull(BitmapFactory.decodeStream(it)) }
    private fun file(name: String) = File(inst.targetContext.cacheDir, name).apply {
        asset(name).use { src -> outputStream().use { src.copyTo(it) } }
    }

    private fun assertPixels(expected: Bitmap, actual: Bitmap, tolerance: Int) {
        assertEquals(expected.width, actual.width)
        assertEquals(expected.height, actual.height)
        val a = IntArray(expected.width * expected.height)
        val b = IntArray(a.size)
        expected.getPixels(a, 0, expected.width, 0, 0, expected.width, expected.height)
        actual.getPixels(b, 0, actual.width, 0, 0, actual.width, actual.height)
        var max = 0
        for (i in a.indices) for (shift in listOf(0, 8, 16)) {
            max = maxOf(max, abs(((a[i] shr shift) and 255) - ((b[i] shr shift) and 255)))
        }
        assertTrue("maximum RGB delta=$max, allowed=$tolerance", max <= tolerance)
    }

    @Test
    fun realNativeRuntimeAndPcTilingParity() {
        for (tile in listOf(256, 512)) {
            val model = file("strnet2-$tile.onnx")
            try {
                val source = bitmap("$tile-source.png")
                val updates = mutableListOf<Int>()
                val result = Engine.run(model, source, tile, 101, 10, 2, { false }) { done, total ->
                    assertEquals(Tiles.count(source.width, source.height, tile), total)
                    updates.add(done)
                }
                assertEquals((1..Tiles.count(source.width, source.height, tile)).toList(), updates)
                assertTrue(result.log.contains("CPUExecutionProvider"))
                assertTrue(result.log.contains("ORT.run"))
                val expectedBinary = bitmap("$tile-pre.png")
                assertPixels(expectedBinary, checkNotNull(result.preprocessed), 0)
                assertEquals(255, result.whiteBackground)
                val reference = checkNotNull(result.binaryReference)
                assertEquals(expectedBinary.width, reference.width)
                assertEquals(expectedBinary.height, reference.height)
                for (y in 0 until reference.height) for (x in 0 until reference.width) {
                    assertEquals(expectedBinary.getPixel(x, y) == android.graphics.Color.BLACK, reference.isBlack(x, y))
                }
                expectedBinary.recycle()
                assertPixels(bitmap("$tile-result.png"), result.result, 1)
                assertPixels(bitmap("$tile-score.png"), checkNotNull(result.score), 1)
                try {
                    Engine.run(model, source, tile, 101, 10, 2, { true }) { _, _ -> }
                    fail("Cancellation must throw")
                } catch (_: CancellationException) {}
                try {
                    Engine.run(model, source, if (tile == 256) 512 else 256, 101, 10, 2, { false }) { _, _ -> }
                    fail("Model shape mismatch must throw")
                } catch (_: IllegalArgumentException) {}
            } finally {
                model.delete()
            }
        }
    }

    @Test
    fun profileParserRejectsSilentFallback() {
        val trace = File(inst.targetContext.cacheDir, "trace-test.json")
        try {
            trace.writeText(
                """[
              {"cat":"Node","name":"conv_kernel_time","dur":1500,"args":{"provider":"CPUExecutionProvider"}},
              {"cat":"Node","name":"fused_kernel_time","dur":2000,"args":{"provider":"QNNExecutionProvider"}},
              {"cat":"Node","name":"fused_fence_before","dur":5,"args":{"provider":"QNNExecutionProvider"}},
              {"cat":"Session","name":"model_run","dur":9999,"args":{}}
            ]"""
            )
            val r = ProviderTrace.read(trace)
            assertEquals(ProviderStats(1, 1500L), r.providers["CPUExecutionProvider"])
            assertEquals(ProviderStats(1, 2000L), r.providers["QNNExecutionProvider"])
            r.requireBackend(Backend.GPU, false)
            try {
                r.requireBackend(Backend.GPU, true)
                fail("Strict mode must reject CPU fallback")
            } catch (_: BackendVerificationException) {}
            try {
                r.requireBackend(Backend.XNNPACK, false)
                fail("Missing target EP must fail")
            } catch (_: BackendVerificationException) {}
        } finally {
            trace.delete()
        }
    }

    @Test
    fun nativeAndClassicWholePageMatchExactly() {
        for (tile in listOf(256, 512)) {
            val model = file("strnet2-$tile.onnx")
            try {
                val source = bitmap("$tile-source.png")
                val classic = Engine.run(model, source, tile, 101, 10, 2, { false }, blendMode = BlendMode.CLASSIC, sampleEvery = 1) { _, _ -> }
                val bulk = Engine.run(model, source, tile, 101, 10, 2, { false }, blendMode = BlendMode.BULK) { _, _ -> }
                val native = Engine.run(model, source, tile, 101, 10, 2, { false }, blendMode = BlendMode.NATIVE) { _, _ -> }
                for (actual in listOf(bulk, native)) {
                    assertPixels(classic.result, actual.result, 0)
                    assertPixels(checkNotNull(classic.score), checkNotNull(actual.score), 0)
                }
            } finally {
                model.delete()
            }
        }
    }

    @Test
    fun nativeAccumulationMatchesKotlinExactly() {
        val tile = 256
        val rows = Tiles.step(tile) + 2 * Tiles.MARGIN
        val w = 177
        val h = 165
        val weights = FloatArray(rows) { Tiles.weight(it, Tiles.step(tile)) }
        val random = kotlin.random.Random(887)
        val rgb = FloatArray(3 * tile * tile) { random.nextFloat() * 1.2f - 0.1f }
        val score = FloatArray(rgb.size) { random.nextFloat() * 1.2f - 0.1f }
        val a = FloatArray(w * rows * 5)
        val b = FloatArray(a.size)
        for (x in listOf(0, 128)) {
            TileBlend.accumulate(a, rgb, score, weights, w, h, x, 0, tile)
            NativeBlend.accumulate(b, rgb, score, weights, w, h, x, 0, tile)
        }
        assertArrayEquals(a, b, 0f)
    }

    @Test
    fun sessionReuseMatchesColdAndInvalidatesOnSettingsChange() {
        val tile = 256
        val model = file("strnet2-$tile.onnx")
        val cache = SessionCache()
        try {
            val source = bitmap("$tile-source.png")
            fun run(
                threads: Int = 2,
                identity: String = "fixture",
                progress: (Int, Int) -> Unit = { _, _ -> },
                cancel: () -> Boolean = { false }
            ) =
                Engine.run(
                    model,
                    source,
                    tile,
                    101,
                    10,
                    threads,
                    cancel,
                    sessionCache = cache,
                    modelIdentity = identity,
                    progress = progress
                )
            val cold = run()
            assertTrue(cold.log, cold.log.contains("Session: 新建"))
            assertTrue(cache.hasVerifiedSession)
            val warm = run()
            assertTrue(warm.log, warm.log.contains("Session: 复用"))
            assertTrue(warm.log, warm.log.contains("复用 Session 的首次已验证 EP"))
            assertPixels(cold.result, warm.result, 0)
            assertPixels(checkNotNull(cold.score), checkNotNull(warm.score), 0)
            val changedThreads = run(1)
            assertTrue(changedThreads.log, changedThreads.log.contains("Session: 新建"))
            val changedIdentity = run(1, "fixture-new")
            assertTrue(changedIdentity.log, changedIdentity.log.contains("Session: 新建"))
            var completedTiles = 0
            try {
                run(1, "fixture-new", progress = { done, _ -> completedTiles = done }) {
                    completedTiles > 0
                }
                fail("Must cancel after entering inference")
            } catch (_: CancellationException) {}
            assertEquals(1, completedTiles)
            assertFalse(cache.hasVerifiedSession)
            assertTrue(run(1, "fixture-new").log.contains("Session: 新建"))
            cache.close()
            assertFalse(cache.hasVerifiedSession)
        } finally {
            cache.close()
            model.delete()
        }
    }
}
