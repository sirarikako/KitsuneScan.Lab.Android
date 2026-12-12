@file:OptIn(com.kitsunescan.restoration.ExperimentalRestorationApi::class)

package com.kitsunescan.lab

import android.graphics.Bitmap
import com.kitsunescan.lab.tools.DiagnosticPng
import com.kitsunescan.lab.tools.DiagnosticImage
import com.kitsunescan.restoration.BorderDiagnosticRaster
import com.kitsunescan.restoration.BorderPaperReport
import com.kitsunescan.restoration.BorderProfileOptions
import com.kitsunescan.restoration.BorderCleanupOptions
import com.kitsunescan.restoration.BorderCleanupReport
import com.kitsunescan.restoration.BorderCleanupResult
import com.kitsunescan.restoration.BorderCleanupStrength
import com.kitsunescan.restoration.BorderImage
import com.kitsunescan.restoration.PaperBoundaryOptions
import com.kitsunescan.restoration.PaperBoundaryPolicy
import com.kitsunescan.restoration.cleanDocumentEdgesWithRasters
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal fun BorderCleanupOptions.activeKey(): BorderCleanupOptions {
    val defaults = BorderCleanupOptions()
    return copy(
        searchPercent = if (enabled) searchPercent else defaults.searchPercent,
        transitionPixels = if (enabled) transitionPixels else defaults.transitionPixels,
        protectColor = if (enabled) protectColor else defaults.protectColor,
        strength = if (removeBorder || boundary.diagnoseNoise) strength else defaults.strength,
        darkThreshold = if (removeBorder) darkThreshold else defaults.darkThreshold,
        protectStrokes = if (removeBorder) protectStrokes else defaults.protectStrokes,
        profile = if (removeBorder && profile.enabled) profile else defaults.profile.copy(enabled = false),
        boundary = boundary.copy(
            enabled = (removeBorder || compensateShadow) && boundary.enabled,
            maxSearchPercent = if (removeBorder && boundary.enabled || boundary.diagnoseNoise) boundary.maxSearchPercent
                else defaults.boundary.maxSearchPercent,
            cleanupResidual = removeBorder && boundary.enabled && boundary.cleanupResidual,
            connected = removeBorder && boundary.connected
        )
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
    .put("paper_boundary", JSONObject().put("enabled", boundary.enabled)
        .put("max_search_percent", boundary.maxSearchPercent).put("cleanup_residual", boundary.cleanupResidual)
        .put("diagnose_noise", boundary.diagnoseNoise).put("connected", boundary.connected))
    .put("profile", JSONObject().put("enabled", profile.enabled).put("adaptive_luma", profile.adaptiveLuma)
        .put("max_gap", profile.maxGap).put("max_inset", profile.maxInset)
        .put("smoothing_radius", profile.smoothingRadius)
        .put("minimum_confidence", profile.minimumConfidence ?: JSONObject.NULL))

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
        protectColor = optBoolean("protect_color", defaults.protectColor),
        profile = optJSONObject("profile")?.readProfile(defaults.profile) ?: defaults.profile,
        boundary = optJSONObject("paper_boundary")?.readBoundary(defaults.boundary) ?: defaults.boundary
    )
}

private fun JSONObject.readProfile(defaults: BorderProfileOptions) = BorderProfileOptions(
    enabled = optBoolean("enabled", defaults.enabled),
    adaptiveLuma = optBoolean("adaptive_luma", defaults.adaptiveLuma),
    maxGap = optInt("max_gap", defaults.maxGap).takeIf { it in 0..16 } ?: defaults.maxGap,
    maxInset = optInt("max_inset", defaults.maxInset).takeIf { it in 0..8 } ?: defaults.maxInset,
    smoothingRadius = optInt("smoothing_radius", defaults.smoothingRadius).takeIf { it in 1..12 } ?: defaults.smoothingRadius,
    minimumConfidence = optInt("minimum_confidence", -1).takeIf { it in 55..95 }
)

