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
    fun apply(rgba: Mat, options: ColorPreeraseOptions, diagnostics: Boolean, cancelled: () -> Boolean): Result {
        if (!options.enabled) return Result(null, null)
        val mats = mutableListOf<Mat>()
        fun mat(): Mat = Mat().also { mats.add(it) }
        fun checkCancelled() { if (cancelled()) throw CancellationException("已取消") }
        var maskBitmap: Bitmap? = null
        var repairedBitmap: Bitmap? = null
        try {
            val rgb = mat()
            Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            val hsv = mat()
            Imgproc.cvtColor(rgb, hsv, Imgproc.COLOR_RGB2HSV)
            val w = rgb.cols()
            val h = rgb.rows()
            val n = w * h
            val pixels = ByteArray(n * 3)
            val hues = ByteArray(n * 3)
            rgb.get(0, 0, pixels)
            hsv.get(0, 0, hues)
            val lab = if (options.method in listOf(InkDetection.LAB, InkDetection.COMBINED)) {
                val m = mat()
                Imgproc.cvtColor(rgb, m, Imgproc.COLOR_RGB2Lab)
                ByteArray(n * 3).also { m.get(0, 0, it) }
            } else null
            fun round(v: Double) = Math.rint(v).toInt()
            val spread = round(7.0 * options.strength / 100)
            val satMin = round(145.0 - options.strength)
            val valMin = round(60.0 - 35.0 * options.strength / 100)
            val delta = round(18.0 - 15.0 * options.strength / 100)
            val selected = ByteArray(n)
            for (red in listOf(true, false)) {
                if (red && options.colors == InkColors.BLUE || !red && options.colors == InkColors.RED) continue
                checkCancelled()
                val chroma = ShortArray(n)
                for (i in 0 until n) {
                    val j = i * 3
                    val r = pixels[j].toInt() and 255
                    val g = pixels[j+1].toInt() and 255
                    val b = pixels[j+2].toInt() and 255
                    chroma[i] = (if (red) r - max(g,b) else b - max(r,g)).toShort()
                }
                val background = if (options.method in listOf(InkDetection.LOCAL, InkDetection.COMBINED)) {
                    val src = mat()
                    src.create(h,w,CvType.CV_32FC1)
                    for (y in 0 until h) {
                        checkCancelled()
                        src.put(y,0,FloatArray(w) { chroma[y*w+it].toFloat() })
                    }
                    val ratio = min(1.0,512.0/max(w,h))
                    val small = mat()
                    Imgproc.resize(src,small,Size(max(1,round(w*ratio)).toDouble(),max(1,round(h*ratio)).toDouble()),0.0,0.0,Imgproc.INTER_AREA)
                    val positive = mat()
                    small.convertTo(positive,CvType.CV_8UC1)
                    val median = mat()
                    Imgproc.medianBlur(positive,median,11)
                    val medianFloat = mat()
                    median.convertTo(medianFloat,CvType.CV_32FC1)
                    val bg = mat()
                    Imgproc.resize(medianFloat,bg,Size(w.toDouble(),h.toDouble()),0.0,0.0,Imgproc.INTER_LINEAR)
                    src.release()
                    FloatArray(n).also { bg.get(0,0,it); bg.release() }
                } else null
                for (i in 0 until n) {
                    if (i % w == 0) checkCancelled()
                    val j = i * 3
                    val hue = hues[j].toInt() and 255
                    val sat = hues[j+1].toInt() and 255
                    val value = hues[j+2].toInt() and 255
                    if (value < valMin) continue
                    val hsvMatch = sat >= satMin && if (red) hue <= 5+spread || hue >= 175-spread else hue in (105-spread)..(125+spread)
                    val rgbMatch = chroma[i] >= delta
                    val axis = if (lab == null) 0 else if (red) (lab[j+1].toInt() and 255)-128 else 128-(lab[j+2].toInt() and 255)
                    val labMatch = axis >= max(2,round(delta*0.5)) && chroma[i] >= max(2,delta/2)
                    val localMatch = background != null && chroma[i] >= max(2,delta/2) && chroma[i]-background[i] >= delta
                    val match = when(options.method) {
                        InkDetection.HSV -> hsvMatch
                        InkDetection.RGB -> rgbMatch
                        InkDetection.LAB -> labMatch
                        InkDetection.LOCAL -> localMatch
                        InkDetection.COMBINED -> hsvMatch || localMatch && (rgbMatch || labMatch)
                    }
                    if(match) selected[i] = 255.toByte()
                }
            }
            val mask = mat()
            mask.create(h,w,CvType.CV_8UC1)
            mask.put(0,0,selected)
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
                repaired.copyTo(rgb,mask)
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
            return Result(maskBitmap,repairedBitmap)
        } catch(t: Throwable) {
            maskBitmap?.recycle()
            repairedBitmap?.recycle()
            throw t
        } finally { mats.asReversed().forEach { it.release() } }
    }
}
