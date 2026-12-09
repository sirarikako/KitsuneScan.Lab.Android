package com.kitsunescan.restoration

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

@OptIn(ExperimentalRestorationApi::class)
class P2SpatialTest {
    private val black = QualityAlgorithms.gray(0)
    private val white = QualityAlgorithms.gray(255)
    private val gray = QualityAlgorithms.gray(130)
    private val neverDilate: (ByteArray, Int, Int, Int) -> Unit = { _,_,_,_ -> error("Unexpected OpenCV") }

    private fun connected(distance: Int = 2, restricted: Boolean = false) =
        QualityComposition(AiOutputMode.MASKED, 0.5f,
            expansionMode = AiMaskExpansionMode.HYSTERESIS_CONNECTED,
            connectedMaxDistance = distance, connectedRestrictNearOriginalInk = restricted)

    private fun eval(binary: ByteArray, raw: IntArray, score: FloatArray, w: Int,
                     policy: QualityComposition, cancel: () -> Boolean = { false }) =
        QualityEvaluation(binary, raw, score, w, binary.size/w, policy, cancel, neverDilate)

    @Test fun connectedDistanceAndBarriersAndNoSeed() {
        val score = floatArrayOf(0.9f,0.2f,0.2f,0.2f,0.05f,0.2f,0.6f,0.2f)
        val binary = ByteArray(score.size)
        val raw = IntArray(score.size) { gray }
        val a = eval(binary,raw,score,8,connected(2))
        assertArrayEquals(intArrayOf(gray,gray,gray,black,black,black,gray,black), IntArray(8){a.composed(it)})
        val b = eval(binary,raw,score,8,connected(12))
        assertArrayEquals(intArrayOf(gray,gray,gray,gray,black,black,gray,black), IntArray(8){b.composed(it)})
        val no = eval(binary,raw,score,8,connected().copy(connectedSeedThreshold = 1f))
        assertArrayEquals(intArrayOf(gray,black,black,black,black,black,gray,black),IntArray(8){no.composed(it)})
    }

    @Test fun originalInkRestrictionAndHybridTargets() {
        val binary = byteArrayOf(-1,-1,0,-1,-1,-1,-1)
        val raw = IntArray(7){gray}
        val score = floatArrayOf(0.2f,0.2f,0.9f,0.2f,0.2f,0.2f,0.2f)
        val policy = connected(4,true).copy(mode=AiOutputMode.HYBRID)
        val a = eval(binary,raw,score,7,policy)
        assertArrayEquals(intArrayOf(white,gray,white,gray,white,white,white), IntArray(7){a.composed(it)})
        assertEquals(white,a.pixel(QualityImage.REPLACEMENT_MASK,1))
        assertEquals(black,a.pixel(QualityImage.HARD_ERASE_MASK,1))
        assertEquals(black,a.pixel(QualityImage.REPLACEMENT_MASK,2))
        val both = eval(binary,raw,score,7,policy.copy(expansionTarget=AiMaskExpansionTarget.BOTH))
        assertEquals(white,both.pixel(QualityImage.HARD_ERASE_MASK,1))
        assertEquals(black,both.pixel(QualityImage.REPLACEMENT_MASK,1))
        val unrestricted = eval(binary,raw,score,7,policy.copy(connectedRestrictNearOriginalInk=false))
        assertEquals(gray,unrestricted.composed(6))
        val hard = eval(binary,raw,score,7,policy.copy(expansionTarget=AiMaskExpansionTarget.HARD_ERASE_ONLY))
        assertEquals(black,hard.pixel(QualityImage.REPLACEMENT_MASK,1))
        assertEquals(white,hard.pixel(QualityImage.HARD_ERASE_MASK,1))
    }

