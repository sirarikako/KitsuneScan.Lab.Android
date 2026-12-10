package com.kitsunescan.restoration
import org.junit.Test
import org.junit.Assert.*
class TilesTest {
    @Test fun countAndOverlap() {
        assertEquals(384, Tiles.step(512))
        assertEquals(6, Tiles.count(1000, 500, 512))
        for(i in 0 until 64) assertEquals(1f, Tiles.weight(i,384)+Tiles.weight(384+i,384), .00001f)
    }
    @Test fun selectableHaloChangesGrid() {
        val halos = listOf(64, 96, 106, 128, 192)
        assertEquals(listOf(384, 320, 300, 256, 128), halos.map { Tiles.step(512, it) })
        assertEquals(listOf(128, 64, 44), halos.take(3).map { Tiles.step(256, it) })
        assertEquals(96, Tiles.count(1000, 1500, 512, 192))
        for (halo in halos.drop(3)) {
            assertTrue(runCatching { Tiles.step(256, halo) }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test fun shortStrideHasSymmetricPositiveWeights() {
        val step = Tiles.step(256, 106)
        val size = step + 2 * Tiles.MARGIN
        for (index in 0 until size) {
            val weight = Tiles.weight(index, step)
            assertTrue(weight > 0f)
            assertEquals(weight, Tiles.weight(size - 1 - index, step), 0f)
        }
    }

    @Test fun clampAndRound() {
        assertEquals(0,Tiles.pixel(-1f))
        assertEquals(255,Tiles.pixel(2f))
        assertEquals(128,Tiles.pixel(.5f))
    }
}
