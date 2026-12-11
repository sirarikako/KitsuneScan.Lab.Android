package com.kitsunescan.lab

import java.util.concurrent.CancellationException
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal enum class ImageState(val label: String) {
    RAW_LIKE("背景需要增强"),
    WHITE_BACKGROUND("背景已白且均匀"),
    BINARIZED("已有黑白二值化特征"),
    UNCERTAIN("无法确定")
}

internal enum class AnalysisReason(val label: String) {
    BINARY_EXTREMES("黑白两端像素占主导，且有足量黑色内容"),
    EVEN_WHITE("纸底亮、均匀且接近中性"),
    BACKGROUND_TOO_DARK("纸底明显偏暗"),
    BACKGROUND_COLOR_CAST("纸底存在明显偏色"),
    UNEVEN_ILLUMINATION("纸底光照明显不均"),
    INSUFFICIENT_SAMPLES("图片太小或有效背景区域不足"),
    BORDERLINE("纸底处于白底与增强阈值之间"),
    ANALYSIS_FAILED("读取或分析失败")
}

internal enum class AnalysisConfidence(val label: String) {
    HIGH("明确"), MODERATE("有依据"), LOW("证据不足")
}

internal data class ImageAnalysisMetrics(
    val globalP10: Int, val globalP50: Int, val globalP90: Int, val globalP95: Int, val globalP99: Int,
    val nearWhite: Double, val nearBlack: Double, val middleGray: Double, val binaryExtremes: Double, val colored: Double,
    val backgroundMedian: Int?, val backgroundP10: Int?, val backgroundP90: Int?,
    val backgroundStddev: Double?, val backgroundRange: Int?, val backgroundChroma: Double?,
    val backgroundCoverage: Double
)

internal data class ImageStateAnalysis(
    val state: ImageState,
    val confidence: AnalysisConfidence,
    val reasons: List<AnalysisReason>,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val metrics: ImageAnalysisMetrics?,
    val tiles: List<Int?> = emptyList()
) {
    val recommended get() = if (state == ImageState.RAW_LIKE) LabPreprocessing.COLOR_ENHANCEMENT
        else LabPreprocessing.NONE
    val failed get() = AnalysisReason.ANALYSIS_FAILED in reasons

    companion object {
        fun failure(durationMs: Long) = ImageStateAnalysis(
            ImageState.UNCERTAIN, AnalysisConfidence.LOW, listOf(AnalysisReason.ANALYSIS_FAILED),
            0, 0, durationMs, null
        )
    }
}

internal object ImageStateAnalyzer {
    const val VERSION = 1
    const val MAX_EDGE = 1024
    const val GRID = 8

    // Also exported with each result so samples from different revisions remain comparable.
    private const val NEAR_WHITE = 245
    private const val NEAR_BLACK = 10
    private const val WHITE_MEDIAN = 245
    private const val WHITE_P10 = 235
    private const val WHITE_STDDEV = 6.0
    private const val WHITE_RANGE = 15
    private const val WHITE_CHROMA = 6.0
    private const val BINARY_EXTREMES = 0.98
    private const val BINARY_MAX_COLOR = 0.005
    private const val BINARY_MIN_BLACK = 0.015
    private const val BINARY_MIN_WHITE = 0.35
    private const val MIN_COVERAGE = 0.50
    private const val MIN_EDGE = 16
    private const val MIN_TILE_PIXELS = 4
    private const val TILE_PERCENTILE = 0.90
    private const val TILE_MIN_BACKGROUND = 115
    private const val TILE_BACKGROUND_BAND = 12
    private const val TILE_MIN_PAPER_FRACTION = 0.32
    private const val TILE_MAX_CHROMA = 55.0
    private const val TILE_MAX_CHROMA_STDDEV = 14.0
    private const val COLOR_MIN_LUMA = 35
    private const val COLOR_MIN_CHROMA = 24
    private const val RAW_MEDIAN = 229
    private const val RAW_P10 = 215
    private const val RAW_RANGE = 26
    private const val RAW_STDDEV = 10.0
    private const val RAW_CHROMA = 13.0

