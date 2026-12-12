package com.kitsunescan.restoration

import android.graphics.Bitmap
import android.os.SystemClock
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException

enum class AiOutputMode { FULL, MASKED, HARD_ERASE, HYBRID }

enum class AiMaskExpansionMode { NONE, MORPHOLOGICAL, HYSTERESIS_CONNECTED }

enum class AiMaskExpansionTarget { REPLACEMENT_ONLY, HARD_ERASE_ONLY, BOTH }

enum class MirrorEnhancement { NONE, HORIZONTAL_FLIP }

/** An explicit preprocessing request supersedes the legacy binary flag. */
data class RestorationOptions(
    val mirror: MirrorEnhancement = MirrorEnhancement.NONE,
    val composition: QualityComposition = QualityComposition(),
    val binarizationEnabled: Boolean = true,
    val preprocessing: PreprocessingOptions? = null
)

/** Inference-affecting options, independent of runtime and composition policy. */
@ExperimentalRestorationApi
data class QualityInferenceOptions(
    val mirror: MirrorEnhancement = MirrorEnhancement.NONE,
    val color: ColorPreeraseOptions = ColorPreeraseOptions(),
    val binarizationEnabled: Boolean = true,
    val halo: Int = DEFAULT_HALO
) {
    init { require(halo in SUPPORTED_HALOS) }

    companion object {
        const val DEFAULT_HALO = Tiles.HALO
        val SUPPORTED_HALOS: List<Int> = listOf(64, 96, 106, 128, 192)
    }
}

data class ResidualCleanupOptions(
    val enabled: Boolean = false,
    val minCandidateScore: Float = 0.15f,
    val maxNeighborDistance: Int = 2,
    val maxComponentArea: Int = 400,
    val minScorePixelRatio: Float = 0.35f
) {
    init {
        require(minCandidateScore.isFinite() && minCandidateScore in 0f..1f)
        require(maxNeighborDistance in 1..12)
        require(maxComponentArea in 1..5000)
        require(minScorePixelRatio.isFinite() && minScorePixelRatio in 0f..1f)
    }
}

data class NoiseCleanupOptions(
    val enabled: Boolean = false,
    val maxNoiseArea: Int = 16,
    val minScoreEvidence: Float = 0.15f,
    val requireNearAiErased: Boolean = true,
    val maxNeighborDistance: Int = 4
) {
    init {
        require(maxNoiseArea in 1..200)
        require(minScoreEvidence.isFinite() && minScoreEvidence in 0f..1f)
        require(maxNeighborDistance in 1..12)
    }
}

