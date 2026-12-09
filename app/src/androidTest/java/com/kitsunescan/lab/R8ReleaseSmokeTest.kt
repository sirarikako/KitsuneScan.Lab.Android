package com.kitsunescan.lab

import android.graphics.BitmapFactory
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class R8ReleaseSmokeTest {
    @Test
    fun minifiedReleaseStartsAndRecreatesComposeWorkspace() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.recreate()
        }
    }

    @Test
    fun minifiedReleaseRestoresInputGridAcrossAllScales() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val model = File(inst.targetContext.cacheDir, "r8-smoke-256.onnx")
        inst.context.assets.open("generated/strnet2-256.onnx").use { src ->
            model.outputStream().use { src.copyTo(it) }
        }
        val sha = MessageDigest.getInstance("SHA-256")
            .digest(model.readBytes())
            .joinToString("") { "%02x".format(it) }
        val source = inst.context.assets.open("generated/256-source.png").use {
            requireNotNull(BitmapFactory.decodeStream(it))
        }
        try {
            for (scale in listOf(1.0, 1.5, 2.0, 2.5)) {
                val out = R8SmokeHarness.verifyMinifiedEngine(model, sha, source, scale)
                try {
                    assertEquals(source.width, out.width)
                    assertEquals(source.height, out.height)
                } finally {
                    out.recycle()
                }
            }
        } finally {
            source.recycle()
            model.delete()
        }
    }
}
