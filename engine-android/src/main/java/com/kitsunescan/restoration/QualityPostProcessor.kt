package com.kitsunescan.restoration

import android.graphics.Bitmap
import org.opencv.android.OpenCVLoader
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.util.concurrent.CancellationException

/** Full-grid evaluation. Only expanded targets allocate masks; no full ARGB scratch.
 * All output paths sample the same pixel rule. Temporary arrays are scoped to one evaluation.
 */
@OptIn(ExperimentalRestorationApi::class)
internal class QualityEvaluation(
    private val binary: ByteArray,
    private val restored: IntArray,
    private val score: FloatArray,
    private val width: Int,
    private val height: Int,
    private val policy: QualityComposition,
    private val cancelled: () -> Boolean,
    dilate: (ByteArray, Int, Int, Int) -> Unit = ::dilateAiMask,
    private val rgbInput: IntArray? = null
) {
    private fun checkCancelled() { if (cancelled()) throw CancellationException("已取消") }
    private val replacementExpanded: ByteArray?
    private val hardExpanded: ByteArray?
    private val expansionMs: Long
    private var compositionMs = 0L
    private val cleanupFlags: ByteArray?
    private val residualCleanupMs: Long
    private val noiseCleanupMs: Long
    private val cleanupNeighborhoodMs: Long
    init {
        val started = System.nanoTime()
        val spatial = policy.hasMaskExpansion
        val replacement = spatial && (policy.mode == AiOutputMode.MASKED ||
            policy.mode == AiOutputMode.HYBRID && policy.expansionTarget != AiMaskExpansionTarget.HARD_ERASE_ONLY)
        val hard = spatial && (policy.mode == AiOutputMode.HARD_ERASE ||
            policy.mode == AiOutputMode.HYBRID && policy.expansionTarget != AiMaskExpansionTarget.REPLACEMENT_ONLY)
        fun mask(predicate: (Int) -> Boolean): ByteArray {
            if (policy.expansionMode == AiMaskExpansionMode.HYSTERESIS_CONNECTED) {
                return SpatialCleanup.connectedExpansion(binary, score, width, height, policy, predicate, cancelled)
            }
            val values = ByteArray(binary.size)
            for (y in 0 until height) {
                checkCancelled()
                for (i in y * width until (y + 1) * width) if (predicate(i)) values[i] = 255.toByte()
            }
            dilate(values, width, height, policy.dilationRadius)
            checkCancelled()
            return values
        }
        // High-confidence handwriting also seeds the AI repair fringe; hard erase
        // still wins only at its own effective mask, never via replacement dilation.
        replacementExpanded = if (replacement) mask { i -> score[i] >= policy.handwritingThreshold } else null
        hardExpanded = if (hard) mask(::baseHard) else null
        expansionMs = (System.nanoTime() - started) / 1_000_000
        val residual = policy.residualCleanup
        val noise = policy.noiseCleanup
        cleanupFlags = if (residual.enabled || noise.enabled) ByteArray(binary.size) else null
        var nearMs = 0L
        var residualMs = 0L
        var noiseMs = 0L
        if (cleanupFlags != null) {
            val nearDistance = maxOf(if (residual.enabled) residual.maxNeighborDistance else 0,
                if (noise.enabled && noise.requireNearAiErased) noise.maxNeighborDistance else 0)
            val nearStart = System.nanoTime()
            // The seed evidence comes exclusively from raw AI, not from previous cleanup.
            val near = if (nearDistance > 0) SpatialCleanup.aiErasedNeighborhood(binary, restored,
                width, height, nearDistance, cancelled) else null
            nearMs = if (nearDistance > 0) (System.nanoTime() - nearStart) / 1_000_000 else 0
            if (residual.enabled) {
                val start = System.nanoTime()
                if (near != null) SpatialCleanup.cleanComponents(width, height, score, cleanupFlags,
                    stage = 1, maxArea = residual.maxComponentArea, near = near,
                    nearDistance = residual.maxNeighborDistance, candidateScore = residual.minCandidateScore,
                    minEvidence = residual.minScorePixelRatio, ratioEvidence = true, cancelled = cancelled,
                    isInk = { QualityAlgorithms.luma(baseComposed(it)) < QualityAlgorithms.INK_LUMA_THRESHOLD })
                residualMs = (System.nanoTime() - start) / 1_000_000
            }
            if (noise.enabled) {
                val start = System.nanoTime()
                if (!noise.requireNearAiErased || near != null) SpatialCleanup.cleanComponents(width, height, score, cleanupFlags,
                    stage = 2, maxArea = noise.maxNoiseArea, near = if (noise.requireNearAiErased) near else null,
                    nearDistance = noise.maxNeighborDistance, candidateScore = 0f,
                    minEvidence = noise.minScoreEvidence, ratioEvidence = false, cancelled = cancelled,
                    isInk = { QualityAlgorithms.luma(baseComposed(it)) < QualityAlgorithms.INK_LUMA_THRESHOLD })
                noiseMs = (System.nanoTime() - start) / 1_000_000
            }
        }
        residualCleanupMs = residualMs
        noiseCleanupMs = noiseMs
        cleanupNeighborhoodMs = nearMs
    }
    private fun baseReplacement(i: Int): Boolean = when (policy.mode) {
        AiOutputMode.MASKED -> score[i] >= policy.handwritingThreshold
        AiOutputMode.HYBRID -> score[i] >= policy.handwritingThreshold && score[i] < policy.hardEraseThreshold
        else -> false
    }
    private fun baseHard(i: Int): Boolean = when (policy.mode) {
        AiOutputMode.HARD_ERASE -> score[i] >= policy.handwritingThreshold
        AiOutputMode.HYBRID -> score[i] >= policy.hardEraseThreshold
        else -> false
    }
    private fun hard(i: Int): Boolean = hardExpanded?.let { it[i] != 0.toByte() } ?: baseHard(i)
    private fun replacement(i: Int): Boolean =
        (replacementExpanded?.let { it[i] != 0.toByte() } ?: baseReplacement(i)) && !hard(i)
    private fun expanded(i: Int): Boolean =
        (replacementExpanded?.let { it[i] != 0.toByte() } ?: false) ||
            (hardExpanded?.let { it[i] != 0.toByte() } ?: false)
    private fun base(i: Int): Int = rgbInput?.get(i) ?: QualityAlgorithms.gray(binary[i].toInt() and 255)
    private fun baseComposed(i: Int): Int {
        if (!policy.hasMaskExpansion) return QualityAlgorithms.composePixel(base(i), restored[i], score[i], policy)
        return when {
            hard(i) -> QualityAlgorithms.gray(255)
            replacement(i) -> restored[i]
            else -> base(i)
        }
    }
    internal fun composed(i: Int): Int =
        if (cleanupFlags?.get(i)?.toInt()?.let { it != 0 } == true) QualityAlgorithms.gray(255) else baseComposed(i)
    private fun cleaned(i: Int, stage: Int): Boolean = cleanupFlags?.get(i)?.toInt() == stage
    private fun ink(i: Int): Boolean = QualityAlgorithms.luma(composed(i)) < QualityAlgorithms.INK_LUMA_THRESHOLD
    private fun maskPixel(active: Boolean): Int = QualityAlgorithms.gray(if (active) 255 else 0)
    internal fun pixel(kind: QualityImage, i: Int): Int = when (kind) {
        QualityImage.MODEL_INPUT -> base(i)
        QualityImage.AI_RAW -> restored[i]
        QualityImage.SCORE -> QualityAlgorithms.gray(Tiles.pixel(score[i]))
        QualityImage.THRESHOLD_MASK -> maskPixel(score[i] >= policy.handwritingThreshold)
        QualityImage.COMPOSED -> composed(i)
        QualityImage.REPLACEMENT_MASK -> maskPixel(replacement(i))
        QualityImage.HARD_ERASE_MASK -> maskPixel(hard(i))
        QualityImage.EXPANDED_MASK -> maskPixel(expanded(i))
        QualityImage.ACTUAL_ERASED_MASK -> maskPixel(QualityAlgorithms.isInputInk(binary[i]) && !ink(i))
        QualityImage.ADDED_INK_MASK -> maskPixel(!QualityAlgorithms.isInputInk(binary[i]) && ink(i))
        QualityImage.EFFECTIVE_MASK -> maskPixel(replacement(i) || hard(i))
        QualityImage.RESIDUAL_CLEANUP_MASK -> maskPixel(cleaned(i, 1))
        QualityImage.NOISE_CLEANUP_MASK -> maskPixel(cleaned(i, 2))
    }

    fun render(kind: QualityImage, maxEdge: Int): Bitmap {
        require(maxEdge >= 0)
        val startTime = System.nanoTime()
        val ratio = if (maxEdge == 0) 1.0 else minOf(1.0, maxEdge.toDouble() / maxOf(width, height))
        val targetW = maxOf(1, kotlin.math.round(width * ratio).toInt())
        val targetH = maxOf(1, kotlin.math.round(height * ratio).toInt())
        val bitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        try {
            val row = IntArray(targetW)
            for (y in 0 until targetH) {
                checkCancelled()
                val start = minOf(height - 1, ((y + 0.5) * height / targetH).toInt()) * width
                for (x in row.indices) row[x] = pixel(kind, start + minOf(width - 1, ((x + 0.5) * width / targetW).toInt()))
                bitmap.setPixels(row, 0, targetW, 0, y, targetW, 1)
            }
            checkCancelled()
            if (kind == QualityImage.COMPOSED && maxEdge == 0) compositionMs = (System.nanoTime() - startTime) / 1_000_000
            return bitmap
        } catch (t: Throwable) { bitmap.recycle(); throw t }
    }

    fun statistics(): QualityStatistics {
        val start = System.nanoTime()
        var original = 0L; var remaining = 0L; var erased = 0L; var added = 0L
        var threshold = 0L; var replace = 0L; var hardCount = 0L; var expandedCount = 0L
        var residualCount = 0L; var noiseCount = 0L
        for (y in 0 until height) {
            checkCancelled()
            for (i in y * width until (y + 1) * width) {
                val before = QualityAlgorithms.isInputInk(binary[i])
                val after = ink(i)
                if (before) original++
                if (after) remaining++
                if (before && !after) erased++
                if (!before && after) added++
                if (score[i] >= policy.handwritingThreshold) threshold++
                if (replacement(i)) replace++
                if (hard(i)) hardCount++
                if (expanded(i)) expandedCount++
                if (cleaned(i, 1)) residualCount++
                if (cleaned(i, 2)) noiseCount++
            }
        }
        return QualityStatistics(original, remaining, erased, added, buildMap {
            put(QualityImage.THRESHOLD_MASK, threshold)
            if (policy.mode == AiOutputMode.MASKED || policy.mode == AiOutputMode.HYBRID) put(QualityImage.REPLACEMENT_MASK, replace)
            if (policy.mode == AiOutputMode.HARD_ERASE || policy.mode == AiOutputMode.HYBRID) put(QualityImage.HARD_ERASE_MASK, hardCount)
            if (policy.hasMaskExpansion) put(QualityImage.EXPANDED_MASK, expandedCount)
            if (policy.residualCleanup.enabled) put(QualityImage.RESIDUAL_CLEANUP_MASK, residualCount)
            if (policy.noiseCleanup.enabled) put(QualityImage.NOISE_CLEANUP_MASK, noiseCount)
            put(QualityImage.ACTUAL_ERASED_MASK, erased)
            put(QualityImage.ADDED_INK_MASK, added)
        }, expansionMs, (System.nanoTime() - start) / 1_000_000, compositionMs,
            residualCleanupMs, noiseCleanupMs, cleanupNeighborhoodMs)
    }
}

private fun dilateAiMask(mask: ByteArray, width: Int, height: Int, radius: Int) {
    require(OpenCVLoader.initLocal()) { "OpenCV 初始化失败" }
    val mat = Mat()
    var kernel: Mat? = null
    try {
        mat.create(height, width, CvType.CV_8UC1)
        mat.put(0, 0, mask)
        val size = (2 * radius + 1).toDouble()
        val k = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(size, size))
        kernel = k
        Imgproc.dilate(mat, mat, k)
        mat.get(0, 0, mask)
    } finally { kernel?.release(); mat.release() }
}
