package com.kitsunescan.restoration

import java.util.concurrent.CancellationException

/**
 * P2 spatial operations. A breadth-first layer is encoded directly in a ByteArray,
 * so even a 12MP frontier never allocates a 12MP IntArray queue. Each layer scans
 * only the bounding rectangle of its frontier and consumes the previous layer.
 * Component traversal uses parent-direction bytes instead of an unbounded stack.
 */
@OptIn(ExperimentalRestorationApi::class)
internal object SpatialCleanup {
    private const val BASE = 64
    private val dx = intArrayOf(-1, 0, 1, -1, 1, -1, 0, 1)
    private val dy = intArrayOf(-1, -1, -1, 0, 0, 1, 1, 1)
    private fun check(cancelled: () -> Boolean) {
        if (cancelled()) throw CancellationException("已取消")
    }

    private fun nearOriginal(binary: ByteArray, width: Int, height: Int, i: Int): Boolean {
        val x = i % width
        val y = i / width
        for (ny in maxOf(0, y-1)..minOf(height-1, y+1)) {
            for (nx in maxOf(0, x-1)..minOf(width-1, x+1)) {
                if (QualityAlgorithms.isInputInk(binary[ny*width+nx])) return true
            }
        }
        return false
    }

    /** Seeds are a subset of the target base mask; non-seed base pixels are retained
     * but do not become additional zero-distance sources. High scores in HYBRID
     * also seed the replacement target, matching P1's repair-fringe semantics.
     */
    fun connectedExpansion(binary: ByteArray, score: FloatArray, width: Int, height: Int,
        policy: QualityComposition, base: (Int) -> Boolean, cancelled: () -> Boolean): ByteArray {
        val state = ByteArray(binary.size)
        var minX = width; var maxX = -1
        var minY = height; var maxY = -1
        for (y in 0 until height) {
            check(cancelled)
            for (i in y*width until (y+1)*width) if (base(i)) {
                val seed = score[i] >= policy.connectedSeedThreshold
                state[i] = (BASE or if (seed) 1 else 0).toByte()
                if (seed) {
                    val x = i-y*width
                    minX = minOf(minX, x); maxX = maxOf(maxX, x)
                    minY = minOf(minY, y); maxY = maxOf(maxY, y)
                }
            }
        }
        if (maxX >= 0) grow(state, width, height, policy.connectedMaxDistance, minX, maxX, minY, maxY, cancelled) { i ->
            score[i] >= policy.connectedCandidateThreshold &&
                (!policy.connectedRestrictNearOriginalInk || nearOriginal(binary, width, height, i))
        }
        for (y in 0 until height) {
            check(cancelled)
            for (i in y*width until (y+1)*width) state[i] = if (state[i] != 0.toByte()) (-1).toByte() else 0
        }
        return state
    }

    /** Returns distance+1 (0 = outside), or null when the raw model erased no ink. */
    fun aiErasedNeighborhood(binary: ByteArray, restored: IntArray, width: Int, height: Int,
        distance: Int, cancelled: () -> Boolean): ByteArray? {
        val state = ByteArray(binary.size)
        var minX = width; var maxX = -1
        var minY = height; var maxY = -1
        for (y in 0 until height) {
            check(cancelled)
            for (i in y*width until (y+1)*width) {
                if (QualityAlgorithms.isInputInk(binary[i]) && QualityAlgorithms.luma(restored[i]) >= QualityAlgorithms.INK_LUMA_THRESHOLD) {
                    state[i] = 1
                    val x = i-y*width
                    minX = minOf(minX, x); maxX = maxOf(maxX, x)
                    minY = minOf(minY, y); maxY = maxOf(maxY, y)
                }
            }
        }
        if (maxX < 0) return null
        grow(state, width, height, distance, minX, maxX, minY, maxY, cancelled) { true }
        return state
    }

