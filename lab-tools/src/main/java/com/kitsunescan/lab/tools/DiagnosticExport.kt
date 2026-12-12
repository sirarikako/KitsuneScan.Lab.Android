package com.kitsunescan.lab.tools

import android.graphics.Bitmap
import android.os.SystemClock
import com.kitsunescan.restoration.BorderImage
import com.kitsunescan.restoration.ExperimentalRestorationApi
import com.kitsunescan.restoration.RestorationDiagnostics
import com.kitsunescan.restoration.RestorationOutput
import com.kitsunescan.restoration.RecomposableRestoration
import com.kitsunescan.restoration.QualityComposition
import com.kitsunescan.restoration.QualityImage
import com.kitsunescan.restoration.QualityStatistics
import com.kitsunescan.restoration.QualityDiagnosticsContract
import org.json.JSONObject
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Snapshot of one completed run. Exports inference-resolution diagnostic PNGs alongside execution metadata. */
@OptIn(ExperimentalRestorationApi::class)
class DiagnosticExport(
    private val output: RestorationOutput,
    private val diagnostics: RestorationDiagnostics,
    parameters: JSONObject,
    private val report: String,
    private val baseOriginal: Bitmap? = null,
    private val retained: RecomposableRestoration? = null,
    private val composition: QualityComposition = retained?.initialComposition ?: diagnostics.initialComposition,
    private val recompositionMs: Long? = null,
    private val basePreprocessed: DiagnosticPng? = null,
    private val borderImages: Map<BorderImage, DiagnosticImage> = emptyMap()
) {
    private val metadata = JSONObject(parameters.toString()).apply {
        val cfg = output.effectiveConfig
        val exec = output.execution
        put("schema_version", 1)
        put("engine_id", output.engineId)
        put("engine_version", output.engineVersion)
        put("pipeline_version", output.pipelineVersion ?: JSONObject.NULL)
        put("pipeline_variant", output.pipelineVariant)
        put("experimental", output.experimental)
        put("profile_id", cfg.profile.profileId)
        put("profile_version", cfg.profile.profileVersion)
        put("profile_schema_version", cfg.profile.schemaVersion)
        put("runtime_schema_version", cfg.runtime.schemaVersion)
        put("effective_config_schema_version", cfg.schemaVersion)
        put("requested_backend", exec.requestedBackend.name)
        put("actual_backend", exec.actualBackend.name)
        put("mixed_execution", exec.mixedExecution)
        put("fallback_occurred", exec.fallbackOccurred)
        put("fallback_reason", exec.wholeRunFallbackReason ?: JSONObject.NULL)
        put("verification_scope", exec.verificationScope)
        put(
            "actual_providers",
            JSONObject().apply {
                exec.actualProviders.forEach { (name, stats) ->
                    put(name, JSONObject().put("calls", stats.calls).put("micros", stats.micros))
                }
            }
        )
        put("width", diagnostics.inferenceOriginal.width)
        put("height", diagnostics.inferenceOriginal.height)
        put("input_width", cfg.inputWidth)
        put("input_height", cfg.inputHeight)
        put("output_width", cfg.outputWidth)
        put("output_height", cfg.outputHeight)
        put("alignment", output.alignment.name)
        val enhanced = optString("preprocessing_mode") == "COLOR_ENHANCEMENT"
        put(
            "original_semantics",
            when {
                BorderImage.AFTER in borderImages -> "base_after_edge_processing_at_inference_resolution"
                enhanced -> "color_enhanced_at_inference_resolution"
                baseOriginal != null -> "resampled_color_at_inference_resolution"
                else -> "decoded_oriented_white_composited_at_processing_resolution"
            }
        )
        put("base_original_available", baseOriginal != null)
        put("base_preprocessed_available", basePreprocessed != null)
        put("base_original_file", if (baseOriginal != null) "base_original.png"
            else if (cfg.profile.scale == 1.0 && !enhanced) "original.png" else JSONObject.NULL)
        put("inference_original_file", "original.png")
        put("model_input_file", "model_input.png")
        put("color_preerase_ms", diagnostics.colorPreeraseMs ?: JSONObject.NULL)
        put("preprocessing_images", JSONObject().apply {
            if (baseOriginal != null) put("base_original.png", "base_before_enhancement")
            if (basePreprocessed != null) put("base_preprocessed.png", "base_after_enhancement_before_scale")
            put("original.png", "inference_before_color_preerase")
            if (diagnostics.colorResult != null) put("color_result.png", "inference_after_color_preerase")
            if (diagnostics.colorMask != null) put("color_mask.png", "color_preerase_mask_in_inference_grid")
            put("model_input.png", "final_model_input_in_inference_grid")
            borderImages.keys.forEach { put(it.fileName, it.meaning) }
        })
        val binarized = diagnostics.inferenceOptions.binarizationEnabled
        put("binarization_enabled", binarized)
        put("model_input_semantics", when {
            binarized -> "gaussian_adaptive_binary_replicated_to_rgb"
            enhanced -> "color_enhanced_rgb_uint8_normalized_float01"
            else -> "rgb_uint8_normalized_float01_without_binarization"
        })
        put("input_ink_semantics", if (binarized) "binary_black" else "model_input_luma_lt_${QualityDiagnosticsContract.INK_LUMA_THRESHOLD}")
        if (!binarized) {
            put("window", JSONObject.NULL)
            put("offset", JSONObject.NULL)
            put("base_window", JSONObject.NULL)
            put("scale_window", false)
        }
        put("ai_raw_semantics", "full_stitched_restored_rgb_uint8_at_inference_resolution")
        put("score_semantics", "channel_mean_clamped_weighted_blended_uint8_0_255_not_calibrated_probability")
        put("score_float_available", retained != null)
        put("model_id", output.modelId)
        put("model_version", output.modelVersion)
        put("model_sha256", output.modelSha256)
        put("model_run_count", exec.modelRunCount)
        put("tile_count", exec.tileCount)
        put("infer_ms", exec.inferMs)
        put("prep_ms", exec.prepMs)
        put("output_mode", composition.mode.name)
        put("handwriting_threshold", composition.handwritingThreshold.toDouble())
        put("hard_erase_threshold", composition.hardEraseThreshold.toDouble())
        put("ai_mask_expansion_mode", composition.expansionMode.name)
        val effectiveRadius = composition.effectiveDilationRadius
        put("ai_mask_dilation_requested_radius", composition.dilationRadius)
        put("ai_mask_dilation_radius", effectiveRadius)
        put("ai_mask_dilation_grid", "inference")
        put("ai_mask_dilation_approx_input_px", effectiveRadius.toDouble() * cfg.inputWidth / cfg.inferenceWidth)
        put("ai_mask_dilation_approx_input_px_y", effectiveRadius.toDouble() * cfg.inputHeight / cfg.inferenceHeight)
        put("ai_mask_expansion_target", composition.expansionTarget.name)
        put("connected_seed_threshold", composition.connectedSeedThreshold.toDouble())
        put("connected_candidate_threshold", composition.connectedCandidateThreshold.toDouble())
        put("connected_max_distance", composition.connectedMaxDistance)
        val connectedDistance = composition.effectiveConnectedMaxDistance
        put("connected_effective_max_distance", connectedDistance)
        put("connected_approx_input_px", connectedDistance.toDouble() * cfg.inputWidth / cfg.inferenceWidth)
        put("connected_approx_input_px_y", connectedDistance.toDouble() * cfg.inputHeight / cfg.inferenceHeight)
        put("connected_restrict_near_original_ink", composition.connectedRestrictNearOriginalInk)
        val residual = composition.residualCleanup
        put("residual_cleanup", JSONObject().put("enabled", residual.enabled)
            .put("min_candidate_score", residual.minCandidateScore.toDouble())
            .put("max_neighbor_distance", residual.maxNeighborDistance)
            .put("max_component_area", residual.maxComponentArea)
            .put("min_score_pixel_ratio", residual.minScorePixelRatio.toDouble()))
        val noise = composition.noiseCleanup
        put("noise_cleanup", JSONObject().put("enabled", noise.enabled)
            .put("max_noise_area", noise.maxNoiseArea)
            .put("min_score_evidence", noise.minScoreEvidence.toDouble())
            .put("require_near_ai_erased", noise.requireNearAiErased)
            .put("max_neighbor_distance", noise.maxNeighborDistance))
        put("postprocess_algorithm_version", if (connectedDistance > 0 || residual.enabled || noise.enabled) "p2-v1" else "p1-v2")
        put("ink_luma_threshold", QualityDiagnosticsContract.INK_LUMA_THRESHOLD)
        put("active_postprocess_stages", org.json.JSONArray(buildList {
            add(composition.mode.name)
            if (composition.hasMaskExpansion) add(composition.expansionMode.name)
            if (composition.residualCleanup.enabled) add("RESIDUAL_CLEANUP")
            if (composition.noiseCleanup.enabled) add("NOISE_CLEANUP")
        }))
        put("recomposed_without_inference", recompositionMs != null)
        put("recomposition_ms", recompositionMs ?: JSONObject.NULL)
        // result.png is always exported, including one-shot restore.
        put("final_result_semantics", "composed_at_inference_grid_then_restored_to_input_grid")
        if (retained != null) {
            put("threshold_mask_semantics", "float32_score_gte_threshold_at_inference_grid")
            put("composed_inference_semantics", "composed_at_inference_grid_before_output_grid")
            put("score_storage", "float32_le_row_major_inference_grid")
        } else {
            // Caller parameters must not advertise files absent from this export.
            remove("threshold_mask_semantics")
            remove("composed_inference_semantics")
            remove("score_storage")
        }
        val quality = diagnostics.inferenceOptions
        put("initial_output_mode", diagnostics.initialComposition.mode.name)
        put("initial_handwriting_threshold", diagnostics.initialComposition.handwritingThreshold.toDouble())
        put("mirror_enhancement", quality.mirror.name)
        val color = quality.color
        put("color_preerase", color.enabled)
        put("color_colors", color.colors.name)
        put("color_detection", color.method.name)
        put("color_strength", color.strength)
        put("color_mask_dilation", color.dilation)
        put("color_mask_dilation_grid", "inference")
        put("total_ms", exec.totalMs)
        put("ort_run_ms", exec.ortRunMs)
        put("peak_sampled_pss_mib", exec.peakSampledPssMiB)
        put("session_hit", exec.sessionHit)
    }

    /** Closes the supplied output stream. */
    fun writeTo(destination: OutputStream) {
        val exportMetadata = JSONObject(metadata.toString())
        val original = diagnostics.inferenceOriginal
        val images = buildList {
            add("original.png" to original)
            add("model_input.png" to diagnostics.modelInput)
            add("ai_raw.png" to diagnostics.inferenceRaw)
            add("score.png" to diagnostics.score)
            diagnostics.colorResult?.let { add("color_result.png" to it) }
            diagnostics.colorMask?.let { add("color_mask.png" to it) }
        }
        require(images.all { (_, b) -> b.width == original.width && b.height == original.height && !b.isRecycled }) {
            "诊断图片尺寸不一致或已释放"
        }
        ZipOutputStream(destination.buffered()).use { zip ->
            fun entry(name: String, write: () -> Unit) {
                zip.putNextEntry(ZipEntry(name))
                write()
                zip.closeEntry()
            }
            for ((name, bitmap) in images) entry(name) {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip)) { "PNG 编码失败: $name" }
            }
            baseOriginal?.let { bitmap ->
                check(!bitmap.isRecycled)
                entry("base_original.png") {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip)) { "PNG 编码失败: base_original.png" }
                }
            }
            basePreprocessed?.let { png -> entry("base_preprocessed.png") { png.writeTo(zip) } }
            if (borderImages.isNotEmpty()) {
                val started = SystemClock.elapsedRealtime()
                borderImages.forEach { (kind, png) -> entry(kind.fileName) { png.writeTo(zip) } }
                exportMetadata.optJSONObject("border_cleanup")?.put("export_images_ms", SystemClock.elapsedRealtime() - started)
            }
            retained?.let { cache ->
                val names = linkedMapOf(
                    QualityImage.THRESHOLD_MASK to "ai_threshold_mask.png",
                    QualityImage.COMPOSED to "composed_inference.png",
                    QualityImage.REPLACEMENT_MASK to "ai_replacement_mask.png",
                    QualityImage.HARD_ERASE_MASK to "ai_hard_erase_mask.png",
                    QualityImage.EXPANDED_MASK to "ai_expanded_mask.png",
                    QualityImage.ACTUAL_ERASED_MASK to "actual_erased_mask.png",
                    QualityImage.ADDED_INK_MASK to "added_ink_mask.png",
                    QualityImage.RESIDUAL_CLEANUP_MASK to "residual_cleanup_mask.png",
                    QualityImage.NOISE_CLEANUP_MASK to "noise_cleanup_mask.png"
                )
                val kinds = listOf(QualityImage.THRESHOLD_MASK, QualityImage.COMPOSED) + composition.applicableMasks()
                val stats = checkNotNull(cache.renderBatch(composition, kinds, includeStatistics = true) { kind, bitmap ->
                    try {
                        entry(names.getValue(kind)) { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip)) }
                    } finally { bitmap.recycle() }
                })
                appendStatistics(exportMetadata, stats, original.width.toLong() * original.height)
                entry("score_f32le.bin") { cache.writeScores(zip) }
            }
            entry("result.png") { check(output.bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip)) }
            writeBackgroundAnalysis(exportMetadata, zip)
            entry("metadata.json") { zip.write(exportMetadata.toString(2).toByteArray(Charsets.UTF_8)) }
            entry("run_log.txt") { zip.write(report.toByteArray(Charsets.UTF_8)) }
        }
    }

    private fun appendStatistics(j: JSONObject, s: QualityStatistics, area: Long) {
        j.put("original_black_pixels", s.originalBlackPixels)
        j.put("remaining_black_pixels", s.remainingBlackPixels)
        j.put("actual_erased_black_pixels", s.actualErasedBlackPixels)
        j.put("added_ink_pixels", s.addedInkPixels)
        val stageTimes = JSONObject().put("threshold_and_expansion", s.expansionMs).put("composition", s.compositionMs).put("statistics", s.statisticsMs)
        if (composition.residualCleanup.enabled || composition.noiseCleanup.enabled) stageTimes.put("ai_erased_neighborhood", s.cleanupNeighborhoodMs)
        s.maskPixels[QualityImage.RESIDUAL_CLEANUP_MASK]?.let {
            stageTimes.put("residual_cleanup", s.residualCleanupMs)
            j.put("residual_cleanup_erased_ink_pixels", it)
            j.put("residual_cleanup_mask_semantics", "ink_whitened_by_residual_stage_before_noise")
        }
        s.maskPixels[QualityImage.NOISE_CLEANUP_MASK]?.let {
            stageTimes.put("noise_cleanup", s.noiseCleanupMs)
            j.put("noise_cleanup_erased_ink_pixels", it)
            j.put("noise_cleanup_mask_semantics", "ink_whitened_by_noise_stage_after_residual")
        }
        j.put("postprocess_stage_ms", stageTimes)
        j.put("mask_coverage", JSONObject().apply { s.maskPixels.forEach { (kind, count) ->
            put(kind.name, count.toDouble() / area)
        } })
        val threshold = QualityDiagnosticsContract.INK_LUMA_THRESHOLD
        val binarized = diagnostics.inferenceOptions.binarizationEnabled
        val ink = if (binarized) "binary_black" else "model_input_luma_lt_$threshold"
        val background = if (binarized) "binary_white" else "model_input_luma_gte_$threshold"
        j.put("actual_erased_mask_semantics", "${ink}_and_composed_luma_gte_$threshold")
        j.put("added_ink_mask_semantics", "${background}_and_composed_luma_lt_$threshold")
        if (QualityImage.REPLACEMENT_MASK in s.maskPixels) j.put("ai_replacement_mask_semantics", "effective_ai_replacement_excluding_hard_erase")
        if (QualityImage.HARD_ERASE_MASK in s.maskPixels) j.put("ai_hard_erase_mask_semantics", "effective_force_white")
        if (QualityImage.EXPANDED_MASK in s.maskPixels) j.put("ai_expanded_mask_semantics", "union_of_expanded_selected_target_masks_including_seeds")
    }

    fun dispose() {
        diagnostics.dispose()
    }
}