private fun JSONObject.readBoundary(defaults: PaperBoundaryOptions) = PaperBoundaryOptions(
    enabled = optBoolean("enabled", defaults.enabled),
    maxSearchPercent = optDouble("max_search_percent", defaults.maxSearchPercent)
        .takeIf { it in 2.0..8.0 } ?: defaults.maxSearchPercent,
    cleanupResidual = optBoolean("cleanup_residual", defaults.cleanupResidual),
    diagnoseNoise = optBoolean("diagnose_noise", defaults.diagnoseNoise),
    connected = optBoolean("connected", defaults.connected)
)

private fun BorderPaperReport.toJson() = JSONObject()
    .put("luma", luma ?: JSONObject.NULL).put("chroma", chroma ?: JSONObject.NULL)
    .put("coverage", coverage).put("neutral_coverage", neutralCoverage)
    .put("confidence", confidence).put("reason", reason ?: JSONObject.NULL)

internal fun BorderCleanupOptions.runJson(report: BorderCleanupReport?, width: Int, height: Int): JSONObject =
    toJson().apply {
        val area = width.toDouble() * height
        put("algorithm_version", 3)
        put("boundary_analysis_ms", report?.boundaryMs ?: JSONObject.NULL)
        put("shadow_paper_source", report?.shadowPaperSource ?: JSONObject.NULL)
        put("exterior_pixels", report?.exteriorPixels ?: 0)
        put("exterior_removed_pixels", report?.exteriorRemoved ?: 0)
        put("residual_removed_pixels", report?.residualRemoved ?: 0)
        put("content_protection_pixels", report?.contentProtected ?: 0)
        put("noise_candidate_pixels", report?.noiseCandidates ?: 0)
        put("noise_removed_pixels", 0)
        if (report?.boundaryMs != null) {
            val policy = PaperBoundaryPolicy.of(minOf(width, height), strength)
            put("effective_paper_boundary", JSONObject()
                .put("window", policy.window).put("leading", policy.leading).put("paper_run", policy.paperRun)
                .put("tolerance", policy.tolerance).put("support_percent", policy.support)
                .put("contact_percent", policy.contact).put("minimum_length_fraction", policy.minimumFraction)
                .put("minimum_confidence", policy.minimumConfidence).put("bridge", policy.bridge)
                .put("residual", if (boundary.cleanupResidual) policy.residual else 0))
        }
        put("original_paper", report?.originalPaper?.toJson() ?: JSONObject.NULL)
        put("enhanced_paper", report?.enhancedPaper?.toJson() ?: JSONObject.NULL)
        put("paired_paper_coverage", report?.pairedPaperCoverage ?: JSONObject.NULL)
        put("border_paper_source", report?.borderPaperSource ?: JSONObject.NULL)
        put("connected_candidate_pixels", report?.connectedCandidates ?: 0)
        put("profile_candidate_pixels", report?.profileCandidates ?: 0)
        put("connected_removed_pixels", report?.connectedRemoved ?: 0)
        put("profile_removed_pixels", report?.profileRemoved ?: 0)
        put("rejected_pixels", report?.rejected ?: 0)
        put("paper_analysis_ms", report?.paperAnalysisMs ?: JSONObject.NULL)
        put("edge_analysis_ms", report?.edgeAnalysisMs ?: JSONObject.NULL)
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
            .put("minimum_paper_gap", if (removeBorder) strength.minimumPaperGap else JSONObject.NULL)
            .put("profile", if (removeBorder && profile.enabled && report?.borderPaperSource != null) {
                val policy = profile.effective(strength)
                JSONObject().put("confidence", policy.confidence).put("length_fraction", policy.lengthFraction)
                    .put("minimum_paper_gap", policy.paperGap)
                    .put("dark_cutoff", report.profileDarkThreshold ?: JSONObject.NULL)
                    .put("adaptive_luma", profile.adaptiveLuma).put("max_gap", profile.maxGap)
                    .put("max_inset", profile.maxInset).put("smoothing_radius", profile.smoothingRadius)
            } else JSONObject.NULL))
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
                .put("profile_length", side.profileLength).put("accepted_profile_length", side.acceptedProfileLength)
                .put("minimum_profile_width", side.minimumProfileWidth ?: JSONObject.NULL)
                .put("maximum_profile_width", side.maximumProfileWidth ?: JSONObject.NULL)
                .put("mean_profile_width", side.meanProfileWidth ?: JSONObject.NULL)
                .put("mean_original_profile_luma", side.meanOriginalProfileLuma ?: JSONObject.NULL)
                .put("mean_current_profile_luma", side.meanCurrentProfileLuma ?: JSONObject.NULL)
                .put("boundary_search_depth", side.boundarySearchDepth ?: JSONObject.NULL)
                .put("boundary_length", side.boundaryLength)
                .put("minimum_boundary_width", side.minimumBoundaryWidth ?: JSONObject.NULL)
                .put("maximum_boundary_width", side.maximumBoundaryWidth ?: JSONObject.NULL)
                .put("mean_boundary_width", side.meanBoundaryWidth ?: JSONObject.NULL)
                .put("boundary_rejections", JSONObject(side.boundaryRejections))
                .put("profile_rejected_rays", JSONObject(side.profileRejections))
                .put("connected_rejected_rays", JSONObject(side.connectedRejections))
        }))
    }

