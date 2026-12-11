package com.kitsunescan.restoration

import android.graphics.Bitmap
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.util.concurrent.CancellationException
import kotlin.math.pow
import kotlin.math.roundToInt

@ExperimentalRestorationApi
data class ColorEnhancementOptions(
    val backgroundEdge: Int = 320,
    val closingKernel: Int = 17,
    val smoothingKernel: Int = 21,
    val sharpen: Boolean = true,
    val minimumSigma: Double = 0.8,
    val sigmaDivisor: Int = 1600,
    val amount: Double = 0.70,
    val blackClip: Double = 0.16,
    val whiteClip: Double = 0.91,
    val gamma: Double = 1.65
) {
    init {
        require(backgroundEdge in 160..640)
        require(closingKernel in 3..41 && closingKernel % 2 == 1)
        require(smoothingKernel in 3..51 && smoothingKernel % 2 == 1)
        require(minimumSigma in 0.3..2.0 && sigmaDivisor in 800..3200 && amount in 0.0..1.5)
        require(blackClip in 0.0..0.40 && whiteClip in 0.70..1.0 && gamma in 0.5..3.0)
    }

    internal fun toneTable(): ByteArray = ByteArray(256) { i ->
        val x = ((i / 255.0 - blackClip) / (whiteClip - blackClip)).coerceIn(0.0, 1.0)
        (255 * x.pow(gamma)).roundToInt().toByte()
    }
}

/** Whole-image Lab experiments. The caller owns the returned bitmap. */
@ExperimentalRestorationApi
object ExperimentalImagePreprocessing {
    /** Owns model input and color diagnostics. At 1x the inference original borrows the source. */
    @ExperimentalRestorationApi
    class ModelInput internal constructor(
        val inferenceOriginal: Bitmap,
        val modelInput: Bitmap,
        val colorMask: Bitmap?,
        val colorResult: Bitmap?,
        val effectiveWindow: Int,
        val scaleMs: Long,
        val colorPreeraseMs: Long?,
        private val ownsOriginal: Boolean
    ) : AutoCloseable {
        fun releaseInferenceOriginal() {
            if (ownsOriginal && !inferenceOriginal.isRecycled) inferenceOriginal.recycle()
        }

        override fun close() {
            modelInput.recycle()
            colorMask?.recycle()
            colorResult?.recycle()
            releaseInferenceOriginal()
        }
    }

    fun prepare(
        source: Bitmap,
        profile: ProcessingProfile,
        binarizationEnabled: Boolean,
        color: ColorPreeraseOptions,
        cancelled: () -> Boolean = { false }
    ): ModelInput {
        if (cancelled()) throw CancellationException("已取消")
        val plan = InferenceScaleAdapter.plan(source.width, source.height, profile.scale)
        val window = InferenceScaleAdapter.window(profile.window, profile.scale, profile.scaleWindow)
        val start = android.os.SystemClock.elapsedRealtime()
        val scaled = InferenceScaleAdapter.resize(source, plan, profile.interpolation)
        val scaleMs = android.os.SystemClock.elapsedRealtime() - start
        try {
            val prepared = prepareModelInput(scaled, binarizationEnabled, color, window, profile.offset,
                diagnostics = true, captureTensorInput = false, cancelled = cancelled)
            return ModelInput(scaled, checkNotNull(prepared.bitmap), prepared.color.mask, prepared.color.repaired,
                window, scaleMs, prepared.colorMs, ownsOriginal = scaled !== source)
        } catch (failure: Throwable) {
            if (scaled !== source) scaled.recycle()
            throw failure
        }
    }

    fun enhanceColor(
        source: Bitmap,
        options: ColorEnhancementOptions = ColorEnhancementOptions(),
        cancelled: () -> Boolean = { false },
        sampleMemory: () -> Unit = {}
    ): Bitmap {
        fun checkpoint() {
            if (cancelled()) throw CancellationException("保色白底增强已取消")
            sampleMemory()
        }
        if (cancelled()) throw CancellationException("保色白底增强已取消")
        require(OpenCVLoader.initLocal()) { "OpenCV 初始化失败，无法执行保色白底增强" }

        val width = source.width
        val height = source.height
        val longSide = maxOf(width, height)
        val scale = options.backgroundEdge.toDouble() / longSide
        val smallSize = Size(maxOf(1, (width * scale).roundToInt()).toDouble(),
            maxOf(1, (height * scale).roundToInt()).toDouble())
        val rgba = Mat()
        val rgb = Mat()
        val small = Mat()
        val scratch = Mat()
        val lut = Mat()
        val closingSize = options.closingKernel.toDouble()
        val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(closingSize, closingSize))
        try {
            Utils.bitmapToMat(source, rgba)
            Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            checkpoint()
            rgba.release()

            Imgproc.resize(rgb, small, smallSize, 0.0, 0.0, Imgproc.INTER_AREA)
            Imgproc.morphologyEx(small, small, Imgproc.MORPH_CLOSE, kernel)
            val smoothSize = options.smoothingKernel.toDouble()
            Imgproc.GaussianBlur(small, small, Size(smoothSize, smoothSize), 0.0)
            Imgproc.resize(small, scratch, Size(width.toDouble(), height.toDouble()), 0.0, 0.0, Imgproc.INTER_LINEAR)
            Core.max(scratch, Scalar(1.0, 1.0, 1.0), scratch)
            checkpoint()
            Core.divide(rgb, scratch, rgb, 255.0)

            if (options.sharpen && options.amount > 0.0) {
                val sigma = maxOf(options.minimumSigma, longSide.toDouble() / options.sigmaDivisor)
                Imgproc.GaussianBlur(rgb, scratch, Size(0.0, 0.0), sigma)
                Core.addWeighted(rgb, 1.0 + options.amount, scratch, -options.amount, 0.0, rgb)
            }
            checkpoint()
            lut.create(1, 256, CvType.CV_8UC1)
            // Cache Java bytes only. Each run owns and releases its native LUT.
            val table = toneTable(options)
            lut.put(0, 0, table)
            Core.LUT(rgb, lut, scratch)
            rgb.release()
            return scratch.toBitmap(width, height, ::checkpoint)
        } finally {
            kernel.release()
            lut.release()
            scratch.release()
            small.release()
            rgb.release()
            rgba.release()
        }
    }

    private data class ToneKey(val blackClip: Double, val whiteClip: Double, val gamma: Double)
    private var lastTable: Pair<ToneKey, ByteArray>? = null

    @Synchronized
    private fun toneTable(options: ColorEnhancementOptions): ByteArray {
        val key = ToneKey(options.blackClip, options.whiteClip, options.gamma)
        return lastTable?.takeIf { it.first == key }?.second
            ?: options.toneTable().also { lastTable = key to it }
    }

    private fun Mat.toBitmap(width: Int, height: Int, afterConversion: () -> Unit = {}): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            Utils.matToBitmap(this, bitmap)
            afterConversion()
            return bitmap
        } catch (failure: Throwable) {
            bitmap.recycle()
            throw failure
        }
    }
}

internal fun gaussianThreshold(rgba: Mat, gray: Mat, binary: Mat, window: Int, offset: Int) {
    Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
    Imgproc.adaptiveThreshold(gray, binary, 255.0, Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
        Imgproc.THRESH_BINARY, window, offset.toDouble())
}