    @Test fun invalidParametersAndFullDefaults() {
        for (bad in listOf(-0.1f,1.1f,Float.NaN,Float.POSITIVE_INFINITY,Float.NEGATIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java){ connected().copy(connectedSeedThreshold=bad) }
            assertThrows(IllegalArgumentException::class.java){ connected().copy(connectedCandidateThreshold=bad) }
            assertThrows(IllegalArgumentException::class.java){ ResidualCleanupOptions(minCandidateScore=bad) }
            assertThrows(IllegalArgumentException::class.java){ ResidualCleanupOptions(minScorePixelRatio=bad) }
            assertThrows(IllegalArgumentException::class.java){ NoiseCleanupOptions(minScoreEvidence=bad) }
        }
        assertThrows(IllegalArgumentException::class.java){ connected().copy(connectedSeedThreshold=0.1f,connectedCandidateThreshold=0.2f) }
        assertThrows(IllegalArgumentException::class.java){ connected(13) }
        assertThrows(IllegalArgumentException::class.java){ ResidualCleanupOptions(maxComponentArea=5001) }
        assertThrows(IllegalArgumentException::class.java){ NoiseCleanupOptions(maxNoiseArea=0) }
        val p = connected().copy(mode=AiOutputMode.FULL)
        assertFalse(p.requiresArtifacts()); assertFalse(p.hasSpatialPostprocessing)
        val a = eval(byteArrayOf(0,-1),intArrayOf(white,black),floatArrayOf(1f,1f),2,p)
        assertEquals(white,a.composed(0)); assertEquals(black,a.composed(1))
        assertTrue(p.copy(residualCleanup=ResidualCleanupOptions(enabled=true)).requiresArtifacts())
    }

    @Test fun residualNeighborDistanceTwelveIncludesBoundaryNotThirteen() {
        assertEquals(12, ResidualCleanupOptions(maxNeighborDistance = 12).maxNeighborDistance)
        assertThrows(IllegalArgumentException::class.java) { ResidualCleanupOptions(maxNeighborDistance = 13) }
        val w = 15
        val n = w * 3
        val binary = ByteArray(n) { -1 }
        val raw = IntArray(n) { white }
        val scores = FloatArray(n) { 0.9f }
        for (i in listOf(0, 12, 2*w+13)) binary[i] = 0
        raw[12] = black
        raw[2*w+13] = black
        val policy = QualityComposition(residualCleanup = ResidualCleanupOptions(enabled = true, maxNeighborDistance = 12))
        val result = eval(binary, raw, scores, w, policy)
        assertEquals(white, result.composed(12))
        assertEquals(black, result.composed(2*w+13))
        assertEquals(black, eval(binary, raw, scores, w, policy.copy(
            residualCleanup = policy.residualCleanup.copy(maxNeighborDistance = 11)
        )).composed(12))
    }

