@file:OptIn(com.kitsunescan.restoration.ExperimentalRestorationApi::class)

package com.kitsunescan.lab

import android.graphics.Bitmap
import com.kitsunescan.restoration.ColorPreeraseOptions
import org.json.JSONArray
import org.json.JSONObject

internal data class ImageAnalysisKey(
    val contentSha256: String,
    val maxEdge: Int,
    val version: Int = ImageStateAnalyzer.VERSION
)

internal class ImageAnalysisCache {
    // All callers use the Lab's serial worker. Values never own source pixels.
    private val entries = object : LinkedHashMap<ImageAnalysisKey, ImageStateAnalysis>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ImageAnalysisKey, ImageStateAnalysis>?) =
            size > 12
    }

    fun getOrAnalyze(key: ImageAnalysisKey, analyze: () -> ImageStateAnalysis): ImageStateAnalysis =
        entries[key] ?: analyze().also { if (!it.failed) entries[key] = it }
}

internal fun analyzeBitmap(bitmap: Bitmap, cancelled: () -> Boolean): ImageStateAnalysis =
    ImageStateAnalyzer.analyze(bitmap.width, bitmap.height, cancelled) { y, row ->
        bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
    }

internal data class PreprocessingDecision(
    val requested: LabPreprocessing,
    val analysis: ImageStateAnalysis,
    val color: ColorPreeraseOptions
) {
    val effective = if (requested == LabPreprocessing.AUTO) analysis.recommended else requested
    val enhance get() = effective == LabPreprocessing.COLOR_ENHANCEMENT
    val binarize get() = effective == LabPreprocessing.GAUSSIAN_BINARY
    val summary get() = "预处理：选择 ${requested.label} · ${analysis.state.label} · " +
        "推荐 ${analysis.recommended.label} · 实际 ${effective.label} · " +
        "彩笔预擦除 ${if (color.enabled) "开启" else "关闭"} · 分析 ${analysis.durationMs}ms" +
        if (analysis.failed) "（分析失败）" else ""

    fun toJson() = JSONObject().apply {
        put("algorithm_version", ImageStateAnalyzer.VERSION)
        put("state", analysis.state.name)
        put("confidence", analysis.confidence.name)
        put("recommended_preprocessing", analysis.recommended.name)
        put("requested_preprocessing", requested.name)
        put("effective_preprocessing", effective.name)
        put("color_preerase", color.enabled)
        put("analysis_width", analysis.width)
        put("analysis_height", analysis.height)
        put("analysis_duration_ms", analysis.durationMs)
        put("reason_codes", JSONArray(analysis.reasons.map { it.name }))
        put("thresholds", JSONObject(ImageStateAnalyzer.thresholds))
        analysis.metrics?.let { m ->
            put("metrics", JSONObject().apply {
                put("luma_p10", m.globalP10)
                put("luma_p50", m.globalP50)
                put("luma_p90", m.globalP90)
                put("luma_p95", m.globalP95)
                put("luma_p99", m.globalP99)
                put("near_white_ratio", m.nearWhite)
                put("near_black_ratio", m.nearBlack)
                put("middle_gray_ratio", m.middleGray)
                put("binary_extreme_ratio", m.binaryExtremes)
                put("colored_pixel_ratio", m.colored)
                put("background_median", m.backgroundMedian ?: JSONObject.NULL)
                put("background_p10", m.backgroundP10 ?: JSONObject.NULL)
                put("background_p90", m.backgroundP90 ?: JSONObject.NULL)
                put("background_stddev", m.backgroundStddev ?: JSONObject.NULL)
                put("background_range", m.backgroundRange ?: JSONObject.NULL)
                put("background_chroma", m.backgroundChroma ?: JSONObject.NULL)
                put("background_coverage", m.backgroundCoverage)
                put("shadow_candidate_tiles", m.shadowCandidateTiles)
                put("largest_shadow_region_tiles", m.largestShadowRegionTiles)
            })
        }
        if (analysis.tiles.isNotEmpty()) {
            put("background_grid_size", ImageStateAnalyzer.GRID)
            put("background_tile_luma", JSONArray(analysis.tiles.map { it ?: JSONObject.NULL }))
            put("background_tile_exclusions", JSONArray(analysis.tileExclusions.map { it?.name ?: JSONObject.NULL }))
            put("background_analysis_file", "input_background_analysis.png")
        }
    }
}
