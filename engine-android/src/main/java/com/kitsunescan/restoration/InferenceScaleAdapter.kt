package com.kitsunescan.restoration

import android.graphics.Bitmap
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class ScaleInterpolation { BICUBIC, LANCZOS4 }

data class ScalePlan(val baseWidth:Int,val baseHeight:Int,val width:Int,val height:Int)

/** Explicit experimental resize before the unchanged inference engine. */
object InferenceScaleAdapter {
    val FACTORS=listOf(1.0,1.5,2.0,2.5)
    const val MAX_PIXELS=12_000_000L

    fun plan(width:Int,height:Int,maxEdge:Int,factor:Double):ScalePlan {
        require(width>0 && height>0 && maxEdge>=0 && factor in FACTORS)
        val ratio=if(maxEdge>0) min(1.0,maxEdge.toDouble()/max(width,height)) else 1.0
        val bw=max(1,(width*ratio).roundToInt())
        val bh=max(1,(height*ratio).roundToInt())
        val w=(bw*factor).roundToInt()
        val h=(bh*factor).roundToInt()
        require(w.toLong()*h<=MAX_PIXELS) { "放大后 ${w}×${h} 超过1200万像素，请降低倍率或基础最长边" }
        return ScalePlan(bw,bh,w,h)
    }

    fun window(base:Int,factor:Double,adjust:Boolean):Int {
        require(base in 11..151 && base%2==1 && factor in FACTORS)
        if(!adjust) return base
        val rounded=(base*factor).roundToInt()
        return if(rounded%2==0) rounded+1 else rounded
    }

    /** The caller owns both bitmaps; 1× returns the same bitmap without copying. */
    fun resize(source:Bitmap,plan:ScalePlan,method:ScaleInterpolation):Bitmap {
        require(source.width==plan.baseWidth && source.height==plan.baseHeight)
        require(plan.width>0 && plan.height>0 && plan.width.toLong()*plan.height<=MAX_PIXELS)
        if(plan.width==source.width && plan.height==source.height) return source
        require(OpenCVLoader.initLocal()) { "OpenCV 初始化失败" }
        val input=Mat()
        val output=Mat()
        try {
            Utils.bitmapToMat(source,input)
            Imgproc.resize(input,output,Size(plan.width.toDouble(),plan.height.toDouble()),0.0,0.0,
                if(method==ScaleInterpolation.BICUBIC) Imgproc.INTER_CUBIC else Imgproc.INTER_LANCZOS4)
            val result=Bitmap.createBitmap(plan.width,plan.height,Bitmap.Config.ARGB_8888)
            try {
                Utils.matToBitmap(output,result)
                return result
            } catch(e:Throwable) {
                result.recycle()
                throw e
            }
        } finally { input.release(); output.release() }
    }
}
