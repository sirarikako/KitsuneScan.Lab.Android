package com.kitsunescan.restoration

import kotlin.math.max
import kotlin.math.min

/** Same accumulation order, weights, finite-value checks and ties-to-even rounding as P1.1. */
internal object TileBlend {
    fun accumulate(
        band:FloatArray, rgb:FloatArray, scores:FloatArray, weights:FloatArray,
        width:Int, height:Int, x:Int, y:Int, tile:Int, reducedScores: Boolean = false, halo: Int = Tiles.HALO
    ) {
        val step=Tiles.step(tile, halo)
        val margin=Tiles.MARGIN
        val area=tile*tile
        require(rgb.size==3*area && scores.size==3*area)
        require(weights.size==step+2*margin && band.size==width*weights.size*5)
        val left=max(0,x-margin)
        val right=min(width,x+step+margin)
        for(gy in max(0,y-margin) until min(height,y+step+margin)) {
            val by=gy-y+margin
            val wy=weights[by]
            var p=(gy-y+halo)*tile+left-x+halo
            var b=(by*width+left)*5
            var wx=left-x+margin
            for(gx in left until right) {
                val weight=wy*weights[wx]
                band[b]+=Tiles.pixel(rgb[p])*weight
                band[b+1]+=Tiles.pixel(rgb[p+area])*weight
                band[b+2]+=Tiles.pixel(rgb[p+2*area])*weight
                val score=if (reducedScores) scores[p] else (scores[p]+scores[p+area]+scores[p+2*area])/3f
                require(score.isFinite()) { "非有限分数" }
                band[b+3]+=score.coerceIn(0f,1f)*weight
                band[b+4]+=weight
                p++; b+=5; wx++
            }
        }
    }
}