    private inline fun grow(state: ByteArray, width: Int, height: Int, distance: Int,
        seedMinX: Int, seedMaxX: Int, seedMinY: Int, seedMaxY: Int,
        noinline cancelled: () -> Boolean, candidate: (Int) -> Boolean) {
        var minX = seedMinX; var maxX = seedMaxX
        var minY = seedMinY; var maxY = seedMaxY
        for (layer in 1..distance) {
            var nextMinX = width; var nextMaxX = -1
            var nextMinY = height; var nextMaxY = -1
            for (y in minY..maxY) {
                check(cancelled)
                for (x in minX..maxX) {
                    val i = y*width+x
                    if ((state[i].toInt() and 63) != layer) continue
                    for (ny in maxOf(0,y-1)..minOf(height-1,y+1)) {
                        for (nx in maxOf(0,x-1)..minOf(width-1,x+1)) {
                            val n = ny*width+nx
                            val old = state[n].toInt()
                            if ((old and 63) == 0 && candidate(n)) {
                                state[n] = (old or (layer+1)).toByte()
                                nextMinX = minOf(nextMinX, nx); nextMaxX = maxOf(nextMaxX, nx)
                                nextMinY = minOf(nextMinY, ny); nextMaxY = maxOf(nextMaxY, ny)
                            }
                        }
                    }
                }
            }
            if (nextMaxX < 0) break
            minX = nextMinX; maxX = nextMaxX
            minY = nextMinY; maxY = nextMaxY
        }
    }

    /**
     * Scan all 8-connected components. A byte stores the direction back to the
     * parent (1..8), or finished/root (9). Walking back needs no boxed objects or
     * full-image queue. Only up to maxArea indices are retained for deletion.
     * Larger components are fully visited but never erased.
     */
    fun cleanComponents(width: Int, height: Int, score: FloatArray, flags: ByteArray,
        stage: Int, maxArea: Int, near: ByteArray?, nearDistance: Int, candidateScore: Float,
        minEvidence: Float, ratioEvidence: Boolean, cancelled: () -> Boolean, isInk: (Int) -> Boolean) {
        val visited = ByteArray(flags.size)
        val small = IntArray(maxArea)
        var operations = 0
        fun eligible(i: Int): Boolean {
            if (visited[i] != 0.toByte()) return false
            if (flags[i] != 0.toByte() || !isInk(i)) {
                visited[i] = 9
                return false
            }
            return true
        }
        for (root in flags.indices) {
            if ((root and 1023) == 0) check(cancelled)
            if (!eligible(root)) continue
            var area = 0
            var evidence = 0
            var sum = 0.0
            var close = near == null
            visited[root] = 9
            var current = root
            var entering = true
            while (true) {
                if ((operations++ and 1023) == 0) check(cancelled)
                if (entering) {
                    if (area < maxArea) {
                        small[area] = current
                        if (score[current] >= candidateScore) evidence++
                        sum += score[current].toDouble()
                        val d = if (near != null) near[current].toInt() else 0
                        if (d in 1..(nearDistance+1)) close = true
                    }
                    area++
                    entering = false
                }
                val x = current % width
                val y = current / width
                var advanced = false
                for (d in 0..7) {
                    val nx = x+dx[d]; val ny = y+dy[d]
                    if (nx !in 0 until width || ny !in 0 until height) continue
                    val n = ny*width+nx
                    if (!eligible(n)) continue
                    // The reverse direction is 7-d with this symmetric ordering.
                    visited[n] = (8-d).toByte()
                    current = n
                    entering = true
                    advanced = true
                    break
                }
                if (advanced) continue
                val parent = visited[current].toInt()
                visited[current] = 9
                if (current == root) break
                val d = parent-1
                current = (y+dy[d])*width+x+dx[d]
            }
            if (area <= maxArea && close) {
                val value = if (ratioEvidence) evidence.toFloat()/area else (sum/area).toFloat()
                if (value >= minEvidence) {
                    for (j in 0 until area) flags[small[j]] = stage.toByte()
                }
            }
        }
        check(cancelled)
    }
}
