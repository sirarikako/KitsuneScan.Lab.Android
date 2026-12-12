package com.kitsunescan.restoration

import kotlin.math.abs
import kotlin.math.roundToInt

internal object PaperEdgePixel {
    const val OUTSIDE = 1
    const val RESIDUAL = 2
    const val INK = 4
    const val NOISE = 8
    const val PAGE = 16
    const val CORNER_SUPPORT = 32
}

@ExperimentalRestorationApi
data class PaperBoundaryPolicy(
    val window: Int, val leading: Int, val paperRun: Int, val tolerance: Int,
    val support: Int, val contact: Int, val minimumFraction: Double,
    val minimumConfidence: Int, val bridge: Int, val residual: Int
) {
    companion object {
        fun of(short: Int, strength: BorderCleanupStrength): PaperBoundaryPolicy {
            val radius = (short * .011).roundToInt().coerceIn(9, 40)
            val leading = (short * .008).roundToInt().coerceIn(3, 22)
            val paperRun = (short / 700.0).roundToInt().coerceIn(4, 8)
            val tolerance = (radius * .25).roundToInt().coerceIn(3, 6)
            return when (strength) {
                BorderCleanupStrength.CONSERVATIVE ->
                    PaperBoundaryPolicy(radius, leading, paperRun, tolerance, 61, 57, .045, 78, 5, 2)
                BorderCleanupStrength.BALANCED ->
                    PaperBoundaryPolicy(radius, leading, paperRun, tolerance, 52, 35, .035, 69, 9, 4)
                BorderCleanupStrength.STRONG ->
                    PaperBoundaryPolicy(radius, leading, paperRun, tolerance, 48, 32, .028, 65, 12, 4)
            }
        }
    }
}

internal class PaperBoundary(
    val depth: Int, val observed: IntArray, val accepted: IntArray, val confidence: IntArray,
    private val pixels: ByteArray, val rejection: Map<String, Int>
) {
    val affectedDepth = pixels.indices.fold(0) { maximum, i ->
        if (pixels[i].toInt() != 0) maxOf(maximum, i % depth + 1) else maximum
    }

    fun pixel(t: Int, d: Int): Int = if (d in 0 until depth) pixels[t * depth + d].toInt() else 0
}

private data class PaperRay(
    val first: Int, val end: Int, val contrast: Int, val cast: Int,
    val peak: Boolean, val outerLuma: Int, val ink: Boolean, val sharp: Boolean
)

/**
 * Fits a paper-facing step on each normal. Tangential support can reject or cap a position;
 * it cannot invent a paper transition on an unobserved ray.
 */
