package com.kitsunescan.lab
import android.graphics.Bitmap
/** L2 post-processing boundary. Only deterministic input-grid restoration; no unapproved P2 region protection. */
object ContentProtection {
    fun restoreInputGrid(result:Bitmap,width:Int,height:Int,interpolation:ScaleInterpolation):Bitmap =
        InferenceScaleAdapter.resize(result,ScalePlan(result.width,result.height,width,height),interpolation)
}
