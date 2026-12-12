@file:OptIn(com.kitsunescan.restoration.ExperimentalRestorationApi::class)

package com.kitsunescan.lab

import android.graphics.Bitmap
import com.kitsunescan.lab.tools.DiagnosticPng
import com.kitsunescan.restoration.BorderCleanupOptions
import com.kitsunescan.restoration.BorderCleanupReport
import com.kitsunescan.restoration.BorderCleanupResult
import com.kitsunescan.restoration.BorderCleanupStrength
import com.kitsunescan.restoration.BorderImage
import com.kitsunescan.restoration.cleanDocumentEdges
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal fun BorderCleanupOptions.activeKey(): BorderCleanupOptions {
    val defaults = BorderCleanupOptions()
    return copy(
        searchPercent = if (enabled) searchPercent else defaults.searchPercent,
        transitionPixels = if (enabled) transitionPixels else defaults.transitionPixels,
        protectColor = if (enabled) protectColor else defaults.protectColor,
        strength = if (removeBorder) strength else defaults.strength,
        darkThreshold = if (removeBorder) darkThreshold else defaults.darkThreshold,
        protectStrokes = if (removeBorder) protectStrokes else defaults.protectStrokes
    )
}

internal fun BorderCleanupOptions.toJson() = JSONObject()
    .put("remove_border", removeBorder)
    .put("compensate_shadow", compensateShadow)
    .put("strength", strength.name)
    .put("search_percent", searchPercent)
    .put("dark_threshold", darkThreshold)
    .put("transition_pixels_at_1000_short_edge", transitionPixels)
    .put("protect_strokes", protectStrokes)
    .put("protect_color", protectColor)

internal fun JSONObject.readBorderCleanup(): BorderCleanupOptions {
    val defaults = BorderCleanupOptions()
    return BorderCleanupOptions(
        removeBorder = optBoolean("remove_border", defaults.removeBorder),
        compensateShadow = optBoolean("compensate_shadow", defaults.compensateShadow),
        strength = BorderCleanupStrength.entries.find { it.name == optString("strength") } ?: defaults.strength,
        searchPercent = optDouble("search_percent", defaults.searchPercent).takeIf { it in 0.5..5.0 } ?: defaults.searchPercent,
        darkThreshold = optInt("dark_threshold", defaults.darkThreshold).takeIf { it in 30..200 } ?: defaults.darkThreshold,
        transitionPixels = optInt("transition_pixels_at_1000_short_edge", defaults.transitionPixels)
            .takeIf { it in 1..10 } ?: defaults.transitionPixels,
        protectStrokes = optBoolean("protect_strokes", defaults.protectStrokes),
        protectColor = optBoolean("protect_color", defaults.protectColor)
    )
}

internal fun BorderCleanupOptions.runJson(report: BorderCleanupReport?, width: Int, height: Int): JSONObject =
    toJson().apply {
        val area = width.toDouble() * height
        put("algorithm_version", 1)
        put("coordinate_grid", "base")
        put("effective_parameters", if (!enabled) JSONObject.NULL else JSONObject()
            .put("horizontal_search_depth", searchDepth(height).coerceAtMost(minOf(width, height) / 3))
            .put("vertical_search_depth", searchDepth(width).coerceAtMost(minOf(width, height) / 3))
            .put("transition_width", transitionWidth(minOf(width, height)))
            .put("max_shadow_gain", if (compensateShadow) 1.40 else JSONObject.NULL)
            .put("dark_threshold", report?.effectiveDarkThreshold ?: JSONObject.NULL)
            .put("minimum_contact_fraction", if (removeBorder) strength.minimumContactFraction else JSONObject.NULL)
            .put("minimum_width_at_1000", if (removeBorder) strength.minimumWidthAt1000 else JSONObject.NULL)
            .put("minimum_width_pixels", if (removeBorder) minimumBorderWidth(minOf(width, height)) else JSONObject.NULL)
            .put("minimum_paper_gap", if (removeBorder) strength.minimumPaperGap else JSONObject.NULL))
        put("paper_luma", report?.paperLuma ?: JSONObject.NULL)
        put("candidate_pixels", report?.candidates ?: 0)
        put("candidate_fraction", (report?.candidates ?: 0) / area)
        put("removed_pixels", report?.removed ?: 0)
        put("removed_fraction", (report?.removed ?: 0) / area)
        put("protected_pixels", report?.protected ?: 0)
        put("protected_fraction", (report?.protected ?: 0) / area)
        put("shadow_pixels", report?.shadowPixels ?: 0)
        put("border_skip_reason", if (report == null) "disabled" else report.borderSkip ?: JSONObject.NULL)
        put("shadow_skip_reason", if (report == null) "disabled" else report.shadowSkip ?: JSONObject.NULL)
        put("analysis_ms", report?.analysisMs ?: JSONObject.NULL)
        put("cleanup_ms", report?.cleanupMs ?: JSONObject.NULL)
        put("shadow_ms", report?.shadowMs ?: JSONObject.NULL)
        put("diagnostics_ms", report?.diagnosticsMs ?: JSONObject.NULL)
        put("sampled_process_native_heap_bytes", report?.sampledNativeBytes ?: JSONObject.NULL)
        put("sides", JSONArray(report?.sides.orEmpty().map { side ->
            JSONObject().put("side", side.side).put("search_depth", side.searchDepth)
                .put("candidate_contact", side.candidateContact).put("accepted_contact", side.acceptedContact)
                .put("maximum_accepted_depth", side.maximumAcceptedDepth).put("shadow_windows", side.shadowWindows)
        }))
    }

internal val BorderCleanupReport.summary get() =
    "边缘清理 ${processingMs}ms · 清除 ${removed} px · 保护 ${protected} px · 阴影补偿 ${shadowPixels} px"

/** Close files at the end of the run snapshot. Once published, display copies are GC-owned. */
internal class BorderDiagnostics : AutoCloseable {
    val files = linkedMapOf<BorderImage, DiagnosticPng>()
    val previews = linkedMapOf<BorderImage, Bitmap>()

    fun run(
        source: Bitmap, enhanced: Bitmap, options: BorderCleanupOptions, cacheDir: File,
        capture: Boolean, cancelled: () -> Boolean, progress: (String) -> Unit, preview: (Bitmap) -> Bitmap
    ): BorderCleanupResult? {
        if (!options.enabled) return null
        val receiver: ((BorderImage, Bitmap) -> Unit)? = if (capture) { kind, image ->
            files[kind] = DiagnosticPng.capture(cacheDir, image)
            if (kind in previewImages) previews[kind] = preview(image)
        } else null
        return cleanDocumentEdges(source, enhanced, options, cancelled, progress, receiver)
    }

    fun discard() {
        close()
        previews.values.forEach { it.recycle() }
    }

    override fun close() = files.values.forEach { it.close() }

    private companion object {
        val previewImages = setOf(BorderImage.BEFORE, BorderImage.AFTER, BorderImage.CANDIDATE,
            BorderImage.REMOVED, BorderImage.SHADOW)
    }
}