/** Score is an uncalibrated model score, not a probability. */
data class QualityComposition(
    val mode: AiOutputMode = AiOutputMode.FULL,
    val handwritingThreshold: Float = 0.5f,
    val hardEraseThreshold: Float = 0.8f,
    val expansionMode: AiMaskExpansionMode = AiMaskExpansionMode.NONE,
    val dilationRadius: Int = 0,
    val expansionTarget: AiMaskExpansionTarget = AiMaskExpansionTarget.REPLACEMENT_ONLY,
    val connectedSeedThreshold: Float = 0.8f,
    val connectedCandidateThreshold: Float = 0.1f,
    val connectedMaxDistance: Int = 4,
    val connectedRestrictNearOriginalInk: Boolean = true,
    val residualCleanup: ResidualCleanupOptions = ResidualCleanupOptions(),
    val noiseCleanup: NoiseCleanupOptions = NoiseCleanupOptions()
) {
    init {
        require(handwritingThreshold.isFinite() && handwritingThreshold in 0f..1f)
        require(hardEraseThreshold.isFinite() && hardEraseThreshold in 0f..1f)
        require(mode != AiOutputMode.HYBRID || handwritingThreshold <= hardEraseThreshold)
        require(dilationRadius in 0..8)
        require(connectedSeedThreshold.isFinite() && connectedSeedThreshold in 0f..1f)
        require(connectedCandidateThreshold.isFinite() && connectedCandidateThreshold in 0f..1f)
        require(expansionMode != AiMaskExpansionMode.HYSTERESIS_CONNECTED || connectedCandidateThreshold <= connectedSeedThreshold)
        require(connectedMaxDistance in 1..12)
    }
    internal fun requiresArtifacts(): Boolean = mode != AiOutputMode.FULL || residualCleanup.enabled || noiseCleanup.enabled
    @ExperimentalRestorationApi
    fun applicableMasks(): List<QualityImage> = buildList {
        if (mode == AiOutputMode.MASKED || mode == AiOutputMode.HYBRID) add(QualityImage.REPLACEMENT_MASK)
        if (mode == AiOutputMode.HARD_ERASE || mode == AiOutputMode.HYBRID) add(QualityImage.HARD_ERASE_MASK)
        if (hasMaskExpansion) add(QualityImage.EXPANDED_MASK)
        if (residualCleanup.enabled) add(QualityImage.RESIDUAL_CLEANUP_MASK)
        if (noiseCleanup.enabled) add(QualityImage.NOISE_CLEANUP_MASK)
        add(QualityImage.ACTUAL_ERASED_MASK)
        add(QualityImage.ADDED_INK_MASK)
    }
    val hasMaskExpansion: Boolean get() = mode != AiOutputMode.FULL && when (expansionMode) {
        AiMaskExpansionMode.NONE -> false
        AiMaskExpansionMode.MORPHOLOGICAL -> dilationRadius > 0
        AiMaskExpansionMode.HYSTERESIS_CONNECTED -> true
    }
    val hasSpatialPostprocessing: Boolean get() = hasMaskExpansion || residualCleanup.enabled || noiseCleanup.enabled

    val effectiveDilationRadius: Int get() =
        if (hasMaskExpansion && expansionMode == AiMaskExpansionMode.MORPHOLOGICAL) dilationRadius else 0
    val effectiveConnectedMaxDistance: Int get() =
        if (hasMaskExpansion && expansionMode == AiMaskExpansionMode.HYSTERESIS_CONNECTED) connectedMaxDistance else 0
}

@ExperimentalRestorationApi
object QualityDiagnosticsContract {
    const val INK_LUMA_THRESHOLD = 192
}

@ExperimentalRestorationApi
enum class QualityImage {
    MODEL_INPUT, AI_RAW, SCORE, THRESHOLD_MASK, COMPOSED,
    REPLACEMENT_MASK, HARD_ERASE_MASK, EXPANDED_MASK, ACTUAL_ERASED_MASK, ADDED_INK_MASK, EFFECTIVE_MASK,
    RESIDUAL_CLEANUP_MASK, NOISE_CLEANUP_MASK
}

@ExperimentalRestorationApi
data class QualityStatistics(
    val originalBlackPixels: Long,
    val remainingBlackPixels: Long,
    val actualErasedBlackPixels: Long,
    val addedInkPixels: Long,
    val maskPixels: Map<QualityImage, Long>,
    val expansionMs: Long,
    val statisticsMs: Long,
    val compositionMs: Long,
    val residualCleanupMs: Long = 0,
    val noiseCleanupMs: Long = 0,
    val cleanupNeighborhoodMs: Long = 0
)

data class RecompositionOutput(
    val output: RestorationOutput,
    val composition: QualityComposition,
    val recompositionMs: Long
)

