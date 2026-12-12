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
    PAPER_BOUNDARY("paper_boundary_overlay.png", "base_dynamic_paper_boundary_green_yellow_red_cyan"),
    PAPER_CONFIDENCE("paper_boundary_confidence.png", "base_dynamic_boundary_confidence_scaled_to_255"),
    EXTERIOR("exterior_background_mask.png", "base_confirmed_exterior_before_replacement"),
    CONTENT_PROTECTION("content_protection_mask.png", "base_dynamic_ink_and_paper_safety_veto"),
    RESIDUAL("edge_residual_cleanup_mask.png", "base_changes_from_light_residual_cleanup"),
    NOISE_CANDIDATE("edge_noise_candidate_mask.png", "base_experimental_noise_candidates"),
    NOISE_REMOVED("edge_noise_removed_mask.png", "base_experimental_noise_changes"),
    BEFORE("enhanced_before_border_cleanup.png", "base_before_edge_shadow_and_border_cleanup"),
    CANDIDATE("border_candidate_mask.png", "base_union_of_connected_and_profile_candidates"),
    CONNECTED("border_connected_candidate_mask.png", "base_connected_candidates"),
    PROFILE("border_profile_candidate_mask.png", "base_profile_candidates"),
    PROFILE_OVERLAY("border_profile_overlay.png", "base_transparent_profile_outline_green_accepted_amber_rejected"),
    PROFILE_CONFIDENCE("border_profile_confidence.png", "base_profile_confidence_0_to_100_scaled_to_255"),
    REJECTED("border_rejected_mask.png", "base_candidates_rejected_by_evidence_or_protection"),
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
    val shadowWindows: Int,
    val profileLength: Int = 0,
    val acceptedProfileLength: Int = 0,
    val minimumProfileWidth: Int? = null,
    val maximumProfileWidth: Int? = null,
    val meanProfileWidth: Double? = null,
    val profileRejections: Map<String, Int> = emptyMap(),
    val connectedRejections: Map<String, Int> = emptyMap(),
    val meanOriginalProfileLuma: Double? = null,
    val meanCurrentProfileLuma: Double? = null,
    val boundarySearchDepth: Int? = null,
    val boundaryLength: Int = 0,
    val minimumBoundaryWidth: Int? = null,
    val maximumBoundaryWidth: Int? = null,
    val meanBoundaryWidth: Double? = null,
    val boundaryRejections: Map<String, Int> = emptyMap()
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
    val sampledNativeBytes: Long,
    val originalPaper: BorderPaperReport? = null,
    val enhancedPaper: BorderPaperReport? = null,
    val pairedPaperCoverage: Double? = null,
    val borderPaperSource: String? = null,
    val connectedCandidates: Int = 0,
    val profileCandidates: Int = 0,
    val connectedRemoved: Int = 0,
    val profileRemoved: Int = 0,
    val rejected: Int = 0,
    val paperAnalysisMs: Long? = null,
    val edgeAnalysisMs: Long? = null,
    val profileDarkThreshold: Int? = null,
    val exteriorPixels: Int = 0,
    val exteriorRemoved: Int = 0,
    val residualRemoved: Int = 0,
    val contentProtected: Int = 0,
    val noiseCandidates: Int = 0,
    val boundaryMs: Long? = null,
    val shadowPaperSource: String? = null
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
): BorderCleanupResult = cleanDocumentEdgesWithRasters(original, source, options, cancelled, progress, null, diagnostic)

/** Delivers immutable sparse masks for deferred export. The RGB callback borrows the image. */
@ExperimentalRestorationApi
fun cleanDocumentEdgesWithRasters(
    original: Bitmap,
    source: Bitmap,
    options: BorderCleanupOptions,
    cancelled: () -> Boolean,
    progress: (String) -> Unit,
    raster: ((BorderImage, BorderDiagnosticRaster) -> Unit)?,
    diagnostic: ((BorderImage, Bitmap) -> Unit)?
): BorderCleanupResult = DocumentBorderCleanup(original, source, options, cancelled, progress, raster, diagnostic).run()

