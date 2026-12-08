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

    @Test fun fullMaskAgainstWindowsRuleGoldenAndCancellation() {
        assertTrue(OpenCVLoader.initLocal())
        val w = 53; val h = 49
        val original = Mat(h,w,CvType.CV_8UC4,Scalar(245.0,245.0,245.0,255.0))
        try {
            for ((x,c) in listOf(
                4 to Scalar(210.0,25.0,25.0,255.0), 11 to Scalar(25.0,35.0,210.0,255.0),
                18 to Scalar(245.0,230.0,230.0,255.0), 25 to Scalar(225.0,225.0,245.0,255.0),
                32 to Scalar(0.0,0.0,0.0,255.0), 39 to Scalar(30.0,190.0,40.0,255.0),
                46 to Scalar(200.0,160.0,30.0,255.0))) {
                Imgproc.line(original,Point(x.toDouble(),5.0),Point(x.toDouble(),43.0),c,1)
            }
            Imgproc.rectangle(original,Point(9.0,15.0),Point(13.0,17.0),Scalar(200.0,60.0,75.0,255.0),-1)
            // SHA256 of full row-major 0/255 mask, computed from Windows detection rules with Python OpenCV 4.13.
            val gold = mapOf(
                InkDetection.HSV to listOf("5054c780b4f942cc6ef6722982a421e91f05cf2c128883eebeb6e8bb3ccfcedf","fc0525f4bded655fb6c6708a0861b9e7d866a0c7bb9139e1f1e7187f6f29d778"),
                InkDetection.RGB to listOf("9e5080ea6c98a3ef311e44a845d197a6c396c21ed014cf985cd75406900a3714","2eb7f922ccc1e5c90887e0a19a54806b2c25367203450d03f51353bd641d78a6"),
                InkDetection.LAB to listOf("fb25c60cb7aa2a9f9cf2eaf340b387203ded4ed6b9b5d88adddf2c12001275b8","9cdcb57413e7a04892890bb63c71bc57479be2385c2ac744dcc147447a4b913f"),
                InkDetection.LOCAL to listOf("9e5080ea6c98a3ef311e44a845d197a6c396c21ed014cf985cd75406900a3714","2eb7f922ccc1e5c90887e0a19a54806b2c25367203450d03f51353bd641d78a6"),
                InkDetection.COMBINED to listOf("9e5080ea6c98a3ef311e44a845d197a6c396c21ed014cf985cd75406900a3714","2eb7f922ccc1e5c90887e0a19a54806b2c25367203450d03f51353bd641d78a6")
            )
            for ((method, hashes) in gold) for (i in hashes.indices) {
                val copy = original.clone()
                try {
                    val result = ColorPreerase.apply(copy,ColorPreeraseOptions(true,method=method,strength=25+25*i,dilation=i),true,{false})
                    val mask = checkNotNull(result.mask)
                    val repaired = checkNotNull(result.repaired)
                    try {
                        val pixels = IntArray(w*h)
                        mask.getPixels(pixels,0,w,0,0,w,h)
                        val bytes = ByteArray(w*h) { (pixels[it] and 255).toByte() }
                        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
                            .joinToString("") { "%02x".format(it) }
                        assertEquals("method=$method strength=${25+25*i}",hashes[i],digest)
                        val before = ByteArray(w*h*4); original.get(0,0,before)
                        val after = ByteArray(w*h*4); copy.get(0,0,after)
                        for (j in bytes.indices) if (bytes[j] == 0.toByte()) {
                            for (c in 0..3) assertEquals(before[j*4+c],after[j*4+c])
                        }
                    } finally { mask.recycle(); repaired.recycle() }
                } finally { copy.release() }
            }
            val copy = original.clone()
            try {
                var checks = 0
                assertThrows(java.util.concurrent.CancellationException::class.java) {
                    ColorPreerase.apply(copy,ColorPreeraseOptions(true),true,{ ++checks > 5 })
                }
                val before = ByteArray(w*h*4); val after = ByteArray(w*h*4)
                original.get(0,0,before); copy.get(0,0,after)
                assertArrayEquals(before,after)
            } finally { copy.release() }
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
