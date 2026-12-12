@file:OptIn(com.kitsunescan.restoration.ExperimentalRestorationApi::class)
package com.kitsunescan.lab

import android.content.SharedPreferences
import com.kitsunescan.restoration.*
import org.json.JSONObject

internal class LabPreferences(private val prefs: SharedPreferences) {
    private fun read(): JSONObject = runCatching {
        JSONObject(prefs.getString("labConfigV1", "{}") ?: "{}")
    }.getOrElse { JSONObject() }

    fun load(backends: List<Backend>): LabConfig {
        val j = read()
        val d = LabConfig()
        fun number(key: String, default: Int, allowed: Iterable<Int>) = j.optInt(key, default).takeIf { it in allowed } ?: default
        fun index(key: String, names: List<String>, default: Int): Int =
            names.indexOf(j.optString(key)).takeIf { it >= 0 } ?: default
        val w = j.optString("window", d.window).toIntOrNull()?.takeIf { it in 11..151 && it % 2 == 1 }
        val o = j.optString("offset", d.offset).toIntOrNull()?.takeIf { it in 0..30 }
        return d.copy(
            importTile = number("importTile", d.importTile, listOf(256, 512)),
            halo = number("halo", d.halo, QualityInferenceOptions.SUPPORTED_HALOS),
            maxEdge = number("maxEdge", d.maxEdge, listOf(0, 1200, 1600, 2400)),
            scaleIndex = index("scale", ProcessingProfile.SUPPORTED_SCALES.map { it.toString() }, d.scaleIndex),
            interpolationIndex = index("interpolation", ScaleInterpolation.entries.map { it.name }, d.interpolationIndex),
            scaleWindow = j.optBoolean("scaleWindow", d.scaleWindow),
            preprocessing = LabPreprocessing.entries.find { it.name == j.optString("preprocessing") }
                ?: if (j.optBoolean("binarizationEnabled", true)) LabPreprocessing.GAUSSIAN_BINARY else LabPreprocessing.NONE,
            enhancement = j.optJSONObject("enhancement")?.readColorEnhancement() ?: d.enhancement,
            border = j.optJSONObject("border_cleanup")?.readBorderCleanup() ?: d.border,
            window = w?.toString() ?: d.window,
            offset = o?.toString() ?: d.offset,
            mirror = j.optBoolean("mirror", d.mirror),
            colorEnabled = j.optBoolean("colorEnabled", d.colorEnabled),
            colorIndex = index("color", InkColors.entries.map { it.name }, d.colorIndex),
            colorMethodIndex = index("colorMethod", InkDetection.entries.map { it.name }, d.colorMethodIndex),
            colorStrength = number("colorStrength", d.colorStrength, 0..100),
            colorDilation = number("colorDilation", d.colorDilation, 0..3),
            backendIndex = index("backend", backends.map { it.name }, d.backendIndex),
            strict = j.optBoolean("strict", d.strict),
            blendIndex = index("blend", BlendMode.entries.map { it.name }, d.blendIndex),
            sampleEvery = number("sampleEvery", d.sampleEvery, listOf(1, 8)),
            reuseSession = j.optBoolean("reuseSession", d.reuseSession),
            threads = number("threads", d.threads, listOf(1, 2, 4, 6, 8))
        )
    }

    fun missingBackend(backends: List<Backend>): String? =
        read().optString("backend").takeIf { it.isNotEmpty() && backends.none { backend -> backend.name == it } }

    fun save(c: LabConfig, backends: List<Backend>, unavailableBackend: String? = null) {
        val old = read()
        val j = JSONObject().apply {
            put("importTile", c.importTile)
            put("halo", c.halo)
            put("maxEdge", c.maxEdge)
            put("scale", ProcessingProfile.SUPPORTED_SCALES[c.scaleIndex].toString())
            put("interpolation", ScaleInterpolation.entries[c.interpolationIndex].name)
            put("scaleWindow", c.scaleWindow)
            put("preprocessing", c.preprocessing.name)
            put("enhancement", c.enhancement.toJson())
            put("border_cleanup", c.border.toJson())
            put("binarizationEnabled", c.binarizationEnabled)
            put("window", c.window.takeIf { it.toIntOrNull()?.let { n -> n in 11..151 && n % 2 == 1 } == true } ?: old.optString("window", "101"))
            put("offset", c.offset.takeIf { it.toIntOrNull()?.let { n -> n in 0..30 } == true } ?: old.optString("offset", "10"))
            put("mirror", c.mirror)
            put("colorEnabled", c.colorEnabled)
            put("color", InkColors.entries[c.colorIndex].name)
            put("colorMethod", InkDetection.entries[c.colorMethodIndex].name)
            put("colorStrength", c.colorStrength)
            put("colorDilation", c.colorDilation)
            put("backend", unavailableBackend ?: backends[c.backendIndex].name)
            put("strict", c.strict)
            put("blend", BlendMode.entries[c.blendIndex].name)
            put("sampleEvery", c.sampleEvery)
            put("reuseSession", c.reuseSession)
            put("threads", c.threads)
        }
        prefs.edit().putString("labConfigV1", j.toString()).apply()
    }

