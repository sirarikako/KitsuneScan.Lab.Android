package com.kitsunescan.restoration

import android.graphics.Bitmap
import kotlin.math.abs

@ExperimentalRestorationApi
data class BorderPaperReport(
    val luma: Int?,
    val chroma: Int?,
    val coverage: Double,
    val confidence: String,
    val reason: String?,
    val neutralCoverage: Double
)

@OptIn(ExperimentalRestorationApi::class)
internal class BorderPaperSamples(private val cells: Array<IntArray>) {
    private data class Tile(val luma: Int, val rgb: Int)

    private val neutral = tiles(170, coherentCast = false) { chroma(it) <= 32 }
    private val coherent = tiles(114) { chroma(it) <= 72 }

    val neutralPaper = estimate(neutral, 19, 47, coherentCast = false)?.takeIf { it.luma >= 170 }
    val whitePaper = estimate(neutral.filter { it.luma >= 232 && chroma(it.rgb) <= 20 }, 19, 30)
    val coherentPaper = estimate(coherent, 19, 53)

    fun pairedCoverage(enhanced: BorderPaperSamples): Double {
        val raw = coherentPaper ?: return 0.0
        val white = enhanced.whitePaper ?: return 0.0
        var accepted = 0
        for (i in cells.indices) {
            val before = cells[i]
            val after = enhanced.cells[i]
            val aligned = before.indices.count { j ->
                luma(before[j]) >= maxOf(110, raw.luma - 43) &&
                    castDifference(before[j], raw.rgb) <= 20 &&
                    luma(after[j]) >= white.luma - 22 && chroma(after[j]) <= 22
            }
            if (aligned >= 35) accepted++
        }
        return accepted / 25.0
    }

    fun report(): BorderPaperReport {
        val paper = neutralPaper ?: coherentPaper
        return BorderPaperReport(paper?.luma, paper?.let { chroma(it.rgb) }, coherent.size / 25.0,
            when {
                whitePaper != null -> "white"
                neutralPaper != null -> "neutral_light"
                coherentPaper != null -> "coherent_cast"
                else -> "insufficient"
            },
            when {
                neutralPaper != null -> null
                coherentPaper != null -> "not_neutral_light"
                else -> "insufficient_coherent_light_tiles"
            }, neutral.size / 25.0)
    }

    private fun tiles(minLuma: Int, coherentCast: Boolean = true, allow: (Int) -> Boolean): List<Tile> = cells.mapNotNull { samples ->
        val p80 = samples.map(::luma).sorted()[51]
        if (p80 < minLuma) return@mapNotNull null
        val near = samples.filter { abs(luma(it) - p80) <= 16 && allow(it) }
        if (near.size < 32) return@mapNotNull null
        val rgb = averageRgb(near)
        if (coherentCast && near.count { castDifference(it, rgb) <= 18 } < 32) return@mapNotNull null
        Tile(p80, rgb)
    }.sortedBy { it.luma }

    private fun estimate(tiles: List<Tile>, minimum: Int, range: Int, coherentCast: Boolean = true): BorderPaper? {
        if (tiles.size < minimum || tiles.last().luma - tiles[tiles.size / 5].luma > range) return null
        val tile = tiles[tiles.size / 2]
        if (coherentCast && tiles.count { castDifference(it.rgb, tile.rgb) <= 20 } < minimum) return null
        return BorderPaper(tile.luma, tile.rgb)
    }

    companion object {
        fun read(bitmap: Bitmap, checkpoint: () -> Unit): BorderPaperSamples {
            val row = IntArray(bitmap.width)
            val cells = Array(25) { IntArray(64) }
            for (j in 0 until 40) {
                checkpoint()
                val y = ((0.12 + (j + 0.5) * 0.76 / 40) * bitmap.height).toInt()
                bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
                for (i in 0 until 40) {
                    val x = ((0.12 + (i + 0.5) * 0.76 / 40) * bitmap.width).toInt()
                    cells[j / 8 * 5 + i / 8][j % 8 * 8 + i % 8] = row[x]
                }
            }
            return BorderPaperSamples(cells)
        }
    }
}

internal data class BorderPaper(val luma: Int, val rgb: Int)

internal fun castDifference(a: Int, b: Int): Int {
    val red = (a shr 16 and 255) - (b shr 16 and 255)
    val green = (a shr 8 and 255) - (b shr 8 and 255)
    val blue = (a and 255) - (b and 255)
    return maxOf(red, green, blue) - minOf(red, green, blue)
}
