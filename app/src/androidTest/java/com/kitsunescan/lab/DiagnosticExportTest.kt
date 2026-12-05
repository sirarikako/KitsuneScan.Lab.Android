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
class DiagnosticExportTest {
    @Test fun archivePreservesAlignedPixelsAndRunSnapshot() {
        val original=Bitmap.createBitmap(3,2,Bitmap.Config.ARGB_8888).apply { eraseColor(0xffaabbcc.toInt()) }
        val input=Bitmap.createBitmap(3,2,Bitmap.Config.ARGB_8888).apply { eraseColor(0xff000000.toInt()) }
        val raw=Bitmap.createBitmap(3,2,Bitmap.Config.ARGB_8888).apply { eraseColor(0xffffffff.toInt()) }
        val score=Bitmap.createBitmap(3,2,Bitmap.Config.ARGB_8888).apply { eraseColor(0xff808080.toInt()) }
        try {
            val parameters=JSONObject().put("window",101).put("model_sha256","fixture")
            val result=LabResult(raw,input,score,"run",12,8,50,true)
            val snapshot=DiagnosticExport(original,result,parameters,"completed run")
            parameters.put("window",51)
            val bytes=ByteArrayOutputStream()
            snapshot.writeTo(bytes)
            val files=mutableMapOf<String,ByteArray>()
            ZipInputStream(bytes.toByteArray().inputStream()).use { zip ->
                while(true) {
                    val entry=zip.nextEntry ?: break
                    assertFalse(files.containsKey(entry.name))
                    files[entry.name]=zip.readBytes()
                    zip.closeEntry()
                }
            }
            val images=mapOf("original.png" to original,"model_input.png" to input,
                "ai_raw.png" to raw,"score.png" to score)
            assertEquals(images.keys+setOf("metadata.json","run_log.txt"),files.keys)
            for((name,expected) in images) {
                val encoded=files.getValue(name)
                val actual=BitmapFactory.decodeByteArray(encoded,0,encoded.size)
                try {
                    assertEquals(expected.width,actual.width); assertEquals(expected.height,actual.height)
                    for(y in 0 until actual.height) for(x in 0 until actual.width)
                        assertEquals(expected.getPixel(x,y),actual.getPixel(x,y))
                } finally { actual.recycle() }
            }
            val meta=JSONObject(files.getValue("metadata.json").toString(Charsets.UTF_8))
            assertEquals(101,meta.getInt("window"))
            assertEquals("fixture",meta.getString("model_sha256"))
            assertEquals(3,meta.getInt("width")); assertEquals(2,meta.getInt("height"))
            assertFalse(meta.getBoolean("score_float_available"))
            assertEquals("completed run",files.getValue("run_log.txt").toString(Charsets.UTF_8))
        } finally { listOf(original,input,raw,score).forEach { it.recycle() } }
    }

    @Test fun rejectsMismatchedDimensions() {
        val a=Bitmap.createBitmap(2,2,Bitmap.Config.ARGB_8888)
        val b=Bitmap.createBitmap(1,2,Bitmap.Config.ARGB_8888)
        try {
            val snapshot=DiagnosticExport(a,LabResult(b,a,a,"",0,0,0,false),JSONObject(),"")
            try { snapshot.writeTo(ByteArrayOutputStream()); fail("must reject misaligned images") }
            catch(_:IllegalArgumentException) {}
        } finally { a.recycle(); b.recycle() }
    }
}