    fun composition(): QualityComposition {
        val legacyMode = runCatching { prefs.getInt("labMode", 0) }.getOrDefault(0).coerceIn(0, 1)
        val legacyStep = runCatching { prefs.getInt("labThreshold", 10) }.getOrDefault(10).coerceIn(0, 20)
        val fallback = QualityComposition(AiOutputMode.entries[legacyMode], legacyStep / 20f)
        val j = runCatching { JSONObject(prefs.getString("labCompositionV2", "{}") ?: "{}") }.getOrElse { JSONObject() }
        val mode = AiOutputMode.entries.find { it.name == j.optString("mode") } ?: fallback.mode
        fun step(name: String, default: Int) = j.optInt(name, default).coerceIn(0, 20)
        val threshold = step("thresholdStep", legacyStep)
        val hard = step("hardEraseStep", 16).let { if (mode == AiOutputMode.HYBRID) maxOf(it, threshold) else it }
        val expansion = AiMaskExpansionMode.entries.find { it.name == j.optString("expansionMode") } ?: AiMaskExpansionMode.NONE
        fun score(key: String, default: Float): Float =
            j.optDouble(key, default.toDouble()).toFloat().takeIf { it.isFinite() && it in 0f..1f } ?: default
        val candidate = score("connectedCandidateThreshold", 0.1f)
        val seed = score("connectedSeedThreshold", 0.8f).let {
            if (expansion == AiMaskExpansionMode.HYSTERESIS_CONNECTED) maxOf(it, candidate) else it
        }
        return QualityComposition(mode, threshold / 20f, hard / 20f, expansion,
            j.optInt("dilationRadius", 0).coerceIn(0, 8),
            AiMaskExpansionTarget.entries.find { it.name == j.optString("expansionTarget") } ?: AiMaskExpansionTarget.REPLACEMENT_ONLY,
            connectedSeedThreshold = seed, connectedCandidateThreshold = candidate,
            connectedMaxDistance = j.optInt("connectedMaxDistance", 4).coerceIn(1, 12),
            connectedRestrictNearOriginalInk = j.optBoolean("connectedRestrictNearOriginalInk", true),
            residualCleanup = ResidualCleanupOptions(
                enabled = j.optBoolean("residualEnabled", false),
                minCandidateScore = score("residualMinCandidateScore", 0.15f),
                maxNeighborDistance = j.optInt("residualMaxNeighborDistance", 2).coerceIn(1, 12),
                maxComponentArea = j.optInt("residualMaxComponentArea", 400).coerceIn(1, 5000),
                minScorePixelRatio = score("residualMinScorePixelRatio", 0.35f)
            ),
            noiseCleanup = NoiseCleanupOptions(
                enabled = j.optBoolean("noiseEnabled", false),
                maxNoiseArea = j.optInt("noiseMaxArea", 16).coerceIn(1, 200),
                minScoreEvidence = score("noiseMinScoreEvidence", 0.15f),
                requireNearAiErased = j.optBoolean("noiseRequireNearAiErased", true),
                maxNeighborDistance = j.optInt("noiseMaxNeighborDistance", 4).coerceIn(1, 12)
            ))
    }
    fun mode(): Int = composition().mode.ordinal
    fun threshold(): Int = kotlin.math.round(composition().handwritingThreshold * 20).toInt()
    fun comparison(): Int {
        val name = runCatching { prefs.getString("labCompareV2", null) }.getOrNull()
        if (name != null) return LabComparison.entries.indexOfFirst { it.name == name }.coerceAtLeast(0)
        return runCatching { prefs.getInt("labCompare", 0) }.getOrDefault(0).coerceIn(0, 6)
    }
    fun saveComposition(mode: Int, step: Int) = saveComposition(QualityComposition(AiOutputMode.entries[mode], step / 20f))
    fun saveComposition(policy: QualityComposition) {
        val j = JSONObject().put("mode", policy.mode.name)
            .put("thresholdStep", kotlin.math.round(policy.handwritingThreshold * 20).toInt())
            .put("hardEraseStep", kotlin.math.round(policy.hardEraseThreshold * 20).toInt())
            .put("expansionMode", policy.expansionMode.name).put("dilationRadius", policy.dilationRadius)
            .put("expansionTarget", policy.expansionTarget.name)
            .put("connectedSeedThreshold", policy.connectedSeedThreshold.toDouble())
            .put("connectedCandidateThreshold", policy.connectedCandidateThreshold.toDouble())
            .put("connectedMaxDistance", policy.connectedMaxDistance)
            .put("connectedRestrictNearOriginalInk", policy.connectedRestrictNearOriginalInk)
            .put("residualEnabled", policy.residualCleanup.enabled)
            .put("residualMinCandidateScore", policy.residualCleanup.minCandidateScore.toDouble())
            .put("residualMaxNeighborDistance", policy.residualCleanup.maxNeighborDistance)
            .put("residualMaxComponentArea", policy.residualCleanup.maxComponentArea)
            .put("residualMinScorePixelRatio", policy.residualCleanup.minScorePixelRatio.toDouble())
            .put("noiseEnabled", policy.noiseCleanup.enabled)
            .put("noiseMaxArea", policy.noiseCleanup.maxNoiseArea)
            .put("noiseMinScoreEvidence", policy.noiseCleanup.minScoreEvidence.toDouble())
            .put("noiseRequireNearAiErased", policy.noiseCleanup.requireNearAiErased)
            .put("noiseMaxNeighborDistance", policy.noiseCleanup.maxNeighborDistance)
        prefs.edit().putString("labCompositionV2", j.toString()).apply()
    }
    fun saveComparison(index: Int) {
        prefs.edit().putString("labCompareV2", LabComparison.entries[index].name).apply()
    }
}
