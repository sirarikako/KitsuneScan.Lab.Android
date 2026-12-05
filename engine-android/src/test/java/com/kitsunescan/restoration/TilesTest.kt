package com.kitsunescan.restoration
import org.junit.Test
import org.junit.Assert.*
class TilesTest {
    @Test fun countAndOverlap() {
        assertEquals(384, Tiles.step(512))
        assertEquals(6, Tiles.count(1000, 500, 512))
        for(i in 0 until 64) assertEquals(1f, Tiles.weight(i,384)+Tiles.weight(384+i,384), .00001f)
    }
    @Test fun clampAndRound() {
        assertEquals(0,Tiles.pixel(-1f))
        assertEquals(255,Tiles.pixel(2f))
        assertEquals(128,Tiles.pixel(.5f))
    }
}
