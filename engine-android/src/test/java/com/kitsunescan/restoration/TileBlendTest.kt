package com.kitsunescan.restoration

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*
import kotlin.random.Random
import java.nio.FloatBuffer

class TileBlendTest {
    // Original P1.1 inner loop, independent of optimized implementation.
    private fun reference(band:FloatArray,rgb:FloatArray,scores:FloatArray,w:Int,h:Int,x:Int,y:Int,tile:Int) {
        val step=Tiles.step(tile)
        val margin=Tiles.MARGIN
        val halo=Tiles.HALO
        val area=tile*tile
        val rf=FloatBuffer.wrap(rgb)
        val mf=FloatBuffer.wrap(scores)
        for(gy in max(0,y-margin) until min(h,y+step+margin)) {
            val iy=gy-y+halo; val by=gy-y+margin
            val wy=Tiles.weight(by,step)
            for(gx in max(0,x-margin) until min(w,x+step+margin)) {
                val ix=gx-x+halo; val p=iy*tile+ix
                val weight=wy*Tiles.weight(gx-x+margin,step)
                val b=(by*w+gx)*5
                for(c in 0..2) band[b+c]+=Tiles.pixel(rf.get(p+c*area))*weight
                val score=(mf.get(p)+mf.get(p+area)+mf.get(p+2*area))/3f
                require(score.isFinite())
                band[b+3]+=score.coerceIn(0f,1f)*weight
                band[b+4]+=weight
            }
        }
    }
    @Test fun matchesPreviousAccumulationExactly() {
        val random=Random(872)
        for(tile in listOf(256,512)) {
            val step=Tiles.step(tile)
            val rows=step+2*Tiles.MARGIN
            val weights=FloatArray(rows){Tiles.weight(it,step)}
            for((w,h) in listOf(41 to 29,(step*2+17) to (step+23))) {
                val old=FloatArray(w*rows*5)
                val new=FloatArray(old.size)
                for(y in 0 until h step step) {
                    for(x in 0 until w step step) {
                        val rgb=FloatArray(3*tile*tile){random.nextFloat()*1.2f-.1f}
                        val scores=FloatArray(rgb.size){random.nextFloat()*1.2f-.1f}
                        reference(old,rgb,scores,w,h,x,y,tile)
                        TileBlend.accumulate(new,rgb,scores,weights,w,h,x,y,tile)
                    }
                    assertArrayEquals("tile=$tile w=$w h=$h y=$y",old,new,0f)
                    if(y+step<h) {
                        val retained=2*Tiles.MARGIN*w*5
                        for(band in listOf(old,new)) {
                            System.arraycopy(band,step*w*5,band,0,retained)
                            java.util.Arrays.fill(band,retained,band.size,0f)
                        }
                    }
                }
            }
        }
    }
    @Test fun nonFiniteRgbStillRejected() {
        val tile=256
        val rows=Tiles.step(tile)+2*Tiles.MARGIN
        val rgb=FloatArray(3*tile*tile){Float.NaN}
        try {
            TileBlend.accumulate(FloatArray(rows*5),rgb,FloatArray(rgb.size),FloatArray(rows){1f},1,1,0,0,tile)
            fail("Must reject non-finite RGB")
        } catch(_:IllegalArgumentException) {}
    }
}
