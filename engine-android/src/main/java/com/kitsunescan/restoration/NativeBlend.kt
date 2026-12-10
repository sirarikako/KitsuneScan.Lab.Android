package com.kitsunescan.restoration

import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min

@ExperimentalRestorationApi
enum class BlendMode(val label: String) {
    CLASSIC("原始逐像素"),
    BULK("批量 Kotlin"),
    NATIVE("C++ 原生")
}

internal object NativeBlend {
    // Lazy initialization: reference modes remain independent of JNI loading.
    private val loaded by lazy {
        System.loadLibrary("restoration_blend")
        true
    }

    private external fun accumulateNative(
        band: FloatArray,
        rgb: FloatArray,
        scores: FloatArray,
        weights: FloatArray,
        w: Int,
        h: Int,
        x: Int,
        y: Int,
        tile: Int,
        halo: Int,
        reducedScores: Boolean
    ): Boolean

    private external fun finishNative(
        band: FloatArray,
        pixels: IntArray,
        mask: IntArray,
        w: Int,
        y: Int,
        first: Int,
        end: Int
    ): Boolean

    fun accumulate(
        band: FloatArray,
        rgb: FloatArray,
        scores: FloatArray,
        weights: FloatArray,
        w: Int,
        h: Int,
        x: Int,
        y: Int,
        tile: Int,
        reducedScores: Boolean = false, halo: Int = Tiles.HALO
    ) {
        val step = Tiles.step(tile, halo)
        require(w > 0 && h > 0 && x in 0 until w && y in 0 until h)
        require(rgb.size == 3 * tile * tile && scores.size == rgb.size)
        require(weights.size == step + 2 * Tiles.MARGIN && band.size.toLong() == w.toLong() * weights.size * 5)
        check(loaded)
        require(accumulateNative(band, rgb, scores, weights, w, h, x, y, tile, halo, reducedScores)) { "原生融合失败或非有限输出" }
    }

    fun finish(band: FloatArray, pixels: IntArray, mask: IntArray, w: Int, y: Int, first: Int, end: Int) {
        require(w > 0 && first >= 0 && end >= first && first >= y - Tiles.MARGIN)
        require(end.toLong() * w <= pixels.size && pixels.size == mask.size)
        require((end.toLong() - y + Tiles.MARGIN) * w * 5 <= band.size)
        check(loaded)
        require(finishNative(band, pixels, mask, w, y, first, end)) { "原生融合权重或输出无效" }
    }

    fun classic(band: FloatArray, rf: FloatBuffer, mf: FloatBuffer, w: Int, h: Int, x: Int, y: Int, tile: Int, reducedScores: Boolean = false, halo: Int = Tiles.HALO) {
        val step = Tiles.step(tile, halo)
        val margin = Tiles.MARGIN
        val area = tile * tile
        for (gy in max(0, y - margin) until min(h, y + step + margin)) {
            val iy = gy - y + halo
            val by = gy - y + margin
            val wy = Tiles.weight(by, step)
            for (gx in max(0, x - margin) until min(w, x + step + margin)) {
                val ix = gx - x + halo
                val p = iy * tile + ix
                val weight = wy * Tiles.weight(gx - x + margin, step)
                val b = (by * w + gx) * 5
                for (c in 0..2) band[b + c] += Tiles.pixel(rf.get(p + c * area)) * weight
                val score = if (reducedScores) mf.get(p) else (mf.get(p) + mf.get(p + area) + mf.get(p + 2 * area)) / 3f
                require(score.isFinite()) { "非有限分数" }
                band[b + 3] += score.coerceIn(0f, 1f) * weight
                band[b + 4] += weight
            }
        }
    }
}
