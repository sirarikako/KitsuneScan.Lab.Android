@file:OptIn(com.kitsunescan.restoration.ExperimentalRestorationApi::class)
package com.kitsunescan.lab

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kitsunescan.restoration.Backend
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LabPreferencesTest {
    @Test
    fun optionsSurviveNewStoreAndBackendOrderChange() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("lab-options-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        try {
            val backends = listOf(Backend.CPU, Backend.NPU)
            val original = LabConfig(importTile = 256, maxEdge = 1600, scaleIndex = 2,
                interpolationIndex = 1, scaleWindow = true, window = "71", offset = "17", mirror = true,
                colorEnabled = true, colorIndex = 0, colorMethodIndex = 1, colorStrength = 76,
                colorDilation = 2, backendIndex = 1, strict = true, blendIndex = 1,
                sampleEvery = 1, reuseSession = false, threads = 6)
            LabPreferences(prefs).apply {
                save(original, backends)
                saveComposition(1, 8)
                saveComparison(4)
            }
            val fresh = LabPreferences(prefs)
            assertEquals(original, fresh.load(backends))
            assertEquals(original.copy(backendIndex = 0), fresh.load(backends.reversed()))
            assertEquals(Backend.NPU.name, fresh.missingBackend(listOf(Backend.CPU)))
            assertEquals(1, fresh.mode())
            assertEquals(8, fresh.threshold())
            assertEquals(4, fresh.comparison())
            fresh.save(original.copy(window = "", offset = "99"), backends)
            assertEquals("71", fresh.load(backends).window)
            assertEquals("17", fresh.load(backends).offset)
            prefs.edit().putString("labConfigV1", "{broken").commit()
            assertEquals(LabConfig(), fresh.load(backends))
        } finally { prefs.edit().clear().commit() }
    }
}
