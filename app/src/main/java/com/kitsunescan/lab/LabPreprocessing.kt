@file:OptIn(com.kitsunescan.restoration.ExperimentalRestorationApi::class)

package com.kitsunescan.lab

import android.graphics.Bitmap
import android.os.Debug
import android.os.SystemClock
import com.kitsunescan.restoration.*
import com.kitsunescan.lab.tools.DiagnosticPng
import com.kitsunescan.lab.tools.writeBackgroundAnalysis
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal enum class LabPreprocessing(val label: String) {
    AUTO("自动判断（实验）"),
    NONE("不处理"),
    GAUSSIAN_BINARY("高斯自适应二值化"),
    COLOR_ENHANCEMENT("保色白底增强（OpenCV）")
}

internal fun LabConfig.preprocessingKey(autoRecommendation: LabPreprocessing? = null): LabConfig {
    val defaults = LabConfig()
    val usesEnhancement = preprocessing == LabPreprocessing.COLOR_ENHANCEMENT ||
        (preprocessing == LabPreprocessing.AUTO && autoRecommendation != LabPreprocessing.NONE)
    return defaults.copy(
        preprocessing = preprocessing,
        maxEdge = maxEdge,
        scaleIndex = scaleIndex,
        interpolationIndex = if (scaleIndex != 0) interpolationIndex else 0,
        window = if (binarizationEnabled) window else defaults.window,
        offset = if (binarizationEnabled) offset else defaults.offset,
        scaleWindow = binarizationEnabled && scaleWindow,
        enhancement = when {
            !usesEnhancement -> defaults.enhancement
            enhancement.sharpen && enhancement.amount > 0.0 -> enhancement
            else -> enhancement.copy(minimumSigma = defaults.enhancement.minimumSigma,
                sigmaDivisor = defaults.enhancement.sigmaDivisor,
                amount = if (enhancement.sharpen) enhancement.amount else defaults.enhancement.amount)
        },
        border = border.activeKey(),
        colorEnabled = colorEnabled,
        colorIndex = if (colorEnabled) colorIndex else defaults.colorIndex,
        colorMethodIndex = if (colorEnabled) colorMethodIndex else InkDetection.COMBINED.ordinal,
        colorStrength = if (colorEnabled) colorStrength else defaults.colorStrength,
        colorDilation = if (colorEnabled) colorDilation else 0
    )
}

internal fun LabConfig.colorOptions() = ColorPreeraseOptions(
    colorEnabled, InkColors.entries[colorIndex], InkDetection.entries[colorMethodIndex], colorStrength, colorDilation
)

