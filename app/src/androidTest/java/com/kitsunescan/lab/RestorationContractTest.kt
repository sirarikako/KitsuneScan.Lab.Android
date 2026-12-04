package com.kitsunescan.lab

import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CancellationException

@RunWith(AndroidJUnit4::class)
class RestorationContractTest {
    @Test fun lifecycleAndInputGrid() {
        val inst=InstrumentationRegistry.getInstrumentation()
        val source=inst.context.assets.open("generated/256-source.png").use { BitmapFactory.decodeStream(it) }
        val path=File(inst.targetContext.cacheDir,"contract.onnx")
        inst.context.assets.open("generated/strnet2-256.onnx").use { input -> path.outputStream().use { input.copyTo(it) } }
        val hash=MessageDigest.getInstance("SHA-256").digest(path.readBytes()).joinToString("") { "%02x".format(it) }
        val model=ModelPackage("synthetic","1",hash,path,256)
        val engine=AndroidRestorationEngine(idleTimeoutMs=2000)
        val runtime=RuntimeConfig(threads=2,diagnostics=true)
        fun dispose(out:RestorationOutput) {
            listOfNotNull(out.images.result,out.inferenceResult,out.images.preprocessed,out.images.score).distinct().forEach { it.recycle() }
        }
        try {
            val a=engine.restore(model,source,ProcessingProfile(scale=1.5),runtime) { _,_ ->
                try { engine.releaseSession(); fail("reentrant release accepted") } catch(_:IllegalStateException) {}
            }
            assertEquals(source.width,a.images.result.width)
            assertEquals(source.height,a.images.result.height)
            assertEquals(647,a.effectiveConfig.inferenceWidth)
            assertEquals(626,a.effectiveConfig.inferenceHeight)
            assertEquals(647.0/431,a.effectiveConfig.mapping.inferenceScaleX,1e-10)
            assertEquals(AlignmentSemantics.INPUT_GRID_RESTORED_CONTENT_UNVERIFIED,a.alignment)
            assertEquals(647,a.inferenceResult!!.width)
            assertEquals(626,a.images.score!!.height)
            dispose(a)
            val b=engine.restore(model,source,ProcessingProfile(),runtime)
            assertTrue(b.images.sessionHit)
            dispose(b)
            val deadline=android.os.SystemClock.elapsedRealtime()+5000
            while(engine.hasCachedSession() && android.os.SystemClock.elapsedRealtime()<deadline) Thread.sleep(20)
            assertFalse(engine.hasCachedSession())
            val cold=engine.restore(model,source,ProcessingProfile(),runtime)
            assertFalse(cold.images.sessionHit); dispose(cold)
            engine.signal(LifecycleSignal.MEMORY_PRESSURE)
            assertFalse(engine.hasCachedSession())
            var cancelled=false
            try {
                engine.restore(model,source,ProcessingProfile(),runtime,{cancelled}) { _,_-> cancelled=true }
                fail("cancelled processing returned output")
            } catch(_:CancellationException) {}
            assertFalse(engine.hasCachedSession())
            val changed=engine.restore(model,source,ProcessingProfile(),runtime.copy(threads=1))
            assertFalse(changed.images.sessionHit); dispose(changed)
            val other=File(path.parentFile,"contract-copy.onnx")
            try {
                path.copyTo(other,overwrite=true)
                val switched=engine.restore(model.copy(id="other",file=other),source,ProcessingProfile(),runtime.copy(threads=1))
                assertFalse(switched.images.sessionHit); dispose(switched)
            } finally { engine.releaseSession(); other.delete() }
            assertFalse(source.isRecycled)
        } finally { engine.close(); path.delete(); source.recycle() }
    }
}
