package com.kitsunescan.consumer
import android.graphics.BitmapFactory
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
@RunWith(AndroidJUnit4::class)
class ConsumerSmokeTest {
    @Test fun publishedAarRunsUnderR8() {
        val inst=InstrumentationRegistry.getInstrumentation()
        val model=File(inst.targetContext.cacheDir,"smoke.onnx")
        inst.context.assets.open("generated/strnet2-256.onnx").use { input -> model.outputStream().use { input.copyTo(it) } }
        val sha=MessageDigest.getInstance("SHA-256").digest(model.readBytes()).joinToString("") { "%02x".format(it) }
        val source=inst.context.assets.open("generated/256-source.png").use { BitmapFactory.decodeStream(it) }
        try {
            for(scale in listOf(1.0,1.5,2.0,2.5)) {
                val result=SmokeHarness.run(model,sha,source,scale)
                assertEquals(source.width,result.width)
                assertEquals(source.height,result.height)
                result.recycle()
            }
        } finally { source.recycle();model.delete() }
    }
}