internal fun JSONObject.recordPreprocessing(
    config: LabConfig,
    profile: ProcessingProfile,
    base: Bitmap,
    inferenceWidth: Int,
    inferenceHeight: Int,
    effectiveWindow: Int,
    scaleMs: Long,
    enhancement: EnhancementRun?,
    border: BorderCleanupReport?,
    colorMs: Long?,
    decision: PreprocessingDecision
) {
    val color = decision.color
    put("preprocessing_mode", decision.effective.name)
    put("image_state_analysis", decision.toJson())
    put("border_cleanup", config.border.runJson(border, base.width, base.height))
    put("preprocessing_stages", JSONArray(buildList {
        if (enhancement != null) add("color_enhancement")
        if (border?.paperAnalysisMs != null) add("edge_paper_analysis")
        if (!border?.sides.isNullOrEmpty()) add("edge_analysis")
        if (border?.boundaryMs != null) add("paper_boundary_analysis")
        if (border?.shadowMs != null) add("edge_shadow_compensation")
        if (border?.cleanupMs != null && config.border.removeBorder) add("border_cleanup")
        if ((border?.residualRemoved ?: 0) > 0) add("edge_residual_cleanup")
        if (config.border.boundary.diagnoseNoise && border?.boundaryMs != null) add("edge_noise_diagnostics")
        if (profile.scale != 1.0) add("inference_scale")
        if (color.enabled) add("color_preerase")
        if (decision.binarize) add("gaussian_adaptive_threshold")
        add("model_input")
    }))
    put("binarization_enabled", decision.binarize)
    put("window", if (decision.binarize) effectiveWindow else JSONObject.NULL)
    put("offset", if (decision.binarize) profile.offset else JSONObject.NULL)
    put("base_window", if (decision.binarize) profile.window else JSONObject.NULL)
    put("scale_window", profile.scaleWindow)
    put("base_width", base.width)
    put("base_height", base.height)
    put("inference_width", inferenceWidth)
    put("inference_height", inferenceHeight)
    put("inference_scale", profile.scale)
    put("interpolation", if (profile.scale == 1.0) "none" else profile.interpolation.name)
    put("effective_interpolation", if (profile.scale == 1.0) "none" else profile.interpolation.name)
    put("requested_interpolation", profile.interpolation.name)
    put("scale_ms", scaleMs)
    put("color_preerase", color.enabled)
    put("color_colors", color.colors.name)
    put("color_detection", color.method.name)
    put("color_strength", color.strength)
    put("color_mask_dilation", color.dilation)
    put("color_mask_dilation_grid", "inference")
    put("color_preerase_ms", colorMs ?: JSONObject.NULL)
    if (enhancement != null) {
        put("color_enhancement", config.enhancement.toJson())
        put("color_enhancement_ms", enhancement.elapsedMs)
        put("enhancement_sampled_native_heap_bytes", enhancement.sampledNativeBytes)
        put("enhancement_width", base.width)
        put("enhancement_height", base.height)
    }
}

internal fun ColorEnhancementOptions.toJson() = JSONObject()
    .put("background_edge", backgroundEdge)
    .put("closing_kernel", closingKernel)
    .put("smoothing_kernel", smoothingKernel)
    .put("sharpen", sharpen)
    .put("minimum_sigma", minimumSigma)
    .put("sigma_divisor", sigmaDivisor)
    .put("amount", amount)
    .put("black_clip", blackClip)
    .put("white_clip", whiteClip)
    .put("gamma", gamma)

internal fun JSONObject.readColorEnhancement(): ColorEnhancementOptions {
    val d = ColorEnhancementOptions()
    fun integer(key: String, default: Int, allowed: IntRange, odd: Boolean = false) =
        optInt(key, default).takeIf { it in allowed && (!odd || it % 2 == 1) } ?: default
    fun decimal(key: String, default: Double, allowed: ClosedFloatingPointRange<Double>) =
        optDouble(key, default).takeIf { it in allowed } ?: default
    return ColorEnhancementOptions(
        backgroundEdge = integer("background_edge", d.backgroundEdge, 160..640),
        closingKernel = integer("closing_kernel", d.closingKernel, 3..41, odd = true),
        smoothingKernel = integer("smoothing_kernel", d.smoothingKernel, 3..51, odd = true),
        sharpen = optBoolean("sharpen", d.sharpen),
        minimumSigma = decimal("minimum_sigma", d.minimumSigma, 0.3..2.0),
        sigmaDivisor = integer("sigma_divisor", d.sigmaDivisor, 800..3200),
        amount = decimal("amount", d.amount, 0.0..1.5),
        blackClip = decimal("black_clip", d.blackClip, 0.0..0.40),
        whiteClip = decimal("white_clip", d.whiteClip, 0.70..1.0),
        gamma = decimal("gamma", d.gamma, 0.5..3.0)
    )
}

internal data class EnhancementRun(val bitmap: Bitmap, val elapsedMs: Long, val sampledNativeBytes: Long) {
    val report get() = "保色白底增强 ${elapsedMs}ms · 采样 Native 堆 ${sampledNativeBytes / (1024 * 1024)} MiB"
}

