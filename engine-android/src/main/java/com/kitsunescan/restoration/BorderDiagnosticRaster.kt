package com.kitsunescan.restoration

import android.graphics.Bitmap
import kotlin.math.roundToInt

/** An export snapshot of base-grid edge pixels. No input or output Bitmap is retained. */
@ExperimentalRestorationApi
class BorderDiagnosticRaster internal constructor(
    val width: Int, val height: Int, private val level: (Int, Int) -> Int
) {
    /** The caller owns the returned Bitmap. A reduced preview uses the same base-grid coordinates. */
    fun bitmap(
        maxEdge: Int = 0, preserveMaskPixels: Boolean = false, cancelled: () -> Boolean = { false }
    ): Bitmap {
        val scale = if (maxEdge > 0) minOf(1.0, maxEdge.toDouble() / maxOf(width, height)) else 1.0
        val w = (width * scale).roundToInt().coerceAtLeast(1)
        val h = (height * scale).roundToInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val row = IntArray(w)
            val columns = IntArray(w) { ((it + 0.5) * width / w).toInt() }
            for (y in 0 until h) {
                if (cancelled()) throw java.util.concurrent.CancellationException("边缘诊断已取消")
                val sourceY = ((y + 0.5) * height / h).toInt()
                for (x in 0 until w) {
                    row[x] = if (preserveMaskPixels && scale < 1.0) {
                        val right = (((x + 1L) * width + w - 1) / w).toInt()
                        val bottom = (((y + 1L) * height + h - 1) / h).toInt()
                        var peak = 0
                        footprint@ for (sy in (y.toLong() * height / h).toInt() until bottom) {
                            for (sx in (x.toLong() * width / w).toInt() until right) {
                                peak = maxOf(peak, level(sx, sy) and 255)
                                if (peak == 255) break@footprint
                            }
                        }
                        borderGray(peak)
                    } else level(columns[x], sourceY)
                }
                bitmap.setPixels(row, 0, w, 0, y, w, 1)
            }
            return bitmap
        } catch (failure: Throwable) {
            bitmap.recycle()
            throw failure
        }
    }
}

@OptIn(ExperimentalRestorationApi::class)
internal class BorderBandPixels(val width: Int, val height: Int, val across: Int, val down: Int) {
    private val data = ByteArray(2 * down * width + (height - 2 * down) * 2 * across)

    private fun index(x: Int, y: Int): Int = when {
        y < down -> y * width + x
        y >= height - down -> (y - (height - 2 * down)) * width + x
        x < across -> 2 * down * width + (y - down) * 2 * across + x
        x >= width - across -> 2 * down * width + (y - down) * 2 * across + x - width + 2 * across
        else -> -1
    }

    operator fun set(x: Int, y: Int, value: Int) {
        data[index(x, y)] = value.toByte()
    }

    fun rasterWith(other: BorderBandPixels, shade: (Int, Int) -> Int): BorderDiagnosticRaster =
        BorderDiagnosticRaster(width, height) { x, y ->
            val i = index(x, y)
            if (i < 0) shade(0, 0) else shade(data[i].toInt() and 255, other.data[i].toInt() and 255)
        }

    fun raster(shade: (Int) -> Int): BorderDiagnosticRaster = BorderDiagnosticRaster(width, height) { x, y ->
        val i = index(x, y)
        shade(if (i < 0) 0 else data[i].toInt() and 255)
    }
}

private const val BLACK = -16777216
internal fun borderGray(value: Int) = BLACK or (value * 0x010101)
