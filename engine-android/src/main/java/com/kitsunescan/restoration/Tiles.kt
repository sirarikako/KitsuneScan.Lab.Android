package com.kitsunescan.restoration

import kotlin.math.*

internal object Tiles {
    const val HALO = 64
    const val MARGIN = 32
    fun step(tile: Int, halo: Int = HALO): Int {
        require(tile == 256 || tile == 512)
        require(halo in MARGIN until tile / 2) { "Halo $halo is incompatible with tile $tile" }
        return tile - 2 * halo
    }
    fun count(width: Int, height: Int, tile: Int, halo: Int = HALO): Int {
        val s = step(tile, halo)
        return ((width + s - 1) / s) * ((height + s - 1) / s)
    }
    // Same half-pixel ramp as PC ai_worker.tiled_predict, blend mode.
    fun weight(index: Int, step: Int): Float {
        val n = step + 2 * MARGIN
        require(index in 0 until n)
        return ((min(index, n - 1 - index) + 0.5f) / (2 * MARGIN)).coerceAtMost(1f)
    }
    fun pixel(value: Float): Int {
        require(value.isFinite())
        return Math.rint(value.coerceIn(0f, 1f).toDouble() * 255).toInt()
    }
}