internal val BorderCleanupReport.summary get() =
    "边缘清理 ${processingMs}ms · 清除 ${removed} px · 保护 ${protected} px · 阴影补偿 ${shadowPixels} px"

/** Close files at the end of the run snapshot. Once published, display copies are GC-owned. */
internal class BorderDiagnostics : AutoCloseable {
    val files = linkedMapOf<BorderImage, DiagnosticImage>()
    private val ownedPngs = mutableListOf<DiagnosticPng>()
    val previews = linkedMapOf<BorderImage, Bitmap>()

    fun run(
        source: Bitmap, enhanced: Bitmap, options: BorderCleanupOptions, cacheDir: File,
        capture: Boolean, cancelled: () -> Boolean, progress: (String) -> Unit, preview: (Bitmap) -> Bitmap,
        beforePng: DiagnosticPng? = null, beforePreview: Bitmap? = null
    ): BorderCleanupResult? {
        if (!options.enabled) return null
        val receiver: ((BorderImage, Bitmap) -> Unit)? = if (capture) { kind, image ->
            files[kind] = if (kind == BorderImage.BEFORE && beforePng != null) beforePng
                else DiagnosticPng.capture(cacheDir, image).also(ownedPngs::add)
            if (kind in previewImages) {
                previews[kind] = if (kind == BorderImage.BEFORE && beforePreview != null)
                    checkNotNull(beforePreview.copy(Bitmap.Config.ARGB_8888, false)) else preview(image)
            }
        } else null
        val captureRaster: ((BorderImage, BorderDiagnosticRaster) -> Unit)? = if (capture) { kind, raster ->
            files[kind] = DiagnosticImage { destination ->
                val bitmap = raster.bitmap()
                try {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, destination)) {
                        "边缘诊断 PNG 编码失败"
                    }
                } finally { bitmap.recycle() }
            }
            if (kind in previewImages) previews[kind] = raster.bitmap(maxEdge = 1200, preserveMaskPixels = true, cancelled = cancelled)
        } else null
        return cleanDocumentEdgesWithRasters(source, enhanced, options, cancelled, progress, captureRaster, receiver)
    }

    fun discard() {
        close()
        previews.values.forEach { it.recycle() }
    }

    override fun close() = ownedPngs.forEach { it.close() }

    private companion object {
        val previewImages = setOf(BorderImage.BEFORE, BorderImage.AFTER, BorderImage.CANDIDATE,
            BorderImage.REMOVED, BorderImage.SHADOW)
    }
}
