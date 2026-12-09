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
            maxEdge = number("maxEdge", d.maxEdge, listOf(0, 1200, 1600, 2400)),
            scaleIndex = index("scale", ProcessingProfile.SUPPORTED_SCALES.map { it.toString() }, d.scaleIndex),
            interpolationIndex = index("interpolation", ScaleInterpolation.entries.map { it.name }, d.interpolationIndex),
            scaleWindow = j.optBoolean("scaleWindow", d.scaleWindow),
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
            put("maxEdge", c.maxEdge)
            put("scale", ProcessingProfile.SUPPORTED_SCALES[c.scaleIndex].toString())
            put("interpolation", ScaleInterpolation.entries[c.interpolationIndex].name)
            put("scaleWindow", c.scaleWindow)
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

    fun mode(): Int = runCatching { prefs.getInt("labMode", 0) }.getOrDefault(0).coerceIn(0, 1)
    fun threshold(): Int = runCatching { prefs.getInt("labThreshold", 10) }.getOrDefault(10).coerceIn(0, 20)
    fun comparison(): Int = runCatching { prefs.getInt("labCompare", 0) }.getOrDefault(0).coerceIn(0, 6)
    fun saveComposition(mode: Int, step: Int) { prefs.edit().putInt("labMode", mode).putInt("labThreshold", step).apply() }
    fun saveComparison(index: Int) { prefs.edit().putInt("labCompare", index).apply() }
}
