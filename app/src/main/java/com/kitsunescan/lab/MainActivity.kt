package com.kitsunescan.lab

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.*
import com.kitsunescan.lab.tools.*
import com.kitsunescan.restoration.*
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@OptIn(ExperimentalRestorationApi::class)
class MainActivity : Activity() {
    private val executor = Executors.newSingleThreadExecutor()
    private val cancelled = AtomicBoolean(false)
    private val restorationEngine = AndroidRestorationEngine()
    private var busy = false
    private var model: File? = null
    private var modelHash = ""
    private var loadedModelTile: Int? = null
    private lateinit var modelTileSummary: TextView
    private lateinit var sizeSummary: TextView
    private var sourceSize: Pair<Int, Int>? = null
    private var image: Uri? = null
    private var currentBaseBitmap: Bitmap? = null
    private var output: RestorationOutput? = null
    private var diagnostics: RestorationDiagnostics? = null
    private var diagnosticExport: DiagnosticExport? = null
    private var retained: RecomposableRestoration? = null
    private var composition = QualityComposition()
    private var runParameters: org.json.JSONObject? = null
    private var comparisonPreviews: Map<String, Bitmap> = emptyMap()
    private var composedPreview: Bitmap? = null
    private var maskPreview: Bitmap? = null
    private var destroyed = false
    private lateinit var mirror: CheckBox
    private lateinit var colorEnabled: CheckBox
    private lateinit var colorColors: Spinner
    private lateinit var colorMethod: Spinner
    private lateinit var colorStrength: SeekBar
    private lateinit var colorDilation: Spinner
    private lateinit var mode: Spinner
    private lateinit var threshold: SeekBar
    private lateinit var thresholdLabel: TextView
    private lateinit var compare: Spinner
    private lateinit var comparisonLabel: TextView
    private lateinit var comparisonLeft: ImageView
    private lateinit var comparisonRight: ImageView
    private lateinit var comparisonZoomBar: SeekBar
    private var zoom = 1f
    private var centerX = 0.5f
    private var centerY = 0.5f
    private lateinit var clearButton: Button
    private var draggingThreshold = false
    private val previewGeneration = java.util.concurrent.atomic.AtomicLong()
    private var previewRunning = false
    private var transientPreview: Pair<Bitmap, Bitmap>? = null
    private val adjustment = Runnable { applyComposition() }
    private val dragAdjustment = Runnable { requestDragPreview() }
    private lateinit var status: TextView
    private lateinit var originalView: ImageView
    private lateinit var resultView: ImageView
    private lateinit var modelButton: Button
    private lateinit var encryptedButton: Button
    private lateinit var imageButton: Button
    private lateinit var runButton: Button
    private lateinit var repeatButton: Button
    private lateinit var cancelButton: Button
    private lateinit var saveButton: Button
    private lateinit var exportButton: Button
    private lateinit var tile: Spinner
    private lateinit var edge: Spinner
    private lateinit var scale: Spinner
    private lateinit var interpolation: Spinner
    private lateinit var scaleWindow: CheckBox
    private lateinit var window: EditText
    private lateinit var offset: EditText
    private lateinit var threads: Spinner
    private lateinit var backend: Spinner
    private lateinit var strict: CheckBox
    private lateinit var blend: Spinner
    private lateinit var samples: Spinner
    private lateinit var reuseSession: CheckBox
    private lateinit var releaseSession: Button
    private lateinit var probeButton: Button
    private var lastReport = ""
    private var backends = listOf(Backend.CPU, Backend.XNNPACK)

    companion object {
        // Lab-only decode downsampling helper; :engine-android never performs maxEdge pre-downscaling.
        internal fun decodeTargetSize(width: Int, height: Int, maxEdge: Int): Pair<Int, Int> {
            require(width > 0 && height > 0 && maxEdge >= 0)
            val ratio = if (maxEdge > 0) min(1.0, maxEdge.toDouble() / max(width, height)) else 1.0
            return max(1, (width * ratio).roundToInt()) to max(1, (height * ratio).roundToInt())
        }
    }

