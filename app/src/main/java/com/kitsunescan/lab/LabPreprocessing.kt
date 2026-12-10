@file:OptIn(com.kitsunescan.restoration.ExperimentalRestorationApi::class)

package com.kitsunescan.lab

import android.graphics.Bitmap
import android.os.Debug
import android.os.SystemClock
import com.kitsunescan.restoration.ColorEnhancementOptions
import com.kitsunescan.restoration.ExperimentalImagePreprocessing
import org.json.JSONObject
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal enum class LabPreprocessing(val label: String) {
    NONE("不处理"),
    GAUSSIAN_BINARY("高斯自适应二值化"),
    COLOR_ENHANCEMENT("保色白底增强（OpenCV）")
}

internal fun LabConfig.preprocessingKey(): LabConfig = when (preprocessing) {
    LabPreprocessing.NONE -> LabConfig(preprocessing = preprocessing, maxEdge = maxEdge)
    LabPreprocessing.COLOR_ENHANCEMENT -> LabConfig(preprocessing = preprocessing, maxEdge = maxEdge, enhancement = enhancement)
    LabPreprocessing.GAUSSIAN_BINARY -> LabConfig(preprocessing = preprocessing, maxEdge = maxEdge, scaleIndex = scaleIndex,
        interpolationIndex = interpolationIndex, scaleWindow = scaleWindow, window = window, offset = offset)
}

internal fun LabConfig.useColorPreerase() =
    colorEnabled && preprocessing != LabPreprocessing.COLOR_ENHANCEMENT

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
    val bitmap: Bitmap,
    private val metadata: JSONObject,
    private val report: String
) : AutoCloseable {
    override fun close() {
        if (original !== bitmap) bitmap.recycle()
        original.recycle()
    }

    fun writeTo(destination: OutputStream) {
        ZipOutputStream(destination.buffered()).use { zip ->
            fun entry(name: String, write: () -> Unit) {
                zip.putNextEntry(ZipEntry(name))
                write()
                zip.closeEntry()
            }
            entry("original.png") { check(original.compress(Bitmap.CompressFormat.PNG, 100, zip)) }
            entry("preprocessed.png") { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip)) }
            entry("metadata.json") { zip.write(metadata.toString(2).toByteArray(Charsets.UTF_8)) }
            entry("run_log.txt") { zip.write(report.toByteArray(Charsets.UTF_8)) }
        }
    }
}
