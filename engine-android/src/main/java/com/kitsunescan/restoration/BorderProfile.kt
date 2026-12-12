package com.kitsunescan.restoration

import kotlin.math.abs
import kotlin.math.ceil

internal enum class ProfileRejection {
    WEAK_TRANSITION, LOW_CONTRAST, COLORED_CONTENT, TEXTURE_OR_BRANCH, INSUFFICIENT_SUPPORT, LOW_CONFIDENCE
}

internal data class ProfileRay(
    val start: Int,
    val end: Int,
    val rawLevel: Int,
    val level: Int,
    val color: Int,
    val contrast: Int,
    val exterior: Boolean,
    val brown: Boolean,
    val rejection: ProfileRejection? = null,
    val confidence: Int = 0,
    val accepted: Boolean = false
) {
    val width get() = end - start
    fun contains(d: Int) = d in start until end
}

@OptIn(ExperimentalRestorationApi::class)
internal fun traceBorderProfile(
    length: Int, depth: Int, probe: Int, minimumSolidWidth: Int, rawPaper: BorderPaper, paper: BorderPaper,
    options: BorderCleanupOptions, rawAt: (Int, Int) -> Int, at: (Int, Int) -> Int,
    checkpoint: () -> Unit
): Array<ProfileRay?> {
    val profile = options.profile
    val policy = profile.effective(options.strength)
    val cutoff = profile.darkCutoff(options, paper.luma)
    val colorLimit = if (options.protectColor) 24 else 42
    val rays = arrayOfNulls<ProfileRay>(length)
    for (t in 0 until length) {
        if (t % 64 == 0) checkpoint()
        var d = 0
        while (d < depth && d <= profile.maxInset && luma(at(t, d)) > cutoff) d++
        if (d >= depth || d > profile.maxInset) continue
        val start = d
        var high = 0
        var low = 255
        var rawSum = 0
        var sum = 0
        var brown = false
        var ink = false
        val representative = rawAt(t, start)
        while (d < depth && luma(at(t, d)) <= cutoff) {
            val before = rawAt(t, d)
            val current = at(t, d)
            val level = luma(current)
            high = maxOf(high, level)
            low = minOf(low, level)
            rawSum += luma(before)
            sum += level
            if (chroma(before) >= colorLimit || chroma(current) >= colorLimit) {
                if (isWarmExterior(before) && (chroma(current) < colorLimit || isWarmExterior(current))) brown = true
                else ink = true
            }
            d++
        }
        val width = d - start
        val rawLevel = rawSum / width
        val level = sum / width
        val rawInner = rawAt(t, minOf(d, probe - 1))
        val inner = at(t, minOf(d, probe - 1))
        val rawLevelDiff = luma(rawInner) - rawLevel
        val normalContrast = luma(inner) - level
        // Compare raw and enhanced on the same ray. A white pixel between strokes is
        // insufficient: the inward samples must continue on the same paper surface.
        var paperHits = 0
        for (k in d until minOf(probe, d + 4)) {
            val raw = rawAt(t, k)
            val pixel = at(t, k)
            if (luma(pixel) >= paper.luma - 33 && castDifference(pixel, paper.rgb) <= 27 &&
                luma(raw) >= rawPaper.luma - 46 && castDifference(raw, rawPaper.rgb) <= 30) paperHits++
        }
        val exterior = start == 0 || (0 until start).any { k ->
            val p = rawAt(t, k)
            luma(p) < luma(rawInner) - 13 || castDifference(p, rawInner) > 17
        }
        val reason = when {
            ink -> ProfileRejection.COLORED_CONTENT
            high - low > if (options.protectStrokes) 43 else 55 -> ProfileRejection.TEXTURE_OR_BRANCH
            d >= probe || paperHits < 3 || luma(inner) < paper.luma - 36 -> ProfileRejection.WEAK_TRANSITION
            rawLevelDiff < 21 || normalContrast < policy.paperGap -> ProfileRejection.LOW_CONTRAST
            else -> null
        }
        rays[t] = ProfileRay(start, d, rawLevel, level, representative, normalContrast, exterior, brown, reason)
    }
    return linkProfileRays(rays, minimumSolidWidth, options, policy, checkpoint)
}