@OptIn(ExperimentalRestorationApi::class)
internal fun detectPaperBoundary(
    length: Int, depth: Int, legacyDepth: Int, probeDepth: Int, shortSide: Int,
    rawPaper: BorderPaper, paper: BorderPaper, whiteOutput: Boolean, options: BorderCleanupOptions,
    raw: (Int, Int) -> Int, current: (Int, Int) -> Int, checkpoint: () -> Unit
): PaperBoundary {
    val policy = PaperBoundaryPolicy.of(shortSide, options.strength)
    val observations = arrayOfNulls<PaperRay>(length)
    val inwardInk = IntArray(length) { -1 }
    val confidence = IntArray(length)
    val accepted = IntArray(length)
    val observed = IntArray(length)
    val pixels = ByteArray(length * depth)
    val rejected = linkedMapOf<String, Int>()
    fun reject(reason: String) { rejected[reason] = (rejected[reason] ?: 0) + 1 }
    val paperRun = policy.paperRun
    val horizon = minOf(depth, policy.leading)
    val bright = if (whiteOutput) 248 else paper.luma - 9
    val dark = if (whiteOutput) 244 else paper.luma - 15
    val inner = IntArray(10)
    val scratch = IntArray(23)
    fun isPaper(pixel: Int): Boolean =
        luma(pixel) >= bright && if (whiteOutput) minimumChannel(pixel) >= 233
        else castDifference(pixel, paper.rgb) <= 15

    for (t in 0 until length) {
        if (t % 48 == 0) checkpoint()
        var initial = 0
        while (initial < horizon && luma(current(t, initial)) >= dark) initial++
        if (initial == horizon) continue
        val earlyWhite = initial >= paperRun && (0 until paperRun).all { isPaper(current(t, it)) }
        var run = 0
        // A single antialiased or textured pixel inside the transition may be bright.
        for (d in initial + 1 until probeDepth) {
            if (!isPaper(current(t, d))) {
                run = 0
                continue
            }
            run++
            if (run < paperRun) continue
            val end = d - paperRun + 1
            if (end > depth) break
            val nearEnd = minOf(end + paperRun + 2, probeDepth)
            for (i in end until nearEnd) inner[i - end] = raw(t, i)
            val rawInner = meanPixel(inner, nearEnd - end)
            if (castDifference(rawInner, rawPaper.rgb) > 36) {
                reject("paper_cast_mismatch")
                break
            }
            val recent = maxOf(initial, end - 5)
            val recentPixel = meanStrip(t, recent, end, raw)
            val outside = meanStrip(t, initial, end, raw)
            val outerTone = luma(outside)
            val contrast = luma(rawInner) - minOf(luma(recentPixel), outerTone)
            val color = maxOf(castDifference(rawInner, recentPixel), castDifference(rawInner, outside))
            val directStep = luma(rawInner) - luma(recentPixel)
            // The bright prefix alone looks like paper. Crossing it requires a stronger
            // transition; subsequent tangential contact still has to corroborate the ray.
            if ((contrast < 9 && color < 15) || (earlyWhite && contrast < 17 && color < 20) ||
                (end > legacyDepth && contrast < 14 && color < 18)) {
                reject("weak_original_transition")
                break
            }
            // A slow, nearly neutral rise belongs to the shadow estimator. A sharp
            // original step anywhere before the white run can still anchor several
            // layers of paper, and a coherent chromatic step can anchor wood grain.
            var sharp = directStep >= 15 || color >= 16
            var k = initial + 2
            while (!sharp && k + 2 <= end) {
                val a = meanStrip(t, k - 2, k, raw)
                val b = meanStrip(t, k, k + 2, raw)
                sharp = luma(b) - luma(a) >= 16 || castDifference(a, b) >= 18
                k++
            }
            if (sharp && color < 16 && gradualRise(t, initial, end, raw)) sharp = false
            if (!sharp) reject("gradual_light_transition")
            var ink = false
            for (k in initial until end) {
                if (distinctInk(raw(t, k), rawInner, options.protectColor)) {
                    ink = true
                    break
                }
            }
            observations[t] = PaperRay(initial, end, contrast, color, directStep >= 18 || color >= 22, outerTone, ink, sharp)
            observed[t] = end
            break
        }
        if (observations[t] == null && luma(current(t, initial)) < dark) reject("no_supported_paper_step")
    }

    val nearby = IntArray(2 * policy.window + 1)
    val positions = ArrayList<Int>()
    for (t in observations.indices) {
        if (t % 64 == 0) checkpoint()
        val ray = observations[t] ?: continue
        val start = maxOf(0, t - policy.window)
        val stop = minOf(length - 1, t + policy.window)
        var count = 0
        for (j in start..stop) observations[j]?.takeUnless { it.ink }?.let { nearby[count++] = it.end }
        if (count * 100 < (stop - start + 1) * policy.support || count < 4) {
            reject("weak_local_support")
            continue
        }
        java.util.Arrays.sort(nearby, 0, count)
        val center = nearby[count / 2]
        val difference = ray.end - center
        val flank = if (options.protectStrokes) 3 else 2
        val left = observations.getOrNull(t - flank)
        val right = observations.getOrNull(t + flank)
        if (left != null && right != null && abs(left.end - right.end) <= 2 &&
            ray.end > maxOf(left.end, right.end) + 2) {
            inwardInk[t] = maxOf(left.end, right.end)
            reject("local_ink_projection")
            continue
        }
        val terminal = t < policy.window || t >= length - policy.window
        // A paper step at a terminal corner can be one-sided and still match the neighboring wedge.
        val tolerance = policy.tolerance + if (terminal && ray.peak && ray.contrast >= 20) 2 else 0
        if (ray.ink || abs(difference) > tolerance) {
            reject(if (ray.ink) "chromatic_ink" else "inward_projection_or_unstable_width")
            continue
        }
        confidence[t] = (47 + minOf(20, ray.contrast / 3) + minOf(12, ray.cast / 3) +
            (if (ray.peak) 6 else 0) + count * 15 / (stop - start + 1) -
            2 * abs(difference) + if (ray.first <= 1) 8 else 0).coerceIn(1, 100)
        positions.add(t)
    }

    var start = 0
    while (start < positions.size) {
        checkpoint()
        var stop = start + 1
        while (stop < positions.size && positions[stop] - positions[stop - 1] <= policy.bridge + 1) stop++
        val track = positions.subList(start, stop)
        val rays = track.map { checkNotNull(observations[it]) }
        val widths = rays.map { it.end - it.first }.sorted()
        val low = widths[(widths.size - 1) / 10]
        val high = widths[(widths.size - 1) * 9 / 10]
        val strongCount = rays.count { it.sharp }
        val contact = rays.count { it.first <= 1 } * 100 / rays.size
        val cast = rays.map { it.cast }.sorted()[rays.size / 2]
        val contrast = rays.map { it.contrast }.sorted()[rays.size / 2]
        val substantial = widths[widths.size / 2] >= 6 && rays.count { it.outerLuma >= 105 } * 2 >= rays.size
        val solidPhysicalBand = low >= maxOf(7, (shortSide * .008).roundToInt()) &&
            contact >= 80 && contrast >= 35 && track.size * 5 >= length
        val shape = high - low >= 1 || (cast >= 17 && high >= 2) || substantial || solidPhysicalBand
        val required = maxOf(16, (length * policy.minimumFraction).roundToInt())
        val couldBeInk = cast < 13 && contrast >= 35 && track.size * 100 < length * 13 &&
            widths[widths.size / 2] < 13
        val reliable = !couldBeInk && strongCount * 2 >= rays.size && track.size >= required && track.size * 100 >= (track.last() - track.first() + 1) * policy.support &&
            (contact >= policy.contact || cast >= 17 && contrast >= 14) && shape
        for ((i, t) in track.withIndex()) {
            val ray = rays[i]
            if (!reliable || confidence[t] < policy.minimumConfidence) {
                reject(if (reliable) "low_confidence" else "weak_track_or_printed_rule")
                continue
            }
            if (!ray.sharp) {
                val radius = policy.window * 5
                val before = (i - 1 downTo maxOf(0, i - radius)).firstOrNull { rays[it].sharp }
                val after = (i + 1..minOf(rays.lastIndex, i + radius)).firstOrNull { rays[it].sharp }
                if (before == null || after == null || t - track[before] > radius || track[after] - t > radius ||
                    abs(ray.end - rays[before].end) > policy.tolerance * 2 ||
                    abs(ray.end - rays[after].end) > policy.tolerance * 2 ||
                    abs(ray.outerLuma - rays[before].outerLuma) > 26 ||
                    abs(ray.outerLuma - rays[after].outerLuma) > 26) {
                    reject("unanchored_soft_step")
                    continue
                }
            }
            accepted[t] = ray.end
        }
        start = stop
    }

    for (t in observations.indices) {
        if (t % 48 == 0) checkpoint()
        val ray = observations[t] ?: continue
        val end = accepted[t]
        if (end > 0) {
            val rawInner = raw(t, minOf(end + paperRun, probeDepth - 1))
            var residue = end
            if (whiteOutput && options.boundary.cleanupResidual && end - ray.first >= 4 &&
                end + paperRun * 2 < probeDepth &&
                (end until end + paperRun * 2).count { isPaper(current(t, it)) } >= paperRun * 2 - 1) {
                val limit = minOf(depth, end + policy.residual)
                while (residue < limit && luma(current(t, residue)) >= 243 &&
                    minimumChannel(current(t, residue)) >= 233 &&
                    castDifference(raw(t, residue), rawInner) <= 32 &&
                    luma(raw(t, residue)) >= luma(rawInner) - 34 &&
                    !distinctInk(raw(t, residue), rawInner, options.protectColor)) residue++
            }
            for (d in 0 until end) addPixel(pixels, t * depth + d, PaperEdgePixel.OUTSIDE)
            for (d in end until residue) addPixel(pixels, t * depth + d, PaperEdgePixel.RESIDUAL)
            // The next few pixels establish a hard fence even if a legacy ray extends inward.
            for (d in residue until minOf(depth, end + paperRun * 2)) {
                addPixel(pixels, t * depth + d, PaperEdgePixel.PAGE)
                if (distinctInk(raw(t, d), rawInner, options.protectColor)) {
                    for (x in maxOf(residue, d - 1)..minOf(depth - 1, d + 1)) {
                        addPixel(pixels, t * depth + x, PaperEdgePixel.INK)
                    }
                }
            }
        } else if (inwardInk[t] >= 0) {
            for (d in maxOf(0, inwardInk[t] - 1) until ray.end) {
                addPixel(pixels, t * depth + d, PaperEdgePixel.INK)
            }
        } else if (ray.ink) {
            val reference = raw(t, minOf(ray.end + paperRun, probeDepth - 1))
            // Protect actual ink and its immediate antialiasing halo, locally in both axes.
            for (d in ray.first until ray.end) {
                if (!distinctInk(raw(t, d), reference, options.protectColor)) continue
                for (y in maxOf(0, t - 1)..minOf(length - 1, t + 1))
                    for (x in maxOf(0, d - 1)..minOf(depth - 1, d + 1))
                        pixels[y * depth + x] = (pixels[y * depth + x].toInt() or PaperEdgePixel.INK).toByte()
            }
        }
        if (options.boundary.diagnoseNoise && end == 0 && ray.first <= 2 &&
            ray.end in 1..11 && ray.contrast >= 15) {
            for (d in ray.first until ray.end) {
                val i = t * depth + d
                if (luma(current(t, d)) < dark) pixels[i] = (pixels[i].toInt() or PaperEdgePixel.NOISE).toByte()
            }
        }
    }
    // A rejected ray can support a corner only inside its observed dark extent. The
    // caller additionally requires both independently traced sides at the corner.
    val cornerSpan = minOf(length / 2, policy.window * 2)
    for (t in 0 until length) {
        if (t in cornerSpan until length - cornerSpan || accepted[t] != 0) continue
        val nearStart = t < cornerSpan
        val near = if (nearStart) t until minOf(length, t + cornerSpan) else maxOf(0, t - cornerSpan)..t
        var count = 0
        for (p in near) {
            if (accepted[p] > 0 && count < scratch.size) scratch[count++] = accepted[p]
        }
        if (count < 4) continue
        java.util.Arrays.sort(scratch, 0, count)
        val limit = minOf(depth, scratch[count / 2])
        for (d in 0 until limit) {
            val value = current(t, d)
            if (luma(value) < dark && !distinctInk(raw(t, d), rawPaper.rgb, options.protectColor)) {
                val i = t * depth + d
                pixels[i] = (pixels[i].toInt() or PaperEdgePixel.CORNER_SUPPORT).toByte()
            }
        }
    }
    return PaperBoundary(depth, observed, accepted, confidence, pixels, rejected)
}

