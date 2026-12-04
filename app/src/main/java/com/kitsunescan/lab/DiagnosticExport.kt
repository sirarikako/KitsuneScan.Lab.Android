package com.kitsunescan.lab

import android.graphics.Bitmap
import org.json.JSONObject
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Snapshot of one completed run. Reuses the existing bitmaps; no inference or resampling. */
class DiagnosticExport(
    private val original:Bitmap,
    private val result:LabResult,
    parameters:JSONObject,
    private val report:String,
    private val baseOriginal:Bitmap?=null
) {
    private val metadata=JSONObject(parameters.toString()).apply {
        put("schema_version",1)
        put("engine_id",EngineIdentity.ID); put("engine_version",EngineIdentity.version)
        put("pipeline_version",JSONObject.NULL); put("pipeline_variant",EngineIdentity.pipelineVariant); put("experimental",EngineIdentity.experimental)
        result.execution?.let { execution ->
            put("requested_backend",execution.requestedBackend.name); put("actual_backend",execution.actualBackend.name)
            put("mixed_execution",execution.mixedExecution); put("fallback_reason",execution.wholeRunFallbackReason ?: JSONObject.NULL)
            put("verification_scope",execution.verificationScope); put("fallback_occurred",execution.fallbackOccurred)
            put("actual_providers",JSONObject().apply { execution.actualProviders.forEach { (name,stats) ->
                put(name,JSONObject().put("calls",stats.calls).put("micros",stats.micros))
            } })
        }
        put("width",original.width); put("height",original.height)
        put("original_semantics",if(baseOriginal==null) "decoded_oriented_white_composited_at_processing_resolution" else "resampled_color_at_inference_resolution")
        put("base_original_available",baseOriginal!=null)
        put("model_input_semantics","gaussian_adaptive_binary_replicated_to_rgb")
        put("ai_raw_semantics","full_stitched_restored_rgb_uint8")
        put("score_semantics","channel_mean_clamped_weighted_blended_uint8_0_255_not_calibrated_probability")
        put("score_float_available",false)
        put("total_ms",result.totalMs); put("ort_run_ms",result.runMs)
        put("peak_sampled_pss_mib",result.peakPssMiB); put("session_hit",result.sessionHit)
    }.toString(2)

    /** Closes the supplied output stream. */
    fun writeTo(destination:OutputStream) {
        val images=listOf("original.png" to original, "model_input.png" to requireNotNull(result.preprocessed),
            "ai_raw.png" to result.result, "score.png" to requireNotNull(result.score))
        require(images.all { (_,b) -> b.width==original.width && b.height==original.height && !b.isRecycled }) {
            "诊断图片尺寸不一致或已释放"
        }
        ZipOutputStream(destination.buffered()).use { zip ->
            fun entry(name:String,write:()->Unit) {
                zip.putNextEntry(ZipEntry(name))
                write()
                zip.closeEntry()
            }
            for((name,bitmap) in images) entry(name) {
                check(bitmap.compress(Bitmap.CompressFormat.PNG,100,zip)) { "PNG 编码失败: $name" }
            }
            baseOriginal?.let { bitmap ->
                check(!bitmap.isRecycled)
                entry("base_original.png") {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG,100,zip)) { "PNG 编码失败: base_original.png" }
                }
            }
            entry("metadata.json") { zip.write(metadata.toByteArray(Charsets.UTF_8)) }
            entry("run_log.txt") { zip.write(report.toByteArray(Charsets.UTF_8)) }
        }
    }
}