    @Test fun cleanupEvidenceAreaDistanceAndOrder() {
        // seed=0, residual=2, no score=4, large component=6..9, far=12.
        val w=15
        val binary=ByteArray(w){-1}
        val raw=IntArray(w){white}
        val scores=FloatArray(w)
        for(i in intArrayOf(0,2,4,6,7,8,9,12)){binary[i]=0; scores[i]=0.4f}
        for(i in intArrayOf(2,4,6,7,8,9,12))raw[i]=black
        scores[4]=0f
        val residual=ResidualCleanupOptions(true,0.15f,8,2,0.35f)
        val noise=NoiseCleanupOptions(true,1,0.15f,false,4)
        val policy=QualityComposition(residualCleanup=residual, noiseCleanup=noise)
        val a=eval(binary,raw,scores,w,policy)
        assertEquals(white,a.pixel(QualityImage.RESIDUAL_CLEANUP_MASK,2))
        assertEquals(black,a.pixel(QualityImage.RESIDUAL_CLEANUP_MASK,4))
        assertEquals(black,a.composed(4))
        assertEquals(black,a.composed(6))
        assertEquals(black,a.pixel(QualityImage.RESIDUAL_CLEANUP_MASK,12))
        assertEquals(white,a.pixel(QualityImage.NOISE_CLEANUP_MASK,12))
        assertEquals(black,a.pixel(QualityImage.NOISE_CLEANUP_MASK,2))
        val s=a.statistics()
        assertEquals(1L,s.maskPixels.getValue(QualityImage.RESIDUAL_CLEANUP_MASK))
        assertEquals(1L,s.maskPixels.getValue(QualityImage.NOISE_CLEANUP_MASK))
        assertEquals(s.originalBlackPixels-s.actualErasedBlackPixels+s.addedInkPixels,s.remainingBlackPixels)
        val nearOnly=eval(binary,raw,scores,w,policy.copy(residualCleanup=ResidualCleanupOptions(),noiseCleanup=noise.copy(requireNearAiErased=true)))
        assertEquals(white,nearOnly.composed(2)); assertEquals(black,nearOnly.composed(12))
        val noSeed=eval(binary,raw.copyOf().apply{this[0]=black},scores,w,policy.copy(noiseCleanup=NoiseCleanupOptions()))
        assertEquals(black,noSeed.composed(2))
        assertEquals(0L,noSeed.statistics().maskPixels.getValue(QualityImage.RESIDUAL_CLEANUP_MASK))
    }

    @Test fun componentRatioAndMeanAreNotInterchangeableAndDiagonalIsConnected() {
        val w=5; val n=25
        val binary=ByteArray(n){-1}; val raw=IntArray(n){white}; val score=FloatArray(n)
        binary[0]=0 // raw AI seed
        for(i in intArrayOf(6,12,18)){binary[i]=0;raw[i]=black}
        score[6]=0.6f
        val p=QualityComposition(residualCleanup=ResidualCleanupOptions(true,0.5f,4,3,0.34f))
        val reject=eval(binary,raw,score,w,p)
        assertEquals(black,reject.composed(6)) // 1/3 < .34
        val accept=eval(binary,raw,score,w,p.copy(residualCleanup=p.residualCleanup.copy(minScorePixelRatio=0.33f)))
        assertEquals(white,accept.composed(18))
        val noise=QualityComposition(noiseCleanup=NoiseCleanupOptions(true,3,0.2f,true,4))
        assertEquals(white,eval(binary,raw,score,w,noise).composed(18))
        assertEquals(black,eval(binary,raw,score,w,noise.copy(noiseCleanup=noise.noiseCleanup.copy(maxNoiseArea=2))).composed(18))
    }

    /** Independent test-only queue BFS: no frontier bounding box or byte layer flags. */
    private fun referenceDistances(w: Int, h: Int, seeds: BooleanArray, limit: Int,
                                   allow: (Int) -> Boolean): IntArray {
        val dist = IntArray(w*h) { -1 }
        val queue = java.util.ArrayDeque<Int>()
        for (i in seeds.indices) if (seeds[i]) {
            dist[i] = 0
            queue.addLast(i)
        }
        while (queue.isNotEmpty()) {
            val i = queue.removeFirst()
            if (dist[i] >= limit) continue
            for (y in maxOf(0,i/w-1)..minOf(h-1,i/w+1)) {
                for (x in maxOf(0,i%w-1)..minOf(w-1,i%w+1)) {
                    val n = y*w+x
                    if (dist[n] < 0 && allow(n)) {
                        dist[n] = dist[i]+1
                        queue.addLast(n)
                    }
                }
            }
        }
        return dist
    }

