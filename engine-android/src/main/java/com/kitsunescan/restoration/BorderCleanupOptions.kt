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
    val protectColor: Boolean = true
) {
    init {
        require(searchPercent in 0.5..5.0)
        require(darkThreshold in 30..200)
        require(transitionPixels in 1..10)
    }

    val enabled get() = removeBorder || compensateShadow

    fun searchDepth(size: Int) = (size * searchPercent / 100).roundToInt()

    fun minimumBorderWidth(shortSide: Int) =
        maxOf(if (shortSide < 200) 3 else 4, ceil(shortSide * strength.minimumWidthAt1000 / 1000).toInt())

    // Normalize to a 1000 px short edge. Keep the taper local at high resolutions.
    fun transitionWidth(shortSide: Int) = (transitionPixels * shortSide / 1000.0).roundToInt().coerceIn(1, 48)
}
