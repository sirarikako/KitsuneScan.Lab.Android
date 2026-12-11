@file:OptIn(com.kitsunescan.restoration.ExperimentalRestorationApi::class)
package com.kitsunescan.lab

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kitsunescan.restoration.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LabPreferencesTest {
    @Test fun p2SettingsRoundTripAndOldDefaults() {
        val prefs = InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences("lab-p2-prefs-test", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("labCompositionV2", "{\"mode\":\"MASKED\",\"thresholdStep\":7}").commit()
        try {
            val store = LabPreferences(prefs)
            assertEquals(QualityComposition(AiOutputMode.MASKED, 0.35f), store.composition())
            val policy = QualityComposition(AiOutputMode.HYBRID, 0.4f, 0.7f,
                AiMaskExpansionMode.HYSTERESIS_CONNECTED, 3, AiMaskExpansionTarget.BOTH,
                0.73f, 0.22f, 7, false,
                ResidualCleanupOptions(true, 0.28f, 12, 1234, 0.67f),
                NoiseCleanupOptions(true, 31, 0.23f, false, 9))
            store.saveComposition(policy)
            store.saveComparison(LabComparison.INPUT_NOISE.ordinal)
            assertEquals(policy, LabPreferences(prefs).composition())
            assertEquals(LabComparison.INPUT_NOISE.ordinal, LabPreferences(prefs).comparison())
            store.saveComposition(QualityComposition())
            assertEquals(QualityComposition(), store.composition())
        } finally { prefs.edit().clear().commit() }
    }

    @Test
    fun migratesLegacyAndRoundTripsAllP1Parameters() {
        val prefs = InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences("lab-p1-prefs-test", Context.MODE_PRIVATE)
        prefs.edit().clear().putInt("labMode", 1).putInt("labThreshold", 18).putInt("labCompare", 4).commit()
        try {
            val store = LabPreferences(prefs)
            assertEquals(QualityComposition(AiOutputMode.MASKED, 0.9f), store.composition())
            assertEquals(4, store.comparison())
            val policy = QualityComposition(AiOutputMode.HYBRID, 0.35f, 0.85f,
                AiMaskExpansionMode.MORPHOLOGICAL, 3, AiMaskExpansionTarget.BOTH)
            store.saveComposition(policy)
            store.saveComparison(LabComparison.INPUT_ERASED.ordinal)
            val loaded = LabPreferences(prefs)
            assertEquals(policy, loaded.composition())
            assertEquals(LabComparison.INPUT_ERASED.ordinal, loaded.comparison())
            assertEquals("INPUT_ERASED", prefs.getString("labCompareV2", null))
            loaded.saveComposition(QualityComposition())
            assertEquals(QualityComposition(), loaded.composition())
        } finally { prefs.edit().clear().commit() }
    }

    @Test
    fun optionsSurviveNewStoreAndBackendOrderChange() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("lab-options-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        try {
            val backends = listOf(Backend.CPU, Backend.NPU)
            assertTrue(LabPreferences(prefs).load(backends).binarizationEnabled)
            prefs.edit().putString("labConfigV1", """{"binarizationEnabled":false}""").commit()
            assertEquals(LabPreprocessing.NONE, LabPreferences(prefs).load(backends).preprocessing)
            val original = LabConfig(importTile = 256, maxEdge = 1600, scaleIndex = 2, preprocessing = LabPreprocessing.COLOR_ENHANCEMENT,
                enhancement = ColorEnhancementOptions(backgroundEdge = 480, sharpen = false, gamma = 1.25),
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
