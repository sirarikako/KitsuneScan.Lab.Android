package com.kitsunescan.restoration

import ai.onnxruntime.*
import android.graphics.Bitmap
import android.os.Debug
import android.os.SystemClock
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import kotlin.math.*

internal data class RawEngineRun(
    val result: Bitmap,
    val preprocessed: Bitmap?,
    val score: Bitmap?,
    val log: String,
    val totalMs: Long,
    val runMs: Long,
    val loadMs: Long,
    val prepMs: Long,
    val inferMs: Long,
    val tileCount: Int,
    val peakPssMiB: Long,
    val sessionHit: Boolean,
    val providers: Map<String, ProviderStats>,
    val binaryReference: BinaryReference? = null,
    val whiteBackground: Int? = null,
    val qualityArtifacts: QualityArtifacts? = null,
    val modelRunCount: Int = tileCount,
    val colorMask: Bitmap? = null,
    val colorResult: Bitmap? = null
)

@OptIn(ExperimentalRestorationApi::class)
internal object Engine {
    private const val THRESHOLD_WHITE = 255

    fun run(
        model: File,
        source: Bitmap,
        tile: Int,
        window: Int,
        offset: Int,
        threads: Int,
        cancelled: () -> Boolean,
        backend: Backend = Backend.CPU,
        nativeLibraryDir: String = "",
        strict: Boolean = false,
        blendMode: BlendMode = BlendMode.NATIVE,
        sampleEvery: Int = 8,
        sessionCache: SessionCache? = null,
        modelIdentity: String = "",
        diagnostics: Boolean = true,
        profileCacheDir: File? = null,
        referenceWidth: Int = source.width,
        referenceHeight: Int = source.height,
        quality: QualityInferenceOptions = QualityInferenceOptions(),
        captureArtifacts: Boolean = false,
        progress: (Int, Int) -> Unit
    ): RawEngineRun {
        require(sampleEvery in listOf(1, 8))
        require(sessionCache == null || modelIdentity.isNotBlank()) { "复用 Session 必须提供模型身份" }
        val started = SystemClock.elapsedRealtime()
        val w = source.width
        val h = source.height
        require(w.toLong() * h <= InferenceScaleAdapter.MAX_PIXELS) { "P0 上限 1200 万像素，请缩小处理尺寸" }
        val n = w * h
        val halo = quality.halo
        val step = Tiles.step(tile, halo)
        val margin = Tiles.MARGIN
        fun check() {
            if (cancelled()) throw CancellationException("已取消")
        }
        var peakJava = 0L
        var peakNative = 0L
        var peakPss = 0L
        var sampleNanos = 0L
        var sampleCount = 0
        fun sample() {
            val sampleStart = SystemClock.elapsedRealtimeNanos()
            val rt = Runtime.getRuntime()
            peakJava = max(peakJava, rt.totalMemory() - rt.freeMemory())
            peakNative = max(peakNative, Debug.getNativeHeapAllocatedSize())
            val info = Debug.MemoryInfo()
            Debug.getMemoryInfo(info)
            peakPss = max(peakPss, info.totalPss.toLong() * 1024)
            sampleNanos += SystemClock.elapsedRealtimeNanos() - sampleStart
            sampleCount++
        }
        check()
        require(OpenCVLoader.initLocal()) { "OpenCV 初始化失败" }
        val rgba = Mat()
        val gray = Mat()
        val binary = Mat()
        val input = ByteArray(n)
        // RGB is retained only for the non-binary experiment. The byte grid carries luma for ink evidence.
        val rgbInput = if (quality.binarizationEnabled) null else IntArray(n)
        val pre = if (diagnostics) Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) else null
        val previewRgba = Mat()
        var colorResult: ColorPreerase.Result? = null
        val prepStart = SystemClock.elapsedRealtime()
        try {
            Utils.bitmapToMat(source, rgba)
            colorResult = ColorPreerase.apply(rgba, quality.color, diagnostics, cancelled, ::sample)
            if (rgbInput == null) {
                Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
                Imgproc.adaptiveThreshold(
                    gray,
                    binary,
                    THRESHOLD_WHITE.toDouble(),
                    Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                    Imgproc.THRESH_BINARY,
                    window,
                    offset.toDouble()
                )
                binary.get(0, 0, input)
                if (pre != null) {
                    Imgproc.cvtColor(binary, previewRgba, Imgproc.COLOR_GRAY2RGBA)
                    Utils.matToBitmap(previewRgba, pre)
                }
            } else {
                val row = ByteArray(w * 4)
                for (y in 0 until h) {
                    check()
                    check(rgba.get(y, 0, row) == row.size)
                    for (x in 0 until w) {
                        val k = x * 4
                        val i = y * w + x
                        val pixel = (0xff shl 24) or ((row[k].toInt() and 255) shl 16) or
                            ((row[k + 1].toInt() and 255) shl 8) or (row[k + 2].toInt() and 255)
                        rgbInput[i] = pixel
                        input[i] = QualityAlgorithms.luma(pixel).toByte()
                    }
                    pre?.setPixels(rgbInput, y * w, w, 0, y, w, 1)
                }
            }
        } catch (t: Throwable) {
            pre?.recycle()
            colorResult?.mask?.recycle()
            colorResult?.repaired?.recycle()
            throw t
        } finally {
            rgba.release()
            gray.release()
            binary.release()
            previewRgba.release()
        }
        val reference = try {
            if (quality.binarizationEnabled) BinaryReference.fromThreshold(input, w, h, referenceWidth, referenceHeight, cancelled) else null
        } catch (failure: Throwable) {
            pre?.recycle()
            colorResult?.mask?.recycle()
            colorResult?.repaired?.recycle()
            throw failure
        }
        val prepMs = SystemClock.elapsedRealtime() - prepStart
        var loadMs = 0L
        var inferMs = 0L
        var sessionHit = false
        var runNanos = 0L
        var prepareNanos = 0L
        var copyNanos = 0L
        var blendNanos = 0L
        var profileNanos = 0L
        var firstRunNanos = 0L
        var providerReport = "未验证"
        var trace: ProviderTrace? = null
        var profileDone = false
        val pixels = IntArray(n)
        val maskPixels = IntArray(n)
        val floatScores = if (captureArtifacts) FloatArray(n) else null
        val mirrored = quality.mirror == MirrorEnhancement.HORIZONTAL_FLIP
        // Sliding band: retain only the overlap rows from the previous tile row.
        val bandHeight = step + 2 * margin
        val band = FloatArray(w * bandHeight * 5)
        val patch = FloatArray(3 * tile * tile)
        val restored = FloatArray(patch.size)
        val scores = FloatArray(patch.size)
        val flippedRestored = if (mirrored) FloatArray(patch.size) else null
        val flippedScores = if (mirrored) FloatArray(patch.size) else null
        val weights = FloatArray(bandHeight) { Tiles.weight(it, step) }
        val direct = ByteBuffer.allocateDirect(patch.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        val total = Tiles.count(w, h, tile, halo)
        var done = 0
        val cache = sessionCache ?: SessionCache()
        try {
            check()
            sample()
            val env = OrtEnvironment.getEnvironment()
            val loadStart = SystemClock.elapsedRealtime()
            cache.useSession(
                model = model,
                identity = modelIdentity,
                tile = tile,
                threads = threads,
                backend = backend,
                libDir = nativeLibraryDir,
                strict = strict,
                profileCacheDir = profileCacheDir
            ) { entry, hit ->
                val session = entry.session
                sessionHit = hit
                loadMs = SystemClock.elapsedRealtime() - loadStart
                if (hit) {
                    trace = checkNotNull(entry.verifiedTrace)
                    providerReport = checkNotNull(trace).describe()
                    profileDone = true
                }
                sample()
                val shape = longArrayOf(1, 3, tile.toLong(), tile.toLong())
                val inferStart = SystemClock.elapsedRealtime()
                OnnxTensor.createTensor(env, direct, shape).use { t ->
                    val feeds = mapOf("image" to t)
                    for (y in 0 until h step step) {
                        check()
                        for (x in 0 until w step step) {
                            check()
                            val prepareStart = SystemClock.elapsedRealtimeNanos()
                            val area = tile * tile
                            for (py in 0 until tile) {
                                val sy = (y + py - halo).coerceIn(0, h - 1)
                                for (px in 0 until tile) {
                                    val sx = (x + px - halo).coerceIn(0, w - 1)
                                    val i = sy * w + sx
                                    val p = py * tile + px
                                    if (rgbInput == null) {
                                        val v = (input[i].toInt() and 255) / 255f
                                        patch[p] = v
                                        patch[p + area] = v
                                        patch[p + 2 * area] = v
                                    } else {
                                        val pixel = rgbInput[i]
                                        patch[p] = ((pixel ushr 16) and 255) / 255f
                                        patch[p + area] = ((pixel ushr 8) and 255) / 255f
                                        patch[p + 2 * area] = (pixel and 255) / 255f
                                    }
                                }
                            }
                            direct.clear()
                            direct.put(patch)
                            direct.rewind()
                            prepareNanos += SystemClock.elapsedRealtimeNanos() - prepareStart
                            val runStart = SystemClock.elapsedRealtimeNanos()
                            session.run(feeds).use { result ->
                                val duration = SystemClock.elapsedRealtimeNanos() - runStart
                                runNanos += duration
                                if (done == 0) firstRunNanos = duration
                                val copyStart = SystemClock.elapsedRealtimeNanos()
                                val r = result.get("restored").orElseThrow() as OnnxTensor
                                val m = result.get("mask").orElseThrow() as OnnxTensor
                                require(r.info.shape.contentEquals(shape) && m.info.shape.contentEquals(shape))
                                val rf = r.floatBuffer
                                val mf = m.floatBuffer
                                if (mirrored || blendMode != BlendMode.CLASSIC) {
                                    rf.get(restored)
                                    mf.get(scores)
                                }
                                copyNanos += SystemClock.elapsedRealtimeNanos() - copyStart
                                val blendStart = SystemClock.elapsedRealtimeNanos()
                                if (!mirrored) {
                                    when (blendMode) {
                                        BlendMode.CLASSIC -> NativeBlend.classic(band, rf, mf, w, h, x, y, tile, halo = halo)
                                        BlendMode.BULK -> TileBlend.accumulate(band, restored, scores, weights, w, h, x, y, tile, halo = halo)
                                        BlendMode.NATIVE -> NativeBlend.accumulate(band, restored, scores, weights, w, h, x, y, tile, halo = halo)
                                    }
                                    blendNanos += SystemClock.elapsedRealtimeNanos() - blendStart
                                }
                            }
                            if (!profileDone) {
                                val profileStart = SystemClock.elapsedRealtimeNanos()
                                val report = entry.verifyFirstRun()
                                trace = report
                                providerReport = report.describe()
                                profileDone = true
                                profileNanos += SystemClock.elapsedRealtimeNanos() - profileStart
                            }
                            if (mirrored) {
                                check()
                                val flipStart = SystemClock.elapsedRealtimeNanos()
                                QualityAlgorithms.flipHorizontal(patch, tile, tile)
                                direct.clear()
                                direct.put(patch)
                                direct.rewind()
                                prepareNanos += SystemClock.elapsedRealtimeNanos() - flipStart
                                val flipRunStart = SystemClock.elapsedRealtimeNanos()
                                session.run(feeds).use { result ->
                                    runNanos += SystemClock.elapsedRealtimeNanos() - flipRunStart
                                    val copyStart = SystemClock.elapsedRealtimeNanos()
                                    val r = result.get("restored").orElseThrow() as OnnxTensor
                                    val m = result.get("mask").orElseThrow() as OnnxTensor
                                    require(r.info.shape.contentEquals(shape) && m.info.shape.contentEquals(shape))
                                    r.floatBuffer.get(checkNotNull(flippedRestored))
                                    m.floatBuffer.get(checkNotNull(flippedScores))
                                    copyNanos += SystemClock.elapsedRealtimeNanos() - copyStart
                                }
                                check()
                                val mergeStart = SystemClock.elapsedRealtimeNanos()
                                QualityAlgorithms.mergeMirrored(restored, scores, checkNotNull(flippedRestored), checkNotNull(flippedScores), tile, tile)
                                when (blendMode) {
                                    BlendMode.CLASSIC -> NativeBlend.classic(band, java.nio.FloatBuffer.wrap(restored), java.nio.FloatBuffer.wrap(scores), w, h, x, y, tile, reducedScores = true, halo = halo)
                                    BlendMode.BULK -> TileBlend.accumulate(band, restored, scores, weights, w, h, x, y, tile, reducedScores = true, halo = halo)
                                    BlendMode.NATIVE -> NativeBlend.accumulate(band, restored, scores, weights, w, h, x, y, tile, reducedScores = true, halo = halo)
                                }
                                blendNanos += SystemClock.elapsedRealtimeNanos() - mergeStart
                            }
                            done++
                            if (done == 1 || done == total || done % sampleEvery == 0) sample()
                            progress(done, total)
                        }
                        // Finalize rows that cannot be touched by the next tile row.
                        val finalizeStart = SystemClock.elapsedRealtimeNanos()
                        val next = y + step
                        val end = if (next >= h) h else next - margin
                        if (blendMode == BlendMode.NATIVE) {
                            NativeBlend.finish(band, pixels, maskPixels, w, y, max(0, y - margin), end)
                        } else {
                            for (gy in max(0, y - margin) until end) for (gx in 0 until w) {
                                val b = ((gy - y + margin) * w + gx) * 5
                                val weight = band[b + 4]
                                require(weight > 0)
                                val red = Math.rint((band[b] / weight).toDouble()).toInt().coerceIn(0, 255)
                                val green = Math.rint((band[b + 1] / weight).toDouble()).toInt().coerceIn(0, 255)
                                val blue = Math.rint((band[b + 2] / weight).toDouble()).toInt().coerceIn(0, 255)
                                pixels[gy * w + gx] = (0xff shl 24) or (red shl 16) or (green shl 8) or blue
                                val s = Tiles.pixel(band[b + 3] / weight)
                                maskPixels[gy * w + gx] = (0xff shl 24) or (s shl 16) or (s shl 8) or s
                            }
                        }
                        if (floatScores != null) QualityAlgorithms.captureBandScores(band, floatScores, w, y, max(0, y - margin), end)
                        if (next < h) {
                            val retained = 2 * margin * w * 5
                            System.arraycopy(band, step * w * 5, band, 0, retained)
                            java.util.Arrays.fill(band, retained, band.size, 0f)
                        }
                        blendNanos += SystemClock.elapsedRealtimeNanos() - finalizeStart
                    }
                }
                inferMs = SystemClock.elapsedRealtime() - inferStart
                check()
            }
            check()
        } catch (t: Throwable) {
            pre?.recycle()
            colorResult?.mask?.recycle()
            colorResult?.repaired?.recycle()
            throw t
        } finally {
            if (sessionCache == null) cache.close()
        }
        val result = try {
            Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
        } catch (t: Throwable) {
            pre?.recycle()
            colorResult?.mask?.recycle()
            colorResult?.repaired?.recycle()
            throw t
        }
        val score = try {
            if (diagnostics) Bitmap.createBitmap(maskPixels, w, h, Bitmap.Config.ARGB_8888) else null
        } catch (t: Throwable) {
            result.recycle()
            pre?.recycle()
            colorResult?.mask?.recycle()
            colorResult?.repaired?.recycle()
            throw t
        }
        sample()
        val totalMs = SystemClock.elapsedRealtime() - started
        val log = "${backend.label} | FP32 模型 | ${w}×${h} | tile=$tile | threads=$threads\n" +
            (if (quality.binarizationEnabled) "高斯窗口=$window 偏移=$offset" else "二值化关闭 · RGB 实验输入") + " | halo=$halo blend\n" +
            "Session: ${if (sessionHit) "复用" else "新建"} · 模型加载 ${loadMs}ms · 预处理 ${prepMs}ms\n" +
            "推理及融合 ${inferMs}ms · 总计 ${totalMs}ms · $done 块\n" +
            "镜像增强: ${quality.mirror.name} · 模型执行 ${done * if (mirrored) 2 else 1} 次\n" +
            "ORT.run ${runNanos / 1000000}ms · 首块 ${firstRunNanos / 1000000}ms\n" +
            "输入准备 ${prepareNanos / 1000000}ms · 输出及融合 ${(copyNanos + blendNanos) / 1000000}ms\n" +
            "输出读取 ${copyNanos / 1000000}ms · 分块融合 ${blendNanos / 1000000}ms\n" +
            "融合模式: ${blendMode.label} · 内存采样间隔 $sampleEvery 块\n" +
            "内存采样 ${sampleNanos / 1000000}ms ($sampleCount 次)\n" +
            "首块 profiling ${profileNanos / 1000000}ms（计入总耗时）\n" +
            "${if (sessionHit) "复用 Session 的首次已验证 EP" else "首块实际 EP"}: $providerReport\n" +
            "严格模式: $strict\n" +
            "采样峰值 Java ${peakJava / 1048576}MiB / Native ${peakNative / 1048576}MiB / PSS ${peakPss / 1048576}MiB\n" +
            "${android.os.Build.MODEL} Android ${android.os.Build.VERSION.RELEASE}"
        return RawEngineRun(
            result = result,
            preprocessed = pre,
            score = score,
            log = log,
            totalMs = totalMs,
            runMs = runNanos / 1000000,
            loadMs = loadMs,
            prepMs = prepMs,
            inferMs = inferMs,
            tileCount = done,
            peakPssMiB = peakPss / 1048576,
            sessionHit = sessionHit,
            providers = checkNotNull(trace).providers.toMap(),
            binaryReference = reference,
            whiteBackground = if (quality.binarizationEnabled) THRESHOLD_WHITE else null,
            qualityArtifacts = floatScores?.let { QualityArtifacts(input, pixels, it, w, h, rgbInput) },
            modelRunCount = done * if (mirrored) 2 else 1,
            colorMask = colorResult?.mask,
            colorResult = colorResult?.repaired
        )
    }
}
