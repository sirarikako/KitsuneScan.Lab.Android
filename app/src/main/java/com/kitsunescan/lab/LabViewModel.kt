@file:OptIn(com.kitsunescan.restoration.ExperimentalRestorationApi::class)

package com.kitsunescan.lab

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.AndroidViewModel
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.kitsunescan.lab.tools.*
import com.kitsunescan.restoration.*
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal enum class LabComparison(val label: String) {
    INPUT_COMPOSED("模型输入 / 当前合成结果"),
    INPUT_RAW("模型输入 / AI 原始结果"),
    RAW_COMPOSED("AI 原始结果 / 当前合成结果"),
    ORIGINAL_COLOR("彩笔预擦除前 / 彩笔预擦除后"),
    SCORE_THRESHOLD("手写分数 / 阈值掩膜"),
    COLOR_MASK("彩笔检测掩膜 / 彩笔预擦除"),
    BASE_FINAL("基础原图 / 最终输出"),
    THRESHOLD_EXPANDED("原始阈值掩膜 / 处理后掩膜"),
    SCORE_HARD("手写分数 / 强制擦白掩膜"),
    INPUT_ERASED("模型输入 / 实际擦除掩膜"),
    INPUT_RESIDUAL("模型输入 / 残留笔画清理掩膜"),
    INPUT_NOISE("模型输入 / 小噪点清理掩膜"),
    ORIGINAL_PREPROCESSED("基础原图 / 最终预处理图"),
    BASE_ENHANCED("基础原图 / 保色白底增强图"),
    BORDER_BEFORE_AFTER("边缘清理前 / 边缘清理后"),
    BORDER_MASKS("黑边候选掩膜 / 实际清除掩膜"),
    EDGE_SHADOW("阴影补偿前 / 阴影补偿后");

    val edgeComparison get() = this == BORDER_BEFORE_AFTER || this == BORDER_MASKS || this == EDGE_SHADOW
    val baseGrid get() = this == BASE_FINAL || this == BASE_ENHANCED || edgeComparison

    fun dragPreviewKinds(): List<QualityImage> = when (this) {
        INPUT_COMPOSED, RAW_COMPOSED -> listOf(QualityImage.COMPOSED)
        SCORE_THRESHOLD -> listOf(QualityImage.THRESHOLD_MASK)
        THRESHOLD_EXPANDED -> listOf(QualityImage.THRESHOLD_MASK, QualityImage.EFFECTIVE_MASK)
        SCORE_HARD -> listOf(QualityImage.HARD_ERASE_MASK)
        INPUT_ERASED -> listOf(QualityImage.ACTUAL_ERASED_MASK)
        INPUT_RAW, ORIGINAL_COLOR, COLOR_MASK, BASE_FINAL, INPUT_RESIDUAL, INPUT_NOISE, ORIGINAL_PREPROCESSED, BASE_ENHANCED,
        BORDER_BEFORE_AFTER, BORDER_MASKS, EDGE_SHADOW -> emptyList()
    }
}

internal data class LabConfig(
    val importTile: Int = 512,
    val halo: Int = QualityInferenceOptions.DEFAULT_HALO,
    val maxEdge: Int = 0,
    val scaleIndex: Int = 0,
    val interpolationIndex: Int = 0,
    val scaleWindow: Boolean = false,
    val window: String = "101",
    val offset: String = "10",
    val mirror: Boolean = false,
    val colorEnabled: Boolean = false,
    val colorIndex: Int = 2,
    val colorMethodIndex: Int = InkDetection.COMBINED.ordinal,
    val colorStrength: Int = 50,
    val colorDilation: Int = 0,
    val backendIndex: Int = 0,
    val strict: Boolean = false,
    val blendIndex: Int = 2,
    val sampleEvery: Int = 8,
    val reuseSession: Boolean = true,
    val threads: Int = 4,
    val preprocessing: LabPreprocessing = LabPreprocessing.GAUSSIAN_BINARY,
    val enhancement: ColorEnhancementOptions = ColorEnhancementOptions(),
    val border: BorderCleanupOptions = BorderCleanupOptions()
) {
    val binarizationEnabled get() = preprocessing == LabPreprocessing.GAUSSIAN_BINARY
}

internal data class LabGrid(val sourceWidth: Int, val sourceHeight: Int, val baseWidth: Int, val baseHeight: Int,
                            val inferenceWidth: Int, val inferenceHeight: Int) {
    val pixels: Long get() = inferenceWidth.toLong() * inferenceHeight
    val valid: Boolean get() = pixels <= OutputGrid.MAX_INFERENCE_PIXELS
}

internal fun labGrid(width: Int, height: Int, maxEdge: Int, scale: Double): LabGrid {
    require(width > 0 && height > 0 && maxEdge >= 0)
    val ratio = if (maxEdge > 0) min(1.0, maxEdge.toDouble() / max(width, height)) else 1.0
    val bw = max(1, (width * ratio).roundToInt())
    val bh = max(1, (height * ratio).roundToInt())
    return LabGrid(width, height, bw, bh, (bw * scale).roundToInt(), (bh * scale).roundToInt())
}

