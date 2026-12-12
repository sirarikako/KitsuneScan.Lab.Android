package com.kitsunescan.restoration

import android.graphics.Bitmap
import android.os.Debug
import android.os.SystemClock
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

@ExperimentalRestorationApi
enum class BorderImage(val fileName: String, val meaning: String) {
    BEFORE("enhanced_before_border_cleanup.png", "base_before_edge_shadow_and_border_cleanup"),
    CANDIDATE("border_candidate_mask.png", "base_edges_connected_dark_candidates"),
    REMOVED("border_cleanup_mask.png", "base_pixels_changed_by_border_cleanup"),
    PROTECTED("border_protected_mask.png", "base_candidates_excluded_by_content_safety"),
    BACKGROUND("background_estimation.png", "base_local_shadow_background_luma_in_supported_bands"),
    GAIN("edge_shadow_gain_map.png", "base_applied_shadow_gain_black_is_1_white_is_1_4"),
    SHADOW("edge_shadow_compensated.png", "base_after_shadow_before_border_cleanup"),
    AFTER("enhanced_after_border_cleanup.png", "base_after_edge_shadow_and_border_cleanup")
}

@ExperimentalRestorationApi
data class BorderSideReport(
    val side: String,
    val searchDepth: Int,
    val candidateContact: Int,
    val acceptedContact: Int,
    val maximumAcceptedDepth: Int,
    val shadowWindows: Int
)

@ExperimentalRestorationApi
data class BorderCleanupReport(
    val paperLuma: Int?,
    val effectiveDarkThreshold: Int?,
    val transitionWidth: Int,
    val candidates: Int,
    val removed: Int,
    val protected: Int,
    val shadowPixels: Int,
    val sides: List<BorderSideReport>,
    val borderSkip: String?,
    val shadowSkip: String?,
    val analysisMs: Long,
    val shadowMs: Long?,
    val cleanupMs: Long?,
    val diagnosticsMs: Long,
    val sampledNativeBytes: Long
) {
    val processingMs get() = analysisMs + (shadowMs ?: 0) + (cleanupMs ?: 0)
}

@ExperimentalRestorationApi
data class BorderCleanupResult(val bitmap: Bitmap, val report: BorderCleanupReport)

/** The result borrows [source] when unchanged, and otherwise owns a new bitmap.
 * Diagnostic bitmaps are borrowed for the duration of the callback. */
@ExperimentalRestorationApi
fun cleanDocumentEdges(
    original: Bitmap,
    source: Bitmap,
    options: BorderCleanupOptions,
    cancelled: () -> Boolean = { false },
    progress: (String) -> Unit = {},
    diagnostic: ((BorderImage, Bitmap) -> Unit)? = null
): BorderCleanupResult = DocumentBorderCleanup(original, source, options, cancelled, progress, diagnostic).run()