    val thresholds: Map<String, Number> = mapOf(
        "analysis_max_edge" to MAX_EDGE, "grid" to GRID, "near_white" to NEAR_WHITE, "near_black" to NEAR_BLACK,
        "white_median_min" to WHITE_MEDIAN, "white_p10_min" to WHITE_P10, "white_stddev_max" to WHITE_STDDEV,
        "white_range_max" to WHITE_RANGE, "white_chroma_max" to WHITE_CHROMA,
        "binary_extremes_min" to BINARY_EXTREMES, "binary_color_max" to BINARY_MAX_COLOR,
        "binary_black_min" to BINARY_MIN_BLACK, "binary_white_min" to BINARY_MIN_WHITE,
        "background_coverage_min" to MIN_COVERAGE, "analysis_min_edge" to MIN_EDGE,
        "tile_pixels_min" to MIN_TILE_PIXELS, "tile_percentile" to TILE_PERCENTILE,
        "tile_background_min" to TILE_MIN_BACKGROUND, "tile_background_band" to TILE_BACKGROUND_BAND,
        "tile_paper_fraction_min" to TILE_MIN_PAPER_FRACTION, "tile_chroma_max" to TILE_MAX_CHROMA,
        "tile_chroma_stddev_max" to TILE_MAX_CHROMA_STDDEV,
        "color_luma_min" to COLOR_MIN_LUMA, "color_chroma_min" to COLOR_MIN_CHROMA,
        "raw_median_max" to RAW_MEDIAN, "raw_p10_max" to RAW_P10, "raw_range_min" to RAW_RANGE,
        "raw_stddev_min" to RAW_STDDEV, "raw_chroma_min" to RAW_CHROMA
    )

    /** Reads original, uninterpolated ARGB rows from the effective base grid. */
    fun analyze(
        sourceWidth: Int, sourceHeight: Int,
        cancelled: () -> Boolean = { false },
        readRow: (y: Int, pixels: IntArray) -> Unit
    ): ImageStateAnalysis {
        val started = System.nanoTime()
        require(sourceWidth > 0 && sourceHeight > 0)
        val scale = minOf(1.0, MAX_EDGE.toDouble() / maxOf(sourceWidth, sourceHeight))
        val width = (sourceWidth * scale).roundToInt().coerceAtLeast(1)
        val height = (sourceHeight * scale).roundToInt().coerceAtLeast(1)
        val row = IntArray(sourceWidth)
        // Alternate the position inside each sampling cell to reduce aliasing with repeated rules.
        val sampleX = Array(2) { parity ->
            val position = 2 * parity + 1
            IntArray(width) { x -> ((4L * x + position) * sourceWidth / (4L * width)).toInt() }
        }
        val tileX = IntArray(width) { x -> x * GRID / width }
        val tiles = Array(GRID * GRID) { Tile() }
        val global = IntArray(256)
        var colored = 0
        fun checkCancellation() { if (cancelled()) throw CancellationException() }
        for (y in 0 until height) {
            checkCancellation()
            val sourceY = ((2L * y + 1) * sourceHeight / (2L * height)).toInt()
            readRow(sourceY, row)
            val tileOffset = y * GRID / height * GRID
            val sampledColumns = sampleX[y and 1]
            for (x in 0 until width) {
                val pixel = row[sampledColumns[x]]
                val alpha = pixel ushr 24
                val r = onWhite(pixel ushr 16 and 255, alpha)
                val g = onWhite(pixel ushr 8 and 255, alpha)
                val b = onWhite(pixel and 255, alpha)
                val luma = (77 * r + 150 * g + 29 * b + 128) ushr 8
                val chroma = maxOf(r, g, b) - minOf(r, g, b)
                global[luma]++
                if (luma >= COLOR_MIN_LUMA && chroma >= COLOR_MIN_CHROMA) colored++
                tiles[tileOffset + tileX[x]].add(luma, chroma)
            }
        }

        val background = tiles.map { it.paper() }
        val valid = background.filterNotNull()
        val coverage = valid.size.toDouble() / tiles.size
        val sorted = valid.map { it.first }.sorted()
        val p10 = rank(sorted, 0.10)
        val p90 = rank(sorted, 0.90)
        val median = rank(sorted, 0.50)
        val mean = sorted.average()
        val stddev = if (sorted.isEmpty()) null else sqrt(sorted.sumOf { (it - mean) * (it - mean) } / sorted.size)
        val chroma = valid.map { it.second }.sorted().let { it.getOrNull(it.size / 2) }
        val count = width * height
        val white = (NEAR_WHITE..255).sumOf { global[it] }
        val black = (0..NEAR_BLACK).sumOf { global[it] }
        val extremes = white + black
        fun ratio(pixels: Int) = pixels.toDouble() / count
        val metrics = ImageAnalysisMetrics(
            percentile(global, count, 0.10), percentile(global, count, 0.50),
            percentile(global, count, 0.90), percentile(global, count, 0.95), percentile(global, count, 0.99),
            ratio(white), ratio(black), ratio(count - extremes), ratio(extremes), ratio(colored),
            median, p10, p90, stddev, if (p10 != null && p90 != null) p90 - p10 else null, chroma, coverage
        )
        val (state, reasons) = classify(width, height, metrics)
        val confidence = when (state) {
            ImageState.BINARIZED, ImageState.WHITE_BACKGROUND -> AnalysisConfidence.HIGH
            ImageState.RAW_LIKE -> AnalysisConfidence.MODERATE
            ImageState.UNCERTAIN -> AnalysisConfidence.LOW
        }
        checkCancellation()
        return ImageStateAnalysis(state, confidence, reasons, width, height,
            (System.nanoTime() - started) / 1_000_000, metrics, background.map { it?.first })
    }