/** Keep a short, smooth brightness ramp on the shadow path even when its slope is steep. */
private inline fun gradualRise(t: Int, start: Int, end: Int, pixel: (Int, Int) -> Int): Boolean {
    val initial = luma(pixel(t, start))
    val deficit = luma(pixel(t, end)) - initial
    if (deficit < 16) return false
    var prior = initial
    var largestStep = 0
    var reversal = 0
    var rises = 0
    for (d in start + 1..end) {
        val level = luma(pixel(t, d))
        val delta = level - prior
        largestStep = maxOf(largestStep, delta)
        if (delta > 2) rises++
        if (delta < 0) reversal -= delta
        prior = level
    }
    return rises >= 3 && reversal <= maxOf(5, deficit / 10) && largestStep <= maxOf(12, deficit * 38 / 100)
}

private fun minimumChannel(pixel: Int) = minOf(pixel shr 16 and 255, pixel shr 8 and 255, pixel and 255)

private fun distinctInk(pixel: Int, reference: Int, protectColor: Boolean): Boolean {
    val rg = (pixel shr 16 and 255) - (pixel shr 8 and 255)
    val gb = (pixel shr 8 and 255) - (pixel and 255)
    val paperRg = (reference shr 16 and 255) - (reference shr 8 and 255)
    val paperGb = (reference shr 8 and 255) - (reference and 255)
    val threshold = if (protectColor) 23 else 31
    val redOpponent = rg - gb - (paperRg - paperGb)
    return (rg >= threshold && redOpponent >= threshold + 11 && rg >= gb + 14) ||
        (-gb >= threshold && -gb - rg > threshold && paperGb - gb > threshold)
}

private inline fun meanStrip(t: Int, start: Int, end: Int, pixel: (Int, Int) -> Int): Int {
    var r = 0
    var g = 0
    var b = 0
    for (d in start until end) {
        val value = pixel(t, d)
        r += value shr 16 and 255
        g += value shr 8 and 255
        b += value and 255
    }
    val count = end - start
    return rgb(r / count, g / count, b / count)
}

private fun meanPixel(values: IntArray, size: Int) = meanStrip(0, 0, size) { _, i -> values[i] }

private fun addPixel(pixels: ByteArray, i: Int, flag: Int) {
    pixels[i] = (pixels[i].toInt() or flag).toByte()
}