@OptIn(ExperimentalRestorationApi::class)
private fun linkProfileRays(
    rays: Array<ProfileRay?>, minimumSolidWidth: Int, options: BorderCleanupOptions, policy: BorderProfilePolicy, checkpoint: () -> Unit
): Array<ProfileRay?> {
    val settings = options.profile
    val result = rays.copyOf()
    val minimum = maxOf(12, ceil(rays.size * policy.lengthFraction).toInt())
    // Keep failed rays as evidence for attached strokes, but link only rays with a valid paper step.
    val valid = rays.indices.filter { rays[it]?.let { r -> r.rejection == null } == true }
    var first = 0
    while (first < valid.size) {
        checkpoint()
        var end = first + 1
        while (end < valid.size) {
            val a = valid[end - 1]
            val b = valid[end]
            val left = checkNotNull(rays[a])
            val right = checkNotNull(rays[b])
            if (b - a > settings.maxGap + 1 || abs(left.end - right.end) > maxOf(2, minOf(8, b - a + 2)) ||
                abs(left.rawLevel - right.rawLevel) > 32 || castDifference(left.color, right.color) > 29) break
            end++
        }
        val positions = valid.subList(first, end)
        val extent = positions.last() - positions.first() + 1
        val group = positions.map { checkNotNull(rays[it]) }
        val directCount = group.count { it.start == 0 }
        val exteriorCount = group.count { it.exterior }
        val brownCount = group.count { it.brown }
        val minimumWidth = group.minOf { it.width }
        val maximumWidth = group.maxOf { it.width }
        val varied = maximumWidth - minimumWidth >= 2 &&
            group.count { it.width > minimumWidth } >= maxOf(4, minimum / 3) &&
            group.count { it.width < maximumWidth } >= maxOf(4, minimum / 3)
        val substantial = group.count { it.width >= minimumSolidWidth } >= maxOf(4, minimum / 3)
        val outsideInset = group.count { it.start > 0 && it.exterior } >= maxOf(6, minimum / 2)
        val physicalShape = varied || substantial || outsideInset
        val supported = group.size >= minimum && group.size * 100 >= extent * 63 &&
            (directCount > 0 || outsideInset) && physicalShape
        for ((index, t) in positions.withIndex()) {
            if (index % 64 == 0) checkpoint()
            val ray = group[index]
            val radius = settings.smoothingRadius
            val older = group[(index - radius).coerceAtLeast(0)]
            val newer = group[(index + radius).coerceAtMost(group.lastIndex)]
            val expected = if (older === newer) ray.end else (older.end + newer.end + 1) / 2
            val localBranch = ray.end > maxOf(older.end, newer.end) + 2 || ray.end - expected > 3
            val nearbyExterior = ray.exterior || (maxOf(0, index - radius * 2)..minOf(group.lastIndex, index + radius * 2))
                .any { j -> group[j].exterior && abs(positions[j] - t) <= radius * 3 }
            val reliableBrown = !ray.brown || (exteriorCount * 100 >= group.size * 80 &&
                brownCount * 100 >= group.size * 85 && (substantial || outsideInset))
            val nearInk = if (options.protectStrokes) (maxOf(0, t - 1)..minOf(rays.lastIndex, t + 1)).any { k ->
                val adjacent = rays[k]
                adjacent?.rejection == ProfileRejection.COLORED_CONTENT ||
                    (adjacent?.rejection == ProfileRejection.WEAK_TRANSITION && adjacent.end > ray.end + 2)
            } else false
            val confidence = (52 + minOf(20, ray.contrast / 5) +
                (if (physicalShape) 12 else 0) + (if (nearbyExterior) 9 else 0) +
                minOf(7, 7 * group.size / maxOf(1, 2 * minimum)) - minOf(12, abs(ray.end - expected) * 2))
                .coerceIn(0, 100)
            val rejection = when {
                localBranch || nearInk -> ProfileRejection.TEXTURE_OR_BRANCH
                !reliableBrown -> ProfileRejection.COLORED_CONTENT
                !supported || !nearbyExterior -> ProfileRejection.INSUFFICIENT_SUPPORT
                confidence < policy.confidence -> ProfileRejection.LOW_CONFIDENCE
                else -> null
            }
            result[t] = ray.copy(rejection = rejection, confidence = confidence, accepted = rejection == null)
        }
        first = end
    }
    return result
}

internal fun isWarmExterior(pixel: Int): Boolean {
    val r = pixel shr 16 and 255
    val g = pixel shr 8 and 255
    val b = pixel and 255
    return r - g in 6..36 && g - b in 5..34 && r - b <= 65
}
