package com.kitsunescan.lab

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class NativeSmokeTest {
    private val inst=InstrumentationRegistry.getInstrumentation()
    private fun asset(name:String)=inst.context.assets.open("generated/$name")
    private fun bitmap(name:String)=asset(name).use { requireNotNull(BitmapFactory.decodeStream(it)) }
    private fun file(name:String)=File(inst.targetContext.cacheDir,name).apply {
        asset(name).use { src -> outputStream().use { src.copyTo(it) } }
    }
    private fun assertPixels(expected:Bitmap,actual:Bitmap,tolerance:Int) {
        assertEquals(expected.width,actual.width); assertEquals(expected.height,actual.height)
        val a=IntArray(expected.width*expected.height); val b=IntArray(a.size)
        expected.getPixels(a,0,expected.width,0,0,expected.width,expected.height)
        actual.getPixels(b,0,actual.width,0,0,actual.width,actual.height)
        var max=0
        for(i in a.indices) for(shift in listOf(0,8,16)) {
            max=maxOf(max,abs(((a[i] shr shift) and 255)-((b[i] shr shift) and 255)))
        }
        assertTrue("maximum RGB delta=$max, allowed=$tolerance",max<=tolerance)
    }
    @Test fun realNativeRuntimeAndPcTilingParity() {
        for(tile in listOf(256,512)) {
            val model=file("strnet2-$tile.onnx")
            try {
                val source=bitmap("$tile-source.png")
                val updates=mutableListOf<Int>()
                val result=Engine.run(model,source,tile,101,10,2,{false}) { done,total ->
                    assertEquals(Tiles.count(source.width,source.height,tile),total)
                    updates.add(done)
                }
                assertEquals((1..Tiles.count(source.width,source.height,tile)).toList(),updates)
                assertTrue(result.log.contains("CPUExecutionProvider"))
                assertTrue(result.log.contains("ORT.run"))
                assertPixels(bitmap("$tile-pre.png"),requireNotNull(result.preprocessed),0)
                assertPixels(bitmap("$tile-result.png"),result.result,1)
                assertPixels(bitmap("$tile-score.png"),requireNotNull(result.score),1)
                try {
                    Engine.run(model,source,tile,101,10,2,{true}) { _,_-> }
                    fail("Cancellation must throw")
                } catch(_:CancellationException) {}
                try {
                    Engine.run(model,source,if(tile==256)512 else 256,101,10,2,{false}) { _,_-> }
                    fail("Model shape mismatch must throw")
                } catch(_:IllegalArgumentException) {}
            } finally { model.delete() }
        }
    }
    @Test fun encryptedImportAuthenticatesAndPreservesPreviousFile() {
        val target=File(inst.targetContext.cacheDir,"import-test.onnx")
        try {
            target.writeText("previous")
            try {
                asset("synthetic-encrypted.zip").use { ModelFiles.importModel(it,target,256,"wrong".toCharArray()) }
                fail("Wrong password must fail")
            } catch(_:Exception) {}
            assertEquals("previous",target.readText())
            val hash=asset("synthetic-encrypted.zip").use { ModelFiles.importModel(it,target,256,"synthetic-test-password".toCharArray()) }
            val expected=asset("strnet2-256.onnx").use { src ->
                val md=MessageDigest.getInstance("SHA-256")
                val buffer=ByteArray(8192)
                while(true) { val n=src.read(buffer); if(n<0)break; md.update(buffer,0,n) }
                md.digest().joinToString(""){"%02x".format(it)}
            }
            assertEquals(expected,hash)
            assertArrayEquals(asset("strnet2-256.onnx").use { it.readBytes() },target.readBytes())
            try {
                asset("synthetic-encrypted.zip").use { ModelFiles.importModel(it,target,512,"synthetic-test-password".toCharArray()) }
                fail("Wrong tile must fail")
            } catch(_:Exception) {}
            assertArrayEquals(asset("strnet2-256.onnx").use { it.readBytes() },target.readBytes())
        } finally { target.delete() }
    }
    @Test fun profileParserRejectsSilentFallback() {
        val trace=File(inst.targetContext.cacheDir,"trace-test.json")
        try {
            trace.writeText("""[
              {"cat":"Node","name":"conv_kernel_time","dur":1500,"args":{"provider":"CPUExecutionProvider"}},
              {"cat":"Node","name":"fused_kernel_time","dur":2000,"args":{"provider":"QNNExecutionProvider"}},
              {"cat":"Node","name":"fused_fence_before","dur":5,"args":{"provider":"QNNExecutionProvider"}},
              {"cat":"Session","name":"model_run","dur":9999,"args":{}}
            ]""")
            val r=ProviderTrace.read(trace)
            assertEquals(ProviderStats(1,1500L),r.providers["CPUExecutionProvider"])
            assertEquals(ProviderStats(1,2000L),r.providers["QNNExecutionProvider"])
            r.requireBackend(Backend.GPU,false)
            try { r.requireBackend(Backend.GPU,true); fail("Strict mode must reject CPU fallback") }
            catch(_:IllegalArgumentException) {}
            try { r.requireBackend(Backend.XNNPACK,false); fail("Missing target EP must fail") }
            catch(_:IllegalArgumentException) {}
        } finally { trace.delete() }
    }
    @Test fun tinyProbeRunsOnCpu() {
        val model=inst.targetContext.assets.open("backend-probe.b64").bufferedReader().use {
            android.util.Base64.decode(it.readText(),android.util.Base64.DEFAULT)
        }
        val report=BackendDiagnostics.probe(model,inst.targetContext.cacheDir,inst.targetContext.applicationInfo.nativeLibraryDir,Backend.CPU,2)
        assertTrue(report,report.contains("硬件探针通过"))
        assertTrue(report,report.contains("CPUExecutionProvider"))
    }
    @Test fun nativeAndClassicWholePageMatchExactly() {
        for(tile in listOf(256,512)) {
            val model=file("strnet2-$tile.onnx")
            try {
                val source=bitmap("$tile-source.png")
                val classic=Engine.run(model,source,tile,101,10,2,{false},blendMode=BlendMode.CLASSIC,sampleEvery=1){_,_->}
                val bulk=Engine.run(model,source,tile,101,10,2,{false},blendMode=BlendMode.BULK){_,_->}
                val native=Engine.run(model,source,tile,101,10,2,{false},blendMode=BlendMode.NATIVE){_,_->}
                for(actual in listOf(bulk,native)) {
                    assertPixels(classic.result,actual.result,0)
                    assertPixels(requireNotNull(classic.score),requireNotNull(actual.score),0)
                }
            } finally { model.delete() }
        }
    }
    @Test fun nativeAccumulationMatchesKotlinExactly() {
        val tile=256
        val rows=Tiles.step(tile)+2*Tiles.MARGIN
        val w=177; val h=165
        val weights=FloatArray(rows){Tiles.weight(it,Tiles.step(tile))}
        val random=kotlin.random.Random(887)
        val rgb=FloatArray(3*tile*tile){random.nextFloat()*1.2f-.1f}
        val score=FloatArray(rgb.size){random.nextFloat()*1.2f-.1f}
        val a=FloatArray(w*rows*5); val b=FloatArray(a.size)
        for(x in listOf(0,128)) {
            TileBlend.accumulate(a,rgb,score,weights,w,h,x,0,tile)
            NativeBlend.accumulate(b,rgb,score,weights,w,h,x,0,tile)
        }
        assertArrayEquals(a,b,0f)
    }
    @Test fun sessionReuseMatchesColdAndInvalidatesOnSettingsChange() {
        val tile=256
        val model=file("strnet2-$tile.onnx")
        val cache=SessionCache()
        try {
            val source=bitmap("$tile-source.png")
            fun run(threads:Int=2,identity:String="fixture",cancel:()->Boolean={false}) =
                Engine.run(model,source,tile,101,10,threads,cancel,
                    sessionCache=cache,modelIdentity=identity){_,_->}
            val cold=run()
            assertTrue(cold.log,cold.log.contains("Session: 新建"))
            assertTrue(cache.hasVerifiedSession)
            val warm=run()
            assertTrue(warm.log,warm.log.contains("Session: 复用"))
            assertTrue(warm.log,warm.log.contains("复用 Session 的首次已验证 EP"))
            assertPixels(cold.result,warm.result,0)
            assertPixels(requireNotNull(cold.score),requireNotNull(warm.score),0)
            val changedThreads=run(1)
            assertTrue(changedThreads.log,changedThreads.log.contains("Session: 新建"))
            val changedIdentity=run(1,"fixture-new")
            assertTrue(changedIdentity.log,changedIdentity.log.contains("Session: 新建"))
            // Cancel after session acquisition / first tile. No failed session may be reused.
            var checks=0
            try { run(1,"fixture-new"){ ++checks>=5 }; fail("Must cancel") }
            catch(_:CancellationException) {}
            assertFalse(cache.hasVerifiedSession)
            assertTrue(run(1,"fixture-new").log.contains("Session: 新建"))
            cache.close()
            assertFalse(cache.hasVerifiedSession)
        } finally { cache.close(); model.delete() }
    }
}