@OptIn(ExperimentalRestorationApi::class)
private class DocumentBorderCleanup(
    private val original: Bitmap,
    private val source: Bitmap,
    private val options: BorderCleanupOptions,
    private val cancelled: () -> Boolean,
    private val progress: (String) -> Unit,
    private val diagnostic: ((BorderImage, Bitmap) -> Unit)?
) {
    private val width = original.width
    private val height = original.height
    private val shortSide = minOf(width, height)
    private val transition = options.transitionWidth(shortSide)
    private var nativeBytes = 0L
    private var diagnosticsMs = 0L
    private var output: Bitmap? = null

    private fun checkpoint() {
        if (cancelled()) throw CancellationException("边缘清理已取消")
    }

    private fun sampleMemory() {
        nativeBytes = maxOf(nativeBytes, Debug.getNativeHeapAllocatedSize())
    }

    fun run(): BorderCleanupResult {
        require(width == source.width && height == source.height)
        if (!options.enabled) return skipped("disabled")
        checkpoint()
        if (shortSide < 16) return skipped("image_too_small")
        progress("正在分析纸底与边缘…")
        val start = SystemClock.elapsedRealtime()
        sampleMemory()
        val paper = estimatePaper(original) ?: return skipped("unreliable_light_paper", elapsed(start))
        val targetPaper = if (source === original) paper else estimatePaper(source)
            ?: return skipped("unreliable_enhanced_paper", elapsed(start), paper.luma)
        val threshold = minOf(options.darkThreshold, paper.luma - options.strength.minimumPaperGap)
        val sides = Side.entries.map { side ->
            val tangent = if (side.horizontal) width else height
            val depth = minOf(options.searchDepth(if (side.horizontal) height else width), shortSide / 3)
            analyzeSide(side, tangent, depth, threshold, paper.luma, targetPaper.luma)
        }
        val analysisMs = elapsed(start)
        var candidates = 0
        var protected = 0
        var shadows = 0
        var removed = 0
        var shadowMs: Long? = null
        var cleanupMs: Long? = null
        val hasCandidate = sides.any { it.rays?.depth?.any { n -> n > 0 } == true }
        val hasShadow = sides.any { it.shadow?.windows?.any { window -> window != null } == true }
        try {
            if (hasCandidate || hasShadow) emit(BorderImage.BEFORE, source)
            if (hasShadow) {
                progress("正在补偿边缘阴影…")
                val startShadow = SystemClock.elapsedRealtime()
                editBands(sides, diagnostic != null) { x, y, pixel ->
                    val gain = shadowGain(sides, x, y, pixel)
                    val adjusted = multiplyRgb(pixel, gain)
                    if (adjusted != pixel) shadows++
                    adjusted
                }
                shadowMs = elapsed(startShadow)
                if (shadows > 0) {
                    render(BorderImage.BACKGROUND, sides) { x, y -> shadowBackground(sides, x, y).roundToInt() }
                    render(BorderImage.GAIN, sides, readSource = true) { x, y, pixel ->
                        val gain = shadowGain(sides, x, y, pixel)
                        if (multiplyRgb(pixel, gain) == pixel) 0 else
                            ((gain - 1.0) / (MAX_GAIN - 1.0) * 255).roundToInt().coerceIn(1, 255)
                    }
                    emit(BorderImage.SHADOW, checkNotNull(output))
                }
            }
            if (hasCandidate) {
                progress("正在清理高置信度黑边…")
                val startCleanup = SystemClock.elapsedRealtime()
                // Source is immutable. A hard-border decision and its diagnostic mask always use
                // the same inputs even when the shadow pass already owns an output copy.
                editBands(sides, diagnostic != null) { x, y, pixel ->
                    val status = borderStatus(sides, x, y)
                    if (status == NONE) pixel else {
                        candidates++
                        if (status == PROTECTED) protected++
                        val adjusted = cleanedPixel(sides, x, y, pixel, status, threshold, targetPaper.rgb)
                        if (adjusted != pixel) removed++
                        adjusted
                    }
                }
                cleanupMs = elapsed(startCleanup)
            }
            if (hasCandidate) {
                render(BorderImage.CANDIDATE, sides) { x, y -> if (borderStatus(sides, x, y) != NONE) 255 else 0 }
                render(BorderImage.PROTECTED, sides) { x, y -> if (borderStatus(sides, x, y) == PROTECTED) 255 else 0 }
                render(BorderImage.REMOVED, sides, readSource = true) { x, y, pixel ->
                    val before = if (shadows > 0) multiplyRgb(pixel, shadowGain(sides, x, y, pixel)) else pixel
                    val after = cleanedPixel(sides, x, y, before, borderStatus(sides, x, y), threshold, targetPaper.rgb)
                    if (before != after) 255 else 0
                }
            } else if (options.removeBorder && diagnostic != null) {
                val empty = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                try {
                    empty.eraseColor(0xff000000.toInt())
                    sampleMemory()
                    emit(BorderImage.CANDIDATE, empty)
                    emit(BorderImage.PROTECTED, empty)
                    emit(BorderImage.REMOVED, empty)
                } finally {
                    empty.recycle()
                }
            }
            if (hasCandidate || hasShadow) emit(BorderImage.AFTER, output ?: source)
            checkpoint()
            return BorderCleanupResult(output ?: source, BorderCleanupReport(paper.luma,
                threshold.takeIf { options.removeBorder }, transition, candidates, removed, protected, shadows,
                sides.map { it.report() },
                when {
                    !options.removeBorder -> "disabled"
                    candidates == 0 -> "no_edge_connected_dark_pixels"
                    removed == 0 -> "no_safe_border_change"
                    else -> null
                },
                when {
                    !options.compensateShadow -> "disabled"
                    shadows == 0 -> "no_reliable_shadow_gain"
                    else -> null
                },
                analysisMs, shadowMs, cleanupMs, diagnosticsMs, nativeBytes))
        } catch (failure: Throwable) {
            output?.recycle()
            throw failure
        }
    }

    private fun skipped(reason: String, analysisMs: Long = 0, paperLuma: Int? = null) =
        BorderCleanupResult(source, BorderCleanupReport(paperLuma, null, transition, 0, 0, 0, 0, emptyList(),
            if (options.removeBorder) reason else "disabled", if (options.compensateShadow) reason else "disabled",
            analysisMs, null, null, 0, nativeBytes))

    private fun analyzeSide(
        side: Side, tangent: Int, depth: Int, threshold: Int, paper: Int, targetPaper: Int
    ): EdgeAnalysis {
        checkpoint()
        if (depth == 0) return EdgeAnalysis(side, tangent, depth, null, null, null)
        val normal = if (side.horizontal) height else width
        val probe = minOf(normal, depth + maxOf(4, depth / 3, transition))
        val pixels = readStrip(original, side, tangent, probe)
        val rays = if (options.removeBorder) {
            val lengths = IntArray(tangent)
            val flat = BooleanArray(tangent)
            val color = BooleanArray(tangent)
            val unsupported = BooleanArray(tangent)
            val stride = maxOf(2, transition)
            for (t in 0 until tangent) {
                if (t % 64 == 0) checkpoint()
                var d = 0
                var lo = 255
                var hi = 0
                while (d < depth && luma(pixels[t, d]) <= threshold) {
                    val pixel = pixels[t, d]
                    val value = luma(pixel)
                    lo = minOf(lo, value)
                    hi = maxOf(hi, value)
                    if (chroma(pixel) >= if (options.protectColor) 24 else 42) color[t] = true
                    d++
                }
                if (d == 0) continue
                lengths[t] = d
                flat[t] = hi - lo <= if (options.protectStrokes) 45 else 55
                // Sample just past the dark run for a light transition. Deep runs without a
                // transition may be photographs or content crossing the search limit.
                val inner0 = pixels[t, minOf(d + stride - 1, probe - 1)]
                val inner1 = pixels[t, minOf(d + stride * 2 - 1, probe - 1)]
                unsupported[t] = luma(inner0) < maxOf(145, paper - 48) ||
                    luma(inner1) < maxOf(145, paper - 48)
            }
            sampleMemory()
            classifyBorderRays(lengths, flat, color, unsupported, options, shortSide)
        } else null
        val shadow = if (options.compensateShadow && depth >= 5) {
            val before = shadowProfiles(pixels, tangent, depth, paper)
            if (before.any { it != null } && source !== original) {
                val after = shadowProfiles(readStrip(source, side, tangent, probe), tangent, depth, targetPaper)
                ShadowProfiles(Array(before.size) { i -> after[i].takeIf { before[i] != null } }, tangent, depth)
            } else ShadowProfiles(before, tangent, depth)
        } else null
        val originalColor = if (source !== original && shadow?.windows?.any { it != null } == true) {
            val limit = if (options.protectColor) 24 else 42
            Array(depth) { d ->
                checkpoint()
                BooleanArray(tangent) { t -> chroma(pixels[t, d]) >= limit }
            }
        } else null
        return EdgeAnalysis(side, tangent, depth, rays, shadow, originalColor)
    }

    private fun estimatePaper(bitmap: Bitmap): Paper? {
        // Sampling the inner 76% excludes the full configurable edge band.
        val row = IntArray(width)
        val cells = Array(25) { IntArray(64) }
        for (j in 0 until 40) {
            checkpoint()
            val y = ((0.12 + (j + 0.5) * 0.76 / 40) * height).toInt()
            bitmap.getPixels(row, 0, width, 0, y, width, 1)
            for (i in 0 until 40) {
                val x = ((0.12 + (i + 0.5) * 0.76 / 40) * width).toInt()
                cells[j / 8 * 5 + i / 8][j % 8 * 8 + i % 8] = row[x]
            }
        }
        val valid = cells.mapNotNull { samples ->
            val levels = samples.map(::luma).sorted()
            val p80 = levels[51]
            if (p80 < 170) return@mapNotNull null
            val near = samples.filter { abs(luma(it) - p80) <= 16 && chroma(it) <= 32 }
            if (near.size < 32) null else Paper(p80, averageRgb(near))
        }.sortedBy { it.luma }
        if (valid.size < 19 || valid.last().luma - valid[valid.size / 5].luma > 47) return null
        return valid[valid.size / 2]
    }

    private fun readStrip(bitmap: Bitmap, side: Side, tangent: Int, depth: Int): Strip {
        val first = side.first(width, height, depth)
        val w = if (side.horizontal) tangent else depth
        val h = if (side.horizontal) depth else tangent
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, first.first, first.second, w, h)
        checkpoint()
        return Strip(side, pixels, tangent, depth)
    }

    /** Visit each pixel in the union of the four search bands exactly once. */
    private inline fun bands(sides: List<EdgeAnalysis>, visit: (Int, Int, Int) -> Unit) {
        val across = sides[Side.LEFT.ordinal].depth
        val down = sides[Side.TOP.ordinal].depth
        for (y in 0 until height) {
            checkpoint()
            if (y < down || y >= height - down) visit(y, 0, width)
            else if (across > 0) {
                visit(y, 0, across)
                visit(y, width - across, across)
            }
        }
    }

    private inline fun editBands(
        sides: List<EdgeAnalysis>,
        measure: Boolean,
        pixel: (Int, Int, Int) -> Int
    ) {
        val row = IntArray(width)
        bands(sides) { y, left, length ->
            val current = output ?: source
            current.getPixels(row, 0, length, left, y, length, 1)
            var changed = false
            for (i in 0 until length) {
                val value = pixel(left + i, y, row[i])
                if (value != row[i]) {
                    row[i] = value
                    changed = true
                }
            }
            if (changed) {
                val target = output ?: checkNotNull(source.copy(Bitmap.Config.ARGB_8888, true)).also {
                    output = it
                    if (measure) sampleMemory()
                }
                target.setPixels(row, 0, length, left, y, length, 1)
            }
        }
        sampleMemory()
    }

    private inline fun render(kind: BorderImage, sides: List<EdgeAnalysis>, crossinline value: (Int, Int) -> Int) =
        render(kind, sides, false) { x, y, _ -> value(x, y) }

    private inline fun render(
        kind: BorderImage, sides: List<EdgeAnalysis>, readSource: Boolean,
        crossinline value: (Int, Int, Int) -> Int
    ) {
        if (diagnostic == null) return
        val start = SystemClock.elapsedRealtime()
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(0xff000000.toInt())
            sampleMemory()
            val row = IntArray(width)
            bands(sides) { y, left, length ->
                if (readSource) source.getPixels(row, 0, length, left, y, length, 1)
                for (i in 0 until length) {
                    val level = value(left + i, y, row[i])
                    row[i] = 0xff000000.toInt() or (level * 0x010101)
                }
                bitmap.setPixels(row, 0, length, left, y, length, 1)
            }
            diagnosticsMs += elapsed(start)
            emit(kind, bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    private fun emit(kind: BorderImage, bitmap: Bitmap) {
        if (diagnostic == null) return
        checkpoint()
        val start = SystemClock.elapsedRealtime()
        diagnostic.invoke(kind, bitmap)
        sampleMemory()
        diagnosticsMs += elapsed(start)
        checkpoint()
    }

    private fun borderStatus(sides: List<EdgeAnalysis>, x: Int, y: Int): Int {
        var result = NONE
        for (edge in sides) {
            val rays = edge.rays ?: continue
            val d = edge.side.distance(x, y, width, height)
            if (d >= edge.depth) continue
            val t = if (edge.side.horizontal) x else y
            if (d < rays.depth[t]) {
                if (rays.veto[t]) return PROTECTED
                if (rays.accepted[t]) result = ACCEPTED
                else if (result == NONE) result = CANDIDATE
            }
        }
        if (result == CANDIDATE && cornerDepth(sides, x, y) > 0) return ACCEPTED
        return result
    }

    private fun cornerDepth(sides: List<EdgeAnalysis>, x: Int, y: Int): Int {
        val top = sides[Side.TOP.ordinal]
        val left = sides[Side.LEFT.ordinal]
        val vertical = if (x < left.depth) left else sides[Side.RIGHT.ordinal]
        val horizontal = if (y < top.depth) top else sides[Side.BOTTOM.ordinal]
        val hx = vertical.side.distance(x, y, width, height)
        val hy = horizontal.side.distance(x, y, width, height)
        if (hx >= vertical.depth || hy >= horizontal.depth) return 0
        val horizontalRays = horizontal.rays ?: return 0
        val verticalRays = vertical.rays ?: return 0
        if (hy >= horizontalRays.depth[x] || hx >= verticalRays.depth[y]) return 0
        // The intersection of two independently established border cores can have
        // no paper-facing step along either ray. Both edges must supply a nearby core.
        val a = if (vertical.side == Side.LEFT) horizontalRays.firstCore else horizontalRays.lastCore
        val b = if (horizontal.side == Side.TOP) verticalRays.firstCore else verticalRays.lastCore
        return minOf(a - hy, b - hx).coerceAtLeast(0)
    }

    private fun cleanedPixel(
        sides: List<EdgeAnalysis>, x: Int, y: Int, pixel: Int, status: Int, threshold: Int, paper: Int
    ): Int {
        if (status != ACCEPTED || chroma(pixel) >= if (options.protectColor) 24 else 42) return pixel
        if (luma(pixel) >= luma(paper)) return pixel
        // The penumbra of an antialiased edge tapers on nearly-threshold pixels only.
        // The dark core is fully replaced, including at a hard paper transition.
        var inward = 0
        for (edge in sides) {
            val rays = edge.rays ?: continue
            val t = if (edge.side.horizontal) x else y
            if (rays.accepted[t]) {
                inward = maxOf(inward, rays.depth[t] - edge.side.distance(x, y, width, height))
            }
        }
        val feather = smoothStep(maxOf(inward, cornerDepth(sides, x, y)).toDouble() / transition)
        val darkCore = smoothStep((threshold - luma(pixel)) / 24.0)
        return mixRgb(pixel, paper, maxOf(feather, darkCore))
    }

    private fun shadowBackground(sides: List<EdgeAnalysis>, x: Int, y: Int): Double {
        var darkest = Double.POSITIVE_INFINITY
        for (edge in sides) {
            val profile = edge.shadow ?: continue
            val d = edge.side.distance(x, y, width, height)
            if (d >= edge.depth) continue
            val t = if (edge.side.horizontal) x else y
            val model = profile.at(t, d) ?: continue
            darkest = minOf(darkest, model.local)
        }
        return if (darkest.isFinite()) darkest else 0.0
    }

    private fun shadowGain(sides: List<EdgeAnalysis>, x: Int, y: Int, pixel: Int): Double {
        if (borderStatus(sides, x, y) != NONE || chroma(pixel) >= if (options.protectColor) 24 else 42) return 1.0
        val level = luma(pixel)
        var gain = 1.0
        for (edge in sides) {
            val profile = edge.shadow ?: continue
            val d = edge.side.distance(x, y, width, height)
            if (d >= edge.depth) continue
            val t = if (edge.side.horizontal) x else y
            if (edge.originalColor?.get(d)?.get(t) == true) return 1.0
            val model = profile.at(t, d) ?: continue
            // Fade out ink, specular highlights and the innermost part of the search band.
            val ink = smoothStep((level / model.local - 0.65) / 0.30)
            val highlight = smoothStep((model.reference + 8 - level) / 18.0)
            val fade = smoothStep((edge.depth - d - 1.0) / maxOf(transition.toDouble(), edge.depth / 3.0))
            val full = (model.reference / model.local).coerceIn(1.0, MAX_GAIN)
            gain = maxOf(gain, 1.0 + (full - 1.0) * ink * highlight * fade * model.support)
        }
        return gain
    }

    private data class Paper(val luma: Int, val rgb: Int)

    private data class EdgeAnalysis(
        val side: Side, val tangent: Int, val depth: Int, val rays: BorderRays?, val shadow: ShadowProfiles?,
        val originalColor: Array<BooleanArray>?
    ) {
        fun report() = BorderSideReport(side.name.lowercase(java.util.Locale.ROOT), depth,
            rays?.depth?.count { it > 0 } ?: 0, rays?.accepted?.count { it } ?: 0,
            if (rays == null) 0 else rays.depth.indices.maxOf { if (rays.accepted[it]) rays.depth[it] else 0 },
            shadow?.windows?.count { it != null } ?: 0)
    }

    private enum class Side(val horizontal: Boolean, val reversed: Boolean) {
        TOP(true, false), BOTTOM(true, true), LEFT(false, false), RIGHT(false, true);

        fun distance(x: Int, y: Int, w: Int, h: Int) = when (this) {
            TOP -> y
            BOTTOM -> h - y - 1
            LEFT -> x
            RIGHT -> w - x - 1
        }

        fun first(w: Int, h: Int, depth: Int) =
            (if (this == RIGHT) w - depth else 0) to (if (this == BOTTOM) h - depth else 0)
    }

    private class Strip(val side: Side, val pixels: IntArray, val tangent: Int, val depth: Int) {
        operator fun get(t: Int, d: Int): Int {
            val n = if (side.reversed) depth - 1 - d else d
            return pixels[if (side.horizontal) n * tangent + t else t * depth + n]
        }
    }

    private data class ShadowSample(val local: Double, val reference: Double, val support: Double)

    private class ShadowProfiles(val windows: Array<IntArray?>, val length: Int, val depth: Int) {
        fun at(t: Int, d: Int): ShadowSample? {
            val tangent = ((t + 0.5) * windows.size / length - 0.5).coerceIn(0.0, windows.lastIndex.toDouble())
            val i = tangent.toInt()
            val frac = tangent - i
            val left = windows[i]
            val right = windows[minOf(windows.lastIndex, i + 1)]
            val values = left ?: right ?: return null
            val support = when {
                left == null -> smoothStep(frac)
                right == null -> smoothStep(1.0 - frac)
                else -> 1.0
            }
            if (support == 0.0) return null
            val step = d.toDouble() * SHADOW_STEPS / depth
            val k = step.toInt()
            val f = step - k
            fun local(profile: IntArray) = lerp(profile[k].toDouble(), profile[k + 1].toDouble(), f)
            val bg = if (left != null && right != null) lerp(local(left), local(right), frac) else local(values)
            val ref = if (left != null && right != null) lerp(left.last().toDouble(), right.last().toDouble(), frac)
                else values.last().toDouble()
            return ShadowSample(bg, ref, support)
        }
    }

    private fun shadowProfiles(pixels: Strip, length: Int, depth: Int, paper: Int): Array<IntArray?> {
        val count = (length / 32).coerceIn(1, 48)
        val histogram = IntArray(256)
        return Array(count) { window ->
            checkpoint()
            val a = window * length / count
            val b = (window + 1) * length / count
            val step = maxOf(1, (b - a) / 48)
            val levels = IntArray(SHADOW_STEPS + 1)
            var reliable = true
            for (k in levels.indices) {
                histogram.fill(0)
                val d = (k * depth.toDouble() / SHADOW_STEPS).roundToInt()
                var neutral = 0
                var total = 0
                for (t in a until b step step) {
                    val p = pixels[t, d]
                    if (chroma(p) <= 32) {
                        histogram[luma(p)]++
                        neutral++
                    }
                    total++
                }
                val p75 = quantile(histogram, neutral)
                val near = (maxOf(0, p75 - 15)..minOf(255, p75 + 15)).sumOf { histogram[it] }
                if (total < 8 || p75 < 105 || near * 10 < total * 6) {
                    reliable = false
                    break
                }
                levels[k] = p75
            }
            if (reliable && isSmoothShadow(levels, paper)) levels else null
        }
    }

    private fun quantile(histogram: IntArray, count: Int): Int {
        val target = (count * 3 + 3) / 4
        var accumulator = 0
        for (i in histogram.indices) {
            accumulator += histogram[i]
            if (accumulator >= target) return i
        }
        return 255
    }

    private companion object {
        const val NONE = 0
        const val CANDIDATE = 1
        const val ACCEPTED = 2
        const val PROTECTED = 3
        const val SHADOW_STEPS = 10
        const val MAX_GAIN = 1.40
    }
}

private fun elapsed(start: Long) = SystemClock.elapsedRealtime() - start
private fun luma(pixel: Int) = QualityAlgorithms.luma(pixel)
private fun chroma(pixel: Int): Int {
    val r = (pixel shr 16) and 255
    val g = (pixel shr 8) and 255
    val b = pixel and 255
    return maxOf(r, g, b) - minOf(r, g, b)
}
private fun rgb(r: Int, g: Int, b: Int) = 0xff000000.toInt() or (r shl 16) or (g shl 8) or b
private fun averageRgb(pixels: List<Int>): Int {
    fun channel(shift: Int) = (pixels.sumOf { (it shr shift) and 255 }.toDouble() / pixels.size).roundToInt()
    return rgb(channel(16), channel(8), channel(0))
}
private fun multiplyRgb(pixel: Int, gain: Double): Int {
    if (gain == 1.0) return pixel
    fun channel(shift: Int) = (((pixel shr shift) and 255) * gain).roundToInt().coerceAtMost(255)
    return rgb(channel(16), channel(8), channel(0))
}
private fun mixRgb(pixel: Int, paper: Int, fraction: Double): Int {
    fun channel(shift: Int) = lerp(((pixel shr shift) and 255).toDouble(), ((paper shr shift) and 255).toDouble(), fraction).roundToInt()
    return rgb(channel(16), channel(8), channel(0))
}
private fun lerp(a: Double, b: Double, t: Double) = a + (b - a) * t
private fun smoothStep(value: Double): Double {
    val t = value.coerceIn(0.0, 1.0)
    return t * t * (3 - 2 * t)
}

internal data class BorderRays(
    val depth: IntArray, val accepted: BooleanArray, val veto: BooleanArray,
    val firstCore: Int, val lastCore: Int
)

@OptIn(ExperimentalRestorationApi::class)
internal fun classifyBorderRays(
    depth: IntArray, flat: BooleanArray, color: BooleanArray, unsupported: BooleanArray,
    options: BorderCleanupOptions, shortSide: Int
): BorderRays {
    val accepted = BooleanArray(depth.size)
    val veto = BooleanArray(depth.size)
    val width = options.minimumBorderWidth(shortSide)
    val contact = maxOf(10, ceil(depth.size * options.strength.minimumContactFraction).toInt())
    val nearby = maxOf(2, (shortSide / 350.0).roundToInt())
    val buffer = if (options.protectStrokes) maxOf(1, nearby / 2) else 0
    var i = 0
    while (i < depth.size) {
        if (depth[i] == 0) {
            i++
            continue
        }
        // A run of adjacent edge seeds is a connected component in the edge projection.
        val start = i
        while (i < depth.size && depth[i] > 0) i++
        val end = i
        val solid = (start until end).count { depth[it] >= width && flat[it] && !unsupported[it] && !color[it] }
        if (end - start < contact || solid < contact * 3 / 4 || solid * 100 < (end - start) * 28) {
            // A long edge can reach the search limit at a corner. Only the portions
            // with their own traceable paper transition are eligible.
            for (t in start until end) veto[t] = color[t] || depth[t] < width
            continue
        }
        for (t in start until end) {
            val left = maxOf(start, t - nearby)
            val right = minOf(end - 1, t + nearby)
            val neighborDepth = maxOf(depth[left], depth[right])
            val abruptBranch = depth[t] - neighborDepth >= maxOf(2, nearby)
            val hard = color[t] || !flat[t] || abruptBranch
            if (hard) {
                for (n in maxOf(start, t - buffer)..minOf(end - 1, t + buffer)) veto[n] = true
            }
            accepted[t] = depth[t] >= width && !unsupported[t] && !hard
        }
        for (t in start until end) if (veto[t]) accepted[t] = false
    }
    fun cornerCore(reverse: Boolean): Int {
        val limit = minOf(depth.size, maxOf(contact, (shortSide * options.searchPercent / 50).roundToInt()))
        var consecutive = 0
        var minimum = Int.MAX_VALUE
        for (i in 0 until limit) {
            val t = if (reverse) depth.lastIndex - i else i
            if (!accepted[t]) {
                if (veto[t]) return 0
                consecutive = 0
                minimum = Int.MAX_VALUE
            } else {
                minimum = minOf(minimum, depth[t])
                if (++consecutive >= nearby * 2) return minimum
            }
        }
        return 0
    }
    return BorderRays(depth, accepted, veto, cornerCore(false), cornerCore(true))
}

internal fun isSmoothShadow(levels: IntArray, paper: Int): Boolean {
    val deficit = levels.last() - levels.first()
    if (deficit < 16 || levels.last() < maxOf(155, paper - 32)) return false
    var rises = 0
    var reversal = 0
    for (i in 1 until levels.size) {
        val delta = levels[i] - levels[i - 1]
        if (delta > maxOf(12, deficit * 38 / 100)) return false
        if (delta > 1) rises++
        if (delta < 0) reversal -= delta
    }
    return rises >= 3 && reversal <= 6
}
