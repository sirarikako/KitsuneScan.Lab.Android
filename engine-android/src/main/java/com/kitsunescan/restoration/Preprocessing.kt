package com.kitsunescan.restoration

import android.graphics.Bitmap
import java.util.concurrent.CancellationException

data class PreprocessingOptions(
    val mode: PaperMode = PaperMode.AUTO,
    val enhancement: ColorEnhancementOptions = ColorEnhancementOptions(),
    val edgesEnabled: Boolean = true,
    val edges: BorderCleanupOptions = BorderCleanupOptions(),
    val ink: ColorPreeraseOptions = ColorPreeraseOptions()
) {
    init { require(!edges.boundary.diagnoseNoise) }
    val cleanEdges get() = edgesEnabled && (edges.removeBorder || edges.compensateShadow)
}

data class PreprocessingReport(
    val requested: PreprocessingOptions,
    val actual: PaperMode,
    val state: ImageState,
    val reasons: List<AnalysisReason>,
    val borderSkip: String?,
    val shadowSkip: String?,
    val edgeChanged: Boolean,
    val inkPixels: Int = 0,
    val analyzerVersion: Int = ImageStateAnalyzer.VERSION
)

internal data class PreparedPaper(val bitmap: Bitmap, val report: PreprocessingReport)

@OptIn(ExperimentalRestorationApi::class)
internal fun PreprocessingOptions.prepare(source: Bitmap, cancelled: () -> Boolean): PreparedPaper {
    val analysis = try {
        ImageStateAnalyzer.analyze(source.width, source.height, cancelled) { y, row ->
            source.getPixels(row, 0, source.width, 0, y, source.width, 1)
        }
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        ImageStateAnalysis.failure(0)
    }
    val actual = analysis.resolve(mode)
    var current = source
    try {
        if (actual == PaperMode.COLOR_ENHANCEMENT) {
            current = ExperimentalImagePreprocessing.enhanceColor(source, enhancement, cancelled)
        }
        val cleaned = if (cleanEdges) cleanDocumentEdges(source, current, edges, cancelled) else null
        val changed = cleaned != null && cleaned.bitmap !== current
        if (changed) {
            if (current !== source) current.recycle()
            current = checkNotNull(cleaned).bitmap
        }
        return PreparedPaper(current, PreprocessingReport(this, actual, analysis.state, analysis.reasons,
            cleaned?.report?.borderSkip, cleaned?.report?.shadowSkip, changed))
    } catch (failure: Throwable) {
        if (current !== source) current.recycle()
        throw failure
    }
}

// Only inpainting changes the RGB input after scaling. Borrow the scaled page otherwise.
internal fun PreprocessingReport.reference(
    scaled: Bitmap, repaired: IntArray?, original: Bitmap, interpolation: ScaleInterpolation
): Bitmap? {
    if (actual == PaperMode.GAUSSIAN_BINARY ||
        (actual != PaperMode.COLOR_ENHANCEMENT && !edgeChanged && inkPixels == 0)) return null
    val input = repaired?.let {
        Bitmap.createBitmap(it, scaled.width, scaled.height, Bitmap.Config.ARGB_8888)
    } ?: scaled
    var transferred = false
    try {
        val restored = OutputGrid.restoreToInput(input, original.width, original.height, interpolation)
        if (restored === scaled) return checkNotNull(scaled.copy(Bitmap.Config.ARGB_8888, false))
        transferred = restored === input
        return restored
    } finally {
        if (input !== scaled && !transferred) input.recycle()
    }
}
