package com.kitsunescan.lab

import android.graphics.Bitmap
import com.kitsunescan.restoration.AiOutputMode
import com.kitsunescan.restoration.AiMaskExpansionMode
import com.kitsunescan.restoration.AiMaskExpansionTarget
import com.kitsunescan.restoration.MirrorEnhancement
import com.kitsunescan.restoration.ResidualCleanupOptions
import com.kitsunescan.restoration.NoiseCleanupOptions
import com.kitsunescan.restoration.QualityComposition
import com.kitsunescan.restoration.RestorationOptions
import com.kitsunescan.restoration.RecomposableRestoration
import com.kitsunescan.restoration.RecompositionOutput
import com.kitsunescan.restoration.RestorationOutput
import com.kitsunescan.restoration.ScaleInterpolation
import com.kitsunescan.restoration.AlignmentSemantics
import com.kitsunescan.restoration.AndroidRestorationEngine
import com.kitsunescan.restoration.Backend
import com.kitsunescan.restoration.BackendRequest
import com.kitsunescan.restoration.BackendSelection
import com.kitsunescan.restoration.ContentProtectionStrategy
import com.kitsunescan.restoration.EffectiveConfig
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
    fun qualityOptionsAvailableWithoutOptIn() {
        val defaults = ProcessingProfile()
        assertEquals(101, defaults.window)
        assertEquals(10, defaults.offset)
        assertEquals(ScaleInterpolation.BICUBIC, defaults.interpolation)
        assertTrue(!defaults.scaleWindow)
        assertEquals(listOf(1.0, 1.5, 2.0, 2.5), ProcessingProfile.SUPPORTED_SCALES)
        for (scale in ProcessingProfile.SUPPORTED_SCALES) {
            val p = ProcessingProfile(scale = scale, interpolation = ScaleInterpolation.LANCZOS4, scaleWindow = true)
            assertEquals(scale, p.scale, 0.0)
            assertEquals(ScaleInterpolation.LANCZOS4, p.interpolation)
            assertTrue(p.scaleWindow)
        }
        assertEquals(defaults, ProcessingProfile("strnet2-l2-default", 1, 1, 101, 10, ContentProtectionStrategy.NONE))
        assertEquals(listOf(AiOutputMode.FULL, AiOutputMode.MASKED, AiOutputMode.HARD_ERASE, AiOutputMode.HYBRID), AiOutputMode.entries.toList())
        assertEquals(listOf(AiMaskExpansionMode.NONE, AiMaskExpansionMode.MORPHOLOGICAL, AiMaskExpansionMode.HYSTERESIS_CONNECTED), AiMaskExpansionMode.entries.toList())
        assertEquals(listOf(AiMaskExpansionTarget.REPLACEMENT_ONLY, AiMaskExpansionTarget.HARD_ERASE_ONLY, AiMaskExpansionTarget.BOTH), AiMaskExpansionTarget.entries.toList())
        assertEquals(listOf(MirrorEnhancement.NONE, MirrorEnhancement.HORIZONTAL_FLIP), MirrorEnhancement.entries.toList())
        assertEquals(MirrorEnhancement.NONE, RestorationOptions().mirror)
        assertEquals(QualityComposition(), RestorationOptions().composition)
        assertTrue(RestorationOptions().binarizationEnabled)
        assertEquals(false, RestorationOptions(binarizationEnabled = false).binarizationEnabled)
        val effective = EffectiveConfig(defaults, RuntimeConfig(), 256, 24, 24, 24, 24, 101)
        assertTrue(effective.binarizationEnabled)
        assertEquals(false, effective.copy(binarizationEnabled = false).binarizationEnabled)
        assertEquals(12, ResidualCleanupOptions(maxNeighborDistance = 12).maxNeighborDistance)
        try {
            ResidualCleanupOptions(maxNeighborDistance = 13)
            fail("13px residual neighborhood must be rejected")
        } catch (_: IllegalArgumentException) {}
        val composition = QualityComposition(mode = AiOutputMode.HYBRID,
            expansionMode = AiMaskExpansionMode.HYSTERESIS_CONNECTED,
            expansionTarget = AiMaskExpansionTarget.BOTH, connectedMaxDistance = 12,
            residualCleanup = ResidualCleanupOptions(enabled = true, maxNeighborDistance = 12),
            noiseCleanup = NoiseCleanupOptions(enabled = true, maxNeighborDistance = 12))
        val options = RestorationOptions(MirrorEnhancement.HORIZONTAL_FLIP, composition)
        assertTrue(options.binarizationEnabled)
        assertTrue(options.composition.hasMaskExpansion)
        assertTrue(options.composition.hasSpatialPostprocessing)
        assertEquals(0, options.composition.effectiveDilationRadius)
        assertEquals(12, options.composition.effectiveConnectedMaxDistance)
    }

    // Compile-only Android-dependent calls; not executed by the JVM test runner.
    @Suppress("unused")
    private fun compileProductionEntrypoints(engine: AndroidRestorationEngine, model: ModelPackage, source: Bitmap) {
        val profile = ProcessingProfile()
        val runtime = RuntimeConfig()
        val old: RestorationOutput = engine.restore(model, source, profile, runtime, { false }, { _, _ -> })
        val options = RestorationOptions(binarizationEnabled = false)
        val one: RestorationOutput = engine.restore(model, source, profile, runtime, options = options)
        val minimal: RecomposableRestoration = engine.restoreRecomposable(model, source)
        val four: RecomposableRestoration = engine.restoreRecomposable(model, source, profile, runtime)
        val snapshot: RecomposableRestoration = engine.restoreRecomposable(model, source, profile, runtime, options)
        val initial: RestorationOutput = snapshot.initialOutput
        val actualBinarization: Boolean = initial.effectiveConfig.binarizationEnabled
        val policy: QualityComposition = snapshot.initialComposition
        val output: RecompositionOutput = snapshot.recompose(policy)
        val preview = snapshot.copyComposedPreview(policy)
        preview.recycle()
        output.output.bitmap.recycle()
        for (cache in listOf(minimal, four, snapshot)) {
            cache.close()
            cache.initialOutput.bitmap.recycle()
        }
        old.bitmap.recycle()
        one.bitmap.recycle()
    }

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
