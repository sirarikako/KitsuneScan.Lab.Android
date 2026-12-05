package com.kitsunescan.lab

import com.kitsunescan.restoration.AlignmentSemantics
import com.kitsunescan.restoration.AndroidRestorationEngine
import com.kitsunescan.restoration.Backend
import com.kitsunescan.restoration.BackendRequest
import com.kitsunescan.restoration.BackendSelection
import com.kitsunescan.restoration.ContentProtectionStrategy
import com.kitsunescan.restoration.EngineIdentity
import com.kitsunescan.restoration.LifecycleSignal
import com.kitsunescan.restoration.ModelCapabilities
import com.kitsunescan.restoration.ModelPackage
import com.kitsunescan.restoration.ModelValidationFailure
import com.kitsunescan.restoration.ModelValidationResult
import com.kitsunescan.restoration.OutputGrid
import com.kitsunescan.restoration.ProcessingProfile
import com.kitsunescan.restoration.RuntimeConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Intentionally does NOT opt into @ExperimentalRestorationApi.
 * Verifies the production contract consumed by KitsuneScan compiles cleanly without experimental knobs.
 */
class ProductionContractApiTest {
    @Test
    fun productionDefaultsAndIdentityAreAvailableWithoutExperimentalOptIn() {
        assertEquals("kitsunescan-android", EngineIdentity.ID)
        assertNull(EngineIdentity.pipelineVersion)
        assertTrue(EngineIdentity.EXPERIMENTAL)
        assertTrue(1 in EngineIdentity.SUPPORTED_MODEL_SCHEMAS)
        assertTrue(1 in EngineIdentity.SUPPORTED_PROFILE_SCHEMAS)
        assertTrue(1 in EngineIdentity.SUPPORTED_RUNTIME_SCHEMAS)
        assertEquals(12_000_000L, OutputGrid.MAX_INFERENCE_PIXELS)

        val profile = ProcessingProfile()
        assertEquals(1.0, profile.scale, 0.0)
        assertEquals(ContentProtectionStrategy.NONE, profile.contentProtection)

        val tempDir = Files.createTempDirectory("prod-contract-cache-").toFile()
        try {
            val runtime = RuntimeConfig(
                selection = BackendSelection.AUTO,
                backend = Backend.NPU,
                threads = 4,
                cacheDir = tempDir
            )
            assertEquals(BackendSelection.AUTO, runtime.selection)
            assertEquals(tempDir, runtime.cacheDir)
            assertEquals(BackendRequest.AUTO.name, "AUTO")
            assertEquals(AlignmentSemantics.INPUT_GRID_RESTORED_CONTENT_UNVERIFIED.name, "INPUT_GRID_RESTORED_CONTENT_UNVERIFIED")

            try {
                ModelCapabilities(supportsScoreOutput = false)
                fail("Unsupported supportsScoreOutput=false must be rejected")
            } catch (_: IllegalArgumentException) {}
            try {
                ModelCapabilities(inputColorSpace = "GRAYSCALE")
                fail("Unsupported inputColorSpace must be rejected")
            } catch (_: IllegalArgumentException) {}

            val missingFile = File(tempDir, "missing.onnx")
            val pkg = ModelPackage("strnet2", "1", "a".repeat(64), missingFile, 512, capabilities = ModelCapabilities())
            assertEquals(512, pkg.tile)

            AndroidRestorationEngine(idleTimeoutMs = 120_000L).use { engine ->
                val result = engine.validateModel(pkg)
                assertTrue(result is ModelValidationResult.Invalid)
                assertEquals(ModelValidationFailure.FILE_MISSING, (result as ModelValidationResult.Invalid).reason)
                engine.signal(LifecycleSignal.BACKGROUND_IDLE)
                engine.releaseSession()
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
