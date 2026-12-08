package com.kitsunescan.restoration

import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.android.OpenCVLoader
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Point
import org.opencv.imgproc.Imgproc

@OptIn(ExperimentalRestorationApi::class)
@RunWith(AndroidJUnit4::class)
class ColorPreeraseTest {
    @Test fun redBlueCombinationDilationAndUntouchedPixels() {
        assertTrue(OpenCVLoader.initLocal())
        val original = Mat(64, 80, CvType.CV_8UC4, Scalar(255.0,255.0,255.0,255.0))
        try {
            Imgproc.line(original,Point(10.0,8.0),Point(10.0,48.0),Scalar(200.0,30.0,30.0,255.0),1)
            Imgproc.line(original,Point(40.0,8.0),Point(40.0,48.0),Scalar(30.0,30.0,200.0,255.0),1)
            Imgproc.line(original,Point(65.0,8.0),Point(65.0,48.0),Scalar(0.0,0.0,0.0,255.0),1)
            fun check(colors: InkColors, dilation: Int, method: InkDetection): Int {
                val copy = original.clone()
                try {
                    val result = ColorPreerase.apply(copy,ColorPreeraseOptions(true,colors,method,50,dilation),true,{ false })
                    val mask = checkNotNull(result.mask)
                    val repaired = checkNotNull(result.repaired)
                    try {
                        assertEquals(if (colors != InkColors.BLUE) Color.WHITE else Color.BLACK,mask.getPixel(10,20))
                        assertEquals(if (colors != InkColors.RED) Color.WHITE else Color.BLACK,mask.getPixel(40,20))
                        assertEquals(Color.BLACK,mask.getPixel(65,20))
                        assertEquals(Color.BLACK,repaired.getPixel(65,20))
                        assertEquals(Color.WHITE,repaired.getPixel(0,0))
                        val a = IntArray(mask.width*mask.height)
                        mask.getPixels(a,0,mask.width,0,0,mask.width,mask.height)
                        return a.count { it == Color.WHITE }
                    } finally { mask.recycle(); repaired.recycle() }
                } finally { copy.release() }
            }
            for (method in InkDetection.entries) {
                check(InkColors.RED,0,method)
                check(InkColors.BLUE,0,method)
                val both = check(InkColors.RED_BLUE,0,method)
                assertTrue(check(InkColors.RED_BLUE,1,method) > both)
            }
        } finally { original.release() }
    }

    @Test fun weakColorAndUnsafeCoverage() {
        assertTrue(OpenCVLoader.initLocal())
        val pale = Mat(80,80,CvType.CV_8UC4,Scalar(255.0,255.0,255.0,255.0))
        try {
            Imgproc.line(pale,Point(10.0,10.0),Point(10.0,70.0),Scalar(245.0,230.0,230.0,255.0),1)
            val result = ColorPreerase.apply(pale,ColorPreeraseOptions(true,InkColors.RED,InkDetection.COMBINED,75),true,{false})
            try { assertEquals(Color.WHITE,result.mask!!.getPixel(10,20)) }
            finally { result.mask?.recycle(); result.repaired?.recycle() }
        } finally { pale.release() }
        for (method in InkDetection.entries) {
            val solid = Mat(32,32,CvType.CV_8UC4,Scalar(200.0,30.0,30.0,255.0))
            try {
                // LOCAL intentionally rejects uniform paper tint, not an oversized mask.
                if (method == InkDetection.LOCAL) {
                    val result = ColorPreerase.apply(solid,ColorPreeraseOptions(true,method=method),true,{false})
                    try { assertEquals(Color.BLACK,result.mask!!.getPixel(10,10)) }
                    finally { result.mask?.recycle(); result.repaired?.recycle() }
                } else assertThrows(IllegalArgumentException::class.java) {
                    ColorPreerase.apply(solid,ColorPreeraseOptions(true,method=method),false,{false})
                }
            } finally { solid.release() }
        }
    }
}
