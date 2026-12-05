package com.kitsunescan.restoration

import android.graphics.Bitmap
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.roundToInt

internal data class ScalePlan(
    val baseWidth: Int,
    val baseHeight: Int,
    val width: Int,
    val height: Int
)

/**
 * Internal L2 inference scale adapter. Does not expose or perform maxEdge pre-downsampling;
 * callers supply full L1 input bitmaps and oversize inference resolutions fail explicitly.
 */
internal object InferenceScaleAdapter {
    val FACTORS: List<Double> = listOf(1.0, 1.5, 2.0, 2.5)
    const val MAX_PIXELS: Long = 12_000_000L

    fun plan(width: Int, height: Int, factor: Double): ScalePlan {
        require(width > 0 && height > 0 && factor in FACTORS)
        val w = (width * factor).roundToInt()
        val h = (height * factor).roundToInt()
        require(w.toLong() * h <= MAX_PIXELS) {
            "推理分辨率 ${w}×${h} 超过1200万像素上限，请降低倍率或缩小输入图像"
        }
        return ScalePlan(width, height, w, h)
    }

    fun window(base: Int, factor: Double, adjust: Boolean): Int {
        require(base in 11..151 && base % 2 == 1 && factor in FACTORS)
        if (!adjust) return base
        val rounded = (base * factor).roundToInt()
        return if (rounded % 2 == 0) rounded + 1 else rounded
    }

    /** Caller owns source; 1x returns the same bitmap without copying. */
    fun resize(source: Bitmap, plan: ScalePlan, method: ScaleInterpolation): Bitmap {
        require(source.width == plan.baseWidth && source.height == plan.baseHeight)
        require(plan.width > 0 && plan.height > 0 && plan.width.toLong() * plan.height <= MAX_PIXELS)
        return resizeTo(source, plan.width, plan.height, method)
    }

    fun resizeTo(
        source: Bitmap,
        targetWidth: Int,
        targetHeight: Int,
        method: ScaleInterpolation
    ): Bitmap {
        require(!source.isRecycled && source.width > 0 && source.height > 0)
        require(targetWidth > 0 && targetHeight > 0)
        require(source.width.toLong() * source.height <= MAX_PIXELS && targetWidth.toLong() * targetHeight <= MAX_PIXELS)
        if (targetWidth == source.width && targetHeight == source.height) return source
        require(OpenCVLoader.initLocal()) { "OpenCV 初始化失败" }
        val input = Mat()
        val output = Mat()
        try {
            Utils.bitmapToMat(source, input)
            Imgproc.resize(
                input,
                output,
                Size(targetWidth.toDouble(), targetHeight.toDouble()),
                0.0,
                0.0,
                if (method == ScaleInterpolation.BICUBIC) Imgproc.INTER_CUBIC else Imgproc.INTER_LANCZOS4
            )
            val result = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
            try {
                Utils.matToBitmap(output, result)
                return result
            } catch (e: Throwable) {
                result.recycle()
                throw e
            }
        } finally {
            input.release()
            output.release()
        }
    }
}
