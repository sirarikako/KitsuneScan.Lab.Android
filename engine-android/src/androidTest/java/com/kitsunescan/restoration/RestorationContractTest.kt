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
    fun formalPreprocessingDecidesPerPageAndReturnsOnlyEffectiveReferences() {
        val model = copyAssetModel("strnet2-256.onnx", "paper-mode.onnx")
        val source = Bitmap.createBitmap(65, 67, Bitmap.Config.ARGB_8888)
        try {
            AndroidRestorationEngine().use { engine ->
                fun run(options: PreprocessingOptions, actual: PaperMode, rgb: Boolean) {
                    val output = engine.restore(model, source, ProcessingProfile(scale = 1.5), RuntimeConfig(threads = 2),
                        RestorationOptions(binarizationEnabled = actual != PaperMode.GAUSSIAN_BINARY, preprocessing = options))
                    try {
                        val report = checkNotNull(output.effectiveConfig.preprocessing)
                        assertEquals(options, report.requested)
                        assertEquals(actual, report.actual)
                        assertEquals(actual == PaperMode.GAUSSIAN_BINARY, output.binaryReference != null)
                        assertEquals(rgb, output.rgbReference != null)
                        output.rgbReference?.let {
                            assertEquals(65, it.width)
                            assertEquals(67, it.height)
                            assertNotSame(source, it)
                            if (report.inkPixels > 0) assertNotEquals(source.getPixel(32, 32), it.getPixel(32, 32))
                        }
                    } finally {
                        output.bitmap.recycle()
                        output.rgbReference?.recycle()
                    }
                }
                val auto = PreprocessingOptions()
                assertThrows(IllegalArgumentException::class.java) {
                    engine.restoreRecomposable(model, source, options = RestorationOptions(preprocessing = auto))
                }
                source.eraseColor(android.graphics.Color.WHITE)
                run(auto, PaperMode.NONE, false)
                run(auto.copy(mode = PaperMode.COLOR_ENHANCEMENT), PaperMode.COLOR_ENHANCEMENT, true)
                source.eraseColor(android.graphics.Color.LTGRAY)
                run(auto, PaperMode.COLOR_ENHANCEMENT, true)
                val ink = auto.copy(mode = PaperMode.NONE, ink = ColorPreeraseOptions(enabled = true))
                run(ink, PaperMode.NONE, false)
                for (y in 20..40) for (x in 30..33) source.setPixel(x, y, android.graphics.Color.RED)
                run(ink, PaperMode.NONE, true)
                run(ink.copy(mode = PaperMode.GAUSSIAN_BINARY), PaperMode.GAUSSIAN_BINARY, false)
                assertEquals(android.graphics.Color.RED, source.getPixel(32, 32))
            }
        } finally {
            source.recycle()
        }
    }

    @Test
    fun optionalBinarizationPreservesRgbModelInputAndRecompositionBase() {
        val source = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        val color = android.graphics.Color.rgb(110, 155, 210)
        source.eraseColor(color)
        val model = copyAssetModel("strnet2-256.onnx", "optional-binarization.onnx")
        try {
            AndroidRestorationEngine().use { engine ->
                val profile = ProcessingProfile.experimental()
                val runtime = RuntimeConfig(threads = 2)
                for (enabled in listOf(true, false)) {
                    var diag: RestorationDiagnostics? = null
                    val snapshot = engine.restoreRecomposable(model, source, profile, runtime,
                        experimental = ExperimentalRestorationOptions(
                            quality = QualityInferenceOptions(binarizationEnabled = enabled)),
                        onDiagnostics = { diag = it })
                    try {
                        val diagnostics = checkNotNull(diag)
                        val expected = if (enabled) android.graphics.Color.WHITE else color
                        assertEquals(expected, diagnostics.modelInput.getPixel(12, 12))
                        // 24x24 fits in one 256 tile. Independent synthetic_fixtures.py
                        // contract: restored = image * 0.5 + ramp, with a 64px halo.
                        // Do not derive expected channels from diagnostics or production packing.
                        val channels = if (enabled) intArrayOf(255, 255, 255) else intArrayOf(110, 155, 210)
                        assertEquals(1, snapshot.initialOutput.execution.tileCount)
                        for (y in 0 until source.height) for (x in 0 until source.width) {
                            val tx = x + 64
                            val ty = y + 64
                            val ramps = doubleArrayOf(tx / 1024.0, ty / 1024.0, (tx + ty) / 2048.0)
                            val raw = diagnostics.inferenceRaw.getPixel(x, y)
                            val actual = intArrayOf(android.graphics.Color.red(raw), android.graphics.Color.green(raw),
                                android.graphics.Color.blue(raw))
                            for (c in 0..2) {
                                val predicted = Math.rint((channels[c] / 255.0 * 0.5 + ramps[c]) * 255.0).toInt()
                                // Permit one level of FP32/tile-blend quantization only.
                                assertTrue("binary=$enabled pixel=($x,$y) channel=$c expected=$predicted actual=${actual[c]}",
                                    kotlin.math.abs(predicted - actual[c]) <= 1)
                            }
                        }
                        assertEquals(enabled, diagnostics.inferenceOptions.binarizationEnabled)
                        assertEquals(enabled, snapshot.initialOutput.binaryReference != null)
                        val input = snapshot.copyInferenceImage(QualityImage.MODEL_INPUT, QualityComposition())
                        try { assertTrue(input.sameAs(diagnostics.modelInput)) } finally { input.recycle() }
                        val policy = QualityComposition(AiOutputMode.MASKED, 1f)
                        val result = snapshot.copyInferenceImage(QualityImage.COMPOSED, policy)
                        val mask = snapshot.copyInferenceImage(QualityImage.THRESHOLD_MASK, policy)
                        try {
                            for (y in 0 until source.height) for (x in 0 until source.width) {
                                val expectedPixel = if (mask.getPixel(x, y) == android.graphics.Color.WHITE)
                                    diagnostics.inferenceRaw.getPixel(x, y) else expected
                                assertEquals(expectedPixel, result.getPixel(x, y))
                            }
                        } finally { result.recycle(); mask.recycle() }
                    } finally {
                        snapshot.initialOutput.bitmap.recycle()
                        snapshot.close()
                        diag?.dispose()
                    }
                }
                assertEquals(color, source.getPixel(12, 12))
            }
        } finally { model.file.delete(); source.recycle() }
    }

    @Test
    fun formalOptionalBinarizationMatchesExperimentalAndPreservesDefaultReference() {
        val source = Bitmap.createBitmap(25, 23, Bitmap.Config.ARGB_8888)
        for (y in 0 until source.height) for (x in 0 until source.width) {
            source.setPixel(x, y, android.graphics.Color.rgb(90 + x * 3, 120 + y * 4, 210 - x))
        }
        val model = copyAssetModel("strnet2-256.onnx", "formal-optional-binarization.onnx")
        try {
            AndroidRestorationEngine().use { engine ->
                val runtime = RuntimeConfig(threads = 2)
                for (scale in listOf(1.0, 1.5)) {
                    val profile = ProcessingProfile(scale = scale)
                    val legacy = engine.restore(model, source, profile, runtime, { false }, { _, _ -> })
                    try {
                        assertTrue(legacy.effectiveConfig.binarizationEnabled)
                        val legacyReference = checkNotNull(legacy.binaryReference).openStream().use { it.readBytes() }
                        assertArrayEquals("KBR1".toByteArray(Charsets.US_ASCII), legacyReference.copyOfRange(0, 4))
                        val legacyWhite = checkNotNull(legacy.whiteBackground)
                        assertTrue(legacyWhite in 0..255)
                        for (enabled in listOf(false, true)) {
                            val options = RestorationOptions(binarizationEnabled = enabled)
                            val experimental = ExperimentalRestorationOptions(
                                quality = QualityInferenceOptions(binarizationEnabled = enabled))
                            fun checkOutput(out: RestorationOutput) {
                                assertEquals(source.width, out.bitmap.width)
                                assertEquals(source.height, out.bitmap.height)
                                assertEquals(enabled, out.effectiveConfig.binarizationEnabled)
                                if (enabled) {
                                    assertArrayEquals(legacyReference, checkNotNull(out.binaryReference).openStream().use { it.readBytes() })
                                    assertEquals(legacyWhite, out.whiteBackground)
                                    assertTrue(legacy.bitmap.sameAs(out.bitmap))
                                } else {
                                    assertNull(out.binaryReference)
                                    assertNull(out.whiteBackground)
                                }
                            }
                            val one = engine.restore(model, source, profile, runtime, options = options)
                            try {
                                checkOutput(one)
                                val reference = engine.restore(model, source, profile, runtime, experimental = experimental)
                                try {
                                    checkOutput(reference)
                                    assertTrue(one.bitmap.sameAs(reference.bitmap))
                                } finally { reference.bitmap.recycle() }
                                val snapshot = engine.restoreRecomposable(model, source, profile, runtime, options = options)
                                try {
                                    checkOutput(snapshot.initialOutput)
                                    assertTrue(one.bitmap.sameAs(snapshot.initialOutput.bitmap))
                                    val experimentalSnapshot = engine.restoreRecomposable(model, source, profile, runtime, experimental = experimental)
                                    try {
                                        checkOutput(experimentalSnapshot.initialOutput)
                                        assertTrue(snapshot.initialOutput.bitmap.sameAs(experimentalSnapshot.initialOutput.bitmap))
                                        val adjusted = snapshot.recompose(options.composition).output
                                        try {
                                            checkOutput(adjusted)
                                            assertTrue(one.bitmap.sameAs(adjusted.bitmap))
                                        } finally { adjusted.bitmap.recycle() }
                                    } finally { experimentalSnapshot.close(); experimentalSnapshot.initialOutput.bitmap.recycle() }
                                } finally { snapshot.close(); snapshot.initialOutput.bitmap.recycle() }
                            } finally { one.bitmap.recycle() }
                        }
                    } finally { legacy.bitmap.recycle() }
                }
            }
        } finally { model.file.delete(); source.recycle() }
    }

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
    fun recompositionMatchesFloatReferenceAndSurvivesSessionAndEngineClose() {
        val source = decodeSource("256-source.png")
        val model = copyAssetModel("strnet2-256.onnx", "quality-recompose.onnx")
        val runtime = RuntimeConfig(threads = 2)
        try {
            for (scale in ProcessingProfile.SUPPORTED_SCALES) {
                val profile = ProcessingProfile.experimental(scale = scale)
                val engine = AndroidRestorationEngine()
                var diag: RestorationDiagnostics? = null
                val baseline = engine.restore(model, source, profile, runtime)
                val cache = engine.restoreRecomposable(model, source, profile, runtime,
                    experimental = ExperimentalRestorationOptions(), onDiagnostics = { diag = it })
                val diagnostics = checkNotNull(diag)
                try {
                    assertTrue(baseline.bitmap.sameAs(cache.initialOutput.bitmap))
                    assertArrayEquals(baseline.binaryReference!!.openStream().use { it.readBytes() },
                        cache.initialOutput.binaryReference!!.openStream().use { it.readBytes() })
                    assertEquals(baseline.whiteBackground, cache.initialOutput.whiteBackground)
                    assertEquals(cache.initialOutput.execution.tileCount, cache.initialOutput.execution.modelRunCount)
                    engine.releaseSession()
                    assertFalse(engine.hasCachedSession())
                    engine.close()
                    // Independent float-reference implementation; compare each pixel on inference grid.
                    val bytes = java.io.ByteArrayOutputStream().also { cache.writeScores(it) }.toByteArray()
                    val scores = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                    val w = diagnostics.modelInput.width
                    val h = diagnostics.modelInput.height
                    assertEquals(w*h, scores.remaining())
                    for (threshold in listOf(0f, 0.2f, 0.5f, 0.8f, 1f)) {
                        val policy = QualityComposition(AiOutputMode.MASKED, threshold)
                        val composed = cache.copyInferenceImage(QualityImage.COMPOSED, policy)
                        val mask = cache.copyInferenceImage(QualityImage.THRESHOLD_MASK, policy)
                        val output = cache.recompose(policy).output
                        val expected = Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
                        try {
                            val bin = IntArray(w*h); val raw = IntArray(w*h); val actual = IntArray(w*h)
                            val actualMask = IntArray(w*h)
                            diagnostics.modelInput.getPixels(bin,0,w,0,0,w,h)
                            diagnostics.inferenceRaw.getPixels(raw,0,w,0,0,w,h)
                            composed.getPixels(actual,0,w,0,0,w,h)
                            mask.getPixels(actualMask,0,w,0,0,w,h)
                            for (i in bin.indices) {
                                val selected = scores.get(i) >= threshold
                                assertEquals(if (selected) -1 else android.graphics.Color.BLACK, actualMask[i])
                                bin[i] = if (selected) raw[i] else bin[i]
                            }
                            assertArrayEquals(bin,actual)
                            expected.setPixels(bin,0,w,0,0,w,h)
                            val mapped = OutputGrid.restoreToInput(expected,source.width,source.height,profile.interpolation)
                            try { assertTrue(mapped.sameAs(output.bitmap)) }
                            finally { if (mapped !== expected) mapped.recycle() }
                            assertEquals(source.width,output.bitmap.width)
                            assertEquals(source.height,output.bitmap.height)
                        } finally { expected.recycle(); composed.recycle(); mask.recycle(); output.bitmap.recycle() }
                    }
                    val full = cache.recompose(QualityComposition(AiOutputMode.FULL, 0f)).output
                    try { assertTrue(baseline.bitmap.sameAs(full.bitmap)) } finally { full.bitmap.recycle() }
                    assertThrows(CancellationException::class.java) { cache.recompose(QualityComposition()) { true } }
                    assertFalse(source.isRecycled)
                } finally {
                    engine.close()
                    cache.close(); cache.close()
                    assertThrows(IllegalStateException::class.java) { cache.recompose(QualityComposition()) }
                    diagnostics.dispose(); cache.initialOutput.bitmap.recycle(); baseline.bitmap.recycle()
                }
            }
        } finally { source.recycle(); model.file.delete() }
    }

    @Test
    fun mirroredRunCountsBothDirectionsAndKeepsGrid() {
        val source = decodeSource("256-source.png")
        val model = copyAssetModel("strnet2-256.onnx", "quality-mirror.onnx")
        try {
            AndroidRestorationEngine().use { engine ->
                val profile = ProcessingProfile.experimental()
                val runtime = RuntimeConfig(threads = 2)
                val opts = ExperimentalRestorationOptions(quality = QualityInferenceOptions(MirrorEnhancement.HORIZONTAL_FLIP))
                val a = engine.restoreRecomposable(model, source, profile, runtime, opts)
                try {
                    assertEquals(a.initialOutput.execution.tileCount * 2, a.initialOutput.execution.modelRunCount)
                    assertEquals(source.width, a.initialOutput.bitmap.width)
                    assertEquals(source.height, a.initialOutput.bitmap.height)
                    val score = a.copyInferenceImage(QualityImage.SCORE)
                    try { assertEquals(source.width,score.width); assertEquals(source.height,score.height) }
                    finally { score.recycle() }
                    for (mode in listOf(BlendMode.BULK, BlendMode.CLASSIC)) {
                        val b = engine.restoreRecomposable(model, source, profile, runtime, opts.copy(blendMode = mode))
                        try {
                            assertTrue(a.initialOutput.bitmap.sameAs(b.initialOutput.bitmap))
                            val x = java.io.ByteArrayOutputStream().also { a.writeScores(it) }.toByteArray()
                            val y = java.io.ByteArrayOutputStream().also { b.writeScores(it) }.toByteArray()
                            assertArrayEquals(x,y)
                        } finally { b.close(); b.initialOutput.bitmap.recycle() }
                    }
                } finally { a.close(); a.initialOutput.bitmap.recycle() }
            }
        } finally { source.recycle(); model.file.delete() }
    }

    @Test
    fun oneShotMaskedMatchesSnapshotAndColorDoesNotMutateSource() {
        val model = copyAssetModel("strnet2-256.onnx", "quality-one-shot.onnx")
        val source = Bitmap.createBitmap(73, 61, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.WHITE)
            for (y in 10 until 45) {
                setPixel(10,y,android.graphics.Color.RED)
                setPixel(30,y,android.graphics.Color.BLACK)
            }
        }
        val original = checkNotNull(source.copy(Bitmap.Config.ARGB_8888,false))
        val policy = QualityComposition(AiOutputMode.MASKED, 0.35f)
        val options = ExperimentalRestorationOptions(
            quality = QualityInferenceOptions(color = ColorPreeraseOptions(enabled = true, method = InkDetection.RGB)),
            composition = policy
        )
        try {
            AndroidRestorationEngine().use { engine ->
                val profile = ProcessingProfile.experimental(scale = 1.5)
                val runtime = RuntimeConfig(threads = 2)
                var diag: RestorationDiagnostics? = null
                val one = engine.restore(model,source,profile,runtime,options,onDiagnostics = { diag = it })
                val snapshot = engine.restoreRecomposable(model,source,profile,runtime,options)
                try {
                    assertTrue(one.bitmap.sameAs(snapshot.initialOutput.bitmap))
                    assertTrue(original.sameAs(source))
                    assertEquals(options.quality,diag!!.inferenceOptions)
                    assertEquals(policy,diag!!.initialComposition)
                    assertTrue(one.execution.diagnosticSummary.contains("初始合成模式: MASKED"))
                    assertTrue(one.execution.diagnosticSummary.contains("彩笔预擦除: true"))
                    val next = snapshot.recompose(QualityComposition(AiOutputMode.FULL)).output
                    try {
                        assertFalse(snapshot.initialOutput.bitmap.isRecycled)
                        assertTrue(original.sameAs(source))
                    } finally { next.bitmap.recycle() }
                } finally {
                    diag?.dispose(); one.bitmap.recycle(); snapshot.close(); snapshot.initialOutput.bitmap.recycle()
                }
            }
        } finally { original.recycle(); source.recycle(); model.file.delete() }
    }

    @Test
    fun productionOptionsMatchExperimentalPathAndRetainedPreviewAcrossScales() {
        val model = copyAssetModel("strnet2-256.onnx", "formal-quality.onnx")
        val source = Bitmap.createBitmap(73, 61, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.WHITE)
            for (y in 4 until 57) setPixel(31, y, android.graphics.Color.BLACK)
            for (x in 10 until 63) setPixel(x, 27, android.graphics.Color.BLACK)
        }
        val runtime = RuntimeConfig(threads = 2)
        val policy = QualityComposition(mode = AiOutputMode.HYBRID,
            handwritingThreshold = 0.35f, hardEraseThreshold = 0.8f,
            expansionMode = AiMaskExpansionMode.HYSTERESIS_CONNECTED,
            expansionTarget = AiMaskExpansionTarget.BOTH,
            residualCleanup = ResidualCleanupOptions(enabled = true, maxNeighborDistance = 12),
            noiseCleanup = NoiseCleanupOptions(enabled = true))
        val adjusted = policy.copy(expansionMode = AiMaskExpansionMode.MORPHOLOGICAL,
            dilationRadius = 2, handwritingThreshold = 0.45f)
        val options = RestorationOptions(MirrorEnhancement.HORIZONTAL_FLIP, policy)
        val experimental = ExperimentalRestorationOptions(
            quality = QualityInferenceOptions(mirror = options.mirror), composition = policy)
        try {
            for (scale in ProcessingProfile.SUPPORTED_SCALES) {
                val profile = ProcessingProfile(scale = scale, scaleWindow = scale > 1.0,
                    interpolation = if (scale == 2.5) ScaleInterpolation.LANCZOS4 else ScaleInterpolation.BICUBIC)
                AndroidRestorationEngine().use { engine ->
                    val one = engine.restore(model, source, profile, runtime, options)
                    try {
                        val baseline = engine.restore(model, source, profile, runtime, experimental)
                        try {
                            assertTrue(one.bitmap.sameAs(baseline.bitmap))
                            assertArrayEquals(one.binaryReference!!.openStream().use { it.readBytes() },
                                baseline.binaryReference!!.openStream().use { it.readBytes() })
                            assertEquals(one.whiteBackground, baseline.whiteBackground)
                        } finally { baseline.bitmap.recycle() }
                        val snapshot = engine.restoreRecomposable(model, source, profile, runtime, options)
                        try {
                            val reference = engine.restoreRecomposable(model, source, profile, runtime, experimental)
                            try {
                                assertEquals(policy, snapshot.initialComposition)
                                assertTrue(one.bitmap.sameAs(snapshot.initialOutput.bitmap))
                                assertTrue(reference.initialOutput.bitmap.sameAs(snapshot.initialOutput.bitmap))
                                assertEquals(2 * snapshot.initialOutput.execution.tileCount, snapshot.initialOutput.execution.modelRunCount)
                                engine.releaseSession()
                                assertFalse(engine.hasCachedSession())
                                val beforeClose = snapshot.copyComposedPreview(adjusted, 37)
                                beforeClose.recycle()
                                engine.close()
                                val a = snapshot.recompose(adjusted)
                                try {
                                    val b = reference.recompose(adjusted)
                                    try {
                                        assertTrue(a.output.bitmap.sameAs(b.output.bitmap))
                                        assertEquals(source.width, a.output.bitmap.width)
                                        assertEquals(source.height, a.output.bitmap.height)
                                        assertEquals(snapshot.initialOutput.execution, a.output.execution)
                                        assertEquals(adjusted, a.composition)
                                    } finally { b.output.bitmap.recycle() }
                                } finally { a.output.bitmap.recycle() }
                                val preview = snapshot.copyComposedPreview(adjusted, 37)
                                try {
                                    val expected = reference.copyPreviewImage(QualityImage.COMPOSED, adjusted, 37)
                                    try { assertTrue(preview.sameAs(expected)) }
                                    finally { expected.recycle() }
                                } finally { preview.recycle() }
                                assertThrows(IllegalArgumentException::class.java) { snapshot.copyComposedPreview(adjusted, 0) }
                                assertThrows(CancellationException::class.java) { snapshot.copyComposedPreview(adjusted, cancelled = { true }) }
                                snapshot.close()
                                assertThrows(IllegalStateException::class.java) { snapshot.copyComposedPreview(adjusted) }
                            } finally { reference.close(); reference.initialOutput.bitmap.recycle() }
                        } finally { snapshot.close(); snapshot.initialOutput.bitmap.recycle() }
                    } finally { one.bitmap.recycle() }
                }
            }
        } finally { source.recycle(); model.file.delete() }
    }

    @Test
    fun p1OneShotInitialAndBatchRecompositionMatchAcrossScales() {
        val model = copyAssetModel("strnet2-256.onnx", "quality-p1-one-shot.onnx")
        val source = Bitmap.createBitmap(73, 61, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.WHITE)
            for (y in 4 until 57) setPixel(31, y, android.graphics.Color.BLACK)
        }
        val policies = listOf(
            QualityComposition(AiOutputMode.HARD_ERASE, 0.35f),
            QualityComposition(AiOutputMode.HYBRID, 0.35f, 0.75f),
            QualityComposition(AiOutputMode.HARD_ERASE, 0.35f, expansionMode = AiMaskExpansionMode.MORPHOLOGICAL, dilationRadius = 2),
            QualityComposition(AiOutputMode.HYBRID, 0.35f, 0.75f, AiMaskExpansionMode.MORPHOLOGICAL, 2, AiMaskExpansionTarget.BOTH),
            QualityComposition(AiOutputMode.HYBRID, 0.35f, 0.75f,
                AiMaskExpansionMode.HYSTERESIS_CONNECTED, expansionTarget = AiMaskExpansionTarget.BOTH,
                connectedSeedThreshold = 0.6f, connectedCandidateThreshold = 0.2f,
                connectedMaxDistance = 3, connectedRestrictNearOriginalInk = false,
                residualCleanup = ResidualCleanupOptions(true, 0.2f, 3, 90, 0.4f),
                noiseCleanup = NoiseCleanupOptions(true, 12, 0.2f, true, 5)),
            QualityComposition(noiseCleanup = NoiseCleanupOptions(enabled = true, requireNearAiErased = false)),
            QualityComposition(residualCleanup = ResidualCleanupOptions(enabled = true))
        )
        try {
            AndroidRestorationEngine().use { engine ->
                val runtime = RuntimeConfig(threads = 2)
                for (scale in ProcessingProfile.SUPPORTED_SCALES) {
                    val profile = ProcessingProfile.experimental(scale = scale)
                    val initial = policies.last()
                    val previews = mutableMapOf<QualityImage, Bitmap>()
                    var initialStats: QualityStatistics? = null
                    val cache = engine.restoreRecomposableWithPreviews(model, source, profile, runtime,
                        ExperimentalRestorationOptions(composition = initial),
                        listOf(QualityImage.COMPOSED, QualityImage.ACTUAL_ERASED_MASK), maxEdge = 1600,
                        onStatistics = { initialStats = it }) { kind, bitmap -> previews[kind] = bitmap }
                    try {
                        val initialComposed = cache.copyInferenceImage(QualityImage.COMPOSED, initial)
                        try { assertTrue(initialComposed.sameAs(previews.getValue(QualityImage.COMPOSED))) }
                        finally { initialComposed.recycle() }
                        assertNotNull(initialStats)
                        val originalRuns = cache.initialOutput.execution.modelRunCount
                        // Invalid sizes fail before evaluating even an empty batch or
                        // invoking cancellation/visitor callbacks.
                        for (edge in listOf(-1, 0)) {
                            assertThrows(IllegalArgumentException::class.java) {
                                cache.recomposeWithPreviews(initial, emptyList(), maxEdge = edge,
                                    cancelled = { error("validated too late") }) { _, _ -> error("unexpected preview") }
                            }
                        }
                        assertThrows(IllegalArgumentException::class.java) {
                            cache.renderBatch(initial, emptyList(), maxEdge = -1,
                                cancelled = { error("validated too late") }) { _, _ -> error("unexpected preview") }
                        }
                        assertNull(cache.renderBatch(initial.copy(expansionMode = AiMaskExpansionMode.NONE),
                            emptyList(), maxEdge = 0) { _, _ -> error("unexpected preview") })
                        for (policy in policies) {
                            val one = engine.restore(model, source, profile, runtime, ExperimentalRestorationOptions(composition = policy))
                            try {
                                engine.releaseSession()
                                val statsImages = mutableMapOf<QualityImage, Bitmap>()
                                var stats: QualityStatistics? = null
                                val adjusted = cache.recomposeWithPreviews(policy, listOf(QualityImage.COMPOSED, QualityImage.ACTUAL_ERASED_MASK),
                                    onStatistics = { stats = it }) { kind, bitmap -> statsImages[kind] = bitmap }
                                try {
                                    assertTrue(one.bitmap.sameAs(adjusted.output.bitmap))
                                    if (policy == initial) assertTrue(cache.initialOutput.bitmap.sameAs(adjusted.output.bitmap))
                                    assertEquals(originalRuns, adjusted.output.execution.modelRunCount)
                                    assertFalse(engine.hasCachedSession())
                                    val s = checkNotNull(stats)
                                    assertEquals(s.originalBlackPixels-s.actualErasedBlackPixels+s.addedInkPixels, s.remainingBlackPixels)
                                } finally {
                                    adjusted.output.bitmap.recycle()
                                    statsImages.values.forEach { it.recycle() }
                                }
                            } finally { one.bitmap.recycle() }
                        }
                        assertThrows(CancellationException::class.java) { cache.recompose(policies.last()) { true } }
                    } finally {
                        previews.values.forEach { it.recycle() }
                        cache.close()
                        cache.initialOutput.bitmap.recycle()
                    }
                }
            }
        } finally { source.recycle(); model.file.delete() }
    }

    @Test
    fun preInferenceRejectionAndCancellationKeepVerifiedSession() {
        val source = decodeSource("256-source.png")
        val red = Bitmap.createBitmap(73,61,Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.RED)
        }
        val model = copyAssetModel("strnet2-256.onnx", "quality-preflight-session.onnx")
        try {
            AndroidRestorationEngine(idleTimeoutMs = 120_000).use { engine ->
                val profile = ProcessingProfile.experimental()
                val runtime = RuntimeConfig(threads = 2)
                engine.restore(model, source, profile, runtime).bitmap.recycle()
                assertTrue(engine.hasCachedSession())
                assertThrows(IllegalArgumentException::class.java) {
                    engine.restore(model, red, profile, runtime, ExperimentalRestorationOptions(
                        quality = QualityInferenceOptions(color = ColorPreeraseOptions(enabled = true, method = InkDetection.HSV))
                    ))
                }
                assertTrue(engine.hasCachedSession())
                assertThrows(CancellationException::class.java) {
                    engine.restore(model, source, profile, runtime, cancelled = { true })
                }
                assertTrue(engine.hasCachedSession())
                val warm = engine.restore(model, source, profile, runtime)
                try { assertTrue(warm.execution.sessionHit) } finally { warm.bitmap.recycle() }
            }
        } finally { red.recycle(); source.recycle(); model.file.delete() }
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
                    Engine.run(
                        model = m.file,
                        source = scaled,
                        tile = m.tile,
                        window = win,
                        offset = prof.offset,
                        threads = rt.threads,
                        cancelled = cancel,
                        backend = backend,
                        nativeLibraryDir = rt.nativeLibraryDir,
                        strict = rt.strict,
                        blendMode = blend,
                        sampleEvery = sample,
                        sessionCache = cache,
                        modelIdentity = m.sha256,
                        diagnostics = diag,
                        profileCacheDir = rt.cacheDir,
                        progress = prog
                    )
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

    @Test
    fun validateModelChecksRealOnnxContractWithoutEvictingCachedSession() {
        val source = decodeSource("256-source.png")
        val model = copyAssetModel("strnet2-256.onnx", "contract-validate.onnx")
        val corruptFile = File(inst.targetContext.cacheDir, "contract-corrupt.onnx").apply {
            writeBytes("not an onnx protobuf".toByteArray())
        }
        val corruptSha = MessageDigest.getInstance("SHA-256")
            .digest(corruptFile.readBytes())
            .joinToString("") { "%02x".format(it) }
        try {
            AndroidRestorationEngine().use { engine ->
                val warm = engine.restore(model, source, ProcessingProfile(), RuntimeConfig(threads = 2))
                warm.bitmap.recycle()
                assertTrue(engine.hasCachedSession())

                val validResult = engine.validateModel(model)
                assertTrue(validResult is ModelValidationResult.Valid)
                assertEquals(256, (validResult as ModelValidationResult.Valid).tile)

                val wrongTile = engine.validateModel(model.copy(tile = 512))
                assertTrue(wrongTile is ModelValidationResult.Invalid)
                assertEquals(ModelValidationFailure.INCOMPATIBLE_CONTRACT, (wrongTile as ModelValidationResult.Invalid).reason)

                val wrongHash = engine.validateModel(model.copy(sha256 = "0".repeat(64)))
                assertTrue(wrongHash is ModelValidationResult.Invalid)
                assertEquals(ModelValidationFailure.SHA256_MISMATCH, (wrongHash as ModelValidationResult.Invalid).reason)

                val corrupt = engine.validateModel(ModelPackage("corrupt", "1", corruptSha, corruptFile, 256))
                assertTrue(corrupt is ModelValidationResult.Invalid)
                assertEquals(ModelValidationFailure.SESSION_LOAD_FAILED, (corrupt as ModelValidationResult.Invalid).reason)

                val missing = engine.validateModel(model.copy(file = File(inst.targetContext.cacheDir, "does-not-exist.onnx")))
                assertTrue(missing is ModelValidationResult.Invalid)
                assertEquals(ModelValidationFailure.FILE_MISSING, (missing as ModelValidationResult.Invalid).reason)

                assertTrue("validateModel must not evict an active cached session", engine.hasCachedSession())
            }
        } finally {
            corruptFile.delete()
            model.file.delete()
            source.recycle()
        }
    }

    @Test
    fun sessionProfilingUsesConfiguredCacheDirWithoutTouchingModelDirectory() {
        val source = decodeSource("256-source.png")
        val modelsDir = File(inst.targetContext.cacheDir, "isolated-models-dir").apply {
            deleteRecursively()
            mkdirs()
        }
        val profileCacheDir = File(inst.targetContext.cacheDir, "isolated-profile-cache").apply {
            deleteRecursively()
            mkdirs()
        }
        val modelFile = File(modelsDir, "strnet2-256.onnx")
        inst.context.assets.open("generated/strnet2-256.onnx").use { input ->
            modelFile.outputStream().use { input.copyTo(it) }
        }
        val sha = MessageDigest.getInstance("SHA-256")
            .digest(modelFile.readBytes())
            .joinToString("") { "%02x".format(it) }
        val model = ModelPackage("isolated", "1", sha, modelFile, 256)
        try {
            AndroidRestorationEngine().use { engine ->
                val out1 = engine.restore(
                    model = model,
                    source = source,
                    profile = ProcessingProfile(),
                    runtime = RuntimeConfig(threads = 2, cacheDir = profileCacheDir)
                )
                out1.bitmap.recycle()
                assertEquals(listOf("strnet2-256.onnx"), modelsDir.list()?.toList().orEmpty())
                assertTrue(
                    "Configured cacheDir should hold active profiling dir",
                    profileCacheDir.list()?.any { it.startsWith("ort-profile-") } == true
                )

                engine.releaseSession()
                assertTrue(
                    "Releasing session must clean up profiling dir in cacheDir",
                    profileCacheDir.list()?.isEmpty() == true
                )

                // When cacheDir is null, fallback temp dir must still leave modelsDir untouched.
                val out2 = engine.restore(
                    model = model,
                    source = source,
                    profile = ProcessingProfile(),
                    runtime = RuntimeConfig(threads = 2, cacheDir = null)
                )
                out2.bitmap.recycle()
                assertEquals(listOf("strnet2-256.onnx"), modelsDir.list()?.toList().orEmpty())
            }
        } finally {
            modelsDir.deleteRecursively()
            profileCacheDir.deleteRecursively()
            source.recycle()
        }
    }
}
