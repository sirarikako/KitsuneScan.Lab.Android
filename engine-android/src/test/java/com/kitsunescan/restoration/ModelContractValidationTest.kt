package com.kitsunescan.restoration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

class ModelContractValidationTest {
    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }

    @Test
    fun modelCapabilitiesRejectsUnsupportedContractDeclarations() {
        val valid = ModelCapabilities()
        assertEquals(ModelCapabilities.SUPPORTED_INPUT_COLOR_SPACE, valid.inputColorSpace)
        assertTrue(valid.supportsScoreOutput)

        try {
            ModelCapabilities(inputChannels = 1)
            fail("Non-3-channel model must be rejected")
        } catch (_: IllegalArgumentException) {}

        try {
            ModelCapabilities(inputColorSpace = "RGB_FLOAT01")
            fail("Unsupported inputColorSpace must be rejected")
        } catch (_: IllegalArgumentException) {}

        try {
            ModelCapabilities(supportsScoreOutput = false)
            fail("Missing score output support must be rejected")
        } catch (_: IllegalArgumentException) {}
    }

    @Test
    fun runtimeConfigCacheDirMustNotBeRegularFile() {
        val tempDir = Files.createTempDirectory("runtime-cache-test-").toFile()
        val regularFile = File(tempDir, "not-a-dir").apply { writeText("x") }
        try {
            val nonExistentChild = File(tempDir, "nested-cache")
            assertEquals(nonExistentChild, RuntimeConfig(cacheDir = nonExistentChild).cacheDir)
            assertEquals(tempDir, RuntimeConfig(cacheDir = tempDir).cacheDir)
            try {
                RuntimeConfig(cacheDir = regularFile)
                fail("Regular file cacheDir must be rejected")
            } catch (_: IllegalArgumentException) {}
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun validateModelClassifiesMissingHashContractAndLoadErrors() {
        val tempDir = Files.createTempDirectory("validate-model-unit-").toFile()
        val payload = byteArrayOf(1, 2, 3, 4)
        val modelFile = File(tempDir, "candidate.onnx").apply { writeBytes(payload) }
        val goodHash = sha256(payload)
        val badHash = "0".repeat(64)
        try {
            val missing = ModelPackage("m", "1", goodHash, File(tempDir, "absent.onnx"), 256)
            val mismatched = ModelPackage("m", "1", badHash, modelFile, 256)
            val validPkg = ModelPackage("m", "1", goodHash, modelFile, 256)

            AndroidRestorationEngine(
                idleTimeoutMs = 5_000,
                availableBackendsProvider = { listOf(Backend.CPU) },
                rawExecutor = null,
                modelValidator = { _, _ -> }
            ).use { engine ->
                val missingRes = engine.validateModel(missing) as ModelValidationResult.Invalid
                assertEquals(ModelValidationFailure.FILE_MISSING, missingRes.reason)

                val mismatchRes = engine.validateModel(mismatched) as ModelValidationResult.Invalid
                assertEquals(ModelValidationFailure.SHA256_MISMATCH, mismatchRes.reason)

                val ok = engine.validateModel(validPkg) as ModelValidationResult.Valid
                assertEquals("m", ok.modelId)
                assertEquals(256, ok.tile)
                assertEquals("image", ok.inputName)
                assertEquals(setOf("restored", "mask"), ok.outputNames)
            }

            AndroidRestorationEngine(
                idleTimeoutMs = 5_000,
                availableBackendsProvider = { listOf(Backend.CPU) },
                rawExecutor = null,
                modelValidator = { _, _ -> throw IllegalArgumentException("ONNX 输入/输出不符合 STRnet2 契约") }
            ).use { engine ->
                val res = engine.validateModel(validPkg) as ModelValidationResult.Invalid
                assertEquals(ModelValidationFailure.INCOMPATIBLE_CONTRACT, res.reason)
            }

            AndroidRestorationEngine(
                idleTimeoutMs = 5_000,
                availableBackendsProvider = { listOf(Backend.CPU) },
                rawExecutor = null,
                modelValidator = { _, _ -> throw RuntimeException("corrupt protobuf") }
            ).use { engine ->
                val res = engine.validateModel(validPkg) as ModelValidationResult.Invalid
                assertEquals(ModelValidationFailure.SESSION_LOAD_FAILED, res.reason)
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
