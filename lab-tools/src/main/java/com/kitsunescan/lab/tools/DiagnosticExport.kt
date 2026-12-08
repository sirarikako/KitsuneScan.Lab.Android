package com.kitsunescan.lab.tools

import android.graphics.Bitmap
import com.kitsunescan.restoration.ExperimentalRestorationApi
import com.kitsunescan.restoration.RestorationDiagnostics
import com.kitsunescan.restoration.RestorationOutput
import com.kitsunescan.restoration.RecomposableRestoration
import com.kitsunescan.restoration.QualityComposition
import com.kitsunescan.restoration.QualityImage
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
    private val recompositionMs: Long? = null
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
        put(
            "original_semantics",
            if (baseOriginal == null) "decoded_oriented_white_composited_at_processing_resolution"
            else "resampled_color_at_inference_resolution"
        )
        put("base_original_available", baseOriginal != null)
        put("model_input_semantics", "gaussian_adaptive_binary_replicated_to_rgb")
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
    }.toString(2)

    /** Closes the supplied output stream. */
    fun writeTo(destination: OutputStream) {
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
            retained?.let { cache ->
                for ((name, kind) in listOf("ai_threshold_mask.png" to QualityImage.THRESHOLD_MASK, "composed_inference.png" to QualityImage.COMPOSED)) {
                    val bitmap = cache.copyInferenceImage(kind, composition)
                    try {
                        entry(name) { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip)) }
                    } finally { bitmap.recycle() }
                }
                entry("score_f32le.bin") { cache.writeScores(zip) }
            }
            entry("result.png") { check(output.bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip)) }
            entry("metadata.json") { zip.write(metadata.toByteArray(Charsets.UTF_8)) }
            entry("run_log.txt") { zip.write(report.toByteArray(Charsets.UTF_8)) }
        }
    }

    fun dispose() {
        diagnostics.dispose()
    }
}
