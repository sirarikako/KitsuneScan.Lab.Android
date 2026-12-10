package com.kitsunescan.lab

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kitsunescan.lab.tools.BackendDiagnostics
import com.kitsunescan.lab.tools.DiagnosticExport
import com.kitsunescan.lab.tools.DiagnosticPng
import com.kitsunescan.restoration.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipInputStream

@OptIn(ExperimentalRestorationApi::class)
@RunWith(AndroidJUnit4::class)
class LabIntegrationSmokeTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private fun asset(name: String) = inst.context.assets.open("generated/$name")
    private fun bitmap(name: String) = asset(name).use { requireNotNull(BitmapFactory.decodeStream(it)) }

    @Test
    fun capturedStageLeavesNoNamedFileAndClosesItsDescriptor() {
        val directory = java.nio.file.Files.createTempDirectory(inst.targetContext.cacheDir.toPath(), "stage-test-").toFile()
        val source = Bitmap.createBitmap(16, 8, Bitmap.Config.ARGB_8888)
        source.eraseColor(android.graphics.Color.MAGENTA)
        try {
            val capture = DiagnosticPng.capture(directory, source)
            capture.use {
                assertTrue(directory.listFiles().orEmpty().isEmpty())
                repeat(2) {
                    val encoded = ByteArrayOutputStream()
                    capture.writeTo(encoded)
                    val decoded = checkNotNull(BitmapFactory.decodeStream(encoded.toByteArray().inputStream()))
                    try { assertTrue(source.sameAs(decoded)) } finally { decoded.recycle() }
                }
            }
            assertThrows(java.io.IOException::class.java) { capture.writeTo(ByteArrayOutputStream()) }
            source.recycle()
            assertThrows(IllegalStateException::class.java) { DiagnosticPng.capture(directory, source) }
            assertTrue(directory.listFiles().orEmpty().isEmpty())
        } finally {
            if (!source.isRecycled) source.recycle()
            directory.delete()
        }
    }

    @Test
    fun encryptedImportAndHardwareProbeWork() {
        val target = File(inst.targetContext.cacheDir, "import-test.onnx")
        try {
            target.writeText("previous")
            try {
                asset("synthetic-encrypted.zip").use { ModelFiles.importModel(it, target, 256, "wrong".toCharArray()) }
                fail("Wrong password must fail")
            } catch (_: Exception) {}
            assertEquals("previous", target.readText())
            val hash = asset("synthetic-encrypted.zip").use {
                ModelFiles.importModel(it, target, 256, "synthetic-test-password".toCharArray())
            }
            val expected = asset("strnet2-256.onnx").use { src ->
                val md = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(8192)
                while (true) {
                    val n = src.read(buffer)
                    if (n < 0) break
                    md.update(buffer, 0, n)
                }
                md.digest().joinToString("") { "%02x".format(it) }
            }
            assertEquals(expected, hash)
            assertArrayEquals(asset("strnet2-256.onnx").use { it.readBytes() }, target.readBytes())
            try {
                asset("synthetic-encrypted.zip").use { ModelFiles.importModel(it, target, 512, "synthetic-test-password".toCharArray()) }
                fail("Wrong tile must fail")
            } catch (_: Exception) {}
            assertArrayEquals(asset("strnet2-256.onnx").use { it.readBytes() }, target.readBytes())
        } finally {
            target.delete()
        }

        val probeBytes = inst.targetContext.assets.open("backend-probe.b64").bufferedReader().use {
            android.util.Base64.decode(it.readText(), android.util.Base64.DEFAULT)
        }
        val report = BackendDiagnostics.probe(
            probeBytes,
            inst.targetContext.cacheDir,
            inst.targetContext.applicationInfo.nativeLibraryDir,
            Backend.CPU,
            2
        )
        assertTrue(report, report.contains("硬件探针通过"))
        assertTrue(report, report.contains("CPUExecutionProvider"))
    }

    @Test
    fun engineRestoreAndDiagnosticExportPreserveInputResultAndInferenceDiagnostics() {
        val modelFile = File(inst.targetContext.cacheDir, "lab-smoke.onnx")
        asset("strnet2-256.onnx").use { src -> modelFile.outputStream().use { src.copyTo(it) } }
        val sha = MessageDigest.getInstance("SHA-256").digest(modelFile.readBytes()).joinToString("") { "%02x".format(it) }
        val model = ModelPackage("synthetic", "1", sha, modelFile, 256)
        val source = bitmap("256-source.png")
        try {
            AndroidRestorationEngine().use { engine ->
                // 1. Verify production-style AUTO restore across all scales (including under R8 when -Pr8Test=true).
                for (scale in ProcessingProfile.SUPPORTED_SCALES) {
                    val out = engine.restore(
                        model = model,
                        source = source,
                        profile = ProcessingProfile.experimental(scale = scale),
                        runtime = RuntimeConfig(selection = BackendSelection.AUTO, threads = 2)
                    )
                    assertEquals(source.width, out.bitmap.width)
                    assertEquals(source.height, out.bitmap.height)
                    assertEquals(Backend.CPU, out.execution.actualBackend)
                    assertTrue(out.execution.fallbackOccurred)
                    out.bitmap.recycle()
                }

                // 2. Verify Lab 2.0x diagnostic export: saved result is 1x input size; ZIP PNGs are 2x inference size + 1x base_original.png.
                var captured: RestorationDiagnostics? = null
                val out = engine.restore(
                    model = model,
                    source = source,
                    profile = ProcessingProfile.experimental(scale = 2.0, interpolation = ScaleInterpolation.LANCZOS4),
                    runtime = RuntimeConfig(threads = 2),
                    experimental = ExperimentalRestorationOptions(),
                    onDiagnostics = { captured = it }
                )
                val diag = checkNotNull(captured)
                try {
                    assertEquals(source.width, out.bitmap.width)
                    assertEquals(source.height, out.bitmap.height)
                    val params = JSONObject().put("model_sha256", sha).put("window", 101)
                    val export = DiagnosticExport(out, diag, params, "completed run", baseOriginal = source)
                    params.put("window", 51) // Mutating caller JSONObject after construction must not affect snapshot.
                    val archiveBytes = ByteArrayOutputStream()
                    export.writeTo(archiveBytes)

                    val sizes = mutableMapOf<String, Pair<Int, Int>>()
                    var metaJson: JSONObject? = null
                    var logText = ""
                    ZipInputStream(archiveBytes.toByteArray().inputStream()).use { zip ->
                        while (true) {
                            val entry = zip.nextEntry ?: break
                            val data = zip.readBytes()
                            when {
                                entry.name.endsWith(".png") -> {
                                    val img = BitmapFactory.decodeByteArray(data, 0, data.size)
                                    try {
                                        sizes[entry.name] = img.width to img.height
                                    } finally {
                                        img.recycle()
                                    }
                                }
                                entry.name == "metadata.json" -> metaJson = JSONObject(data.toString(Charsets.UTF_8))
                                entry.name == "run_log.txt" -> logText = data.toString(Charsets.UTF_8)
                            }
                            zip.closeEntry()
                        }
                    }
                    assertEquals(source.width to source.height, sizes["base_original.png"])
                    for (name in listOf("original.png", "model_input.png", "ai_raw.png", "score.png")) {
                        assertEquals(name, (source.width * 2) to (source.height * 2), sizes[name])
                    }
                    val meta = checkNotNull(metaJson)
                    assertEquals(101, meta.getInt("window"))
                    assertEquals(source.width * 2, meta.getInt("width"))
                    assertEquals(source.height * 2, meta.getInt("height"))
                    assertEquals(source.width, meta.getInt("input_width"))
                    assertEquals(source.height, meta.getInt("output_height"))
                    assertEquals("kitsunescan-android", meta.getString("engine_id"))
                    assertEquals("CPU", meta.getString("actual_backend"))
                    assertEquals("completed run", logText)
                } finally {
                    diag.dispose()
                    out.bitmap.recycle()
                }
            }
        } finally {
            source.recycle()
            modelFile.delete()
        }
    }

    @Test
    fun diagnosticExportRejectsMisalignedBitmaps() {
        val a = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        val b = Bitmap.createBitmap(2, 4, Bitmap.Config.ARGB_8888)
        try {
            val out = RestorationOutput(
                bitmap = a,
                effectiveConfig = EffectiveConfig(ProcessingProfile(), RuntimeConfig(), 256, 4, 4, 4, 4, 101),
                execution = ExecutionMetadata(BackendRequest.CPU, Backend.CPU, emptyMap(), false, null, 1, 1, 0, 0, 1, 0, 0, 1, 10, ""),
                modelId = "m",
                modelVersion = "1",
                modelSha256 = "0".repeat(64)
            )
            val badDiag = RestorationDiagnostics(a, a, b, a, 0, "")
            val export = DiagnosticExport(out, badDiag, JSONObject(), "")
            try {
                export.writeTo(ByteArrayOutputStream())
                fail("Must reject misaligned diagnostic bitmaps")
            } catch (_: IllegalArgumentException) {}
        } finally {
            a.recycle()
            b.recycle()
        }
    }
}