    private fun classify(width: Int, height: Int, m: ImageAnalysisMetrics): Pair<ImageState, List<AnalysisReason>> {
        if (minOf(width, height) < MIN_EDGE || m.backgroundCoverage < MIN_COVERAGE) {
            return ImageState.UNCERTAIN to listOf(AnalysisReason.INSUFFICIENT_SAMPLES)
        }
        if (m.binaryExtremes >= BINARY_EXTREMES && m.nearBlack >= BINARY_MIN_BLACK &&
            m.nearWhite >= BINARY_MIN_WHITE && m.colored <= BINARY_MAX_COLOR
        ) return ImageState.BINARIZED to listOf(AnalysisReason.BINARY_EXTREMES)

        val median = checkNotNull(m.backgroundMedian)
        val p10 = checkNotNull(m.backgroundP10)
        val spread = checkNotNull(m.backgroundRange)
        val deviation = checkNotNull(m.backgroundStddev)
        val chroma = checkNotNull(m.backgroundChroma)
        if (median >= WHITE_MEDIAN && p10 >= WHITE_P10 && spread <= WHITE_RANGE &&
            deviation <= WHITE_STDDEV && chroma <= WHITE_CHROMA
        ) return ImageState.WHITE_BACKGROUND to listOf(AnalysisReason.EVEN_WHITE)

        val reasons = buildList {
            if (median <= RAW_MEDIAN) add(AnalysisReason.BACKGROUND_TOO_DARK)
            if (chroma >= RAW_CHROMA) add(AnalysisReason.BACKGROUND_COLOR_CAST)
            if (p10 <= RAW_P10 && spread >= RAW_RANGE && deviation >= RAW_STDDEV) {
                add(AnalysisReason.UNEVEN_ILLUMINATION)
            }
        }
        if (reasons.isNotEmpty()) return ImageState.RAW_LIKE to reasons
        return ImageState.UNCERTAIN to listOf(AnalysisReason.BORDERLINE)
    }

    private fun onWhite(channel: Int, alpha: Int): Int =
        if (alpha == 255) channel else 255 - ((255 - channel) * alpha + 127) / 255

    private fun rank(sorted: List<Int>, fraction: Double): Int? =
        sorted.getOrNull(ceil(sorted.size * fraction).toInt() - 1)

    private fun percentile(bins: IntArray, count: Int, fraction: Double): Int {
        val rank = ceil(count * fraction).toInt()
        var cumulative = 0
        for (i in bins.indices) {
            cumulative += bins[i]
            if (cumulative >= rank) return i
        }
        error("Invalid histogram")
    }

    private class Tile {
        private val histogram = IntArray(256)
        private val chromaSum = IntArray(256)
        private val chromaSquares = IntArray(256)
        private var count = 0

        fun add(luma: Int, chroma: Int) {
            count++
            histogram[luma]++
            chromaSum[luma] += chroma
            chromaSquares[luma] += chroma * chroma
        }

        fun paper(): Pair<Int, Double>? {
            if (count < MIN_TILE_PIXELS) return null
            val candidate = percentile(histogram, count, TILE_PERCENTILE)
            if (candidate < TILE_MIN_BACKGROUND) return null
            val band = (candidate - TILE_BACKGROUND_BAND)..minOf(255, candidate + TILE_BACKGROUND_BAND)
            val paper = band.sumOf { histogram[it] }
            if (paper < count * TILE_MIN_PAPER_FRACTION) return null
            val chroma = band.sumOf { chromaSum[it] }.toDouble() / paper
            val variance = band.sumOf { chromaSquares[it] }.toDouble() / paper - chroma * chroma
            if (chroma > TILE_MAX_CHROMA || variance > TILE_MAX_CHROMA_STDDEV * TILE_MAX_CHROMA_STDDEV) return null
            return candidate to chroma
        }
    }
}