    private fun clearRunArtifacts() {
        threshold.removeCallbacks(adjustment)
        threshold.removeCallbacks(dragAdjustment)
        previewGeneration.incrementAndGet()
        draggingThreshold = false
        originalView.setImageDrawable(null)
        resultView.setImageDrawable(null)
        comparisonLeft.setImageDrawable(null)
        comparisonRight.setImageDrawable(null)
        zoom = 1f
        centerX = 0.5f
        centerY = 0.5f
        comparisonZoomBar.progress = 0
        comparisonLabel.text = ""
        val initialBitmap = retained?.initialOutput?.bitmap
        retained?.close()
        retained = null
        transientPreview?.let { it.first.recycle(); it.second.recycle() }
        transientPreview = null
        comparisonPreviews.values.forEach { it.recycle() }
        comparisonPreviews = emptyMap()
        composedPreview?.recycle()
        maskPreview?.recycle()
        composedPreview = null
        maskPreview = null
        runParameters = null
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

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val scroll = ScrollView(this)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 24, 24, 24) }
        scroll.addView(layout); setContentView(scroll)
        fun text(s: String) = TextView(this).apply { text = s; textSize = 16f; layout.addView(this) }
        fun button(s: String, action: () -> Unit) = Button(this).apply { text = s; setOnClickListener { action() }; layout.addView(this) }
        fun spinner(values: List<String>, index: Int) = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, values)
            setSelection(index); layout.addView(this)
        }
        fun number(s: String) = EditText(this).apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER; setText(s); layout.addView(this) }
        text("STRnet2 Android Lab · V0.2.1 引擎契约与输入网格对齐")
        text("01 图片与模型")
        text("待导入模型分块尺寸（256 / 512）")
        tile = spinner(listOf("256", "512"), 1)
        modelTileSummary = text("当前模型分块：未加载")
        modelButton = button("导入 ONNX 模型") { pick(1, "application/octet-stream") }
        encryptedButton = button("导入加密模型 ZIP") { pick(4, "application/zip") }
        imageButton = button("选择图片") { pick(2, "image/*") }
        text("02 图像尺寸")
        text("基础图像最长边（仅 Lab 解码阶段）"); edge = spinner(listOf("原始", "2400", "1600", "1200"), 0)
        text("推理放大倍率（输出强制还原至基础图尺寸）"); scale = spinner(listOf("原始 (1×)", "1.5×", "2×", "2.5×"), 0)
        text("放大/还原插值"); interpolation = spinner(listOf("Bicubic", "Lanczos4"), 0)
        sizeSummary = text("请选择图片以计算尺寸")
        val sizeListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(p: AdapterView<*>?) {}
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (::runButton.isInitialized && ::status.isInitialized) controls(busy) else refreshSizeSummary()
            }
        }
        edge.onItemSelectedListener = sizeListener
        scale.onItemSelectedListener = sizeListener
        text("03 图像预处理")
        scaleWindow = CheckBox(this).apply { text = "高斯窗口随放大倍率调整"; layout.addView(this) }
        text("高斯局部窗口（11–151 奇数）"); window = number("101")
        text("二值化偏移"); offset = number("10")
        colorEnabled = CheckBox(this).apply { text = "彩笔预擦除（可能擦除彩色印刷内容）"; layout.addView(this) }
        text("彩笔颜色"); colorColors = spinner(listOf("红色", "蓝色", "红蓝"), 2)
        text("彩笔检测方法"); colorMethod = spinner(InkDetection.entries.map { it.name }, InkDetection.COMBINED.ordinal)
        val strengthLabel = text("彩笔识别强度：50")
        colorStrength = SeekBar(this).apply {
            max = 100; progress = 50; layout.addView(this)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) { strengthLabel.text = "彩笔识别强度：$value" }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {}
            })
        }
        text("彩笔掩膜扩张（推理像素）"); colorDilation = spinner(listOf("0", "1", "2", "3"), 0)
        text("04 AI 推理（分块使用当前已加载模型）")
        mirror = CheckBox(this).apply { text = "水平镜像双次推理"; layout.addView(this) }
        val libs = File(applicationInfo.nativeLibraryDir)
        val dspSetup = runCatching { Backend.configureDspPath(libs.absolutePath) }.exceptionOrNull()
        backends = Backend.available(libs.absolutePath)
        text("05 运行环境")
        text("推理后端（实际执行结果见日志）")
        backend = spinner(backends.map { it.label }, 0)
        strict = CheckBox(this).apply { text = "严格禁止 CPU 回退（加速后端）"; layout.addView(this) }
        text("融合实现（同模型同规则）")
        blend = spinner(BlendMode.values().map { it.label }, 2)
        text("内存采样间隔（块）"); samples = spinner(listOf("8", "1"), 0)
        reuseSession = CheckBox(this).apply { text = "复用已验证模型 Session"; isChecked = true; layout.addView(this) }
        releaseSession = button("释放模型 Session") { releaseModelSession() }
        text("CPU / XNNPACK 线程"); threads = spinner(listOf("1", "2", "4", "6", "8"), 2)
        text("QNN 库: GPU=${File(libs, "libQnnGpu.so").isFile} / HTP=${File(libs, "libQnnHtp.so").isFile}")
        text("ORT 注册后端: ${ai.onnxruntime.OrtEnvironment.getAvailableProviders().joinToString()}" + (dspSetup?.let { "\nDSP 路径设置失败: ${it.message}" } ?: ""))
        probeButton = button("测试所选后端（无需照片或模型）") { probe() }
        runButton = button("开始处理") { start() }
        repeatButton = button("连续10轮测试（同图，首轮冷启动）") { start(10) }
        cancelButton = button("取消（分块边界）") { cancelled.set(true) }
        clearButton = button("清理结果 / 修改推理参数") {
            clearRunArtifacts()
            status.text = "结果已清理；可修改推理参数"
            controls(false)
        }
        text("结果合成（推理后可直接调整）")
        mode = spinner(listOf("完整修复 FULL", "掩膜修复 MASKED"), 0)
        thresholdLabel = text("手写分数阈值：0.50（FULL 不生效）")
        threshold = SeekBar(this).apply { max = 20; progress = 10; layout.addView(this) }
        saveButton = button("保存结果 PNG（输入尺寸）") {
            if (output != null) startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                type = "image/png"; addCategory(Intent.CATEGORY_OPENABLE); putExtra(Intent.EXTRA_TITLE, "kitsunescan-result.png")
            }, 3)
        }
        exportButton = button("导出画质实验 ZIP") {
            if (diagnosticExport != null) AlertDialog.Builder(this)
                .setTitle("导出画质实验数据")
                .setMessage("ZIP 包含原始试卷（含手写）、推理尺度模型输入、推理尺度 AI 结果、手写分数和运行参数。仅保存到你选择的位置，不自动上传。分享前请确认隐私。")
                .setNegativeButton("取消", null)
                .setPositiveButton("选择保存位置") { _, _ ->
                    startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        type = "application/zip"; addCategory(Intent.CATEGORY_OPENABLE)
                        putExtra(Intent.EXTRA_TITLE, "kitsunescan-quality.zip")
                    }, 5)
                }.show()
        }
        status = text("未选择模型及图片。无网络权限。").apply { setTextIsSelectable(true) }
        button("复制最近诊断日志") {
            val clipboard = getSystemService(android.content.ClipboardManager::class.java)
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("KitsuneScan Lab", lastReport.ifBlank { status.text.toString() }))
            Toast.makeText(this, "已复制诊断", Toast.LENGTH_SHORT).show()
        }
        text("原图（输入尺寸）")
        originalView = ImageView(this).apply { adjustViewBounds = true; maxHeight = 800; layout.addView(this) }
        text("结果（输入尺寸）/ 推理尺度诊断")
        resultView = ImageView(this).apply { adjustViewBounds = true; maxHeight = 800; layout.addView(this) }
        text("推理网格对比（左右同一坐标范围）")
        compare = spinner(listOf("二值模型输入 / AI 原始结果", "二值模型输入 / 当前合成结果", "AI 原始结果 / 当前合成结果", "彩色原图 / 彩笔预擦除", "手写分数 / 阈值掩膜", "彩笔检测掩膜 / 彩笔预擦除"), 0)
        comparisonLabel = text("")
        val pair = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; layout.addView(this) }
        fun compareView() = ImageView(this).apply {
            scaleType = ImageView.ScaleType.MATRIX
            pair.addView(this, LinearLayout.LayoutParams(0, (300 * resources.displayMetrics.density).toInt(), 1f))
        }
        comparisonLeft = compareView()
        comparisonRight = compareView()
        val zoomLabel = text("同步缩放：1×；拖动任一对比图同步平移")
        comparisonZoomBar = SeekBar(this).apply {
            max = 6; progress = 0; layout.addView(this)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    zoom = 1f + value * 0.5f
                    zoomLabel.text = "同步缩放：${zoom}×；拖动任一对比图同步平移"
                    updateComparisonMatrices()
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {}
            })
        }
        for (view in listOf(comparisonLeft, comparisonRight)) {
            view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateComparisonMatrices() }
            var lastX = 0f
            var lastY = 0f
            view.setOnTouchListener { v, event ->
                val drawable = view.drawable ?: return@setOnTouchListener false
                if (zoom <= 1f) return@setOnTouchListener false
                when (event.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        lastX = event.x; lastY = event.y
                        v.parent.requestDisallowInterceptTouchEvent(true)
                        true
                    }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        val dw = drawable.intrinsicWidth.toFloat()
                        val dh = drawable.intrinsicHeight.toFloat()
                        val factor = min(view.width / dw, view.height / dh) * zoom
                        if (factor > 0f) {
                            centerX = ComparisonPan.clampCenter(centerX - (event.x-lastX)/(dw*factor), view.width.toFloat(), dw*factor)
                            centerY = ComparisonPan.clampCenter(centerY - (event.y-lastY)/(dh*factor), view.height.toFloat(), dh*factor)
                            updateComparisonMatrices()
                        }
                        lastX = event.x; lastY = event.y
                        true
                    }
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                        v.parent.requestDisallowInterceptTouchEvent(false)
                        v.performClick(); true
                    }
                    else -> true
                }
            }
        }
        compare.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(p: AdapterView<*>?) {}
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { refreshComparison() }
        }
        colorEnabled.setOnCheckedChangeListener { _, _ -> if (!busy) controls(false) }
        mode.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(p: AdapterView<*>?) {}
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                refreshThreshold()
                if (!busy) applyComposition()
            }
        }
        threshold.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                refreshThreshold()
                if (fromUser && !busy && retained != null) {
                    threshold.removeCallbacks(adjustment)
                    saveButton.isEnabled = false
                    exportButton.isEnabled = false
                    if (draggingThreshold) {
                        previewGeneration.incrementAndGet()
                        threshold.removeCallbacks(dragAdjustment)
                        threshold.postDelayed(dragAdjustment, 70)
                    } else {
                        // Keyboard/accessibility changes have no touch-stop callback.
                        threshold.postDelayed(adjustment, 180)
                    }
                }
            }
            override fun onStartTrackingTouch(bar: SeekBar?) {
                if (busy || retained == null) return
                draggingThreshold = true
                threshold.removeCallbacks(adjustment)
                controls(false)
                status.text = "阈值预览（松手后生成完整结果）"
            }
            override fun onStopTrackingTouch(bar: SeekBar?) {
                draggingThreshold = false
                threshold.removeCallbacks(adjustment)
                threshold.removeCallbacks(dragAdjustment)
                previewGeneration.incrementAndGet()
                if (!busy) applyComposition()
            }
        })
        val existing = File(cacheDir, "strnet2.onnx")
        val previousHash = getPreferences(MODE_PRIVATE).getString("modelHash", null)
        if (existing.isFile && previousHash != null) {
            model = existing; modelHash = previousHash
            val previousTile = getPreferences(MODE_PRIVATE).getInt("modelTile", 512)
            loadedModelTile = previousTile
            tile.setSelection(if (previousTile == 256) 0 else 1)
            status.text = "已恢复上次模型 SHA256: $previousHash"
        }
        controls(false)
    }

    private fun controls(value: Boolean) {
        busy = value
        val available = !value && !draggingThreshold
        modelButton.isEnabled = available; encryptedButton.isEnabled = available; imageButton.isEnabled = available
        val validSize = refreshSizeSummary()
        runButton.isEnabled = available && model != null && loadedModelTile != null && image != null && validSize
        repeatButton.isEnabled = runButton.isEnabled
        val pending = retained != null && mode.selectedItemPosition >= 0 && selectedComposition() != composition
        cancelButton.isEnabled = value; saveButton.isEnabled = available && !pending && output != null; probeButton.isEnabled = available
        exportButton.isEnabled = available && !pending && diagnosticExport != null
        if (available && pending && !destroyed) {
            threshold.removeCallbacks(adjustment)
            threshold.post(adjustment)
        }
        modelTileSummary.text = "当前模型分块：${loadedModelTile?.toString() ?: "未加载"}"
        val editable = available && retained == null
        listOf(tile, edge, scale, interpolation, scaleWindow, window, offset, threads, backend, strict, blend, samples, reuseSession, mirror, colorEnabled).forEach { it.isEnabled = editable }
        listOf(colorColors, colorMethod, colorStrength, colorDilation).forEach { it.isEnabled = editable && colorEnabled.isChecked }
        releaseSession.isEnabled = available
        clearButton.isEnabled = available && (retained != null || currentBaseBitmap != null)
        mode.isEnabled = available
        compare.isEnabled = !value
        refreshThreshold()
    }

    private fun refreshSizeSummary(): Boolean {
        val size = sourceSize ?: run { sizeSummary.text = "请选择图片以计算尺寸"; return false }
        val (w, h) = size
        val maxEdge = edge.selectedItem?.toString()?.toIntOrNull() ?: 0
        val factor = ProcessingProfile.SUPPORTED_SCALES[scale.selectedItemPosition.coerceAtLeast(0)]
        val (bw, bh) = decodeTargetSize(w, h, maxEdge)
        val iw = (bw * factor).roundToInt()
        val ih = (bh * factor).roundToInt()
        val valid = iw.toLong() * ih <= OutputGrid.MAX_INFERENCE_PIXELS
        sizeSummary.text = "原图 ${w}×${h} · 基础/输出 ${bw}×${bh}\n推理 ${iw}×${ih}" +
            if (valid) "" else " · 超过1200万像素，请降低倍率或基础最长边"
        return valid
    }

    private fun selectedComposition() = QualityComposition(
        AiOutputMode.entries[mode.selectedItemPosition], threshold.progress / 20f
    )

    private fun refreshThreshold() {
        val full = mode.selectedItemPosition == 0
        threshold.isEnabled = !busy && !full
        thresholdLabel.text = "手写分数阈值：${"%.2f".format(java.util.Locale.ROOT, threshold.progress / 20f)}" +
            if (full) "（FULL 不生效）" else "（分数，非概率）"
    }

    private fun refreshComparison() {
        val images = comparisonPreviews
        val pair = when (compare.selectedItemPosition) {
            1 -> images["input"] to (transientPreview?.first ?: composedPreview)
            2 -> images["raw"] to (transientPreview?.first ?: composedPreview)
            3 -> images["original"] to images["color"]
            4 -> images["score"] to (transientPreview?.second ?: maskPreview)
            5 -> images["colorMask"] to images["color"]
            else -> images["input"] to images["raw"]
        }
        comparisonLeft.setImageBitmap(pair.first)
        comparisonRight.setImageBitmap(pair.second)
        updateComparisonMatrices()
        comparisonLabel.text = when {
            images.isEmpty() -> ""
            pair.first == null || pair.second == null -> "当前对比图未生成（彩笔功能需开启）"
            else -> compare.selectedItem.toString()
        }
    }

    private fun updateComparisonMatrices() {
        val views = listOf(comparisonLeft, comparisonRight)
        // Clamp shared state to the intersection of both visible image ranges,
        // including when zoom, layout or the selected comparison changes.
        for (view in views) {
            val drawable = view.drawable ?: continue
            val dw = drawable.intrinsicWidth.toFloat()
            val dh = drawable.intrinsicHeight.toFloat()
            if (view.width <= 0 || view.height <= 0 || dw <= 0 || dh <= 0) continue
            val factor = min(view.width / dw, view.height / dh) * zoom
            centerX = ComparisonPan.clampCenter(centerX, view.width.toFloat(), dw*factor)
            centerY = ComparisonPan.clampCenter(centerY, view.height.toFloat(), dh*factor)
        }
        for (view in views) {
            val drawable = view.drawable ?: continue
            val dw = drawable.intrinsicWidth.toFloat()
            val dh = drawable.intrinsicHeight.toFloat()
            if (view.width <= 0 || view.height <= 0 || dw <= 0 || dh <= 0) continue
            val factor = min(view.width / dw, view.height / dh) * zoom
            val displayedW = dw * factor
            val displayedH = dh * factor
            val left = if (displayedW <= view.width) (view.width-displayedW)/2f
                else (view.width/2f-centerX*displayedW).coerceIn(view.width-displayedW,0f)
            val top = if (displayedH <= view.height) (view.height-displayedH)/2f
                else (view.height/2f-centerY*displayedH).coerceIn(view.height-displayedH,0f)
            view.imageMatrix = android.graphics.Matrix().apply { setScale(factor,factor); postTranslate(left,top) }
        }
    }

    private fun makeComparisonPreviews(diag: RestorationDiagnostics): Map<String, Bitmap> {
        val result = mutableMapOf<String, Bitmap>()
        try {
            for ((name, source) in listOf("input" to diag.modelInput, "raw" to diag.inferenceRaw,
                "original" to diag.inferenceOriginal, "score" to diag.score, "color" to diag.colorResult,
                "colorMask" to diag.colorMask)) {
                if (source == null) continue
                if (cancelled.get()) throw CancellationException()
                val ratio = min(1.0, 1600.0 / max(source.width, source.height))
                val w = max(1, (source.width * ratio).roundToInt())
                val h = max(1, (source.height * ratio).roundToInt())
                val preview = Bitmap.createScaledBitmap(source, w, h, false)
                result[name] = if (preview === source) checkNotNull(source.copy(Bitmap.Config.ARGB_8888, false)) else preview
            }
            return result
        } catch (t: Throwable) {
            result.values.forEach { it.recycle() }
            throw t
        }
    }

    private fun makePreview(cache: RecomposableRestoration, policy: QualityComposition,
        maxEdge: Int = 1600, stop: () -> Boolean = { cancelled.get() }): Pair<Bitmap, Bitmap> {
        val composed = cache.copyPreviewImage(QualityImage.COMPOSED, policy, maxEdge = maxEdge, cancelled = stop)
        try {
            return composed to cache.copyPreviewImage(QualityImage.THRESHOLD_MASK, policy, maxEdge = maxEdge, cancelled = stop)
        } catch (t: Throwable) { composed.recycle(); throw t }
    }

    private fun requestDragPreview() {
        val cache = retained ?: return
        if (!draggingThreshold || busy || destroyed || previewRunning) return
        val ticket = previewGeneration.get()
        val policy = selectedComposition()
        previewRunning = true
        executor.execute {
            val images = try {
                makePreview(cache, policy, maxEdge = 1200, stop = { previewGeneration.get() != ticket })
            } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
            runOnUiThread {
                previewRunning = false
                if (!destroyed && draggingThreshold && !busy && retained === cache && previewGeneration.get() == ticket) {
                    if (images != null) {
                        val old = transientPreview
                        transientPreview = images
                        resultView.setImageBitmap(images.first)
                        refreshComparison()
                        old?.let { it.first.recycle(); it.second.recycle() }
                    }
                } else {
                    images?.let { it.first.recycle(); it.second.recycle() }
                    if (!destroyed && draggingThreshold && !busy && retained != null) {
                        threshold.removeCallbacks(dragAdjustment)
                        threshold.post(dragAdjustment)
                    }
                }
            }
        }
    }

    private fun clearDragPreview() {
        previewGeneration.incrementAndGet()
        threshold.removeCallbacks(dragAdjustment)
        val old = transientPreview
        transientPreview = null
        resultView.setImageBitmap(output?.bitmap)
        refreshComparison()
        old?.let { it.first.recycle(); it.second.recycle() }
    }

    private fun applyComposition() {
        val cache = retained ?: return
        if (busy || destroyed || draggingThreshold) return
        threshold.removeCallbacks(adjustment)
        clearDragPreview()
        val policy = selectedComposition()
        if (policy == composition) { status.text = lastReport; controls(false); return }
        cancelled.set(false)
        controls(true)
        status.text = "重新合成（不调用模型）…"
        executor.execute {
            var result: RestorationOutput? = null
            var preview: Pair<Bitmap, Bitmap>? = null
            try {
                val recomposed = cache.recompose(policy) { cancelled.get() }
                val out = recomposed.output
                result = out
                val images = makePreview(cache, policy)
                preview = images
                val report = out.execution.diagnosticSummary + "\n重新合成 ${policy.mode.name} / ${policy.handwritingThreshold} · ${recomposed.recompositionMs}ms · 无模型执行"
                val export = DiagnosticExport(out, checkNotNull(diagnostics), checkNotNull(runParameters), report,
                    currentBaseBitmap?.takeIf { out.effectiveConfig.profile.scale > 1.0 }, cache, policy, recomposed.recompositionMs)
                runOnUiThread {
                    if (destroyed) {
                        out.bitmap.recycle(); images.first.recycle(); images.second.recycle()
                        return@runOnUiThread
                    }
                    val old = output
                    val oldComposed = composedPreview
                    val oldMask = maskPreview
                    output = out
                    composition = policy
                    composedPreview = images.first
                    maskPreview = images.second
                    diagnosticExport = export
                    resultView.setImageBitmap(out.bitmap)
                    refreshComparison()
                    old?.bitmap?.takeIf { it !== cache.initialOutput.bitmap }?.recycle()
                    oldComposed?.recycle(); oldMask?.recycle()
                    lastReport = report; status.text = report; controls(false)
                }
                result = null
                preview = null
            } catch (t: Throwable) {
                result?.bitmap?.recycle()
                preview?.first?.recycle(); preview?.second?.recycle()
                runOnUiThread {
                    if (!destroyed) {
                        mode.setSelection(composition.mode.ordinal)
                        threshold.progress = (composition.handwritingThreshold * 20).roundToInt()
                        status.text = "重新合成失败：${t.message}"
                        controls(false)
                    }
                }
            }
        }
    }

    private fun pick(code: Int, type: String) {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            this.type = if (code == 1 || code == 4) "*/*" else type; addCategory(Intent.CATEGORY_OPENABLE)
        }, code)
    }

    @Deprecated("Activity result API for P0")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        val uri = data?.data ?: return
        if (result != RESULT_OK || busy) return
        when (request) {
            1 -> importModel(uri, null)
            4 -> {
                val password = EditText(this).apply {
                    inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                    isSingleLine = true
                }
                AlertDialog.Builder(this).setTitle("模型包密码（本地解密）")
                    .setView(password).setNegativeButton("取消", null)
                    .setPositiveButton("导入") { _, _ ->
                        val chars = password.text.toString().toCharArray()
                        password.text.clear()
                        importModel(uri, chars)
                    }.show()
            }
            2 -> {
                clearRunArtifacts()
                image = uri
                sourceSize = null
                status.text = "读取图片尺寸…"
                controls(true); cancelButton.isEnabled = false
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
                    runOnUiThread {
                        if (destroyed) return@runOnUiThread
                        sourceSize = measured.getOrNull()
                        status.text = measured.fold({ "图片已选择" }, { "读取图片尺寸失败：${it.message}" })
                        refreshSizeSummary()
                        controls(false)
                    }
                }
            }
            5 -> {
                val snapshot = diagnosticExport ?: return
                controls(true); cancelButton.isEnabled = false
                executor.execute {
                    var temp: File? = null
                    try {
                        val archive = File.createTempFile("quality-", ".zip", cacheDir)
                        temp = archive
                        archive.outputStream().use { snapshot.writeTo(it) }
                        checkNotNull(contentResolver.openOutputStream(uri, "wt")).use { dest ->
                            archive.inputStream().use { it.copyTo(dest) }
                        }
                        runOnUiThread { status.append("\n已保存画质实验 ZIP"); controls(false) }
                    } catch (e: Exception) {
                        runOnUiThread { status.append("\n导出失败（请删除不完整的目标文件）: ${e.message}"); controls(false) }
                    } finally { temp?.delete() }
                }
            }
            3 -> {
                val bitmap = output?.bitmap ?: return
                controls(true); cancelButton.isEnabled = false
                executor.execute {
                    try {
                        contentResolver.openOutputStream(uri, "wt")!!.use {
                            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                        }
                        runOnUiThread { status.append("\n已保存输入尺寸 PNG (${bitmap.width}×${bitmap.height})"); controls(false) }
                    } catch (e: Exception) {
                        runOnUiThread { status.append("\n保存失败: ${e.message}"); controls(false) }
                    }
                }
            }
        }
    }

    private fun importModel(uri: Uri, password: CharArray?) {
        val block = tile.selectedItem.toString().toInt()
        controls(true); cancelButton.isEnabled = false
        executor.execute {
            try {
                restorationEngine.signal(LifecycleSignal.MODEL_SWITCHED)
                val file = File(cacheDir, "strnet2.onnx")
                val hash = contentResolver.openInputStream(uri)!!.use { ModelFiles.importModel(it, file, block, password) }
                runOnUiThread {
                    clearRunArtifacts()
                    model = file; modelHash = hash; loadedModelTile = block
                    getPreferences(MODE_PRIVATE).edit().putString("modelHash", hash).putInt("modelTile", block).apply()
                    status.text = "模型 SHA256: $hash"; controls(false)
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "模型导入失败（请检查密码、分块或文件）: ${e.javaClass.simpleName}"; controls(false) }
            } finally { password?.fill('\u0000') }
        }
    }

    private fun releaseModelSession() {
        controls(true); cancelButton.isEnabled = false
        executor.execute {
            val report = try {
                restorationEngine.releaseSession()
                "模型 Session 已释放，下一次将重新加载"
            } catch (e: Exception) {
                "释放 Session 失败: ${e.message}"
            }
            runOnUiThread { lastReport = report; status.text = report; controls(false) }
        }
    }

    private fun probe() {
        val selected = backends[backend.selectedItemPosition]
        val cores = threads.selectedItem.toString().toInt()
        controls(true); cancelButton.isEnabled = false
        status.text = "硬件探针运行中：${selected.label}"
        executor.execute {
            val since = BackendDiagnostics.timestamp()
            val report = try {
                restorationEngine.releaseSession()
                val bytes = assets.open("backend-probe.b64").bufferedReader().use { android.util.Base64.decode(it.readText(), android.util.Base64.DEFAULT) }
                BackendDiagnostics.probe(bytes, cacheDir, applicationInfo.nativeLibraryDir, selected, cores)
            } catch (e: Exception) {
                "硬件探针失败：${selected.label}\n${e.message}\n" + BackendDiagnostics.nativeLogs(since)
            }
            runOnUiThread { lastReport = report; status.text = report; controls(false) }
        }
    }

    private fun start(repeat: Int = 1) {
        val file = model ?: return
        val uri = image ?: return
        val block = loadedModelTile ?: return
        val maxEdge = edge.selectedItem.toString().toIntOrNull() ?: 0
        val factor = ProcessingProfile.SUPPORTED_SCALES[scale.selectedItemPosition]
        val method = ScaleInterpolation.values()[interpolation.selectedItemPosition]
        val adjustWindow = scaleWindow.isChecked
        val win = window.text.toString().toIntOrNull()
        val off = offset.text.toString().toIntOrNull()
        if (win == null || win !in 11..151 || win % 2 == 0 || off == null || off !in 0..30) {
            status.text = "窗口须为11–151奇数；偏移0–30"; return
        }
        val cores = threads.selectedItem.toString().toInt()
        val chosen = backends[backend.selectedItemPosition]
        val noFallback = strict.isChecked
        val blendMode = BlendMode.values()[blend.selectedItemPosition]
        val sampleEvery = samples.selectedItem.toString().toInt()
        val reuse = reuseSession.isChecked
        val quality = QualityInferenceOptions(
            mirror = if (mirror.isChecked) MirrorEnhancement.HORIZONTAL_FLIP else MirrorEnhancement.NONE,
            color = ColorPreeraseOptions(colorEnabled.isChecked, InkColors.entries[colorColors.selectedItemPosition],
                InkDetection.entries[colorMethod.selectedItemPosition], colorStrength.progress, colorDilation.selectedItemPosition)
        )
        val policy = selectedComposition()
        if (repeat > 1 && !reuse) {
            status.text = "连续测试请先勾选 Session 复用"; return
        }
        cancelled.set(false)
        clearRunArtifacts()
        controls(true)
        status.text = "读取图片…"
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
                if (!reuse || repeat > 1) restorationEngine.releaseSession()
                val modelPkg = ModelPackage("lab-imported", "1", modelHash, file, block)
                modelPkg.verify()
                var decodedWidth = 0
                var decodedHeight = 0
                val source = ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { decoder, info, _ ->
                    val w = info.size.width
                    val h = info.size.height
                    decodedWidth = w
                    decodedHeight = h
                    val (bw, bh) = decodeTargetSize(w, h, maxEdge)
                    val infW = (bw * factor).roundToInt()
                    val infH = (bh * factor).roundToInt()
                    require(infW.toLong() * infH <= OutputGrid.MAX_INFERENCE_PIXELS) {
                        "放大后 ${infW}×${infH} 超过1200万像素，请降低倍率或基础最长边"
                    }
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetSize(bw, bh)
                }
                // Flatten transparency against white, as PC Lab does.
                val flattened = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
                android.graphics.Canvas(flattened).apply {
                    drawColor(android.graphics.Color.WHITE)
                    drawBitmap(source, 0f, 0f, null)
                }
                source.recycle()
                baseImage = flattened
                runOnUiThread {
                    currentBaseBitmap = flattened
                    if (!destroyed) originalView.setImageBitmap(flattened)
                }

                val profile = ProcessingProfile.experimental(
                    window = win,
                    offset = off,
                    scale = factor,
                    interpolation = method,
                    scaleWindow = adjustWindow
                )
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
                    quality = quality,
                    composition = policy
                )

                for (index in 1..repeat) {
                    if (cancelled.get()) throw CancellationException("已取消")
                    var capturedDiagnostics: RestorationDiagnostics? = null
                    val progress: (Int, Int) -> Unit = { done, total ->
                        runOnUiThread {
                            status.text = "${if (repeat > 1) "第 $index/$repeat 轮 · " else ""}${chosen.label} 推理 $done / $total"
                        }
                    }
                    val cache = if (index == repeat) restorationEngine.restoreRecomposable(
                        model = modelPkg, source = flattened, profile = profile, runtime = runtime,
                        experimental = experimental, onDiagnostics = { capturedDiagnostics = it },
                        cancelled = { cancelled.get() }, progress = progress
                    ) else null
                    val out = cache?.initialOutput ?: restorationEngine.restore(
                        model = modelPkg, source = flattened, profile = profile, runtime = runtime,
                        experimental = experimental, cancelled = { cancelled.get() }, progress = progress
                    )
                    val exec = out.execution
                    rounds.add(BenchmarkRound(exec.totalMs, exec.ortRunMs, exec.peakSampledPssMiB, exec.sessionHit, exec.diagnosticSummary))
                    if (index < repeat) {
                        out.bitmap.recycle()
                        val report = partialReport("继续下一轮")
                        runOnUiThread { lastReport = report }
                    } else {
                        val diag = checkNotNull(capturedDiagnostics)
                        val cfg = out.effectiveConfig
                        val report = if (repeat == 1) {
                            "${exec.diagnosticSummary}\n模型 SHA256: $modelHash"
                        } else {
                            partialReport("测试结束")
                        }
                        val display = if (repeat == 1) {
                            report
                        } else {
                            RepeatBenchmark.summary(rounds, repeat) + "\n\n最后一轮\n${exec.diagnosticSummary}\n模型 SHA256: $modelHash"
                        }
                        val parameters = org.json.JSONObject().apply {
                            put("app_version", packageManager.getPackageInfo(packageName, 0).versionName)
                            put("model_sha256", modelHash)
                            put("source_width", decodedWidth)
                            put("source_height", decodedHeight)
                            put("requested_max_edge", maxEdge)
                            put("tile", block)
                            put("window", cfg.effectiveWindow)
                            put("offset", off)
                            put("base_width", flattened.width)
                            put("base_height", flattened.height)
                            put("inference_scale", factor)
                            put("interpolation", if (factor == 1.0) "none" else method.name)
                            put("requested_interpolation", method.name)
                            put("scale_window", adjustWindow)
                            put("base_window", win)
                            put("scale_ms", exec.scaleMs)
                            put("restore_grid_ms", exec.restoreGridMs)
                            put("inference_width", cfg.inferenceWidth)
                            put("inference_height", cfg.inferenceHeight)
                            put("threads", cores)
                            put("backend", chosen.name)
                            put("strict", noFallback)
                            put("blend", blendMode.name)
                            put("sample_every", sampleEvery)
                            put("reuse_session", reuse)
                            put("repeat_requested", repeat)
                            put("exported_round", index)
                        }
                        val retainedResult = checkNotNull(cache)
                        var preview: Pair<Bitmap, Bitmap>? = null
                        var staticPreviews: Map<String, Bitmap> = emptyMap()
                        try {
                            val images = makePreview(retainedResult, policy)
                            preview = images
                            val comparisons = makeComparisonPreviews(diag)
                            staticPreviews = comparisons
                            val snapshot = DiagnosticExport(
                                output = out, diagnostics = diag, parameters = parameters, report = report,
                                baseOriginal = if (factor > 1.0) flattened else null,
                                retained = retainedResult, composition = policy
                            )
                            runOnUiThread {
                                if (destroyed) {
                                    retainedResult.close(); diag.dispose(); out.bitmap.recycle()
                                    images.first.recycle(); images.second.recycle()
                                    comparisons.values.forEach { it.recycle() }
                                    return@runOnUiThread
                                }
                                retained = retainedResult
                                comparisonPreviews = comparisons
                                composition = policy
                                runParameters = parameters
                                composedPreview = images.first
                                maskPreview = images.second
                                diagnostics = diag
                                diagnosticExport = snapshot
                                output = out
                                resultView.setImageBitmap(out.bitmap)
                                refreshComparison()
                                lastReport = report
                                status.text = display
                                controls(false)
                            }
                        } catch (t: Throwable) {
                            retainedResult.close(); diag.dispose(); out.bitmap.recycle()
                            preview?.first?.recycle(); preview?.second?.recycle()
                            staticPreviews.values.forEach { it.recycle() }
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
                    if (currentBaseBitmap == null) baseImage?.recycle()
                    lastReport = report; status.text = report; controls(false)
                }
            } catch (e: OutOfMemoryError) {
                runCatching { restorationEngine.releaseSession() }
                val report = partialReport("内存不足，请选择更小的图像/分块")
                runOnUiThread {
                    if (currentBaseBitmap == null) baseImage?.recycle()
                    lastReport = report; status.text = report; controls(false)
                }
            } catch (e: LinkageError) {
                runCatching { restorationEngine.releaseSession() }
                val report = partialReport("原生库加载失败: ${e.message}")
                runOnUiThread {
                    if (currentBaseBitmap == null) baseImage?.recycle()
                    lastReport = report; status.text = report; controls(false)
                }
            }
        }
    }

    override fun onDestroy() {
        destroyed = true
        cancelled.set(true)
        previewGeneration.incrementAndGet()
        threshold.removeCallbacks(adjustment)
        threshold.removeCallbacks(dragAdjustment)
        // Clear on the UI thread after queued worker tasks have finished using the bitmaps.
        executor.execute {
            runCatching { restorationEngine.close() }
            runOnUiThread { clearRunArtifacts() }
        }
        executor.shutdown()
        super.onDestroy()
    }
}
