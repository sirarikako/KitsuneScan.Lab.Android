package com.kitsunescan.restoration

import kotlin.math.ceil
import kotlin.math.roundToInt

@ExperimentalRestorationApi
enum class BorderCleanupStrength(
    val minimumContactFraction: Double,
    val minimumWidthAt1000: Double,
    val minimumPaperGap: Int
) {
    CONSERVATIVE(0.08, 4.0, 70),
    BALANCED(0.045, 3.0, 55),
    STRONG(0.03, 2.5, 45)
}

@ExperimentalRestorationApi
data class BorderCleanupOptions(
    val removeBorder: Boolean = true,
    val compensateShadow: Boolean = true,
    val strength: BorderCleanupStrength = BorderCleanupStrength.BALANCED,
    val searchPercent: Double = 2.0,
    val darkThreshold: Int = 100,
    val transitionPixels: Int = 3,
    val protectStrokes: Boolean = true,
    val protectColor: Boolean = true,
    val profile: BorderProfileOptions = BorderProfileOptions(),
    val boundary: PaperBoundaryOptions = PaperBoundaryOptions()
) {
    init {
        require(searchPercent in 0.5..5.0)
        require(darkThreshold in 30..200)
        require(transitionPixels in 1..10)
    }

    val enabled get() = removeBorder || compensateShadow || boundary.diagnoseNoise

    fun searchDepth(size: Int) = (size * searchPercent / 100).roundToInt()

    fun minimumBorderWidth(shortSide: Int) =
        maxOf(if (shortSide < 200) 3 else 4, ceil(shortSide * strength.minimumWidthAt1000 / 1000).toInt())

    // Normalize to a 1000 px short edge. Keep the taper local at high resolutions.
    fun transitionWidth(shortSide: Int) = (transitionPixels * shortSide / 1000.0).roundToInt().coerceIn(1, 48)
}

@ExperimentalRestorationApi
data class BorderProfileOptions(
    val enabled: Boolean = true,
    val adaptiveLuma: Boolean = true,
    val maxGap: Int = 6,
    val maxInset: Int = 3,
    val smoothingRadius: Int = 4,
    val minimumConfidence: Int? = null
) {
    init {
        require(maxGap in 0..16 && maxInset in 0..8 && smoothingRadius in 1..12)
        require(minimumConfidence == null || minimumConfidence in 55..95)
    }

    internal fun darkCutoff(options: BorderCleanupOptions, paperLuma: Int) =
        minOf(if (adaptiveLuma) maxOf(options.darkThreshold, 166) else options.darkThreshold,
            paperLuma - effective(options.strength).paperGap)

    fun effective(strength: BorderCleanupStrength): BorderProfilePolicy {
        val (contact, confidence, gap) = when (strength) {
            BorderCleanupStrength.CONSERVATIVE -> Triple(0.026, 84, 60)
            BorderCleanupStrength.BALANCED -> Triple(0.017, 76, 50)
            BorderCleanupStrength.STRONG -> Triple(0.012, 70, 42)
        }
        return BorderProfilePolicy(contact, minimumConfidence ?: confidence, gap)
    }
}

@ExperimentalRestorationApi
data class BorderProfilePolicy(val lengthFraction: Double, val confidence: Int, val paperGap: Int)

@ExperimentalRestorationApi
data class PaperBoundaryOptions(
    val enabled: Boolean = true,
    val maxSearchPercent: Double = 5.0,
    val cleanupResidual: Boolean = true,
    val diagnoseNoise: Boolean = false,
    val connected: Boolean = true
) {
    init { require(maxSearchPercent in 2.0..8.0) }

    fun depth(normal: Int, shortSide: Int) =
        (normal * maxSearchPercent / 100).roundToInt().coerceAtMost(shortSide / 3)
}
