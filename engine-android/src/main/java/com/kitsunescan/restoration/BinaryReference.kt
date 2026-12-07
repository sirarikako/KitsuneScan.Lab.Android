package com.kitsunescan.restoration

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.SequenceInputStream
import java.nio.ByteBuffer
import java.util.concurrent.CancellationException

/** Immutable one-bit reference on the L1 grid. A set bit represents black. */
class BinaryReference private constructor(
    val width: Int,
    val height: Int,
    private val packed: ByteArray
) {
    fun isBlack(x: Int, y: Int): Boolean {
        require(x in 0 until width && y in 0 until height)
        val index = y * width + x
        return packed[index ushr 3].toInt() and (1 shl (index and 7)) != 0
    }

    /** KBR1, followed by big-endian width and height, then row-major, low-bit-first pixels. */
    fun openStream(): InputStream {
        val header = ByteBuffer.allocate(12).putInt(MAGIC).putInt(width).putInt(height).array()
        return SequenceInputStream(ByteArrayInputStream(header), ByteArrayInputStream(packed))
    }

    companion object {
        const val FORMAT_VERSION = 1
        const val GRID_MAPPING = "pixel-center-any-ink-v1"
        private const val MAGIC = 0x4b425231

        private fun packedSize(width: Int, height: Int): Int {
            val area = width.toLong() * height
            require(width > 0 && height > 0 && area <= OutputGrid.MAX_INFERENCE_PIXELS)
            return ((area + 7) / 8).toInt()
        }

        /** Reads an aligned reference and rejects wrong dimensions or malformed storage. */
        fun read(input: InputStream, width: Int, height: Int): BinaryReference {
            val header = input.readNBytes(12)
            require(header.size == 12)
            val fields = ByteBuffer.wrap(header)
            require(fields.int == MAGIC && fields.int == width && fields.int == height)
            val size = packedSize(width, height)
            val pixels = input.readNBytes(size)
            require(pixels.size == size && input.read() == -1)
            return BinaryReference(width, height, pixels)
        }

        /**
         * Collect black samples whose pixel centers fall in the destination pixel's footprint.
         * A footprint with any ink is black, preserving thin lines and isolated dots during
         * reduction. Equal grids preserve every source pixel exactly.
         */
        internal fun fromThreshold(
            pixels: ByteArray,
            sourceWidth: Int,
            sourceHeight: Int,
            width: Int,
            height: Int,
            cancelled: () -> Boolean
        ): BinaryReference {
            require(width in 1..sourceWidth && height in 1..sourceHeight)
            require(pixels.size.toLong() == sourceWidth.toLong() * sourceHeight)
            val packed = ByteArray(packedSize(width, height))
            fun boundary(edge: Int, source: Int, target: Int): Int =
                ((2L * edge * source + target - 1) / (2L * target)).toInt()

            val sourceColumns = IntArray(width + 1) { boundary(it, sourceWidth, width) }
            for (y in 0 until height) {
                if (cancelled()) throw CancellationException()
                val top = boundary(y, sourceHeight, height)
                val bottom = boundary(y + 1, sourceHeight, height)
                for (x in 0 until width) {
                    var black = false
                    footprint@ for (sy in top until bottom) {
                        for (sx in sourceColumns[x] until sourceColumns[x + 1]) {
                            if (pixels[sy * sourceWidth + sx] == 0.toByte()) {
                                black = true
                                break@footprint
                            }
                        }
                    }
                    if (black) {
                        val index = y * width + x
                        val byteIndex = index ushr 3
                        packed[byteIndex] = (packed[byteIndex].toInt() or (1 shl (index and 7))).toByte()
                    }
                }
            }
            return BinaryReference(width, height, packed)
        }
    }
}
