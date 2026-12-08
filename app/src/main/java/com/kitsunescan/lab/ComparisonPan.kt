package com.kitsunescan.lab

/** Normalized center of the displayed image; a fitted axis cannot be panned. */
internal object ComparisonPan {
    fun clampCenter(center: Float, viewport: Float, displayed: Float): Float {
        if (viewport <= 0f || displayed <= 0f || displayed <= viewport) return 0.5f
        val half = (viewport / displayed / 2f).coerceIn(0f, 0.5f)
        return center.coerceIn(half, 1f - half)
    }
}
