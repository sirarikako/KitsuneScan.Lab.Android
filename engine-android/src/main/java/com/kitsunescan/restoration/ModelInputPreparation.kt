package com.kitsunescan.restoration

import android.graphics.Bitmap
import android.os.SystemClock
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import java.util.concurrent.CancellationException

@OptIn(ExperimentalRestorationApi::class)
internal data class PreparedModelInput(
    val luma: ByteArray?,
    val rgb: IntArray?,
    val bitmap: Bitmap?,
    val color: ColorPreerase.Result,
    val colorMs: Long?,
    val elapsedMs: Long
)

/** The inference-grid stages shared by tiled inference and the Lab's model-free preview. */
@OptIn(ExperimentalRestorationApi::class)
internal fun prepareModelInput(
    source: Bitmap,
    binarizationEnabled: Boolean,
    color: ColorPreeraseOptions,
    window: Int,
    offset: Int,
    diagnostics: Boolean,
    captureTensorInput: Boolean,
    cancelled: () -> Boolean,
    sample: () -> Unit = {}
): PreparedModelInput {
    fun check() {
        if (cancelled()) throw CancellationException("已取消")
    }
    check()
    require(OpenCVLoader.initLocal()) { "OpenCV 初始化失败" }
    val w = source.width
    val h = source.height
    val n = w * h
    val input = if (captureTensorInput) ByteArray(n) else null
    val rgbInput = if (captureTensorInput && !binarizationEnabled) IntArray(n) else null
    val rgba = Mat()
    val gray = Mat()
    val binary = Mat()
    val previewRgba = Mat()
    var pre: Bitmap? = null
    var colorResult: ColorPreerase.Result? = null
    try {
        if (diagnostics) pre = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val start = SystemClock.elapsedRealtime()
        Utils.bitmapToMat(source, rgba)
        val colorStart = SystemClock.elapsedRealtime()
        colorResult = ColorPreerase.apply(rgba, color, diagnostics, cancelled, sample)
        val colorMs = if (color.enabled) SystemClock.elapsedRealtime() - colorStart else null
        if (binarizationEnabled) {
            gaussianThreshold(rgba, gray, binary, window, offset)
            input?.let { binary.get(0, 0, it) }
            if (pre != null) {
                Imgproc.cvtColor(binary, previewRgba, Imgproc.COLOR_GRAY2RGBA)
                Utils.matToBitmap(previewRgba, pre)
            }
        } else {
            val row = ByteArray(w * 4)
            val pixelBuffer = rgbInput ?: IntArray(w)
            for (y in 0 until h) {
                check()
                check(rgba.get(y, 0, row) == row.size)
                val pixelOffset = if (rgbInput == null) 0 else y * w
                for (x in 0 until w) {
                    val k = x * 4
                    val pixel = (0xff shl 24) or ((row[k].toInt() and 255) shl 16) or
                        ((row[k + 1].toInt() and 255) shl 8) or (row[k + 2].toInt() and 255)
                    pixelBuffer[pixelOffset + x] = pixel
                    if (input != null) input[pixelOffset + x] = QualityAlgorithms.luma(pixel).toByte()
                }
                pre?.setPixels(pixelBuffer, pixelOffset, w, 0, y, w, 1)
            }
        }
        check()
        return PreparedModelInput(input, rgbInput, pre, colorResult, colorMs, SystemClock.elapsedRealtime() - start)
    } catch (t: Throwable) {
        pre?.recycle()
        colorResult?.mask?.recycle()
        colorResult?.repaired?.recycle()
        throw t
    } finally {
        rgba.release()
        gray.release()
        binary.release()
        previewRgba.release()
    }
}