@OptIn(ExperimentalRestorationApi::class)
internal class LabViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application
    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val cancelled = AtomicBoolean(false)
    private val restorationEngine = AndroidRestorationEngine()
    private val contentResolver get() = app.contentResolver
    private val cacheDir get() = app.cacheDir
    private val applicationInfo get() = app.applicationInfo
    private val assets get() = app.assets
    private val packageManager get() = app.packageManager
    private val packageName get() = app.packageName
    private val preferences = app.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
    private val savedOptions = LabPreferences(preferences)
    private val modelDir get() = File(app.filesDir, "models")
    private fun storedModel(hash: String, tile: Int) = File(modelDir, "strnet2-$hash-$tile.onnx")
    private var model: File? = null
    var modelHash by mutableStateOf("")
        private set
    var loadedModelTile by mutableStateOf<Int?>(null)
        private set
    private var image: Uri? = null
    private val analysisCache = ImageAnalysisCache()
    private val analysisGeneration = AtomicLong()
    @androidx.annotation.VisibleForTesting
    internal var inputAnalyzer: (Bitmap, () -> Boolean) -> ImageStateAnalysis = ::analyzeBitmap
    var imageAnalysis by mutableStateOf<ImageStateAnalysis?>(null)
        private set
    var analyzingImage by mutableStateOf(false)
        private set
    var runAnalysisSummary by mutableStateOf<String?>(null)
        private set
    var sourceSize by mutableStateOf<Pair<Int, Int>?>(null)
        private set
    private var currentBaseBitmap: Bitmap? = null
    private var output: RestorationOutput? = null
    private var preprocessingResult by mutableStateOf<PreprocessingResult?>(null)
    private var displayEnhanced by mutableStateOf<Bitmap?>(null)
    private var basePreprocessedPng: DiagnosticPng? = null
    private var borderDiagnostics by mutableStateOf<BorderDiagnostics?>(null)
    val preprocessingOnly get() = preprocessingResult != null
    private var diagnostics: RestorationDiagnostics? = null
    private var diagnosticExport: DiagnosticExport? = null
    private var retained: RecomposableRestoration? = null
    private var composition = QualityComposition()
    private var runParameters: org.json.JSONObject? = null
    // Display copies are independent of engine/diagnostic buffers. Published copies are GC-owned
    // so a Compose draw using an old snapshot can never observe a recycled bitmap.
    private var comparisonPreviews by mutableStateOf<Map<String, Bitmap>>(emptyMap())
    private var composedPreview by mutableStateOf<Bitmap?>(null)
    private var maskPreview by mutableStateOf<Bitmap?>(null)
    private var postPreviews by mutableStateOf<Map<QualityImage, Bitmap>>(emptyMap())
    var qualityStatistics by mutableStateOf<QualityStatistics?>(null)
        private set
    private var transientPreview by mutableStateOf<Map<QualityImage, Bitmap>?>(null)
    private var displayBase by mutableStateOf<Bitmap?>(null)
    private var displayFinal by mutableStateOf<Bitmap?>(null)
    @Volatile private var destroyed = false
    private var draggingThreshold by mutableStateOf(false)
    private val previewGeneration = java.util.concurrent.atomic.AtomicLong()
    private var previewRunning by mutableStateOf(false)
    private var recomposing by mutableStateOf(false)
    private var dragExactOnly = false
    private val adjustment = Runnable { applyComposition() }
    private val dragAdjustment = Runnable { requestDragPreview() }

    var config by mutableStateOf(LabConfig())
        private set
    var busy by mutableStateOf(false)
        private set
    var cancellable by mutableStateOf(false)
        private set
    var hasCache by mutableStateOf(false)
        private set
    var hasResult by mutableStateOf(false)
        private set
    var canClear by mutableStateOf(false)
        private set
    var canSave by mutableStateOf(false)
        private set
    var canExport by mutableStateOf(false)
        private set
    var page by mutableStateOf(0)
        private set
    var fullscreen by mutableStateOf(false)
        private set
    var status by mutableStateOf("未选择模型及图片。无网络权限。")
        private set
    var lastReport by mutableStateOf("")
        private set
    var benchmarkRounds by mutableStateOf<List<BenchmarkRound>>(emptyList())
        private set
    var benchmarkRequested by mutableStateOf(0)
        private set
    var selectedPolicy by mutableStateOf(savedOptions.composition())
        private set
    val modeIndex get() = selectedPolicy.mode.ordinal
    val thresholdStep get() = (selectedPolicy.handwritingThreshold * 20).roundToInt()
    val hardEraseStep get() = (selectedPolicy.hardEraseThreshold * 20).roundToInt()
    fun inputDistance(pixels: Int): Double? = output?.effectiveConfig?.let {
        pixels.toDouble() * it.inputWidth / it.inferenceWidth
    }
    fun inputArea(pixels: Int): Double? = output?.effectiveConfig?.let {
        pixels.toDouble() * it.inputWidth / it.inferenceWidth * it.inputHeight / it.inferenceHeight
    }
    val radiusInputScale get() = inputDistance(selectedPolicy.dilationRadius)
    val compositionSummary get() = selectedPolicy.let {
        "${it.mode.name} / ${it.handwritingThreshold}" +
            (if (it.mode == AiOutputMode.HYBRID) " / 擦白 ${it.hardEraseThreshold}" else "") +
            (if (it.hasMaskExpansion) {
                if (it.expansionMode == AiMaskExpansionMode.HYSTERESIS_CONNECTED) " / 连通 ${it.connectedMaxDistance}px"
                else " / 椭圆 ${it.dilationRadius}px"
            } else " / 无扩张") +
            (if (it.residualCleanup.enabled) " / 残留清理" else "") +
            (if (it.noiseCleanup.enabled) " / 小噪点清理" else "")
    }
    var compareIndex by mutableStateOf(savedOptions.comparison())
        private set
    var zoom by mutableStateOf(1f)
        private set
    var centerX by mutableStateOf(0.5f)
        private set
    var centerY by mutableStateOf(0.5f)
        private set

    var unavailableSavedBackend by mutableStateOf<String?>(null)
        private set
    val backends: List<Backend>
    val environment: String
    init {
        val libs = File(applicationInfo.nativeLibraryDir)
        val dsp = runCatching { Backend.configureDspPath(libs.absolutePath) }.exceptionOrNull()
        backends = Backend.available(libs.absolutePath)
        environment = "QNN 库: GPU=${File(libs, "libQnnGpu.so").isFile} / HTP=${File(libs, "libQnnHtp.so").isFile}\n" +
            "ORT 注册后端: ${ai.onnxruntime.OrtEnvironment.getAvailableProviders().joinToString()}" +
            (dsp?.let { "\nDSP 路径设置失败: ${it.message}" } ?: "")
        config = savedOptions.load(backends)
        val missing = savedOptions.missingBackend(backends)
        unavailableSavedBackend = missing
        val previousHash = preferences.getString("modelHash", null)
        val previousTile = preferences.getInt("modelTile", 512)
        val note = missing?.let { "上次后端 $it 当前不可用，请确认当前后端；" }.orEmpty()
        if (previousHash != null && previousHash.matches(Regex("[0-9a-f]{64}")) && previousTile in listOf(256, 512)) {
            status = note + "恢复上次模型…"
            controls(true, false)
            executor.execute {
                val recovered = runCatching {
                    check(modelDir.isDirectory || modelDir.mkdirs())
                    val target = storedModel(previousHash, previousTile)
                    val legacy = File(cacheDir, "strnet2.onnx")
                    if (!target.isFile) {
                        check(legacy.isFile) { "原缓存已不存在，请重新导入" }
                        val staging = File.createTempFile("migrate-", ".onnx", modelDir)
                        try {
                            legacy.copyTo(staging, overwrite = true)
                            val pkg = ModelPackage("lab-imported", "1", previousHash, staging, previousTile)
                            require(restorationEngine.validateModel(pkg) is ModelValidationResult.Valid) { "旧模型校验失败" }
                            java.nio.file.Files.move(staging.toPath(), target.toPath(),
                                java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                            legacy.delete()
                        } finally { staging.delete() }
                    }
                    ModelPackage("lab-imported", "1", previousHash, target, previousTile).verify()
                    target
                }
                runOnUiThread {
                    if (destroyed) return@runOnUiThread
                    recovered.onSuccess { file ->
                        model = file; modelHash = previousHash; loadedModelTile = previousTile
                        if (!preferences.contains("labConfigV1")) config = config.copy(importTile = previousTile)
                    }
                    status = note + recovered.fold({ "已恢复上次模型 SHA256: $previousHash" },
                        { "模型恢复失败，请重新导入（${it.javaClass.simpleName}）" })
                    controls(false)
                    restoreLastImage()
                }
            }
        } else {
            if (note.isNotBlank()) status = note
            restoreLastImage()
        }
    }

    val available get() = !busy && !draggingThreshold && !previewRunning && !destroyed
    val editable get() = available && !hasCache
    val grid: LabGrid? get() = sourceSize?.let { (w, h) ->
        labGrid(w, h, config.maxEdge, ProcessingProfile.SUPPORTED_SCALES[config.scaleIndex])
    }
    val haloOptions: List<Int> get() {
        val tile = loadedModelTile ?: return QualityInferenceOptions.SUPPORTED_HALOS
        return QualityInferenceOptions.SUPPORTED_HALOS.filter { it < tile / 2 }
    }
    val canPreprocess get() = editable && image != null && grid?.valid == true
    val canRun get() = editable && unavailableSavedBackend == null && loadedModelTile != null &&
        config.halo in haloOptions && sourceSize != null && grid?.valid == true
    val canAdjust get() = (!busy || recomposing) && hasCache && !destroyed
    val comparisonNames = LabComparison.entries.map { it.label }
    val availableComparisons get() = LabComparison.entries.filter {
        when (it) {
            LabComparison.ORIGINAL_PREPROCESSED -> true
            LabComparison.BASE_ENHANCED -> displayEnhanced != null
            LabComparison.BORDER_BEFORE_AFTER -> borderPreview(BorderImage.AFTER) != null
            LabComparison.BORDER_MASKS -> borderPreview(BorderImage.REMOVED) != null
            LabComparison.EDGE_SHADOW -> borderPreview(BorderImage.SHADOW) != null
            LabComparison.ORIGINAL_COLOR, LabComparison.COLOR_MASK ->
                comparisonPreviews.containsKey("color")
            else -> !preprocessingOnly && when (it) {
                LabComparison.THRESHOLD_EXPANDED -> selectedPolicy.mode != AiOutputMode.FULL
                LabComparison.SCORE_HARD -> selectedPolicy.mode in listOf(AiOutputMode.HARD_ERASE, AiOutputMode.HYBRID)
                LabComparison.INPUT_RESIDUAL -> selectedPolicy.residualCleanup.enabled
                LabComparison.INPUT_NOISE -> selectedPolicy.noiseCleanup.enabled
                else -> true
            }
        }
    }
    val comparisonGrid: Pair<Int, Int>? get() {
        val baseGrid = LabComparison.entries[compareIndex].baseGrid
        val cfg = output?.effectiveConfig
        if (cfg != null) return if (baseGrid) cfg.inputWidth to cfg.inputHeight else cfg.inferenceWidth to cfg.inferenceHeight
        val bitmap = preprocessingResult?.let { if (baseGrid) it.original else it.bitmap }
        return bitmap?.let { it.width to it.height }
    }
    private fun borderPreview(kind: BorderImage) = borderDiagnostics?.previews?.get(kind)

    val pair: Pair<Bitmap?, Bitmap?> get() {
        val images = comparisonPreviews
        return when (compareIndex) {
            1 -> images["input"] to images["raw"]
            2 -> images["raw"] to (transientPreview?.get(QualityImage.COMPOSED) ?: composedPreview)
            3 -> images["original"] to images["color"]
            4 -> images["score"] to (transientPreview?.get(QualityImage.THRESHOLD_MASK) ?: maskPreview)
            5 -> images["colorMask"] to images["color"]
            6 -> displayBase to displayFinal
            7 -> (transientPreview?.get(QualityImage.THRESHOLD_MASK) ?: maskPreview) to (transientPreview?.get(QualityImage.EFFECTIVE_MASK) ?: postPreviews[QualityImage.EFFECTIVE_MASK])
            8 -> images["score"] to (transientPreview?.get(QualityImage.HARD_ERASE_MASK) ?: postPreviews[QualityImage.HARD_ERASE_MASK])
            9 -> images["input"] to (transientPreview?.get(QualityImage.ACTUAL_ERASED_MASK) ?: postPreviews[QualityImage.ACTUAL_ERASED_MASK])
            10 -> images["input"] to postPreviews[QualityImage.RESIDUAL_CLEANUP_MASK]
            11 -> images["input"] to postPreviews[QualityImage.NOISE_CLEANUP_MASK]
            LabComparison.ORIGINAL_PREPROCESSED.ordinal -> displayBase to images["input"]
            LabComparison.BASE_ENHANCED.ordinal -> displayBase to displayEnhanced
            LabComparison.BORDER_BEFORE_AFTER.ordinal -> borderPreview(BorderImage.BEFORE) to borderPreview(BorderImage.AFTER)
            LabComparison.BORDER_MASKS.ordinal -> borderPreview(BorderImage.CANDIDATE) to borderPreview(BorderImage.REMOVED)
            LabComparison.EDGE_SHADOW.ordinal -> borderPreview(BorderImage.BEFORE) to borderPreview(BorderImage.SHADOW)
            else -> images["input"] to (transientPreview?.get(QualityImage.COMPOSED) ?: composedPreview)
        }
    }

    fun updateConfig(change: (LabConfig) -> LabConfig) {
        if (editable) {
            val updated = change(config)
            val recommendation = imageAnalysis?.recommended
            if (preprocessingOnly && config.preprocessingKey(recommendation) != updated.preprocessingKey(recommendation)) {
                clearRunArtifacts()
                controls(false)
                status = "参数已修改，请重新执行预处理"
                lastReport = ""
            }
            val inputChanged = config.maxEdge != updated.maxEdge
            config = updated
            if (inputChanged) requestImageAnalysis()
            savedOptions.save(config, backends, unavailableSavedBackend)
        }
    }
    fun selectBackend(index: Int) {
        if (!editable || index !in backends.indices) return
        config = config.copy(backendIndex = index)
        unavailableSavedBackend = null
        savedOptions.save(config, backends)
    }
    fun resetOptions() {
        if (!editable) return
        val defaults = LabConfig(importTile = loadedModelTile ?: 512)
        val recommendation = imageAnalysis?.recommended
        if (preprocessingOnly && config.preprocessingKey(recommendation) != defaults.preprocessingKey(recommendation)) {
            clearRunArtifacts()
            lastReport = ""
        }
        val inputChanged = config.maxEdge != defaults.maxEdge
        config = defaults
        if (inputChanged) requestImageAnalysis()
        unavailableSavedBackend = null
        selectedPolicy = QualityComposition()
        if (!preprocessingOnly) compareIndex = 0
        savedOptions.save(config, backends)
        savedOptions.saveComposition(selectedPolicy)
        if (!preprocessingOnly) savedOptions.saveComparison(compareIndex)
        resetZoom()
        status = "已恢复默认实验参数；模型和图片保留"
        controls(false)
    }
    fun navigate(target: Int) { finishThreshold(); page = target; fullscreen = false }
    fun showFullscreen(value: Boolean) { fullscreen = value && hasResult }
    fun selectComparison(index: Int) {
        if (LabComparison.entries.getOrNull(index) !in availableComparisons || index == compareIndex) return
        val from = LabComparison.entries[compareIndex]
        val to = LabComparison.entries[index]
        val edgeComparison = from.edgeComparison || to.edgeComparison
        val sameGrid = from.baseGrid == to.baseGrid || config.scaleIndex == 0
        compareIndex = index
        savedOptions.saveComparison(index)
        if (!edgeComparison || !sameGrid) resetZoom()
        // A running drag preview belongs to the old visible pair. Never invalidate
        // the full-grid commit just because the user changes the comparison.
        if (draggingThreshold && !recomposing) {
            transientPreview = null
            previewGeneration.incrementAndGet()
            handler.removeCallbacks(dragAdjustment)
            if (!dragExactOnly) handler.post(dragAdjustment)
        }
    }
    private fun ensureComparison() {
        if (LabComparison.entries[compareIndex] !in availableComparisons) {
            compareIndex = availableComparisons.first().ordinal
            if (!preprocessingOnly) savedOptions.saveComparison(compareIndex)
        }
    }
    fun resetZoom() { zoom = 1f; centerX = 0.5f; centerY = 0.5f }
    fun updateViewport(newZoom: Float, x: Float, y: Float) {
        zoom = newZoom.coerceIn(1f, 8f)
        centerX = if (zoom == 1f) 0.5f else x.coerceIn(0f, 1f)
        centerY = if (zoom == 1f) 0.5f else y.coerceIn(0f, 1f)
    }
    fun cancel() {
        if (!cancellable) return
        cancelled.set(true)
    }
    fun clearResult() = clearResult(true)
    fun clearResult(returnToProcess: Boolean) {
        if (!available) return
        clearRunArtifacts()
        status = "结果已清理；可修改推理参数"
        controls(false)
        if (returnToProcess) page = 0
    }
    fun changeMode(index: Int) {
        if (!canAdjust || draggingThreshold) return
        val mode = AiOutputMode.entries.getOrNull(index) ?: return
        updatePolicy(selectedPolicy.copy(mode = mode, hardEraseThreshold =
            if (mode == AiOutputMode.HYBRID) maxOf(selectedPolicy.hardEraseThreshold, selectedPolicy.handwritingThreshold) else selectedPolicy.hardEraseThreshold))
    }
    fun changeThreshold(value: Int) {
        if (!canAdjust || modeIndex == 0) return
        if (thresholdStep == value) return
        val threshold = value.coerceIn(0, 20) / 20f
        dragPolicy(selectedPolicy.copy(handwritingThreshold = threshold, hardEraseThreshold =
            if (modeIndex == AiOutputMode.HYBRID.ordinal) maxOf(selectedPolicy.hardEraseThreshold, threshold) else selectedPolicy.hardEraseThreshold))
    }
    fun changeHardThreshold(value: Int) {
        if (!canAdjust || modeIndex != AiOutputMode.HYBRID.ordinal) return
        val threshold = value.coerceIn(0, 20) / 20f
        dragPolicy(selectedPolicy.copy(hardEraseThreshold = threshold, handwritingThreshold = minOf(selectedPolicy.handwritingThreshold, threshold)))
    }
    fun changeExpansion(mode: AiMaskExpansionMode) {
        if (canAdjust && !draggingThreshold) updatePolicy(selectedPolicy.copy(expansionMode = mode,
            connectedSeedThreshold = if (mode == AiMaskExpansionMode.HYSTERESIS_CONNECTED)
                maxOf(selectedPolicy.connectedSeedThreshold, selectedPolicy.connectedCandidateThreshold)
            else selectedPolicy.connectedSeedThreshold))
    }
    fun changeExpansionTarget(target: AiMaskExpansionTarget) {
        if (canAdjust && !draggingThreshold) updatePolicy(selectedPolicy.copy(expansionTarget = target))
    }
    fun changeRadius(radius: Int) {
        if (canAdjust) dragPolicy(selectedPolicy.copy(dilationRadius = radius.coerceIn(0, 8)), exactOnly = true)
    }
    fun changeP2(drag: Boolean = false, change: (QualityComposition) -> QualityComposition) {
        if (!canAdjust || (!drag && draggingThreshold)) return
        val next = change(selectedPolicy)
        if (drag) dragPolicy(next, exactOnly = true) else updatePolicy(next)
    }
    private fun updatePolicy(policy: QualityComposition) {
        if (selectedPolicy == policy) return
        selectedPolicy = policy
        previewGeneration.incrementAndGet()
        ensureComparison()
        if (recomposing) status = "参数已调整，准备重新合成" else applyComposition()
    }
    private fun dragPolicy(policy: QualityComposition, exactOnly: Boolean = false) {
        if (policy == selectedPolicy) return
        selectedPolicy = policy
        draggingThreshold = true
        dragExactOnly = exactOnly || policy.hasSpatialPostprocessing || composition.hasSpatialPostprocessing
        if (!recomposing) controls(false)
        status = if (dragExactOnly) "参数已调整，松手后精确合成" else "阈值预览（松手后生成完整结果）"
        previewGeneration.incrementAndGet()
        handler.removeCallbacks(dragAdjustment)
        if (!dragExactOnly) handler.postDelayed(dragAdjustment, 70)
    }
    fun finishThreshold() {
        if (!draggingThreshold) return
        draggingThreshold = false
        dragExactOnly = false
        handler.removeCallbacks(adjustment)
        handler.removeCallbacks(dragAdjustment)
        previewGeneration.incrementAndGet()
        if (!busy) applyComposition()
    }

    private fun controls(value: Boolean, allowCancel: Boolean = value) {
        busy = value
        cancellable = allowCancel
        hasCache = retained != null
        hasResult = output != null || preprocessingOnly
        canClear = available && (retained != null || currentBaseBitmap != null || preprocessingOnly)
        val pending = retained != null && selectedComposition() != composition
        canSave = available && !pending && (output != null || preprocessingOnly)
        canExport = available && !pending && (diagnosticExport != null || preprocessingOnly)
        if (available && pending && !destroyed) {
            handler.removeCallbacks(adjustment)
            handler.post(adjustment)
        }
    }
    private fun selectedComposition() = selectedPolicy
    private fun runOnUiThread(block: () -> Unit) { handler.post { block() } }
    private fun displayPreview(source: Bitmap): Bitmap {
        val ratio = min(1.0, 1600.0 / max(source.width, source.height))
        val preview = Bitmap.createScaledBitmap(source, max(1, (source.width * ratio).roundToInt()),
            max(1, (source.height * ratio).roundToInt()), false)
        return if (preview === source) checkNotNull(source.copy(Bitmap.Config.ARGB_8888, false)) else preview
    }
    private fun clearRunArtifacts() {
        handler.removeCallbacks(adjustment)
        handler.removeCallbacks(dragAdjustment)
        previewGeneration.incrementAndGet()
        draggingThreshold = false
        dragExactOnly = false
        resetZoom()
        fullscreen = false
        val initialBitmap = retained?.initialOutput?.bitmap
        retained?.close()
        retained = null
        transientPreview = null
        comparisonPreviews = emptyMap()
        composedPreview = null
        maskPreview = null
        postPreviews = emptyMap()
        qualityStatistics = null
        displayBase = null
        displayFinal = null
        displayEnhanced = null
        basePreprocessedPng?.close()
        basePreprocessedPng = null
        if (preprocessingResult == null) borderDiagnostics?.close()
        borderDiagnostics = null
        preprocessingResult?.close()
        preprocessingResult = null
        runParameters = null
        runAnalysisSummary = null
        val prevOut = output
        val prevDiag = diagnostics
        val prevBase = currentBaseBitmap
        output = null
        diagnostics = null
        diagnosticExport = null
        currentBaseBitmap = null
        prevDiag?.dispose()
        listOfNotNull(prevOut?.bitmap, initialBitmap).distinct().forEach {
            if (!it.isRecycled) it.recycle()
        }
        if (prevBase != null && !prevBase.isRecycled) prevBase.recycle()
    }

    private fun restoreLastImage() {
        val last = preferences.getString("lastImageUri", null) ?: return
        selectImage(Uri.parse(last), restoring = true)
    }

    fun selectImage(uri: Uri) = selectImage(uri, restoring = false)

    private fun selectImage(uri: Uri, restoring: Boolean) {
        if (!editable) return
        clearRunArtifacts()
        analysisGeneration.incrementAndGet()
        imageAnalysis = null
        analyzingImage = false
        image = uri
        sourceSize = null
        val priorStatus = status
        status = "读取图片尺寸…"
        controls(true, false)
        executor.execute {
            val measured = runCatching {
                var size: Pair<Int, Int>? = null
                val tiny = ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { decoder, info, _ ->
                    size = info.size.width to info.size.height
                    decoder.setTargetSize(1, 1)
                }
                tiny.recycle()
                checkNotNull(size)
            }
            val previous = preferences.getString("lastImageUri", null)
            val persist = measured.isSuccess && uri.scheme == "content" && runCatching {
                contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                true
            }.getOrDefault(false)
            if (persist) preferences.edit().putString("lastImageUri", uri.toString()).apply()
            else preferences.edit().remove("lastImageUri").apply()
            if (previous != null && (!persist || previous != uri.toString())) {
                runCatching { contentResolver.releasePersistableUriPermission(Uri.parse(previous),
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            }
            runOnUiThread {
                if (destroyed) return@runOnUiThread
                sourceSize = measured.getOrNull()
                if (measured.isFailure) image = null
                status = measured.fold({
                    (if (restoring) "已恢复上次图片" else "图片已选择") +
                        if (persist) "" else "（未取得长期访问权限，下次需重新选择）"
                }, { if (restoring) "上次图片已不可访问，请重新选择" else "读取图片尺寸失败：${it.javaClass.simpleName}" })
                if (restoring) status = priorStatus + "；" + status
                if (measured.isSuccess) requestImageAnalysis()
                controls(false)
            }
        }
    }
    fun saveZip(uri: Uri) {
        if (!canExport) return
        val writer = diagnosticExport?.let { it::writeTo }
            ?: preprocessingResult?.let { it::writeTo } ?: return
        controls(true, false)
        executor.execute {
            var temp: File? = null
            try {
                val archive = File.createTempFile("quality-", ".zip", cacheDir)
                temp = archive
                archive.outputStream().use { writer(it) }
                checkNotNull(contentResolver.openOutputStream(uri, "wt")).use { dest ->
                    archive.inputStream().use { it.copyTo(dest) }
                }
                runOnUiThread { status += "\n已保存画质实验 ZIP"; controls(false) }
            } catch (e: Exception) {
                runOnUiThread { status += "\n导出失败（请删除不完整的目标文件）: ${e.message}"; controls(false) }
            } catch (e: OutOfMemoryError) {
                runOnUiThread { status += "\n导出内存不足，请降低图像尺寸；请删除不完整的目标文件"; controls(false) }
            } finally { temp?.delete() }
        }
    }
    fun savePng(uri: Uri) {
        if (!canSave) return
        val bitmap = output?.bitmap ?: preprocessingResult?.bitmap ?: return
        controls(true, false)
        executor.execute {
            try {
                checkNotNull(contentResolver.openOutputStream(uri, "wt")).use {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
                runOnUiThread { status += "\n已保存 PNG (${bitmap.width}×${bitmap.height})"; controls(false) }
            } catch (e: Exception) {
                runOnUiThread { status += "\n保存失败: ${e.message}"; controls(false) }
            }
        }
    }

    private fun makeComparisonPreviews(vararg images: Pair<String, Bitmap?>): Map<String, Bitmap> {
        val result = mutableMapOf<String, Bitmap>()
        try {
            for ((name, source) in images) {
                if (source == null) continue
                if (cancelled.get()) throw CancellationException()
                result[name] = displayPreview(source)
            }
            return result
        } catch (t: Throwable) {
            result.values.forEach { it.recycle() }
            throw t
        }
    }

    private fun previewKinds(policy: QualityComposition) = buildList {
        add(QualityImage.COMPOSED)
        add(QualityImage.THRESHOLD_MASK)
        if (policy.mode != AiOutputMode.FULL) add(QualityImage.EFFECTIVE_MASK)
        if (policy.mode == AiOutputMode.HARD_ERASE || policy.mode == AiOutputMode.HYBRID) add(QualityImage.HARD_ERASE_MASK)
        add(QualityImage.ACTUAL_ERASED_MASK)
        if (policy.residualCleanup.enabled) add(QualityImage.RESIDUAL_CLEANUP_MASK)
        if (policy.noiseCleanup.enabled) add(QualityImage.NOISE_CLEANUP_MASK)
    }

    private fun makePreview(cache: RecomposableRestoration, policy: QualityComposition,
        kinds: List<QualityImage>, maxEdge: Int, stop: () -> Boolean): Map<QualityImage, Bitmap> {
        val images = mutableMapOf<QualityImage, Bitmap>()
        try {
            cache.renderBatch(policy, kinds, maxEdge, cancelled = stop) { kind, bitmap -> images[kind] = bitmap }
            return images
        } catch (t: Throwable) { images.values.forEach { it.recycle() }; throw t }
    }

    private fun requestDragPreview() {
        val cache = retained ?: return
        if (!draggingThreshold || busy || destroyed || previewRunning || dragExactOnly || selectedPolicy.hasSpatialPostprocessing) return
        val ticket = previewGeneration.get()
        val policy = selectedComposition()
        if (policy.hasSpatialPostprocessing) return
        val kinds = LabComparison.entries[compareIndex].dragPreviewKinds()
        if (kinds.isEmpty()) return
        previewRunning = true
        executor.execute {
            val images = try {
                makePreview(cache, policy, kinds, maxEdge = 1200, stop = { previewGeneration.get() != ticket })
            } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
            runOnUiThread {
                previewRunning = false
                if (!destroyed && draggingThreshold && !busy && retained === cache && previewGeneration.get() == ticket) {
                    if (images != null) {
                        transientPreview = images
                    }
                } else {
                    images?.values?.forEach { it.recycle() }
                    if (!destroyed && draggingThreshold && !busy && retained != null) {
                        handler.removeCallbacks(dragAdjustment)
                        handler.post(dragAdjustment)
                    }
                }
                if (!destroyed && !busy && !draggingThreshold) controls(false)
            }
        }
    }

    private fun finishObsoleteComposition() {
        recomposing = false
        controls(false)
        if (draggingThreshold && !dragExactOnly) {
            handler.removeCallbacks(dragAdjustment)
            handler.post(dragAdjustment)
        } else if (!draggingThreshold) {
            applyComposition()
        }
    }

    private fun applyComposition() {
        val cache = retained ?: return
        if (busy || destroyed || draggingThreshold) return
        handler.removeCallbacks(adjustment)
        val ticket = previewGeneration.incrementAndGet()
        handler.removeCallbacks(dragAdjustment)
        val policy = selectedComposition()
        if (policy == composition) {
            transientPreview = null
            status = lastReport
            controls(false)
            return
        }
        // Keep the last published drag preview visible until the full replacement is ready.
        // The generation change prevents late drag work from overwriting the commit.
        cancelled.set(false)
        recomposing = true
        controls(true)
        status = "重新合成（不调用模型）…"
        executor.execute {
            var result: RestorationOutput? = null
            val previews = mutableMapOf<QualityImage, Bitmap>()
            var stats: QualityStatistics? = null
            var finalPreview: Bitmap? = null
            try {
                val recomposed = cache.recomposeWithPreviews(policy, previewKinds(policy),
                    cancelled = { cancelled.get() || previewGeneration.get() != ticket }, onStatistics = { stats = it }) { kind, bitmap -> previews[kind] = bitmap }
                val out = recomposed.output
                result = out
                val images = previews.getValue(QualityImage.COMPOSED) to previews.getValue(QualityImage.THRESHOLD_MASK)
                val finalImage = displayPreview(out.bitmap)
                finalPreview = finalImage
                val report = out.execution.diagnosticSummary + "\n重新合成 ${policy.mode.name} / ${policy.handwritingThreshold} / 擦白 ${policy.hardEraseThreshold} / ${policy.expansionMode.name} ${policy.effectiveDilationRadius}px ${policy.expansionTarget.name} · ${recomposed.recompositionMs}ms · 无模型执行" +
                    "\n连通：seed=${policy.connectedSeedThreshold}, candidate=${policy.connectedCandidateThreshold}, maxDistance=${policy.effectiveConnectedMaxDistance}px, nearInk=${policy.connectedRestrictNearOriginalInk}" +
                    "\n残留：${policy.residualCleanup}；噪点：${policy.noiseCleanup}"
                val export = DiagnosticExport(out, checkNotNull(diagnostics), checkNotNull(runParameters), report,
                    currentBaseBitmap?.takeIf { out.effectiveConfig.profile.scale > 1.0 || basePreprocessedPng != null ||
                        borderDiagnostics?.files?.containsKey(BorderImage.AFTER) == true },
                    cache, policy, recomposed.recompositionMs, basePreprocessed = basePreprocessedPng,
                    borderImages = borderDiagnostics?.files.orEmpty())
                runOnUiThread {
                    if (destroyed) {
                        out.bitmap.recycle(); previews.values.forEach { it.recycle() }; finalImage.recycle()
                        return@runOnUiThread
                    }
                    if (previewGeneration.get() != ticket || cancelled.get()) {
                        out.bitmap.recycle(); previews.values.forEach { it.recycle() }; finalImage.recycle()
                        if (previewGeneration.get() != ticket) finishObsoleteComposition()
                        else {
                            recomposing = false
                            selectedPolicy = composition
                            ensureComparison()
                            transientPreview = null
                            status = "重新合成已取消"
                            controls(false)
                        }
                        return@runOnUiThread
                    }
                    recomposing = false
                    val old = output
                    output = out
                    composition = policy
                    savedOptions.saveComposition(policy)
                    composedPreview = images.first
                    maskPreview = images.second
                    postPreviews = previews.filterKeys { it != QualityImage.COMPOSED && it != QualityImage.THRESHOLD_MASK }
                    qualityStatistics = stats
                    transientPreview = null
                    diagnosticExport = export
                    displayFinal = finalImage
                    old?.bitmap?.takeIf { it !== cache.initialOutput.bitmap }?.recycle()
                    lastReport = report; status = report; controls(false)
                }
                result = null
                finalPreview = null
            } catch (t: Throwable) {
                result?.bitmap?.recycle()
                previews.values.forEach { it.recycle() }; finalPreview?.recycle()
                runOnUiThread {
                    if (!destroyed) {
                        if (previewGeneration.get() != ticket) {
                            finishObsoleteComposition()
                            return@runOnUiThread
                        }
                        recomposing = false
                        transientPreview = null
                        selectedPolicy = composition
                        ensureComparison()
                        status = if (t is CancellationException && cancelled.get()) "重新合成已取消"
                        else "重新合成失败：${t.message}"
                        controls(false)
                    }
                }
            }
        }
    }

    fun importModel(uri: Uri, password: CharArray?) {
        if (!editable) { password?.fill('\u0000'); return }
        val block = config.importTile
        controls(true, false)
        executor.execute {
            try {
                check(modelDir.isDirectory || modelDir.mkdirs())
                val oldFile = model
                val staging = File.createTempFile("validate-model-", ".onnx", modelDir)
                val hash = try {
                    val importedHash = checkNotNull(contentResolver.openInputStream(uri)).use {
                        ModelFiles.importModel(it, staging, block, password)
                    }
                    val validation = restorationEngine.validateModel(ModelPackage("lab-imported", "1", importedHash, staging, block))
                    if (validation is ModelValidationResult.Invalid) throw InvalidImportedModel(validation.reason)
                    restorationEngine.signal(LifecycleSignal.MODEL_SWITCHED)
                    val file = storedModel(importedHash, block)
                    java.nio.file.Files.move(staging.toPath(), file.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                    check(preferences.edit().putString("modelHash", importedHash).putInt("modelTile", block).commit()) { "模型配置写入失败" }
                    if (oldFile != file) oldFile?.delete()
                    File(cacheDir, "strnet2.onnx").delete()
                    importedHash
                } finally { staging.delete() }
                runOnUiThread {
                    if (!preprocessingOnly) clearRunArtifacts()
                    model = storedModel(hash, block); modelHash = hash; loadedModelTile = block
                    status = "模型 SHA256: $hash"; controls(false)
                }
            } catch (e: InvalidImportedModel) {
                val message = when (e.reason) {
                    ModelValidationFailure.INCOMPATIBLE_CONTRACT -> "模型输入/输出张量与所选分块不匹配"
                    ModelValidationFailure.SESSION_LOAD_FAILED -> "ONNX 文件无法加载，可能损坏或不兼容"
                    ModelValidationFailure.SHA256_MISMATCH -> "模型 SHA256 校验失败"
                    ModelValidationFailure.FILE_MISSING -> "模型文件不存在或不可读取"
                }
                runOnUiThread { status = "模型导入失败：$message；保留原模型"; controls(false) }
            } catch (e: Exception) {
                runOnUiThread { status = "模型导入失败（请检查密码、ZIP 内容、分块或文件）: ${e.javaClass.simpleName}"; controls(false) }
            } catch (e: OutOfMemoryError) {
                runOnUiThread { status = "模型验证内存不足；保留原模型"; controls(false) }
            } catch (e: LinkageError) {
                runOnUiThread { status = "模型验证原生库加载失败：${e.message}"; controls(false) }
            } finally { password?.fill('\u0000') }
        }
    }

    private class InvalidImportedModel(val reason: ModelValidationFailure) : Exception()

    fun deleteModel() {
        if (!editable || model == null) return
        val target = model ?: return
        controls(true, false)
        executor.execute {
            val deleted = runCatching {
                restorationEngine.signal(LifecycleSignal.MODEL_SWITCHED)
                check(!target.exists() || target.delete()) { "模型文件无法删除" }
                val legacy = File(cacheDir, "strnet2.onnx")
                check(!legacy.exists() || legacy.delete()) { "旧模型无法删除" }
                check(preferences.edit().remove("modelHash").remove("modelTile").commit())
            }
            runOnUiThread {
                if (deleted.isSuccess) {
                    model = null; modelHash = ""; loadedModelTile = null
                    status = "已移除模型；实验参数保留"
                } else status = "删除模型失败"
                controls(false)
            }
        }
    }

    fun releaseModelSession() {
        if (!available) return
        controls(true, false)
        executor.execute {
            val report = try {
                restorationEngine.releaseSession()
                "模型 Session 已释放，下一次将重新加载"
            } catch (e: Exception) {
                "释放 Session 失败: ${e.message}"
            }
            runOnUiThread { lastReport = report; status = report; controls(false) }
        }
    }

    fun probe() {
        if (!available || unavailableSavedBackend != null) return
        val selected = backends[config.backendIndex]
        val cores = config.threads
        controls(true, false)
        status = "硬件探针运行中：${selected.label}"
        executor.execute {
            val since = BackendDiagnostics.timestamp()
            val report = try {
                restorationEngine.releaseSession()
                val bytes = assets.open("backend-probe.b64").bufferedReader().use { android.util.Base64.decode(it.readText(), android.util.Base64.DEFAULT) }
                BackendDiagnostics.probe(bytes, cacheDir, applicationInfo.nativeLibraryDir, selected, cores)
            } catch (e: Exception) {
                "硬件探针失败：${selected.label}\n${e.message}\n" + BackendDiagnostics.nativeLogs(since)
            }
            runOnUiThread { lastReport = report; status = report; controls(false) }
        }
    }

    private data class DecodedLabImage(val bitmap: Bitmap, val width: Int, val height: Int)

    private fun decodeBase(uri: Uri, maxEdge: Int, factor: Double): DecodedLabImage {
        var decodedWidth = 0
        var decodedHeight = 0
        val source = ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { decoder, info, _ ->
            decodedWidth = info.size.width
            decodedHeight = info.size.height
            val actual = labGrid(decodedWidth, decodedHeight, maxEdge, factor)
            require(actual.valid) {
                "处理尺寸 ${actual.inferenceWidth}×${actual.inferenceHeight} 超过1200万像素，请降低倍率或基础最长边"
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize(actual.baseWidth, actual.baseHeight)
        }
        // Composite transparency on white before either mode or model sees the image.
        try {
            val flattened = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
            try {
                android.graphics.Canvas(flattened).apply {
                    drawColor(android.graphics.Color.WHITE)
                    drawBitmap(source, 0f, 0f, null)
                }
                return DecodedLabImage(flattened, decodedWidth, decodedHeight)
            } catch (failure: Throwable) {
                flattened.recycle()
                throw failure
            }
        } finally {
            source.recycle()
        }
    }

    private fun contentKey(uri: Uri, maxEdge: Int, stop: () -> Boolean): ImageAnalysisKey {
        val digest = MessageDigest.getInstance("SHA-256")
        checkNotNull(contentResolver.openInputStream(uri)) { "无法读取分析输入" }.use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                if (stop()) throw CancellationException()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return ImageAnalysisKey(digest.digest().joinToString("") { "%02x".format(it) }, maxEdge)
    }

    private fun <T> attemptAnalysis(onFailure: () -> T, block: () -> T): T = try {
        block()
    } catch (failure: CancellationException) {
        throw failure
    } catch (_: Exception) {
        onFailure()
    } catch (_: OutOfMemoryError) {
        onFailure()
    }

    private fun requestImageAnalysis() {
        val ticket = analysisGeneration.incrementAndGet()
        val uri = image ?: return
        val maxEdge = config.maxEdge
        imageAnalysis = null
        analyzingImage = true
        executor.execute {
            // Input changes retire analysis. The run's cancellation flag only belongs
            // to the queued preprocessing or inference job.
            val stop = { destroyed || analysisGeneration.get() != ticket }
            if (stop()) return@execute
            val start = android.os.SystemClock.elapsedRealtime()
            val analysis = try {
                attemptAnalysis({ ImageStateAnalysis.failure(android.os.SystemClock.elapsedRealtime() - start) }) {
                    val key = contentKey(uri, maxEdge, stop)
                    analysisCache.getOrAnalyze(key) {
                        val decoded = decodeBase(uri, maxEdge, 1.0)
                        try {
                            check(contentKey(uri, maxEdge, stop) == key) { "分析输入已变化" }
                            inputAnalyzer(decoded.bitmap, stop)
                        } finally {
                            decoded.bitmap.recycle()
                        }
                    }
                }
            } catch (_: CancellationException) {
                return@execute
            }
            runOnUiThread {
                if (!stop()) {
                    imageAnalysis = analysis
                    analyzingImage = false
                }
            }
        }
    }

    private fun decodeForRun(
        uri: Uri, settings: LabConfig, factor: Double, ticket: Long
    ): Pair<DecodedLabImage, PreprocessingDecision> {
        val stop = { destroyed || cancelled.get() }
        if (stop()) throw CancellationException()
        val start = android.os.SystemClock.elapsedRealtime()
        val key = attemptAnalysis({ null }) { contentKey(uri, settings.maxEdge, stop) }
        val decoded = decodeBase(uri, settings.maxEdge, factor)
        try {
            if (stop()) throw CancellationException()
            val analysis = attemptAnalysis({ ImageStateAnalysis.failure(android.os.SystemClock.elapsedRealtime() - start) }) {
                // Compare the encoded content around decode so a provider replacing the same URI
                // cannot reuse a stale analysis. In that case analyze the already decoded run input.
                val currentKey = if (key == null) null else attemptAnalysis({ null }) {
                    contentKey(uri, settings.maxEdge, stop)
                }
                if (key == null || currentKey != key) {
                    inputAnalyzer(decoded.bitmap, stop)
                } else {
                    analysisCache.getOrAnalyze(key) { inputAnalyzer(decoded.bitmap, stop) }
                }
            }
            runOnUiThread {
                if (!stop() && analysisGeneration.get() == ticket) {
                    sourceSize = decoded.width to decoded.height
                    imageAnalysis = analysis
                    analyzingImage = false
                }
            }
            return decoded to PreprocessingDecision(settings.preprocessing, analysis, settings.colorOptions())
        } catch (failure: Throwable) {
            decoded.bitmap.recycle()
            throw failure
        }
    }

    private fun profileFor(settings: LabConfig): ProcessingProfile? {
        val win = if (settings.binarizationEnabled) settings.window.toIntOrNull() else 101
        val off = if (settings.binarizationEnabled) settings.offset.toIntOrNull() else 10
        if (win == null || win !in 11..151 || win % 2 == 0 || off == null || off !in 0..30) {
            status = "窗口须为11–151奇数；偏移0–30"
            return null
        }
        return ProcessingProfile.experimental(
            window = win,
            offset = off,
            scale = ProcessingProfile.SUPPORTED_SCALES[settings.scaleIndex],
            interpolation = ScaleInterpolation.entries[settings.interpolationIndex],
            scaleWindow = settings.binarizationEnabled && settings.scaleWindow
        )
    }

    fun preprocess() {
        if (!canPreprocess) return
        val uri = image ?: return
        val settings = config
        val profile = profileFor(settings) ?: return
        val analysisTicket = analysisGeneration.get()
        cancelled.set(false)
        clearRunArtifacts()
        controls(true)
        status = "正在执行${settings.preprocessing.label}…"
        lastReport = ""
        executor.execute {
            var base: Bitmap? = null
            var enhanced: EnhancementRun? = null
            var cleanedBitmap: Bitmap? = null
            val borderImages = BorderDiagnostics()
            var prepared: ExperimentalImagePreprocessing.ModelInput? = null
            var enhancedPng: DiagnosticPng? = null
            var inferenceOriginalPng: DiagnosticPng? = null
            var previews: Map<String, Bitmap> = emptyMap()
            var before: Bitmap? = null
            var enhancedPreview: Bitmap? = null
            var published = false
            try {
                val (decoded, decision) = decodeForRun(uri, settings, profile.scale, analysisTicket)
                val original = decoded.bitmap
                base = original
                if (cancelled.get()) throw CancellationException()
                val start = android.os.SystemClock.elapsedRealtime()
                if (decision.enhance) {
                    enhanced = enhanceDocument(original, settings.enhancement, cancelled::get)
                }
                val enhancedSource = enhanced?.bitmap ?: original
                if (enhanced != null) {
                    enhancedPng = DiagnosticPng.capture(cacheDir, enhancedSource)
                    enhancedPreview = displayPreview(enhancedSource)
                }
                val border = borderImages.run(original, enhancedSource, settings.border, cacheDir, true,
                    cancelled::get, { message -> runOnUiThread { status = message } }, ::displayPreview,
                    beforePng = enhancedPng, beforePreview = enhancedPreview)
                val modelSource = border?.bitmap ?: enhancedSource
                if (modelSource !== enhancedSource) {
                    cleanedBitmap = modelSource
                    enhanced?.bitmap?.recycle()
                }
                val stages = ExperimentalImagePreprocessing.prepare(modelSource, profile, decision.binarize,
                    decision.color, cancelled::get)
                prepared = stages
                val elapsed = android.os.SystemClock.elapsedRealtime() - start
                if (cancelled.get()) throw CancellationException()
                val result = stages.modelInput
                if (profile.scale != 1.0) {
                    inferenceOriginalPng = DiagnosticPng.capture(cacheDir, stages.inferenceOriginal)
                }
                before = displayPreview(original)
                previews = makeComparisonPreviews("input" to result,
                    "original" to stages.inferenceOriginal.takeIf { stages.colorResult != null },
                    "color" to stages.colorResult, "colorMask" to stages.colorMask)
                stages.releaseInferenceOriginal()
                val report = "仅执行预处理 · ${decision.effective.label} · ${result.width}×${result.height} · ${elapsed}ms" +
                    (enhanced?.let { "\n${it.report}" } ?: "") +
                    (border?.let { "\n${it.report.summary}" } ?: "") + "\n" + decision.summary
                val metadata = org.json.JSONObject().apply {
                    put("schema_version", 1)
                    put("run_kind", "preprocessing_only")
                    put("preprocessing_ms", elapsed)
                    put("source_width", decoded.width)
                    put("source_height", decoded.height)
                    put("width", result.width)
                    put("height", result.height)
                    if (decision.binarize) put("scale", profile.scale)
                    recordPreprocessing(settings, profile, original, result.width, result.height, stages.effectiveWindow,
                        stages.scaleMs, enhanced, border?.report, stages.colorPreeraseMs, decision)
                    if (decision.binarize && profile.scale == 1.0) put("interpolation", profile.interpolation.name)
                }
                val snapshot = PreprocessingResult(original, stages, enhancedPng, inferenceOriginalPng, borderImages, metadata, report)
                runOnUiThread {
                    if (destroyed || cancelled.get()) {
                        snapshot.close()
                        borderImages.previews.values.forEach { it.recycle() }
                        before?.recycle()
                        enhancedPreview?.recycle()
                        previews.values.forEach { it.recycle() }
                        if (!destroyed) { status = "预处理已取消"; controls(false) }
                        return@runOnUiThread
                    }
                    preprocessingResult = snapshot
                    borderDiagnostics = borderImages
                    runAnalysisSummary = decision.summary
                    comparisonPreviews = previews
                    displayBase = before
                    displayEnhanced = enhancedPreview
                    compareIndex = LabComparison.ORIGINAL_PREPROCESSED.ordinal
                    page = 1
                    lastReport = report
                    status = report
                    controls(false)
                }
                published = true
            } catch (failure: Throwable) {
                runOnUiThread {
                    if (destroyed) return@runOnUiThread
                    status = when (failure) {
                        is CancellationException -> "预处理已取消"
                        is OutOfMemoryError -> "预处理内存不足，请缩小图像"
                        is LinkageError -> "无法加载 OpenCV 原生库：${failure.message}"
                        else -> "预处理失败：${failure.message}"
                    }
                    lastReport = status
                    controls(false)
                }
                if (failure is Error && failure !is OutOfMemoryError && failure !is LinkageError) throw failure
            } finally {
                if (!published) {
                    prepared?.close()
                    base?.recycle()
                    enhancedPng?.close()
                    inferenceOriginalPng?.close()
                    borderImages.discard()
                    previews.values.forEach { it.recycle() }
                    before?.recycle()
                    enhancedPreview?.recycle()
                }
                cleanedBitmap?.recycle()
                enhanced?.bitmap?.takeUnless { it.isRecycled }?.recycle()
            }
        }
    }

    fun start(repeat: Int = 1) {
        if (!canRun) return
        val file = model ?: return
        val uri = image ?: return
        val block = loadedModelTile ?: return
        val settings = config
        val maxEdge = settings.maxEdge
        val profile = profileFor(settings) ?: return
        val factor = profile.scale
        val analysisTicket = analysisGeneration.get()
        val cores = settings.threads
        val chosen = backends[settings.backendIndex]
        val noFallback = settings.strict
        val blendMode = BlendMode.entries[settings.blendIndex]
        val sampleEvery = settings.sampleEvery
        val reuse = settings.reuseSession
        val policy = selectedComposition()
        if (repeat > 1 && !reuse) {
            status = "连续测试请先勾选 Session 复用"; return
        }
        cancelled.set(false)
        clearRunArtifacts()
        selectedPolicy = policy
        if (repeat > 1) {
            benchmarkRequested = repeat
            benchmarkRounds = emptyList()
        }
        controls(true)
        status = "读取图片…"
        lastReport = ""
        executor.execute {
            val since = BackendDiagnostics.timestamp()
            val rounds = mutableListOf<BenchmarkRound>()
            var baseImage: Bitmap? = null
            fun partialReport(message: String): String =
                if (repeat == 1) message else RepeatBenchmark.summary(rounds, repeat) + "\n" + message +
                    "\n\n" + rounds.mapIndexed { i, r -> "第${i + 1}轮\n${r.log}" }.joinToString("\n\n") +
                    "\n模型 SHA256: " + modelHash
            try {
                if (cancelled.get()) throw CancellationException("已取消")
                if (!reuse || repeat > 1) restorationEngine.releaseSession()
                val modelPkg = ModelPackage("lab-imported", "1", modelHash, file, block)
                modelPkg.verify()
                val (decoded, decision) = decodeForRun(uri, settings, factor, analysisTicket)
                val enhance = decision.enhance
                val flattened = decoded.bitmap
                baseImage = flattened

                val runtime = RuntimeConfig(
                    selection = BackendSelection.EXPLICIT,
                    backend = chosen,
                    threads = cores,
                    strict = noFallback,
                    reuseSession = reuse,
                    nativeLibraryDir = applicationInfo.nativeLibraryDir,
                    cacheDir = cacheDir
                )
                val experimental = ExperimentalRestorationOptions(
                    blendMode = blendMode,
                    sampleEvery = sampleEvery,
                    quality = QualityInferenceOptions(
                        mirror = if (settings.mirror) MirrorEnhancement.HORIZONTAL_FLIP else MirrorEnhancement.NONE,
                        color = decision.color,
                        binarizationEnabled = decision.binarize,
                        halo = settings.halo
                    ),
                    composition = policy
                )

                for (index in 1..repeat) {
                    if (cancelled.get()) throw CancellationException("已取消")
                    var capturedDiagnostics: RestorationDiagnostics? = null
                    val progress: (Int, Int) -> Unit = { done, total ->
                        runOnUiThread {
                            status = "${if (repeat > 1) "第 $index/$repeat 轮 · " else ""}${chosen.label} 推理 $done / $total"
                        }
                    }
                    val initialPreviews = mutableMapOf<QualityImage, Bitmap>()
                    var initialStats: QualityStatistics? = null
                    val enhanced = if (enhance) {
                        runOnUiThread { status = "正在执行保色白底增强…" }
                        enhanceDocument(flattened, settings.enhancement, cancelled::get)
                    } else null
                    val enhancedSource = enhanced?.bitmap ?: flattened
                    val borderImages = BorderDiagnostics()
                    var border: BorderCleanupResult? = null
                    var enhancedPreview: Bitmap? = null
                    var enhancedPng: DiagnosticPng? = null
                    var pendingCache: RecomposableRestoration? = null
                    val (cache, out) = try {
                        if (enhanced != null && index == repeat) {
                            if (cancelled.get()) throw CancellationException()
                            enhancedPng = DiagnosticPng.capture(cacheDir, enhancedSource)
                            enhancedPreview = displayPreview(enhancedSource)
                        }
                        border = borderImages.run(flattened, enhancedSource, settings.border, cacheDir, index == repeat,
                            cancelled::get, { message -> runOnUiThread { status = message } }, ::displayPreview,
                            beforePng = enhancedPng, beforePreview = enhancedPreview)
                        val modelSource = border?.bitmap ?: enhancedSource
                        if (modelSource !== enhancedSource) enhanced?.bitmap?.recycle()
                        val result = if (index == repeat) {
                            restorationEngine.restoreRecomposableWithPreviews(
                                model = modelPkg, source = modelSource, profile = profile, runtime = runtime,
                                experimental = experimental, kinds = previewKinds(policy),
                                onDiagnostics = { capturedDiagnostics = it }, cancelled = cancelled::get,
                                progress = progress, onStatistics = { initialStats = it }
                            ) { kind, bitmap -> initialPreviews[kind] = bitmap }
                        } else null
                        pendingCache = result
                        result to (result?.initialOutput ?: restorationEngine.restore(
                            model = modelPkg, source = modelSource, profile = profile, runtime = runtime,
                            experimental = experimental, cancelled = cancelled::get, progress = progress
                        ))
                    } catch (t: Throwable) {
                        initialPreviews.values.forEach { it.recycle() }
                        enhancedPreview?.recycle()
                        enhancedPng?.close()
                        pendingCache?.let { it.close(); it.initialOutput.bitmap.recycle() }
                        capturedDiagnostics?.dispose()
                        borderImages.discard()
                        throw t
                    } finally {
                        border?.bitmap?.takeIf { it !== enhancedSource }?.recycle()
                        enhanced?.bitmap?.takeUnless { it.isRecycled }?.recycle()
                    }
                    val exec = out.execution
                    val enhancementMs = enhanced?.elapsedMs ?: 0L
                    val borderMs = border?.report?.processingMs ?: 0L
                    val roundLog = listOfNotNull(enhanced?.report, border?.report?.summary,
                        exec.diagnosticSummary, decision.summary).joinToString("\n")
                    rounds.add(BenchmarkRound(exec.totalMs + enhancementMs + borderMs, exec.ortRunMs,
                        exec.peakSampledPssMiB, exec.sessionHit, roundLog))
                    if (repeat > 1) {
                        val measured = rounds.toList()
                        runOnUiThread { if (!destroyed) benchmarkRounds = measured }
                    }
                    if (index < repeat) {
                        out.bitmap.recycle()
                        val report = partialReport("继续下一轮")
                        runOnUiThread { lastReport = report }
                    } else {
                        val diag = checkNotNull(capturedDiagnostics)
                        val retainedResult = checkNotNull(cache)
                        var staticPreviews: Map<String, Bitmap> = emptyMap()
                        var finalPreview: Bitmap? = null
                        var sourcePreview: Bitmap? = null
                        try {
                            val cfg = out.effectiveConfig
                            val report = if (repeat == 1) {
                                "${roundLog}\n模型 SHA256: $modelHash"
                            } else {
                                partialReport("测试结束")
                            }
                            val display = if (repeat == 1) {
                                report
                            } else {
                                RepeatBenchmark.summary(rounds, repeat) + "\n\n最后一轮\n${roundLog}\n模型 SHA256: $modelHash"
                            }
                            val parameters = org.json.JSONObject().apply {
                                put("app_version", packageManager.getPackageInfo(packageName, 0).versionName)
                                put("model_sha256", modelHash)
                                put("source_width", decoded.width)
                                put("source_height", decoded.height)
                                put("requested_max_edge", maxEdge)
                                put("tile", block)
                                put("halo", settings.halo)
                                recordPreprocessing(settings, profile, flattened, cfg.inferenceWidth, cfg.inferenceHeight,
                                    cfg.effectiveWindow, exec.scaleMs, enhanced, border?.report, diag.colorPreeraseMs, decision)
                                if (enhanced != null) put("total_with_enhancement_ms", exec.totalMs + enhancementMs)
                                put("restore_grid_ms", exec.restoreGridMs)
                                put("threads", cores)
                                put("backend", chosen.name)
                                put("strict", noFallback)
                                put("blend", blendMode.name)
                                put("sample_every", sampleEvery)
                                put("reuse_session", reuse)
                                put("repeat_requested", repeat)
                                put("exported_round", index)
                            }
                            val images = initialPreviews.getValue(QualityImage.COMPOSED) to initialPreviews.getValue(QualityImage.THRESHOLD_MASK)
                            val comparisons = makeComparisonPreviews("input" to diag.modelInput, "raw" to diag.inferenceRaw,
                                "original" to diag.inferenceOriginal.takeIf { diag.colorResult != null },
                                "score" to diag.score, "color" to diag.colorResult, "colorMask" to diag.colorMask)
                            staticPreviews = comparisons
                            val finalImage = displayPreview(out.bitmap)
                            finalPreview = finalImage
                            val basePreview = displayPreview(flattened)
                            sourcePreview = basePreview
                            val snapshot = DiagnosticExport(
                                output = out, diagnostics = diag, parameters = parameters, report = report,
                                baseOriginal = if (factor > 1.0 || enhance || BorderImage.AFTER in borderImages.files) flattened else null,
                                retained = retainedResult, composition = policy, basePreprocessed = enhancedPng,
                                borderImages = borderImages.files
                            )
                            runOnUiThread {
                                if (destroyed || cancelled.get()) {
                                    retainedResult.close(); diag.dispose(); out.bitmap.recycle()
                                    initialPreviews.values.forEach { it.recycle() }
                                    comparisons.values.forEach { it.recycle() }; finalImage.recycle()
                                    basePreview.recycle()
                                    flattened.recycle()
                                    enhancedPreview?.recycle()
                                    enhancedPng?.close()
                                    borderImages.discard()
                                    if (!destroyed) { status = "处理已取消"; controls(false) }
                                    return@runOnUiThread
                                }
                                retained = retainedResult
                                comparisonPreviews = comparisons
                                composition = policy
                                runParameters = parameters
                                runAnalysisSummary = decision.summary
                                composedPreview = images.first
                                maskPreview = images.second
                                postPreviews = initialPreviews.filterKeys { it != QualityImage.COMPOSED && it != QualityImage.THRESHOLD_MASK }
                                qualityStatistics = initialStats
                                diagnostics = diag
                                diagnosticExport = snapshot
                                output = out
                                currentBaseBitmap = flattened
                                displayBase = basePreview
                                displayFinal = finalImage
                                displayEnhanced = enhancedPreview
                                basePreprocessedPng = enhancedPng
                                borderDiagnostics = borderImages
                                ensureComparison()
                                if (repeat == 1) page = 1
                                lastReport = report
                                status = display
                                controls(false)
                            }
                            baseImage = null
                        } catch (t: Throwable) {
                            retainedResult.close(); diag.dispose(); out.bitmap.recycle()
                            initialPreviews.values.forEach { it.recycle() }
                            staticPreviews.values.forEach { it.recycle() }; finalPreview?.recycle()
                            sourcePreview?.recycle()
                            enhancedPreview?.recycle()
                            enhancedPng?.close()
                            borderImages.discard()
                            throw t
                        }
                    }
                }
            } catch (e: Exception) {
                // Validation / cooperative cancellation before or after inference does not
                // invalidate a verified session. SessionCache itself discards any session
                // whose active execution fails, including cancellation inside its block.
                if (e !is IllegalArgumentException && e !is CancellationException) {
                    runCatching { restorationEngine.releaseSession() }
                }
                val details = "处理结束: ${e.message}" + if (chosen == Backend.GPU || chosen == Backend.NPU) "\n" + BackendDiagnostics.nativeLogs(since) else ""
                val report = partialReport(details)
                runOnUiThread {
                    lastReport = report; status = report; controls(false)
                }
            } catch (e: OutOfMemoryError) {
                runCatching { restorationEngine.releaseSession() }
                val report = partialReport("内存不足，请选择更小的图像/分块")
                runOnUiThread {
                    lastReport = report; status = report; controls(false)
                }
            } catch (e: LinkageError) {
                runCatching { restorationEngine.releaseSession() }
                val report = partialReport("原生库加载失败: ${e.message}")
                runOnUiThread {
                    lastReport = report; status = report; controls(false)
                }
            } finally {
                baseImage?.recycle()
            }
        }
    }


    override fun onCleared() {
        destroyed = true
        analysisGeneration.incrementAndGet()
        cancelled.set(true)
        previewGeneration.incrementAndGet()
        handler.removeCallbacks(adjustment)
        handler.removeCallbacks(dragAdjustment)
        executor.execute {
            runCatching { restorationEngine.close() }
            runOnUiThread { clearRunArtifacts() }
        }
        executor.shutdown()
        super.onCleared()
    }
}