@OptIn(ExperimentalRestorationApi::class)
private class DocumentBorderCleanup(
    private val original: Bitmap,
    private val source: Bitmap,
    private val options: BorderCleanupOptions,
    private val cancelled: () -> Boolean,
    private val progress: (String) -> Unit,
    private val raster: ((BorderImage, BorderDiagnosticRaster) -> Unit)?,
    private val diagnostic: ((BorderImage, Bitmap) -> Unit)?
) {
    private val width = original.width
    private val height = original.height
    private val shortSide = minOf(width, height)
    private val transition = options.transitionWidth(shortSide)
    private var nativeBytes = 0L
    private var diagnosticsMs = 0L
    private var output: Bitmap? = null
    private var boundaryMs = 0L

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
        val originalPaper = BorderPaperSamples.read(original, ::checkpoint)
        val enhancedPaper = if (source === original) originalPaper else BorderPaperSamples.read(source, ::checkpoint)
        val pairedCoverage = if (source !== original && enhancedPaper.whitePaper != null)
            originalPaper.pairedCoverage(enhancedPaper) else null
        val legacyPaper = originalPaper.neutralPaper
        val targetNeutral = enhancedPaper.neutralPaper
        val pairedPaper = originalPaper.coherentPaper.takeIf { pairedCoverage != null && pairedCoverage >= 0.76 }
        val rawBorder = legacyPaper ?: pairedPaper
        val borderPaper = if (legacyPaper != null) targetNeutral else enhancedPaper.whitePaper
        val canRemove = options.removeBorder && rawBorder != null && borderPaper != null
        val canTrace = rawBorder != null && borderPaper != null &&
            ((canRemove && options.boundary.enabled) || options.boundary.diagnoseNoise)
        val activeBoundary = canRemove && options.boundary.enabled
        val whiteOutput = source !== original && enhancedPaper.whitePaper != null
        val shadowPaper = legacyPaper ?: pairedPaper.takeIf { options.boundary.enabled }
        val canShadow = options.compensateShadow && shadowPaper != null && targetNeutral != null
        val threshold = minOf(options.darkThreshold, (rawBorder?.luma ?: 255) - options.strength.minimumPaperGap)
        val paperMs = elapsed(start)
        val edgeStart = SystemClock.elapsedRealtime()
        val sides = if (canRemove || canShadow || canTrace) Side.entries.map { side ->
            val tangent = if (side.horizontal) width else height
            val depth = minOf(options.searchDepth(if (side.horizontal) height else width), shortSide / 3)
            analyzeSide(side, tangent, depth, threshold, rawBorder, borderPaper, canRemove,
                shadowPaper.takeIf { canShadow }, targetNeutral.takeIf { canShadow },
                canTrace, whiteOutput)
        } else emptyList()
        val edgeMs = elapsed(edgeStart)
        val analysisMs = elapsed(start)
        var candidates = 0
        var protected = 0
        var rejected = 0
        var connectedCandidates = 0
        var profileCandidates = 0
        var connectedRemoved = 0
        var profileRemoved = 0
        var exteriorPixels = 0
        var exteriorRemoved = 0
        var residualRemoved = 0
        var contentProtected = 0
        var noiseCandidates = 0
        var shadows = 0
        var removed = 0
        var shadowMs: Long? = null
        var cleanupMs: Long? = null
        val hasCandidate = sides.any { it.rays?.depth?.any { n -> n > 0 } == true ||
            it.profile?.any { p -> p != null } == true ||
            it.boundary?.observed?.any { n -> n > 0 } == true }
        val captureMasks = canRemove && (raster != null || diagnostic != null)
        val masks = if (captureMasks) newBandPixels(sides) else null
        val boundaryMasks = if (canTrace && (raster != null || diagnostic != null)) newBandPixels(sides) else null
        val hasShadow = sides.any { it.shadow?.windows?.any { window -> window != null } == true }
        try {
            if (hasCandidate || hasShadow) emit(BorderImage.BEFORE, source)
            if (hasShadow) {
                progress("正在补偿边缘阴影…")
                val startShadow = SystemClock.elapsedRealtime()
                editBands(sides, diagnostic != null, includeBoundary = false) { x, y, pixel ->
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
                    var flags = borderStatus(sides, x, y)
                    val dynamic = paperStatus(sides, x, y)
                    val exterior = dynamic and PAPER_OUTSIDE != 0
                    val residual = dynamic and PAPER_RESIDUAL != 0
                    val protect = activeBoundary && (dynamic and PAPER_INK != 0 ||
                        (dynamic and PAPER_PAGE != 0 && flags and ACCEPTED != 0 && !exterior && !residual))
                    val owned = activeBoundary && (exterior || residual) && !protect
                    val legacyCandidate = flags and (CONNECTED or PROFILE) != 0
                    if (dynamic and PAPER_NOISE != 0) noiseCandidates++
                    if (protect) contentProtected++
                    if (owned && exterior) exteriorPixels++
                    if (legacyCandidate) {
                        candidates++
                        if (flags and CONNECTED != 0) connectedCandidates++
                        if (flags and PROFILE != 0) profileCandidates++
                        if (!owned && flags and ACCEPTED != 0 && chroma(pixel) >= (if (options.protectColor) 24 else 42) &&
                            !(flags and PROFILE_ACCEPTED != 0 && flags and CONNECTED_ACCEPTED == 0 && isWarmExterior(pixel)))
                            flags = flags or PROTECTED
                        if (protect) flags = flags or PROTECTED
                        if (owned) flags = flags and PROTECTED.inv()
                        if (flags and PROTECTED != 0) protected++
                    }
                    var extra = if (protect) PAPER_INK else 0
                    if (dynamic and PAPER_NOISE != 0) extra = extra or PAPER_NOISE
                    if (owned && exterior) extra = extra or PAPER_OUTSIDE
                    val adjusted = when {
                        owned -> if (whiteOutput) -1 else checkNotNull(borderPaper).rgb
                        protect || !legacyCandidate -> pixel
                        else -> cleanedPixel(sides, x, y, pixel, flags, threshold, checkNotNull(borderPaper).rgb)
                    }
                    if (adjusted != pixel) {
                        flags = flags or REMOVED
                        removed++
                        when {
                            owned && exterior -> exteriorRemoved++
                            owned && residual -> {
                                residualRemoved++
                                extra = extra or PAPER_RESIDUAL
                            }
                            flags and CONNECTED_ACCEPTED != 0 -> connectedRemoved++
                            else -> profileRemoved++
                        }
                    }
                    if (legacyCandidate && !owned && (flags and ACCEPTED == 0 || flags and PROTECTED != 0)) {
                        flags = flags or REJECTED
                        rejected++
                    }
                    if (flags != 0) masks?.set(x, y, flags)
                    if (extra != 0) boundaryMasks?.set(x, y, extra)
                    adjusted
                }
                cleanupMs = elapsed(startCleanup)
            }
            if (masks != null) {
                emitMask(BorderImage.CANDIDATE, masks, CONNECTED or PROFILE)
                emitMask(BorderImage.PROTECTED, masks, PROTECTED)
                emitMask(BorderImage.REMOVED, masks, REMOVED)
                if (options.profile.enabled) {
                    emitMask(BorderImage.CONNECTED, masks, CONNECTED)
                    emitMask(BorderImage.PROFILE, masks, PROFILE)
                    emitMask(BorderImage.REJECTED, masks, REJECTED)
                    if (profileCandidates > 0) emitProfiles(sides)
                }
            }
            if (boundaryMasks != null) {
                if (canRemove && options.boundary.enabled) {
                    emitMask(BorderImage.EXTERIOR, boundaryMasks, PAPER_OUTSIDE)
                    emitMask(BorderImage.CONTENT_PROTECTION, boundaryMasks, PAPER_INK)
                    if (options.boundary.cleanupResidual && whiteOutput) emitMask(BorderImage.RESIDUAL, boundaryMasks, PAPER_RESIDUAL)
                    emitBoundary(sides, boundaryMasks)
                }
                if (options.boundary.diagnoseNoise) {
                    emitMask(BorderImage.NOISE_CANDIDATE, boundaryMasks, PAPER_NOISE)
                    emitMask(BorderImage.NOISE_REMOVED, boundaryMasks, 0)
                }
            }
            if (hasCandidate || hasShadow) emit(BorderImage.AFTER, output ?: source)
            checkpoint()
            return BorderCleanupResult(output ?: source, BorderCleanupReport(rawBorder?.luma,
                threshold.takeIf { canRemove }, transition, candidates, removed, protected, shadows,
                sides.map { it.report() },
                when {
                    !options.removeBorder -> "disabled"
                    rawBorder == null -> "unreliable_light_paper"
                    borderPaper == null -> "unreliable_enhanced_paper"
                    candidates == 0 && exteriorPixels == 0 -> "no_border_candidates"
                    removed == 0 -> "no_safe_border_change"
                    else -> null
                },
                when {
                    !options.compensateShadow -> "disabled"
                    shadowPaper == null -> "unreliable_original_shadow_paper"
                    targetNeutral == null -> "unreliable_enhanced_shadow_paper"
                    shadows == 0 -> "no_reliable_shadow_gain"
                    else -> null
                },
                analysisMs, shadowMs, cleanupMs, diagnosticsMs, nativeBytes,
                originalPaper.report(), enhancedPaper.report(), pairedCoverage,
                if (!canRemove) null else if (legacyPaper != null) "neutral_light" else "paired_enhanced_white",
                connectedCandidates, profileCandidates, connectedRemoved, profileRemoved, rejected, paperMs, edgeMs,
                borderPaper?.takeIf { canRemove && options.profile.enabled }
                    ?.let { options.profile.darkCutoff(options, it.luma) },
                exteriorPixels, exteriorRemoved, residualRemoved, contentProtected, noiseCandidates,
                boundaryMs.takeIf { canTrace },
                if (!canShadow) null else if (legacyPaper != null) "neutral_light" else "paired_enhanced_white"))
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
        side: Side, tangent: Int, depth: Int, threshold: Int,
        rawBorder: BorderPaper?, borderPaper: BorderPaper?, canRemove: Boolean,
        shadowPaper: BorderPaper?, shadowTarget: BorderPaper?, canTrace: Boolean, whiteOutput: Boolean
    ): EdgeAnalysis {
        checkpoint()
        val normal = if (side.horizontal) height else width
        val boundaryDepth = if (canTrace) options.boundary.depth(normal, shortSide) else 0
        val workDepth = maxOf(depth, boundaryDepth)
        if (workDepth == 0) return EdgeAnalysis(side, depth, null, null, null, null, null)
        val legacyProbe = minOf(normal, depth + maxOf(4, depth / 3, transition))
        val probe = if (canTrace) maxOf(legacyProbe, minOf(normal, boundaryDepth + 18)) else legacyProbe
        val pixels = readStrip(original, side, tangent, probe)
        val rays = if (canRemove && options.boundary.connected) {
            val paper = checkNotNull(rawBorder).luma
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
                val inner0 = pixels[t, minOf(d + stride - 1, legacyProbe - 1)]
                val inner1 = pixels[t, minOf(d + stride * 2 - 1, legacyProbe - 1)]
                unsupported[t] = luma(inner0) < maxOf(145, paper - 48) ||
                    luma(inner1) < maxOf(145, paper - 48)
            }
            sampleMemory()
            classifyBorderRays(lengths, flat, color, unsupported, options, shortSide)
        } else null
        val enhanced by lazy(LazyThreadSafetyMode.NONE) {
            if (source === original) pixels else readStrip(source, side, tangent, probe)
        }
        val boundary = if (boundaryDepth > 0) {
            val started = SystemClock.elapsedRealtime()
            detectPaperBoundary(tangent, boundaryDepth, depth, probe, shortSide, checkNotNull(rawBorder),
                checkNotNull(borderPaper), whiteOutput, options, pixels::get, enhanced::get, ::checkpoint).also {
                boundaryMs += elapsed(started)
            }
        } else null
        val profile = if (canRemove && options.profile.enabled && depth > 0)
            traceBorderProfile(tangent, depth, legacyProbe, maxOf(5, options.minimumBorderWidth(shortSide)),
                checkNotNull(rawBorder), checkNotNull(borderPaper),
                options, pixels::get, enhanced::get, ::checkpoint) else null
        val shadow = if (shadowPaper != null && shadowTarget != null && depth >= 5) {
            val before = shadowProfiles(pixels, tangent, depth, shadowPaper)
            if (before.any { it != null } && source !== original) {
                val after = shadowProfiles(enhanced, tangent, depth, shadowTarget)
                ShadowProfiles(Array(before.size) { i -> after[i].takeIf { before[i] != null } }, tangent, depth)
            } else ShadowProfiles(before, tangent, depth)
        } else null
        val originalColor = if (source !== original && shadow?.windows?.any { it != null } == true) {
            val limit = if (options.protectColor) 24 else 42
            Array(depth) { d ->
                checkpoint()
                BooleanArray(tangent) { t ->
                    if (options.boundary.enabled) castDifference(pixels[t, d], checkNotNull(shadowPaper).rgb) >= limit
                    else chroma(pixels[t, d]) >= limit
                }
            }
        } else null
        return EdgeAnalysis(side, depth, rays, profile, shadow, originalColor, boundary)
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
    private inline fun bands(sides: List<EdgeAnalysis>, includeBoundary: Boolean, visit: (Int, Int, Int) -> Unit) {
        val across = maxOf(sides[Side.LEFT.ordinal].activeDepth(includeBoundary), sides[Side.RIGHT.ordinal].activeDepth(includeBoundary))
        val down = maxOf(sides[Side.TOP.ordinal].activeDepth(includeBoundary), sides[Side.BOTTOM.ordinal].activeDepth(includeBoundary))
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
        includeBoundary: Boolean = true,
        pixel: (Int, Int, Int) -> Int
    ) {
        val row = IntArray(width)
        bands(sides, includeBoundary) { y, left, length ->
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
        if (diagnostic == null && raster == null) return
        val start = SystemClock.elapsedRealtime()
        val map = newBandPixels(sides)
        val row = IntArray(width)
        bands(sides, includeBoundary = false) { y, left, length ->
            if (readSource) source.getPixels(row, 0, length, left, y, length, 1)
            for (i in 0 until length) map[left + i, y] = value(left + i, y, row[i])
        }
        diagnosticsMs += elapsed(start)
        emitRaster(kind, map.raster(::borderGray))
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

    private fun newBandPixels(sides: List<EdgeAnalysis>) =
        BorderBandPixels(width, height, sides[Side.LEFT.ordinal].workDepth, sides[Side.TOP.ordinal].workDepth)

    private fun emitMask(kind: BorderImage, map: BorderBandPixels, flag: Int) =
        emitRaster(kind, map.raster { bits -> borderGray(if (bits and flag != 0) 255 else 0) })

    private fun emitRaster(kind: BorderImage, image: BorderDiagnosticRaster) {
        checkpoint()
        if (raster != null) {
            val start = SystemClock.elapsedRealtime()
            raster.invoke(kind, image)
            diagnosticsMs += elapsed(start)
        } else if (diagnostic != null) {
            val start = SystemClock.elapsedRealtime()
            val bitmap = image.bitmap(cancelled = cancelled)
            diagnosticsMs += elapsed(start)
            try { emit(kind, bitmap) } finally { bitmap.recycle() }
        }
        checkpoint()
    }

    private fun emitProfiles(sides: List<EdgeAnalysis>) {
        val start = SystemClock.elapsedRealtime()
        val outline = newBandPixels(sides)
        val confidence = newBandPixels(sides)
        for (edge in sides) {
            val rays = edge.profile ?: continue
            for ((t, ray) in rays.withIndex()) {
                if (t % 64 == 0) checkpoint()
                if (ray == null) continue
                val d = ray.end - 1
                val x = when (edge.side) {
                    Side.LEFT -> d
                    Side.RIGHT -> width - 1 - d
                    else -> t
                }
                val y = when (edge.side) {
                    Side.TOP -> d
                    Side.BOTTOM -> height - 1 - d
                    else -> t
                }
                outline[x, y] = if (ray.accepted) 2 else 1
                confidence[x, y] = (ray.confidence * 255 / 100)
            }
        }
        diagnosticsMs += elapsed(start)
        emitRaster(BorderImage.PROFILE_OVERLAY, outline.raster {
            when (it) {
                1 -> 0xffffa522.toInt()
                2 -> 0xff28dd65.toInt()
                else -> 0
            }
        })
        emitRaster(BorderImage.PROFILE_CONFIDENCE, confidence.raster(::borderGray))
    }

    private fun paperStatus(sides: List<EdgeAnalysis>, x: Int, y: Int): Int {
        var status = 0
        var corner = 0
        for (edge in sides) {
            val boundary = edge.boundary ?: continue
            val d = edge.side.distance(x, y, width, height)
            if (d >= boundary.affectedDepth) continue
            val t = if (edge.side.horizontal) x else y
            val flags = boundary.pixel(t, d)
            if (flags and PaperEdgePixel.CORNER_SUPPORT != 0) corner++
            status = status or flags
        }
        if (corner >= 2) status = status or PAPER_OUTSIDE
        return status
    }

    private fun emitBoundary(sides: List<EdgeAnalysis>, mask: BorderBandPixels) {
        val started = SystemClock.elapsedRealtime()
        val outline = newBandPixels(sides)
        val confidence = newBandPixels(sides)
        for (edge in sides) {
            val boundary = edge.boundary ?: continue
            for ((t, end) in boundary.observed.withIndex()) {
                if (t % 64 == 0) checkpoint()
                if (end == 0) continue
                val d = end - 1
                val x = when (edge.side) {
                    Side.LEFT -> d
                    Side.RIGHT -> width - 1 - d
                    else -> t
                }
                val y = when (edge.side) {
                    Side.TOP -> d
                    Side.BOTTOM -> height - 1 - d
                    else -> t
                }
                outline[x, y] = if (boundary.accepted[t] > 0) 2 else 1
                confidence[x, y] = boundary.confidence[t] * 255 / 100
            }
        }
        diagnosticsMs += elapsed(started)
        emitRaster(BorderImage.PAPER_BOUNDARY, outline.rasterWith(mask) { line, flags ->
            when {
                flags and PAPER_INK != 0 -> 0xffff3030.toInt()
                line == 2 -> 0xff28dd65.toInt()
                line == 1 -> 0xffffda35.toInt()
                flags and PAPER_OUTSIDE != 0 -> 0xa000d8df.toInt()
                else -> 0
            }
        })
        emitRaster(BorderImage.PAPER_CONFIDENCE, confidence.raster(::borderGray))
    }

    private fun borderStatus(sides: List<EdgeAnalysis>, x: Int, y: Int): Int {
        var flags = 0
        var veto = false
        var thinVeto = false
        for (edge in sides) {
            val d = edge.side.distance(x, y, width, height)
            if (d >= edge.depth) continue
            val t = if (edge.side.horizontal) x else y
            val profile = edge.profile?.get(t)?.takeIf { it.contains(d) }
            if (profile != null) {
                flags = flags or PROFILE
                if (profile.accepted) flags = flags or PROFILE_ACCEPTED
                if (profile.rejection == ProfileRejection.COLORED_CONTENT ||
                    profile.rejection == ProfileRejection.TEXTURE_OR_BRANCH) veto = true
                if (profile.width <= 3 && !profile.accepted) thinVeto = true
            }
            val rays = edge.rays ?: continue
            if (d < rays.depth[t]) {
                flags = flags or CONNECTED
                if (rays.accepted[t]) flags = flags or CONNECTED_ACCEPTED
                if (rays.veto[t] && rays.hardVeto[t] &&
                    !(profile?.accepted == true && profile.brown && rays.color[t])) veto = true
                if (rays.veto[t] && !rays.hardVeto[t]) thinVeto = true
            }
        }
        if (flags == 0) return 0
        if (veto || (thinVeto && flags and PROFILE_ACCEPTED == 0)) return flags or PROTECTED
        if (flags and CONNECTED != 0 && flags and CONNECTED_ACCEPTED == 0 && cornerDepth(sides, x, y) > 0)
            flags = flags or CONNECTED_ACCEPTED
        return flags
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
        if (status and ACCEPTED == 0 || status and PROTECTED != 0) return pixel
        val useProfile = status and PROFILE_ACCEPTED != 0 && status and CONNECTED_ACCEPTED == 0
        if (chroma(pixel) >= if (options.protectColor) 24 else 42) {
            if (!useProfile || !isWarmExterior(pixel)) return pixel
        }
        if (luma(pixel) >= luma(paper)) return pixel
        if (useProfile) return paper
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
        if (options.removeBorder && options.boundary.enabled && paperStatus(sides, x, y) and
            (PAPER_OUTSIDE or PAPER_INK) != 0) return 1.0
        if (borderStatus(sides, x, y) and (CONNECTED or PROFILE_ACCEPTED) != 0 || chroma(pixel) >= if (options.protectColor) 24 else 42) return 1.0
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

    private data class EdgeAnalysis(
        val side: Side, val depth: Int, val rays: BorderRays?, val profile: Array<ProfileRay?>?,
        val shadow: ShadowProfiles?, val originalColor: Array<BooleanArray>?, val boundary: PaperBoundary?
    ) {
        val workDepth get() = maxOf(boundary?.depth ?: 0, depth)
        fun activeDepth(includeBoundary: Boolean) =
            if (includeBoundary) maxOf(depth, boundary?.affectedDepth ?: 0) else depth

        fun report(): BorderSideReport {
            val widths = boundary?.accepted?.filter { it > 0 }.orEmpty()
            val traced = profile?.filterNotNull().orEmpty()
            val accepted = traced.filter { it.accepted }
            return BorderSideReport(side.name.lowercase(java.util.Locale.ROOT), depth,
                rays?.depth?.count { it > 0 } ?: 0, rays?.accepted?.count { it } ?: 0,
                if (rays == null) 0 else rays.depth.indices.maxOf { if (rays.accepted[it]) rays.depth[it] else 0 },
                shadow?.windows?.count { it != null } ?: 0, traced.size, accepted.size,
                accepted.minOfOrNull { it.width }, accepted.maxOfOrNull { it.width },
                accepted.takeIf { it.isNotEmpty() }?.map { it.width }?.average(),
                traced.mapNotNull { it.rejection?.name }.groupingBy { it }.eachCount(),
                rays?.rejections.orEmpty(),
                traced.takeIf { it.isNotEmpty() }?.map { it.rawLevel }?.average(),
                traced.takeIf { it.isNotEmpty() }?.map { it.level }?.average(),
                boundary?.depth, widths.size, widths.minOrNull(), widths.maxOrNull(),
                widths.takeIf { it.isNotEmpty() }?.average(), boundary?.rejection.orEmpty())
        }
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

    private fun shadowProfiles(pixels: Strip, length: Int, depth: Int, paper: BorderPaper): Array<IntArray?> {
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
                    if (if (options.boundary.enabled) castDifference(p, paper.rgb) <= 29 else chroma(p) <= 32) {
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
            if (reliable && isSmoothShadow(levels, paper.luma)) levels else null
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
        const val CONNECTED = 1
        const val PROFILE = 2
        const val PROTECTED = 4
        const val CONNECTED_ACCEPTED = 8
        const val PROFILE_ACCEPTED = 16
        const val ACCEPTED = CONNECTED_ACCEPTED or PROFILE_ACCEPTED
        const val REMOVED = 32
        const val REJECTED = 64
        const val PAPER_OUTSIDE = PaperEdgePixel.OUTSIDE
        const val PAPER_RESIDUAL = PaperEdgePixel.RESIDUAL
        const val PAPER_INK = PaperEdgePixel.INK
        const val PAPER_NOISE = PaperEdgePixel.NOISE
        const val PAPER_PAGE = PaperEdgePixel.PAGE
        const val SHADOW_STEPS = 10
        const val MAX_GAIN = 1.40
    }
}

private fun elapsed(start: Long) = SystemClock.elapsedRealtime() - start
internal fun luma(pixel: Int) = QualityAlgorithms.luma(pixel)
internal fun chroma(pixel: Int): Int {
    val r = (pixel shr 16) and 255
    val g = (pixel shr 8) and 255
    val b = pixel and 255
    return maxOf(r, g, b) - minOf(r, g, b)
}
internal fun rgb(r: Int, g: Int, b: Int) = 0xff000000.toInt() or (r shl 16) or (g shl 8) or b
internal fun averageRgb(pixels: List<Int>): Int {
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
    val firstCore: Int, val lastCore: Int, val hardVeto: BooleanArray, val color: BooleanArray,
    val rejections: Map<String, Int>
)

@OptIn(ExperimentalRestorationApi::class)
internal fun classifyBorderRays(
    depth: IntArray, flat: BooleanArray, color: BooleanArray, unsupported: BooleanArray,
    options: BorderCleanupOptions, shortSide: Int
): BorderRays {
    val accepted = BooleanArray(depth.size)
    val veto = BooleanArray(depth.size)
    val hardVeto = BooleanArray(depth.size)
    val rejections = mutableMapOf<String, Int>()
    fun reject(reason: String) { rejections[reason] = (rejections[reason] ?: 0) + 1 }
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
            for (t in start until end) {
                hardVeto[t] = color[t]
                veto[t] = color[t] || depth[t] < width
                reject(when {
                    color[t] -> "COLORED_CONTENT"
                    depth[t] < width -> "INSUFFICIENT_WIDTH"
                    unsupported[t] -> "WEAK_TRANSITION"
                    else -> "INSUFFICIENT_CONTACT"
                })
            }
            continue
        }
        for (t in start until end) {
            val left = maxOf(start, t - nearby)
            val right = minOf(end - 1, t + nearby)
            val neighborDepth = maxOf(depth[left], depth[right])
            val abruptBranch = depth[t] - neighborDepth >= maxOf(2, nearby)
            val hard = color[t] || !flat[t] || abruptBranch
            if (hard) {
                for (n in maxOf(start, t - buffer)..minOf(end - 1, t + buffer)) {
                    veto[n] = true
                    hardVeto[n] = true
                }
            }
            accepted[t] = depth[t] >= width && !unsupported[t] && !hard
        }
        for (t in start until end) {
            if (veto[t]) accepted[t] = false
            if (!accepted[t]) reject(when {
                color[t] -> "COLORED_CONTENT"
                hardVeto[t] -> "TEXTURE_OR_BRANCH"
                depth[t] < width -> "INSUFFICIENT_WIDTH"
                else -> "WEAK_TRANSITION"
            })
        }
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
    return BorderRays(depth, accepted, veto, cornerCore(false), cornerCore(true), hardVeto, color, rejections)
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
