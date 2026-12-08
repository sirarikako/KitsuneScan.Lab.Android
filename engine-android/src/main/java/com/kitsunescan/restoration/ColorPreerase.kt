package com.kitsunescan.restoration

import android.graphics.Bitmap
import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import org.opencv.photo.Photo
import kotlin.math.*
import java.util.concurrent.CancellationException

@ExperimentalRestorationApi
enum class InkColors { RED, BLUE, RED_BLUE }
@ExperimentalRestorationApi
enum class InkDetection { HSV, RGB, LAB, LOCAL, COMBINED }

@ExperimentalRestorationApi
data class ColorPreeraseOptions(
    val enabled: Boolean = false,
    val colors: InkColors = InkColors.RED_BLUE,
    val method: InkDetection = InkDetection.COMBINED,
    val strength: Int = 50,
    val dilation: Int = 0
) {
    init { require(strength in 0..100 && dilation in 0..3) }
}

/** OpenCV port of Windows ColorEngine; dilation is in inference-grid pixels. */
@OptIn(ExperimentalRestorationApi::class)
internal object ColorPreerase {
    data class Result(val mask: Bitmap?, val repaired: Bitmap?)
    fun apply(rgba: Mat, options: ColorPreeraseOptions, diagnostics: Boolean, cancelled: () -> Boolean, sample: () -> Unit = {}): Result {
        if (!options.enabled) return Result(null, null)
        val mats = mutableListOf<Mat>()
        fun mat(): Mat = Mat().also { mats.add(it) }
        fun checkCancelled() { if (cancelled()) throw CancellationException("已取消") }
        var maskBitmap: Bitmap? = null
        var repairedBitmap: Bitmap? = null
        try {
            val rgb = mat()
            Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            val w = rgb.cols()
            val h = rgb.rows()
            val n = w * h
            // Compute color-space conversions in bounded strips, after local background construction.
            // No full-page HSV/Lab Mats coexist with the 32F local background.
            val hsv = mat()
            val lab = if (options.method in listOf(InkDetection.LAB, InkDetection.COMBINED)) mat() else null
            val stripHeight = 64
            fun round(v: Double) = Math.rint(v).toInt()
            val spread = round(7.0 * options.strength / 100)
            val satMin = round(145.0 - options.strength)
            val valMin = round(60.0 - 35.0 * options.strength / 100)
            val delta = round(18.0 - 15.0 * options.strength / 100)
            val labMin = max(2, round(delta * 0.5))
            val chromaMin = max(2, delta / 2)
            val mask = Mat.zeros(h, w, CvType.CV_8UC1).also { mats.add(it) }
            // Rows, not three full-page Java RGB/HSV/Lab copies. Local background
            // remains float32 and uses the same OpenCV area/linear resize as Windows.
            val rgbRow = ByteArray(w * 3)
            val hsvRow = ByteArray(w * 3)
            val labRow = ByteArray(w * 3)
            val maskRow = ByteArray(w)
            val chromaRow = FloatArray(w)
            val bgRow = FloatArray(w)
            fun chroma(j: Int, red: Boolean): Int {
                val r = rgbRow[j].toInt() and 255
                val g = rgbRow[j+1].toInt() and 255
                val b = rgbRow[j+2].toInt() and 255
                return if (red) r - max(g,b) else b - max(r,g)
            }
            sample()
            for (red in listOf(true, false)) {
                if (red && options.colors == InkColors.BLUE || !red && options.colors == InkColors.RED) continue
                checkCancelled()
                val background = if (options.method in listOf(InkDetection.LOCAL, InkDetection.COMBINED)) {
                    val src = mat()
                    src.create(h,w,CvType.CV_32FC1)
                    for (y in 0 until h) {
                        checkCancelled()
                        rgb.get(y,0,rgbRow)
                        for (x in 0 until w) chromaRow[x] = chroma(x*3,red).toFloat()
                        src.put(y,0,chromaRow)
                    }
                    sample()
                    val ratio = min(1.0,512.0/max(w,h))
                    val small = mat()
                    Imgproc.resize(src,small,Size(max(1,round(w*ratio)).toDouble(),max(1,round(h*ratio)).toDouble()),0.0,0.0,Imgproc.INTER_AREA)
                    src.release()
                    val positive = mat()
                    small.convertTo(positive,CvType.CV_8UC1)
                    val median = mat()
                    Imgproc.medianBlur(positive,median,11)
                    val medianFloat = mat()
                    median.convertTo(medianFloat,CvType.CV_32FC1)
                    val bg = mat()
                    Imgproc.resize(medianFloat,bg,Size(w.toDouble(),h.toDouble()),0.0,0.0,Imgproc.INTER_LINEAR)
                    small.release(); positive.release(); median.release(); medianFloat.release()
                    sample()
                    bg
                } else null
                for (y in 0 until h) {
                    checkCancelled()
                    val stripRow = y % stripHeight
                    if (stripRow == 0) {
                        val strip = rgb.submat(y, min(h, y + stripHeight), 0, w)
                        try {
                            Imgproc.cvtColor(strip, hsv, Imgproc.COLOR_RGB2HSV)
                            lab?.let { Imgproc.cvtColor(strip, it, Imgproc.COLOR_RGB2Lab) }
                        } finally { strip.release() }
                    }
                    rgb.get(y,0,rgbRow); hsv.get(stripRow,0,hsvRow); lab?.get(stripRow,0,labRow)
                    mask.get(y,0,maskRow); background?.get(y,0,bgRow)
                    for (x in 0 until w) {
                        val j = x * 3
                        val hue = hsvRow[j].toInt() and 255
                        val sat = hsvRow[j+1].toInt() and 255
                        val value = hsvRow[j+2].toInt() and 255
                        if (value < valMin) continue
                        val hsvMatch = sat >= satMin && (if (red) hue <= 5+spread || hue >= 175-spread else hue in (105-spread)..(125+spread))
                        val c = chroma(j, red)
                        val rgbMatch = c >= delta
                        val axis = if (lab == null) 0 else if (red) (labRow[j+1].toInt() and 255)-128 else 128-(labRow[j+2].toInt() and 255)
                        val labMatch = axis >= labMin && c >= chromaMin
                        val localMatch = background != null && c >= chromaMin && c-bgRow[x] >= delta
                        val match = when(options.method) {
                            InkDetection.HSV -> hsvMatch
                            InkDetection.RGB -> rgbMatch
                            InkDetection.LAB -> labMatch
                            InkDetection.LOCAL -> localMatch
                            InkDetection.COMBINED -> hsvMatch || localMatch && (rgbMatch || labMatch)
                        }
                        if(match) maskRow[x] = 255.toByte()
                    }
                    mask.put(y,0,maskRow)
                }
                background?.release()
                hsv.release(); lab?.release()
            }
            hsv.release(); lab?.release()
            if (options.dilation > 0) {
                val k = (2*options.dilation+1).toDouble()
                val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE,Size(k,k)).also { mats.add(it) }
                Imgproc.dilate(mask,mask,kernel)
            }
            val count = Core.countNonZero(mask)
            // Stricter than Windows HSV-only policy: reject >40% in every method.
            require(count.toLong()*5 <= n.toLong()*2) { "彩笔掩膜覆盖超过40%，请降低强度或扩张" }
            checkCancelled()
            if (count > 0) {
                val repaired = mat()
                Photo.inpaint(rgb,mask,repaired,3.0,Photo.INPAINT_TELEA)
                sample()
                repaired.copyTo(rgb,mask)
                repaired.release()
                Imgproc.cvtColor(rgb,rgba,Imgproc.COLOR_RGB2RGBA)
            }
            checkCancelled()
            if(diagnostics) {
                val maskRgba = mat()
                Imgproc.cvtColor(mask,maskRgba,Imgproc.COLOR_GRAY2RGBA)
                maskBitmap = Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
                org.opencv.android.Utils.matToBitmap(maskRgba,maskBitmap)
                repairedBitmap = Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
                org.opencv.android.Utils.matToBitmap(rgba,repairedBitmap)
            }
            sample()
            return Result(maskBitmap,repairedBitmap)
        } catch(t: Throwable) {
            maskBitmap?.recycle()
            repairedBitmap?.recycle()
            throw t
        } finally { mats.asReversed().forEach { it.release() } }
    }
}