internal fun enhanceDocument(
    source: Bitmap,
    options: ColorEnhancementOptions,
    cancelled: () -> Boolean
): EnhancementRun {
    val start = SystemClock.elapsedRealtime()
    var sampledNativeBytes = Debug.getNativeHeapAllocatedSize()
    val bitmap = ExperimentalImagePreprocessing.enhanceColor(source, options, cancelled) {
        sampledNativeBytes = maxOf(sampledNativeBytes, Debug.getNativeHeapAllocatedSize())
    }
    return EnhancementRun(bitmap, SystemClock.elapsedRealtime() - start, sampledNativeBytes)
}

internal class PreprocessingResult(
    val original: Bitmap,
    private val prepared: ExperimentalImagePreprocessing.ModelInput,
    private val basePreprocessed: DiagnosticPng?,
    private val inferenceOriginal: DiagnosticPng?,
    private val borderDiagnostics: BorderDiagnostics,
    private val metadata: JSONObject,
    private val report: String
) : AutoCloseable {
    val bitmap get() = prepared.modelInput

    override fun close() {
        prepared.close()
        original.recycle()
        basePreprocessed?.close()
        inferenceOriginal?.close()
        borderDiagnostics.close()
    }

    fun writeTo(destination: OutputStream) {
        val exportMetadata = JSONObject(metadata.toString()).apply {
            put("base_original_available", true)
            put("original_semantics", "base_before_enhancement")
            put("base_preprocessed_available", basePreprocessed != null)
            put("base_original_file", "original.png")
            put("model_input_file", "preprocessed.png")
            put("inference_original_file", when {
                inferenceOriginal != null -> "inference_original.png"
                BorderImage.AFTER in borderDiagnostics.files -> BorderImage.AFTER.fileName
                basePreprocessed != null -> "base_preprocessed.png"
                else -> "original.png"
            })
            put("preprocessing_images", JSONObject().apply {
                put("original.png", "base_before_enhancement")
                if (basePreprocessed != null) put("base_preprocessed.png", "base_after_enhancement_before_scale")
                if (inferenceOriginal != null) put("inference_original.png", "inference_before_color_preerase")
                if (prepared.colorResult != null) put("color_result.png", "inference_after_color_preerase")
                if (prepared.colorMask != null) put("color_mask.png", "color_preerase_mask_in_inference_grid")
                put("preprocessed.png", "final_model_input_in_inference_grid")
                borderDiagnostics.files.keys.forEach { put(it.fileName, it.meaning) }
            })
        }
        ZipOutputStream(destination.buffered()).use { zip ->
            fun entry(name: String, write: () -> Unit) {
                zip.putNextEntry(ZipEntry(name))
                write()
                zip.closeEntry()
            }
            fun png(name: String, bitmap: Bitmap) = entry(name) {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip)) { "PNG 编码失败: $name" }
            }
            png("original.png", original)
            basePreprocessed?.let { entry("base_preprocessed.png") { it.writeTo(zip) } }
            inferenceOriginal?.let { entry("inference_original.png") { it.writeTo(zip) } }
            prepared.colorResult?.let { png("color_result.png", it) }
            prepared.colorMask?.let { png("color_mask.png", it) }
            png("preprocessed.png", bitmap)
            if (borderDiagnostics.files.isNotEmpty()) {
                val started = SystemClock.elapsedRealtime()
                borderDiagnostics.files.forEach { (kind, image) -> entry(kind.fileName) { image.writeTo(zip) } }
                exportMetadata.getJSONObject("border_cleanup").put("export_images_ms", SystemClock.elapsedRealtime() - started)
            }
            writeBackgroundAnalysis(exportMetadata, zip)
            entry("metadata.json") { zip.write(exportMetadata.toString(2).toByteArray(Charsets.UTF_8)) }
            entry("run_log.txt") { zip.write(report.toByteArray(Charsets.UTF_8)) }
        }
    }
}
