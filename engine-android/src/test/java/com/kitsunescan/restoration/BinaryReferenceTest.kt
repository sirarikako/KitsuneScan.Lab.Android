package com.kitsunescan.restoration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BinaryReferenceTest {
    @Test fun equalGridRoundTripsExactly() {
        val input = ByteArray(15) { if (it % 3 == 0) 0 else 255.toByte() }
        val reference = BinaryReference.fromThreshold(input, 5, 3, 5, 3) { false }
        assertEquals(14, reference.openStream().readBytes().size)
        val decoded = reference.openStream().use { BinaryReference.read(it, 5, 3) }
        for (y in 0 until 3) for (x in 0 until 5) {
            assertEquals(input[y * 5 + x] == 0.toByte(), decoded.isBlack(x, y))
        }
    }

    @Test fun reducingPreservesOnePixelLinesAndIsolatedDots() {
        val input = ByteArray(13 * 9) { 255.toByte() }
        for (y in 0 until 9) input[y * 13 + 2] = 0
        for (x in 5..9) input[3 * 13 + x] = 0
        input[7 * 13 + 12] = 0
        val reference = BinaryReference.fromThreshold(input, 13, 9, 6, 4) { false }
        for (y in 0 until 4) assertTrue(reference.isBlack(1, y))
        for (x in 2..4) assertTrue(reference.isBlack(x, 1))
        assertTrue(reference.isBlack(5, 3))
        assertFalse(reference.isBlack(4, 3))
        assertFalse(reference.isBlack(0, 0))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMismatchedGeometry() {
        val reference = BinaryReference.fromThreshold(ByteArray(6), 3, 2, 3, 2) { false }
        reference.openStream().use { BinaryReference.read(it, 2, 3) }
    }
}
