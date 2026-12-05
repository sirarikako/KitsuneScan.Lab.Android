package com.kitsunescan.lab

import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class R8ReleaseSmokeTest {
    @Test
    fun minifiedReleaseRunsNativeBlendOpenCvAndOrt() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val model = File(inst.targetContext.cacheDir, "r8-smoke-256.onnx")
        inst.context.assets.open("generated/strnet2-256.onnx").use { src ->
            model.outputStream().use { src.copyTo(it) }
        }
        val source = inst.context.assets.open("generated/256-source.png").use {
            requireNotNull(BitmapFactory.decodeStream(it))
        }
        try {
            val out = R8SmokeHarness.verifyMinifiedEngine(model, "r8-fixture", source, 256)
            try {
                assertEquals(647, out.width)
                assertEquals(626, out.height)
            } finally {
                out.recycle()
            }
        } finally {
            source.recycle()
            model.delete()
        }
    }
}