/** Private immutable-by-ownership inference artifacts; no Session or caller Bitmap references. */
@OptIn(ExperimentalRestorationApi::class)
internal class QualityArtifacts(
    private val binary: ByteArray,
    private val restored: IntArray,
    private val score: FloatArray,
    val width: Int,
    val height: Int,
    private val rgbInput: IntArray? = null
) {
    init {
        require(rgbInput == null || rgbInput.size == binary.size)
        require(width > 0 && height > 0 && width.toLong() * height == binary.size.toLong())
        require(binary.size == restored.size && binary.size == score.size)
    }

    fun evaluate(policy: QualityComposition, cancelled: () -> Boolean): QualityEvaluation =
        QualityEvaluation(binary, restored, score, width, height, policy, cancelled, rgbInput = rgbInput)

    fun render(kind: QualityImage, policy: QualityComposition, cancelled: () -> Boolean, maxEdge: Int = 0): Bitmap =
        evaluate(policy, cancelled).render(kind, maxEdge)
    
    /** Row-major Float32, little-endian, on the inference grid. Does not close the stream. */
    fun writeScores(destination: OutputStream, cancelled: () -> Boolean) {
        val row = ByteBuffer.allocate(width * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (y in 0 until height) {
            if (cancelled()) throw CancellationException("已取消")
            row.clear()
            for (x in 0 until width) row.putFloat(score[y * width + x])
            destination.write(row.array())
        }
    }
}

/**
 * Explicit snapshot of one inference, not a cache lookup by mutable UI settings.
 * The initial output and every returned Bitmap are caller-owned and independent.
 * Close releases only the retained arrays, is idempotent, and waits for in-flight reads.
 * Blocking methods must run on a worker. Cancellation is checked per row.
 * Changing source/model/profile/inference settings requires a new snapshot.
 * Session release (including closing the engine) does not invalidate a live snapshot.
 */
@OptIn(ExperimentalRestorationApi::class)
class RecomposableRestoration internal constructor(
    val initialOutput: RestorationOutput,
    @ExperimentalRestorationApi
    val inferenceOptions: QualityInferenceOptions,
    val initialComposition: QualityComposition,
    private var artifacts: QualityArtifacts?
) : AutoCloseable {
    private fun requireArtifacts(): QualityArtifacts = checkNotNull(artifacts) { "Inference snapshot closed" }

    @ExperimentalRestorationApi
    @Synchronized
    fun copyInferenceImage(
        kind: QualityImage,
        composition: QualityComposition = initialComposition,
        cancelled: () -> Boolean = { false }
    ): Bitmap = requireArtifacts().render(kind, composition, cancelled)

    /** Nearest-center sample of the composed inference grid, for previews only. */
    @ExperimentalRestorationApi
    @Synchronized
    fun copyPreviewImage(kind: QualityImage, composition: QualityComposition, maxEdge: Int = 1200, cancelled: () -> Boolean = { false }): Bitmap {
        require(maxEdge > 0)
        return requireArtifacts().render(kind, composition, cancelled, maxEdge)
    }

    /** One spatial evaluation, with caller-owned images delivered one at a time.
     * If the visitor throws, it must release any images already delivered.
     */
    @ExperimentalRestorationApi
    @Synchronized
    fun renderBatch(
        composition: QualityComposition,
        kinds: List<QualityImage>,
        maxEdge: Int = 0,
        includeStatistics: Boolean = false,
        cancelled: () -> Boolean = { false },
        visitor: (QualityImage, Bitmap) -> Unit
    ): QualityStatistics? {
        require(maxEdge >= 0)
        val evaluated = requireArtifacts().evaluate(composition, cancelled)
        for (kind in kinds.distinct()) visitor(kind, evaluated.render(kind, maxEdge))
        return if (includeStatistics) evaluated.statistics() else null
    }

    /** Full-grid evaluation, then nearest-center inference-grid sampling. Caller owns the preview. */
    @Synchronized
    fun copyComposedPreview(
        composition: QualityComposition,
        maxEdge: Int = 1200,
        cancelled: () -> Boolean = { false }
    ): Bitmap = copyPreviewImage(QualityImage.COMPOSED, composition, maxEdge, cancelled)

    @Synchronized
    fun recompose(
        composition: QualityComposition,
        cancelled: () -> Boolean = { false }
    ): RecompositionOutput = recomposeWithPreviews(composition, emptyList(), cancelled = cancelled) { _, bitmap -> bitmap.recycle() }

    /** Reuses the same full-grid evaluation for output and requested previews. */
    @ExperimentalRestorationApi
    @Synchronized
    fun recomposeWithPreviews(
        composition: QualityComposition,
        kinds: List<QualityImage>,
        maxEdge: Int = 1600,
        cancelled: () -> Boolean = { false },
        onStatistics: ((QualityStatistics) -> Unit)? = null,
        visitor: (QualityImage, Bitmap) -> Unit
    ): RecompositionOutput {
        require(maxEdge > 0)
        val started = SystemClock.elapsedRealtime()
        val evaluated = requireArtifacts().evaluate(composition, cancelled)
        val inference = evaluated.render(QualityImage.COMPOSED, 0)
        var result: Bitmap? = null
        try {
            val config = initialOutput.effectiveConfig
            val protected = ContentProtection.apply(config.profile.contentProtection, inference)
            val restored = try {
                OutputGrid.restoreToInput(protected, config.inputWidth, config.inputHeight, config.outputInterpolation)
            } catch (t: Throwable) {
                if (protected !== inference) protected.recycle()
                throw t
            }
            if (protected !== inference && protected !== restored) protected.recycle()
            result = restored
            if (restored !== inference && !inference.isRecycled) inference.recycle()
            if (cancelled()) throw CancellationException("已取消")
            for (kind in kinds.distinct()) visitor(kind, evaluated.render(kind, maxEdge))
            onStatistics?.invoke(evaluated.statistics())
            if (cancelled()) throw CancellationException("已取消")
            return RecompositionOutput(initialOutput.copy(bitmap = restored), composition, SystemClock.elapsedRealtime() - started)
        } catch (t: Throwable) {
            if (result !== inference) result?.recycle()
            if (!inference.isRecycled) inference.recycle()
            throw t
        } finally {
            if (result !== inference && !inference.isRecycled) inference.recycle()
        }
    }

    @ExperimentalRestorationApi
    @Synchronized
    fun writeScores(destination: OutputStream, cancelled: () -> Boolean = { false }) =
        requireArtifacts().writeScores(destination, cancelled)

    @Synchronized
    override fun close() { artifacts = null }
}

@OptIn(ExperimentalRestorationApi::class)
internal object QualityAlgorithms {
    fun gray(value: Int): Int = (0xff shl 24) or (value shl 16) or (value shl 8) or value

    fun composePixel(base: Int, restored: Int, score: Float, policy: QualityComposition): Int =
        when (policy.mode) {
            AiOutputMode.FULL -> restored
            AiOutputMode.MASKED -> if (score >= policy.handwritingThreshold) restored else base
            AiOutputMode.HARD_ERASE -> if (score >= policy.handwritingThreshold) gray(255) else base
            AiOutputMode.HYBRID -> when {
                score >= policy.hardEraseThreshold -> gray(255)
                score >= policy.handwritingThreshold -> restored
                else -> base
            }
        }

    const val INK_LUMA_THRESHOLD = QualityDiagnosticsContract.INK_LUMA_THRESHOLD
    fun isInputInk(luma: Byte): Boolean = (luma.toInt() and 255) < INK_LUMA_THRESHOLD

    fun luma(argb: Int): Int =
        (77 * ((argb ushr 16) and 255) + 150 * ((argb ushr 8) and 255) + 29 * (argb and 255) + 128) ushr 8

    fun captureBandScores(band: FloatArray, destination: FloatArray, width: Int, y: Int, first: Int, end: Int) {
        for (gy in first until end) for (gx in 0 until width) {
            val b = ((gy - y + Tiles.MARGIN) * width + gx) * 5
            val weight = band[b + 4]
            require(weight.isFinite() && weight > 0)
            val score = band[b + 3] / weight
            require(score.isFinite())
            destination[gy * width + gx] = score.coerceIn(0f, 1f)
        }
    }

    fun flipHorizontal(tensor: FloatArray, width: Int, height: Int) {
        require(width > 0 && height > 0 && tensor.size == 3 * width * height)
        val area = width * height
        for (c in 0..2) for (y in 0 until height) for (x in 0 until width / 2) {
            val a = c * area + y * width + x
            val b = c * area + y * width + width - 1 - x
            val v = tensor[a]
            tensor[a] = tensor[b]
            tensor[b] = v
        }
    }

    /** Merge raw RGB and per-orientation reduced/clamped scores before pixel quantization. */
    fun mergeMirrored(rgb: FloatArray, score: FloatArray, flippedRgb: FloatArray, flippedScore: FloatArray, width: Int, height: Int) {
        require(width > 0 && height > 0)
        val area = width * height
        require(listOf(rgb, score, flippedRgb, flippedScore).all { it.size == area * 3 })
        for (y in 0 until height) for (x in 0 until width) {
            val i = y * width + x
            val j = y * width + width - 1 - x
            val a = (score[i] + score[i + area] + score[i + 2 * area]) / 3f
            val b = (flippedScore[j] + flippedScore[j + area] + flippedScore[j + 2 * area]) / 3f
            require(a.isFinite() && b.isFinite())
            val s = (a.coerceIn(0f, 1f) + b.coerceIn(0f, 1f)) / 2f
            for (c in 0..2) {
                val k = i + c * area
                val other = flippedRgb[j + c * area]
                require(rgb[k].isFinite() && other.isFinite())
                rgb[k] = (rgb[k] + other) / 2f
                score[k] = s
            }
        }
    }
}
