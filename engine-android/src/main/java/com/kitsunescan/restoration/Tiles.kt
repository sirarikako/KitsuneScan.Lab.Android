package com.kitsunescan.restoration

import kotlin.math.*

internal object Tiles {
    const val HALO = 64
    const val MARGIN = 32
    fun step(tile: Int): Int { require(tile == 256 || tile == 512); return tile - 2 * HALO }
    fun count(width: Int, height: Int, tile: Int): Int {
        val s = step(tile)
        return ((width + s - 1) / s) * ((height + s - 1) / s)
    }
    // Same half-pixel ramp as PC ai_worker.tiled_predict, blend mode.
    fun weight(index: Int, step: Int): Float {
        val n = step + 2 * MARGIN
        require(index in 0 until n)
        return when {
            index < 2 * MARGIN -> (index + 0.5f) / (2 * MARGIN)
            index >= n - 2 * MARGIN -> (n - index - 0.5f) / (2 * MARGIN)
            else -> 1f
        }
    }
    fun pixel(value: Float): Int {
        require(value.isFinite())
        return Math.rint(value.coerceIn(0f, 1f).toDouble() * 255).toInt()
    }
}
