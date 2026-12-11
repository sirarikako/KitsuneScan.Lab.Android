@file:OptIn(com.kitsunescan.restoration.ExperimentalRestorationApi::class)

package com.kitsunescan.lab

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LabAnalysisCancellationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun cancellingPreprocessingWithAnalysisInFlightAllowsImmediateRetryAndUsesTheCache() {
        AnalysisGate().use { gate ->
            withPage { scenario, source ->
                select(scenario, source, gate)
                gate.awaitEntered()
                queueAndCancel(scenario, LabViewModel::preprocess)
                gate.release()
                await(scenario) { it.editable }
                scenario.onActivity {
                    val vm = it.lab
                    assertEquals("预处理已取消", vm.status)
                    assertEquals(ImageState.RAW_LIKE, vm.imageAnalysis?.state)
                    assertEquals(2f, vm.zoom, 0f)
                    assertEquals(0.4f, vm.centerX, 0f)
                    assertEquals(0.6f, vm.centerY, 0f)
                    assertEquals(LabPreprocessing.NONE, vm.config.preprocessing)
                    assertTrue(vm.config.colorEnabled)
                    vm.preprocess()
                    vm.cancel()
                }
                await(scenario) { it.editable }
                scenario.onActivity { it.lab.preprocess() }
                await(scenario) { it.editable }
                scenario.onActivity { assertTrue(it.lab.status, it.lab.preprocessingOnly) }
                assertEquals("Cancelled and successful runs use the same input analysis", 1, gate.calls.get())
            }
        }
    }

    @Test
    fun cancellingFullInferenceWhileAnalysisIsBlockedStillPublishesTheInputAnalysis() {
        val preferences = context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
        val models = File(context.filesDir, "models")
        assumeTrue("A clean Lab model store is required",
            !File(context.cacheDir, "strnet2.onnx").exists() &&
                models.listFiles().orEmpty().isEmpty() && !preferences.contains("modelHash"))
        val model = File.createTempFile("analysis-cancel-model", ".onnx", context.cacheDir)
        var installed: File? = null
        try {
            instrumentation.context.assets.open("generated/strnet2-256.onnx").use { input ->
                model.outputStream().use { input.copyTo(it) }
            }
            val sha = MessageDigest.getInstance("SHA-256").digest(model.readBytes()).joinToString("") { "%02x".format(it) }
            installed = File(models, "strnet2-$sha-256.onnx")
            AnalysisGate().use { gate ->
                withPage { scenario, source ->
                    scenario.onActivity {
                        it.lab.updateConfig { config -> config.copy(importTile = 256) }
                        it.lab.importModel(Uri.fromFile(model), null)
                    }
                    await(scenario) { it.editable }
                    scenario.onActivity { assertEquals(it.lab.status, 256, it.lab.loadedModelTile) }
                    select(scenario, source, gate)
                    gate.awaitEntered()
                    queueAndCancel(scenario) { vm ->
                        assertTrue(vm.canRun)
                        vm.start()
                    }
                    gate.release()
                    await(scenario) { it.editable }
                    scenario.onActivity {
                        assertFalse(it.lab.hasResult)
                        assertTrue(it.lab.status, it.lab.status.startsWith("处理结束: 已取消"))
                        assertEquals(ImageState.RAW_LIKE, it.lab.imageAnalysis?.state)
                    }
                    assertEquals(1, gate.calls.get())
                }
            }
        } finally {
            model.delete()
            installed?.delete()
            preferences.edit().remove("modelHash").remove("modelTile").commit()
        }
    }

    @Test
    fun cancelledRunCanBeFollowedByAnotherInputAndAnObsoleteSizeCannotPublish() {
        AnalysisGate().use { first ->
            AnalysisGate().use { obsolete ->
                withPage { scenario, source ->
                    val white = page(255)
                    try {
                        select(scenario, source, first)
                        first.awaitEntered()
                        queueAndCancel(scenario, LabViewModel::preprocess)
                        first.release()
                        await(scenario) { it.editable }
                        scenario.onActivity {
                            val vm = it.lab
                            assertEquals(ImageState.RAW_LIKE, vm.imageAnalysis?.state)
                            vm.inputAnalyzer = obsolete::analyze
                            vm.updateConfig { config -> config.copy(maxEdge = 1200) }
                        }
                        obsolete.awaitEntered()
                        scenario.onActivity {
                            val vm = it.lab
                            vm.updateConfig { config -> config.copy(maxEdge = 1600) }
                            vm.selectImage(Uri.fromFile(white))
                        }
                        obsolete.release()
                        assertTrue(obsolete.finished.await(15, TimeUnit.SECONDS))
                        assertTrue("The size/input change must invalidate the old worker", obsolete.cancelled)
                        await(scenario) { it.editable && !it.analyzingImage }
                        scenario.onActivity {
                            assertEquals(1600, it.lab.config.maxEdge)
                            assertEquals(ImageState.WHITE_BACKGROUND, it.lab.imageAnalysis?.state)
                        }
                        assertEquals(2, obsolete.calls.get())
                    } finally {
                        white.delete()
                    }
                }
            }
        }
    }

    @Test
    fun recreatingActivityKeepsThePendingAnalysisAndDestroyingItRetiresThatInput() {
        AnalysisGate().use { first ->
            AnalysisGate().use { destroyed ->
                withPage { scenario, source ->
                    val original = select(scenario, source, first)
                    first.awaitEntered()
                    queueAndCancel(scenario, LabViewModel::preprocess)
                    scenario.recreate()
                    scenario.onActivity {
                        assertSame(original, it.lab)
                        assertTrue(it.lab.analyzingImage)
                    }
                    first.release()
                    await(scenario) { it.editable }
                    scenario.onActivity {
                        assertEquals(ImageState.RAW_LIKE, it.lab.imageAnalysis?.state)
                        it.lab.inputAnalyzer = destroyed::analyze
                        it.lab.updateConfig { config -> config.copy(maxEdge = 1200) }
                    }
                    destroyed.awaitEntered()
                    scenario.close()
                    destroyed.release()
                    assertTrue(destroyed.finished.await(15, TimeUnit.SECONDS))
                    assertTrue("Destroyed ViewModel must retire its in-flight analysis", destroyed.cancelled)
                    instrumentation.waitForIdleSync()
                    instrumentation.runOnMainSync { assertNull(original.imageAnalysis) }
                }
            }
        }
    }

    @Test
    fun failedAnalysisLeavesManualPreprocessingAvailable() {
        withPage { scenario, source ->
            val calls = AtomicInteger()
            scenario.onActivity {
                it.lab.inputAnalyzer = { _, _ ->
                    calls.incrementAndGet()
                    error("Synthetic analysis failure")
                }
                it.lab.updateConfig { config -> config.copy(preprocessing = LabPreprocessing.GAUSSIAN_BINARY) }
                it.lab.selectImage(Uri.fromFile(source))
            }
            await(scenario) { it.editable && !it.analyzingImage }
            scenario.onActivity {
                assertTrue(it.lab.imageAnalysis?.failed == true)
                assertTrue(it.lab.canPreprocess)
                it.lab.preprocess()
            }
            await(scenario) { it.editable }
            scenario.onActivity {
                assertTrue(it.lab.status, it.lab.preprocessingOnly)
                assertEquals(LabPreprocessing.GAUSSIAN_BINARY, it.lab.config.preprocessing)
                assertTrue(it.lab.runAnalysisSummary.orEmpty().contains("实际 ${LabPreprocessing.GAUSSIAN_BINARY.label}"))
            }
            assertEquals(2, calls.get())
        }
    }

    private fun withPage(test: (ActivityScenario<MainActivity>, File) -> Unit) {
        val preferences = context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
        val config = preferences.getString("labConfigV1", null)
        val source = page(214)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                await(scenario) { it.editable }
                scenario.onActivity {
                    it.lab.resetOptions()
                    it.lab.updateConfig { options -> options.copy(preprocessing = LabPreprocessing.NONE, colorEnabled = true) }
                }
                test(scenario, source)
            }
        } finally {
            preferences.edit().putString("labConfigV1", config).commit()
            source.delete()
        }
    }

    private fun select(scenario: ActivityScenario<MainActivity>, source: File, gate: AnalysisGate): LabViewModel {
        lateinit var vm: LabViewModel
        scenario.onActivity {
            vm = it.lab
            vm.inputAnalyzer = gate::analyze
            vm.selectImage(Uri.fromFile(source))
        }
        await(scenario) { it.editable }
        return vm
    }

    private fun queueAndCancel(scenario: ActivityScenario<MainActivity>, run: (LabViewModel) -> Unit) {
        scenario.onActivity {
            val vm = it.lab
            assertTrue(vm.analyzingImage)
            assertNull(vm.imageAnalysis)
            run(vm)
            assertTrue(vm.cancellable)
            vm.updateViewport(2f, 0.4f, 0.6f)
            vm.cancel()
            assertTrue("Processing cancellation must leave input analysis active", vm.analyzingImage)
        }
    }

    private fun await(scenario: ActivityScenario<MainActivity>, ready: (LabViewModel) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        do {
            var done = false
            scenario.onActivity { done = ready(it.lab) }
            if (done) return
            SystemClock.sleep(20)
        } while (SystemClock.elapsedRealtime() < deadline)
        fail("Timed out waiting for Lab state")
    }

    private fun page(shade: Int): File {
        val file = File.createTempFile("analysis-cancel", ".png", context.cacheDir)
        val bitmap = Bitmap.createBitmap(320, 384, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.rgb(shade, shade, shade))
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            return file
        } finally {
            bitmap.recycle()
        }
    }

    private class AnalysisGate : AutoCloseable {
        val calls = AtomicInteger()
        private val entered = CountDownLatch(1)
        private val released = CountDownLatch(1)
        val finished = CountDownLatch(1)
        @Volatile var cancelled = false
            private set

        fun analyze(bitmap: Bitmap, stop: () -> Boolean): ImageStateAnalysis {
            if (calls.incrementAndGet() != 1) return analyzeBitmap(bitmap, stop)
            entered.countDown()
            try {
                check(released.await(15, TimeUnit.SECONDS)) { "Test did not release analysis" }
                return analyzeBitmap(bitmap, stop)
            } finally {
                cancelled = stop()
                finished.countDown()
            }
        }

        fun awaitEntered() = assertTrue("Analysis did not reach test gate", entered.await(15, TimeUnit.SECONDS))
        fun release() = released.countDown()
        override fun close() = release()
    }
}
