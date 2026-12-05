package com.kitsunescan.lab

import com.kitsunescan.lab.tools.*
import com.kitsunescan.restoration.*

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

@RunWith(AndroidJUnit4::class)
class InferenceScaleSmokeTest {
    @Test fun realOpenCvResizeAndAlignedArchive() {
        val base=Bitmap.createBitmap(8,6,Bitmap.Config.ARGB_8888)
        try {
            for(y in 0 until 6) for(x in 0 until 8)
                base.setPixel(x,y,if((x+y)%2==0) 0xff000000.toInt() else 0xffffffff.toInt())
            val same=InferenceScaleAdapter.resize(base,InferenceScaleAdapter.plan(8,6,0,1.0),ScaleInterpolation.BICUBIC)
            assertSame(base,same)
            val plan=InferenceScaleAdapter.plan(8,6,0,2.0)
            for(method in ScaleInterpolation.values()) {
                val scaled=InferenceScaleAdapter.resize(base,plan,method)
                try {
                    assertEquals(16,scaled.width); assertEquals(12,scaled.height)
                    assertNotSame(base,scaled)
                    val result=LabResult(scaled,scaled,scaled,"fixture",0,0,0,false)
                    val bytes=ByteArrayOutputStream()
                    DiagnosticExport(scaled,result,JSONObject(),"",base).writeTo(bytes)
                    val sizes=mutableMapOf<String,Pair<Int,Int>>()
                    ZipInputStream(bytes.toByteArray().inputStream()).use { zip ->
                        while(true) {
                            val entry=zip.nextEntry ?: break
                            val data=zip.readBytes()
                            if(entry.name.endsWith(".png")) {
                                val image=BitmapFactory.decodeByteArray(data,0,data.size)
                                try { sizes[entry.name]=image.width to image.height }
                                finally { image.recycle() }
                            }
                            zip.closeEntry()
                        }
                    }
                    assertEquals(8 to 6,sizes["base_original.png"])
                    for(name in listOf("original.png","model_input.png","ai_raw.png","score.png"))
                        assertEquals(16 to 12,sizes[name])
                    assertEquals(0xff000000.toInt(),base.getPixel(0,0))
                    assertEquals(0xffffffff.toInt(),base.getPixel(1,0))
                } finally { scaled.recycle() }
            }
        } finally { base.recycle() }
    }
}