    @Test fun boundedFrontierMatchesIndependentQueueBfs() {
        val rng = kotlin.random.Random(25)
        val levels = floatArrayOf(0f,0.1f,0.4f,0.6f,0.8f,1f)
        for (w in listOf(1,2,3,7,31)) for (h in listOf(1,2,5,17)) repeat(50) {
            val n = w*h
            val binary = ByteArray(n) { if (rng.nextInt(4)==0) 0 else -1 }
            val scores = FloatArray(n) { levels[rng.nextInt(levels.size)] }
            val distance = rng.nextInt(1,13)
            val base = BooleanArray(n) { scores[it] >= 0.5f }
            val seeds = BooleanArray(n) { base[it] && scores[it] >= 0.8f }
            for (restricted in listOf(false,true)) {
                val policy = connected(distance,restricted)
                val expected = referenceDistances(w,h,seeds,distance) { i ->
                    scores[i] >= 0.1f && (!restricted ||
                        (maxOf(0,i/w-1)..minOf(h-1,i/w+1)).any { y ->
                            (maxOf(0,i%w-1)..minOf(w-1,i%w+1)).any { x -> binary[y*w+x] == 0.toByte() }
                        })
                }
                val actual = SpatialCleanup.connectedExpansion(binary,scores,w,h,policy,{base[it]},{false})
                assertArrayEquals("connected ${w}x${h}, distance=$distance, restricted=$restricted",
                    ByteArray(n) { if (base[it] || expected[it]>=0) -1 else 0 },actual)
            }
            val raw = IntArray(n) { if (rng.nextInt(4)==0) white else black }
            val rawSeeds = BooleanArray(n) { binary[it]==0.toByte() && raw[it]==white }
            val expected = referenceDistances(w,h,rawSeeds,distance) { true }
            val actual = SpatialCleanup.aiErasedNeighborhood(binary,raw,w,h,distance) { false }
            if (rawSeeds.any { it }) assertArrayEquals("raw neighborhood ${w}x${h}, distance=$distance",
                ByteArray(n) { (expected[it]+1).toByte() },actual)
            else assertNull(actual)
        }
    }

    @Test fun sparseFrontierBoundaryAndCancellationDuringGrowth() {
        val w=41; val h=37; val n=w*h
        val binary=ByteArray(n){-1}
        val raw=IntArray(n){black}
        val seeds=listOf(0,18*w+20)
        for (i in seeds) { binary[i]=0; raw[i]=white }
        val near=checkNotNull(SpatialCleanup.aiErasedNeighborhood(binary,raw,w,h,12){false})
        assertEquals(13*13+25*25-5*7,near.count { it!=0.toByte() })
        val expected=referenceDistances(w,h,BooleanArray(n){it in seeds},12){true}
        assertArrayEquals(ByteArray(n){(expected[it]+1).toByte()},near)
        var checks=0
        assertThrows(CancellationException::class.java) {
            SpatialCleanup.aiErasedNeighborhood(binary,raw,w,h,12){++checks>h}
        }
        checks=0
        val score=FloatArray(n){0.2f}
        for (i in seeds) score[i]=0.9f
        assertThrows(CancellationException::class.java) {
            SpatialCleanup.connectedExpansion(binary,score,w,h,connected(12),{score[it]>=0.5f},{++checks>h})
        }
    }

    @Test fun deterministicAndCancellation() {
        val n=1024
        val b=ByteArray(n)
        val raw=IntArray(n){black}.apply{this[0]=white}
        val score=FloatArray(n){0.9f}
        val p=connected().copy(residualCleanup=ResidualCleanupOptions(enabled=true),noiseCleanup=NoiseCleanupOptions(enabled=true))
        val a=eval(b,raw,score,32,p); val c=eval(b,raw,score,32,p)
        assertArrayEquals(IntArray(n){a.composed(it)},IntArray(n){c.composed(it)})
        var checks=0
        assertThrows(CancellationException::class.java){eval(b,raw,score,32,p){++checks>3}}
        val large=eval(b,IntArray(n){black},score,32,QualityComposition(noiseCleanup=NoiseCleanupOptions(true,200,0.15f,false)))
        assertEquals(black,large.composed(1023))
        assertEquals(0L,large.statistics().maskPixels.getValue(QualityImage.NOISE_CLEANUP_MASK))
    }
}
