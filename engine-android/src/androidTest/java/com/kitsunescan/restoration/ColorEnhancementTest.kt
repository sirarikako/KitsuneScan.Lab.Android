package com.kitsunescan.restoration

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalRestorationApi::class)
@RunWith(AndroidJUnit4::class)
class ColorEnhancementTest {
    @Test
    fun normalizesShadedPaperAndRetainsInkColorAndGrid() {
        val width = 360
        val height = 208
        val red = Color.rgb(188, 49, 39)
        val blue = Color.rgb(41, 63, 158)
        val pixels = IntArray(width * height) { i ->
            val x = i % width
            val y = i / width
            val shade = x / 9
            when {
                y in 50..110 && x in 68..71 -> red
                y in 60..125 && x in 270..273 -> blue
                y == 142 && x in 100..235 -> Color.rgb(140, 133, 119)
                else -> Color.rgb(244 - shade, 232 - shade, 211 - shade)
            }
        }
        val source = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        try {
            val sharp = ExperimentalImagePreprocessing.enhanceColor(source)
            try {
                val smooth = ExperimentalImagePreprocessing.enhanceColor(source, ColorEnhancementOptions(sharpen = false))
                try {
                    assertEquals(width, sharp.width)
                    assertEquals(height, sharp.height)
                    assertEquals(red, source.getPixel(69, 80))
                    assertEquals(Color.WHITE, sharp.getPixel(32, 160))
                    assertEquals(Color.WHITE, sharp.getPixel(320, 160))
                    val redInk = sharp.getPixel(69, 80)
                    val blueInk = sharp.getPixel(272, 80)
                    assertTrue(Color.red(redInk) > Color.blue(redInk) + 70)
                    assertTrue(Color.blue(blueInk) > Color.red(blueInk) + 70)
                    assertTrue(Color.red(sharp.getPixel(170, 142)) < Color.red(smooth.getPixel(170, 142)))
                } finally {
                    smooth.recycle()
                }
            } finally {
                sharp.recycle()
            }
        } finally {
            source.recycle()
        }
    }

    @Test
    fun blackBackgroundDoesNotDivideByZeroAndCancelledRunCanBeRetried() {
        val source = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        source.eraseColor(Color.BLACK)
        try {
            var checks = 0
            assertThrows(CancellationException::class.java) {
                ExperimentalImagePreprocessing.enhanceColor(source, cancelled = { ++checks == 3 })
            }
            val result = ExperimentalImagePreprocessing.enhanceColor(source)
            try {
                assertEquals(Color.BLACK, result.getPixel(0, 0))
            } finally {
                result.recycle()
            }
        } finally {
            source.recycle()
        }
    }
}
