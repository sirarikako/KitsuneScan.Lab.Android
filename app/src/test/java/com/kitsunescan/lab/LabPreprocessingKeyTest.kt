@file:OptIn(com.kitsunescan.restoration.ExperimentalRestorationApi::class)

package com.kitsunescan.lab

import org.junit.Assert.*
import org.junit.Test

class LabPreprocessingKeyTest {
    @Test
    fun allModesTrackScaleBaseSizeAndEnabledColorSettings() {
        for (mode in LabPreprocessing.entries) {
            val config = LabConfig(preprocessing = mode, scaleIndex = 1, colorEnabled = true)
            val key = config.preprocessingKey()
            val activeChanges = listOf(
                config.copy(maxEdge = 1600), config.copy(scaleIndex = 2), config.copy(interpolationIndex = 1),
                config.copy(colorEnabled = false), config.copy(colorIndex = 0), config.copy(colorMethodIndex = 0),
                config.copy(colorStrength = 75), config.copy(colorDilation = 2),
                config.copy(preprocessing = LabPreprocessing.entries[(mode.ordinal + 1) % LabPreprocessing.entries.size])
            )
            activeChanges.forEach { assertNotEquals(mode.name, key, it.preprocessingKey()) }
            assertEquals(key, config.copy(backendIndex = 1, threads = 8, reuseSession = false, halo = 32,
                importTile = 256, strict = true, mirror = true, blendIndex = 0, sampleEvery = 1).preprocessingKey())
            assertTrue(config.colorOptions().enabled)
        }
    }

    @Test
    fun inactiveSettingsDoNotInvalidatePreview() {
        for (mode in LabPreprocessing.entries) {
            val config = LabConfig(preprocessing = mode)
            val key = config.preprocessingKey()
            assertEquals(key, config.copy(interpolationIndex = 1, colorIndex = 0, colorMethodIndex = 0,
                colorStrength = 75, colorDilation = 2).preprocessingKey())
            val gaussianChanges = listOf(config.copy(window = "71"), config.copy(offset = "12"), config.copy(scaleWindow = true))
            gaussianChanges.forEach { assertEquals(mode == LabPreprocessing.GAUSSIAN_BINARY, key != it.preprocessingKey()) }
            val enhancement = config.copy(enhancement = config.enhancement.copy(gamma = 1.9))
            assertEquals(mode == LabPreprocessing.COLOR_ENHANCEMENT || mode == LabPreprocessing.AUTO,
                key != enhancement.preprocessingKey())
        }
    }

    @Test
    fun autoOnlyTracksEnhancementOptionsWhenTheRecommendationCanUseThem() {
        val auto = LabConfig(preprocessing = LabPreprocessing.AUTO)
        val edited = auto.copy(enhancement = auto.enhancement.copy(gamma = 1.9))
        assertEquals(auto.preprocessingKey(LabPreprocessing.NONE), edited.preprocessingKey(LabPreprocessing.NONE))
        assertNotEquals(auto.preprocessingKey(LabPreprocessing.COLOR_ENHANCEMENT),
            edited.preprocessingKey(LabPreprocessing.COLOR_ENHANCEMENT))
    }

    @Test
    fun edgeParametersOnlyInvalidateWhenTheirStageUsesThem() {
        val config = LabConfig()
        assertNotEquals(config.preprocessingKey(), config.copy(border = config.border.copy(searchPercent = 3.0)).preprocessingKey())
        val shadowOnly = config.copy(border = config.border.copy(removeBorder = false))
        assertEquals(shadowOnly.preprocessingKey(),
            shadowOnly.copy(border = shadowOnly.border.copy(darkThreshold = 165, protectStrokes = false)).preprocessingKey())
        assertNotEquals(shadowOnly.preprocessingKey(),
            shadowOnly.copy(border = shadowOnly.border.copy(protectColor = false)).preprocessingKey())
        val disabled = shadowOnly.copy(border = shadowOnly.border.copy(compensateShadow = false))
        assertEquals(disabled.preprocessingKey(),
            disabled.copy(border = disabled.border.copy(searchPercent = 5.0, protectColor = false)).preprocessingKey())
    }

    @Test
    fun profileChangesInvalidateOnlyWhenTracingIsActive() {
        val config = LabConfig()
        val edited = config.copy(border = config.border.copy(profile = config.border.profile.copy(maxGap = 9)))
        assertNotEquals(config.preprocessingKey(), edited.preprocessingKey())
        val off = config.copy(border = config.border.copy(profile = config.border.profile.copy(enabled = false)))
        assertEquals(off.preprocessingKey(), off.copy(border = off.border.copy(
            profile = off.border.profile.copy(maxGap = 15, adaptiveLuma = false))).preprocessingKey())
        val shadowOnly = config.copy(border = config.border.copy(removeBorder = false))
        assertEquals(shadowOnly.preprocessingKey(), edited.copy(border = edited.border.copy(removeBorder = false)).preprocessingKey())
    }

    @Test
    fun boundaryAndNoiseCacheKeysReflectEffectiveOptions() {
        val defaults = LabConfig()
        assertNotEquals(defaults.preprocessingKey(), defaults.copy(border = defaults.border.copy(
            boundary = defaults.border.boundary.copy(maxSearchPercent = 6.0))).preprocessingKey())
        val legacy = defaults.copy(border = defaults.border.copy(boundary = defaults.border.boundary.copy(enabled = false)))
        assertEquals(legacy.preprocessingKey(), legacy.copy(border = legacy.border.copy(
            boundary = legacy.border.boundary.copy(maxSearchPercent = 6.0, cleanupResidual = false))).preprocessingKey())
        val disabled = defaults.copy(border = defaults.border.copy(removeBorder = false, compensateShadow = false))
        assertNotEquals(disabled.preprocessingKey(), disabled.copy(border = disabled.border.copy(
            boundary = disabled.border.boundary.copy(diagnoseNoise = true))).preprocessingKey())
    }
}
