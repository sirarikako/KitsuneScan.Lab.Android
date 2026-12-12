@file:OptIn(com.kitsunescan.restoration.ExperimentalRestorationApi::class)
package com.kitsunescan.lab

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.kitsunescan.lab.tools.RepeatBenchmark
import com.kitsunescan.restoration.*
import kotlin.math.min
import kotlin.math.roundToInt
import java.util.Locale

class MainActivity : ComponentActivity() {
    internal lateinit var lab: LabViewModel
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // This workspace deliberately uses a light MaterialTheme; match system bar icons.
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT))
        val factory = viewModelFactory { initializer { LabViewModel(application) } }
        lab = ViewModelProvider(this, factory)[LabViewModel::class.java]
        setContent { MaterialTheme { LabWorkspace(lab) } }
    }

    override fun onStop() {
        lab.finishThreshold()
        super.onStop()
    }

    companion object {
        internal fun decodeTargetSize(width: Int, height: Int, maxEdge: Int): Pair<Int, Int> =
            labGrid(width, height, maxEdge, 1.0).let { it.baseWidth to it.baseHeight }
    }
}

@Composable
private fun LabWorkspace(vm: LabViewModel) {
    val image = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::selectImage) }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(vm::selectImage) }
    val model = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.importModel(it, null) } }
    var encryptedUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    var password by remember { mutableStateOf("") }
    val encrypted = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> encryptedUri = uri; password = "" }
    val png = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri -> uri?.let(vm::savePng) }
    val zip = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri -> uri?.let(vm::saveZip) }
    var confirmZip by rememberSaveable { mutableStateOf(false) }
    val save = { png.launch("kitsunescan-result.png") }
    val export = { confirmZip = true }
    val holder = rememberSaveableStateHolder()
    BackHandler(enabled = vm.fullscreen || vm.page != 0) {
        if (vm.fullscreen) vm.showFullscreen(false) else vm.navigate(0)
    }
    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            Column(Modifier.fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(horizontal = 16.dp, vertical = 6.dp)) {
                // Keep the measured header unchanged when preview/commit toggles busy or cancel.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("KitsuneScan Lab", style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (vm.fullscreen) TextButton(onClick = { vm.showFullscreen(false) }) { Text("退出全屏") }
                    TextButton(onClick = vm::cancel, enabled = vm.cancellable,
                        modifier = if (vm.cancellable) Modifier else Modifier.alpha(0f).clearAndSetSemantics {}) {
                        Text("取消", maxLines = 1)
                    }
                }
                Box(Modifier.fillMaxWidth().height(4.dp)) {
                    if (vm.busy) LinearProgressIndicator(Modifier.fillMaxSize())
                }
                Text(vm.status.lineSequence().firstOrNull().orEmpty(), style = MaterialTheme.typography.bodySmall,
                    minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        },
        bottomBar = {
            if (!vm.fullscreen) NavigationBar {
                listOf("处理", "结果", "实验", "诊断").forEachIndexed { i, title ->
                    NavigationBarItem(selected = vm.page == i, onClick = { vm.navigate(i) },
                        icon = { Text(listOf("⚙", "▧", "◇", "≡")[i]) }, label = { Text(title) })
                }
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            if (vm.fullscreen) ResultPage(vm, save, export)
            else holder.SaveableStateProvider(vm.page) {
                when (vm.page) {
                    0 -> ProcessingPage(vm, { photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, { image.launch(arrayOf("image/*")) }, { model.launch(arrayOf("*/*")) }, { encrypted.launch(arrayOf("*/*")) })
                    1 -> ResultPage(vm, save, export)
                    2 -> ExperimentPage(vm)
                    3 -> DiagnosticPage(vm, export)
                }
            }
        }
    }
    encryptedUri?.let { uri ->
        AlertDialog(onDismissRequest = { encryptedUri = null; password = "" },
            title = { Text("模型包密码（本地解密）") },
            text = { OutlinedTextField(password, { password = it }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), label = { Text("密码") }) },
            confirmButton = { TextButton(onClick = {
                val chars = password.toCharArray()
                password = ""; encryptedUri = null
                vm.importModel(uri, chars)
            }) { Text("导入") } },
            dismissButton = { TextButton(onClick = { encryptedUri = null; password = "" }) { Text("取消") } })
    }
    if (confirmZip) AlertDialog(onDismissRequest = { confirmZip = false },
        title = { Text("导出画质实验数据") },
        text = { Text(if (vm.preprocessingOnly) "ZIP 包含原始文档（含手写）、实际执行的预处理阶段和运行参数。仅保存到你选择的位置。"
            else "ZIP 包含原始文档（含手写）、模型输入、AI 结果、分数图及运行参数。仅保存到你选择的位置，不自动上传。分享前请确认隐私。") },
        confirmButton = { TextButton(enabled = vm.canExport, onClick = { confirmZip = false; zip.launch("kitsunescan-quality.zip") }) { Text("选择保存位置") } },
        dismissButton = { TextButton(onClick = { confirmZip = false }) { Text("取消") } })
}

@Composable
private fun ProcessingPage(vm: LabViewModel, openPhotos: () -> Unit, openImage: () -> Unit, openModel: () -> Unit, openEncrypted: () -> Unit) {
    val c = vm.config
    val enabled = vm.editable
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var confirmReset by rememberSaveable { mutableStateOf(false) }
    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false }, title = { Text("删除已导入模型？") }, text = { Text("仅删除模型，实验配置和图片保留。") }, confirmButton = { TextButton(onClick = { confirmDelete = false; vm.deleteModel() }) { Text("删除") } }, dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } })
    if (confirmReset) AlertDialog(onDismissRequest = { confirmReset = false }, title = { Text("恢复默认实验参数？") }, text = { Text("不会删除模型或图片。") }, confirmButton = { TextButton(onClick = { confirmReset = false; vm.resetOptions() }) { Text("恢复") } }, dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("取消") } })
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (vm.hasCache) Card {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("当前推理结果已保留", style = MaterialTheme.typography.titleMedium)
                    Text("推理参数已锁定；可比较和调整合成，或清理结果后修改。")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { vm.navigate(1) }) { Text("查看结果") }
                        OutlinedButton(enabled = vm.canClear, onClick = vm::clearResult) { Text("清理并修改") }
                    }
                }
            }
            Group("01 图片与模型", "STRnet2 · " + (vm.loadedModelTile?.let { "$it 分块" } ?: "未加载"), true) {
                Button(enabled = enabled, onClick = openPhotos, modifier = Modifier.fillMaxWidth()) { Text("从相册选择") }
                OutlinedButton(enabled = enabled, onClick = openImage, modifier = Modifier.fillMaxWidth()) { Text("从文件选择") }
                vm.sourceSize?.let { Text("原图 ${it.first} × ${it.second}") }
                Text("当前模型分块：${vm.loadedModelTile ?: "未加载"}")
                if (vm.modelHash.isNotBlank()) Text("SHA256：${vm.modelHash.take(12)}…", style = MaterialTheme.typography.bodySmall)
                Choice("待导入模型分块", c.importTile, listOf(256 to "256", 512 to "512"), enabled) { v -> vm.updateConfig { it.copy(importTile = v) } }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = enabled, onClick = openModel, modifier = Modifier.weight(1f)) { Text("导入 ONNX") }
                    OutlinedButton(enabled = enabled, onClick = openEncrypted, modifier = Modifier.weight(1f)) { Text("导入加密 ZIP") }
                }
                if (vm.loadedModelTile != null) TextButton(enabled = enabled, onClick = { confirmDelete = true }) { Text("删除已导入模型") }
                Text("模型长期保存在应用内部，下次启动自动恢复；执行使用已加载模型的分块尺寸。", style = MaterialTheme.typography.bodySmall)
            }
            Group("02 图像尺寸", "${if (c.maxEdge == 0) "原始" else c.maxEdge} · ${ProcessingProfile.SUPPORTED_SCALES[c.scaleIndex]}×", false) {
                Choice("基础图像最长边", c.maxEdge, listOf(0 to "原始", 2400 to "2400", 1600 to "1600", 1200 to "1200"), enabled) { v -> vm.updateConfig { it.copy(maxEdge = v) } }
                Choice("推理放大倍率", c.scaleIndex, ProcessingProfile.SUPPORTED_SCALES.mapIndexed { i, f -> i to "$f×" }, enabled) { v -> vm.updateConfig { it.copy(scaleIndex = v) } }
                if (c.scaleIndex != 0) Choice("放大 / 还原插值", c.interpolationIndex, listOf(0 to "Bicubic", 1 to "Lanczos4"), enabled) { v -> vm.updateConfig { it.copy(interpolationIndex = v) } }
                vm.grid?.let { g ->
                    Text("原图：${g.sourceWidth} × ${g.sourceHeight}")
                    Text("基础 / 最终输出：${g.baseWidth} × ${g.baseHeight}")
                    Text("预处理 / 推理：${g.inferenceWidth} × ${g.inferenceHeight} · ${String.format(Locale.ROOT, "%.2f", g.pixels / 1_000_000.0)} MP")
                    if (!g.valid) Text("超过1200万像素，请降低倍率或基础最长边", color = MaterialTheme.colorScheme.error)
                } ?: Text("选择图片后显示尺寸与像素上限。")
            }
            Group("03 图像预处理", c.preprocessing.label, true) {
                ImageAnalysisSummary(vm)
                HorizontalDivider()
                Choice("预处理方式", c.preprocessing, LabPreprocessing.entries.map { it to it.label }, enabled) { mode ->
                    vm.updateConfig { it.copy(preprocessing = mode) }
                }
                if (c.preprocessing == LabPreprocessing.COLOR_ENHANCEMENT || c.preprocessing == LabPreprocessing.AUTO) {
                    EnhancementControls(c, enabled, vm)
                }
                if (c.binarizationEnabled) {
                    HorizontalDivider()
                    OutlinedTextField(c.window, { v -> vm.updateConfig { it.copy(window = v) } }, enabled = enabled, singleLine = true,
                        label = { Text("局部窗口（11–151 奇数）") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(c.offset, { v -> vm.updateConfig { it.copy(offset = v) } }, enabled = enabled, singleLine = true,
                        label = { Text("二值化偏移（0–30）") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                    Toggle("高斯窗口随推理倍率调整", c.scaleWindow, enabled) { v -> vm.updateConfig { it.copy(scaleWindow = v) } }
                }
                BorderCleanupControls(c, enabled, vm)
                Group("彩笔预擦除", if (c.colorEnabled) "开启" else "关闭", false) {
                    Toggle("彩笔预擦除（可能擦除彩色印刷内容）", c.colorEnabled, enabled) { v -> vm.updateConfig { it.copy(colorEnabled = v) } }
                    if (c.colorEnabled) {
                        Choice("彩笔颜色", c.colorIndex, listOf(0 to "红色", 1 to "蓝色", 2 to "红蓝"), enabled) { v -> vm.updateConfig { it.copy(colorIndex = v) } }
                        val names = mapOf("COMBINED" to "综合识别", "HSV" to "HSV", "RGB" to "RGB 通道差值", "LAB" to "Lab 色彩", "LOCAL" to "局部背景颜色校正")
                        Choice("彩笔检测方法", c.colorMethodIndex, InkDetection.entries.map { it.ordinal to (names[it.name] ?: it.name) }, enabled) { v -> vm.updateConfig { it.copy(colorMethodIndex = v) } }
                        Text("彩笔识别强度：${c.colorStrength}")
                        Slider(c.colorStrength.toFloat(), { n -> vm.updateConfig { it.copy(colorStrength = n.roundToInt()) } }, enabled = enabled, valueRange = 0f..100f)
                        Choice("彩笔掩膜扩张（推理像素）", c.colorDilation, (0..3).map { it to "$it px" }, enabled) { v -> vm.updateConfig { it.copy(colorDilation = v) } }
                    }
                }
            }
            Group("04 AI 推理", "Halo ${c.halo} · " + if (c.mirror) "水平镜像双次推理" else "单次推理", false) {
                Text("模型分块：${vm.loadedModelTile ?: "未加载"}（模型管理中设置）")
                Choice("分块 Halo（像素）", c.halo, vm.haloOptions.map { it to "$it" }, enabled) { v ->
                    vm.updateConfig { it.copy(halo = v) }
                }
                if (c.halo !in vm.haloOptions) {
                    Text("Halo ${c.halo} 不适用于当前分块，请重新选择。", color = MaterialTheme.colorScheme.error)
                }
                Toggle("水平镜像双次推理", c.mirror, enabled) { v -> vm.updateConfig { it.copy(mirror = v) } }
            }
            val backendOverride = vm.unavailableSavedBackend?.let { "上次：${it}（不可用，请重选）" }
            Group("05 运行环境", "${backendOverride ?: vm.backends[c.backendIndex].label} · ${c.threads}线程", false) {
                Choice("推理后端", c.backendIndex, vm.backends.mapIndexed { i, b -> i to b.label },
                    enabled, selectedLabelOverride = backendOverride, onChange = vm::selectBackend)
                vm.unavailableSavedBackend?.let { Text("上次后端 $it 不可用，请明确重新选择后端", color = MaterialTheme.colorScheme.error) }
                Toggle("严格禁止 CPU 回退（加速后端）", c.strict, enabled) { v -> vm.updateConfig { it.copy(strict = v) } }
                Choice("CPU / XNNPACK 线程", c.threads, listOf(1, 2, 4, 6, 8).map { it to "$it" }, enabled) { v -> vm.updateConfig { it.copy(threads = v) } }
                Choice("融合实现（同模型同规则）", c.blendIndex, BlendMode.entries.map { it.ordinal to it.label }, enabled) { v -> vm.updateConfig { it.copy(blendIndex = v) } }
                Choice("内存采样间隔", c.sampleEvery, listOf(8 to "每8块", 1 to "每1块"), enabled) { v -> vm.updateConfig { it.copy(sampleEvery = v) } }
                Toggle("复用已验证模型 Session", c.reuseSession, enabled) { v -> vm.updateConfig { it.copy(reuseSession = v) } }
                OutlinedButton(enabled = vm.available, onClick = vm::releaseModelSession) { Text("释放模型 Session") }
            }
        }
        Text("本次合成：${vm.compositionSummary} · 自动记忆", style = MaterialTheme.typography.bodySmall)
        TextButton(enabled = enabled, onClick = { confirmReset = true }) { Text("恢复默认参数") }
        vm.unavailableSavedBackend?.let { Text("上次后端 $it 不可用，请在运行环境重新选择。", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        if (vm.grid?.valid == false) Text("预处理 / 推理尺寸超过1200万像素，请调整图像尺寸组。", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        if (vm.canClear && !vm.hasCache) TextButton(onClick = vm::clearResult) { Text("清理结果") }
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = vm.canPreprocess, onClick = vm::preprocess, modifier = Modifier.weight(1f)) { Text("仅执行预处理") }
            Button(enabled = vm.canRun, onClick = { vm.start() }, modifier = Modifier.weight(1f)) { Text("执行完整处理") }
        }
    }
}

@Composable
private fun ImageAnalysisSummary(vm: LabViewModel) {
    val analysis = vm.imageAnalysis
    val style = MaterialTheme.typography.bodySmall
    val actual = if (vm.config.preprocessing == LabPreprocessing.AUTO) analysis?.recommended else vm.config.preprocessing
    val result = when {
        vm.analyzingImage -> "正在分析…"
        analysis?.failed == true -> "分析失败"
        analysis != null -> analysis.state.label
        vm.sourceSize == null -> "未选择图片"
        else -> "尚未分析"
    }
    Text("图像自动识别", style = MaterialTheme.typography.titleSmall)
    Text(buildString {
        appendLine("识别结果：$result")
        appendLine("判断依据：${analysis?.reasons?.joinToString("、") { it.label } ?: "—"}")
        appendLine("推荐处理：${analysis?.recommended?.label ?: "—"}")
        append("实际将执行：${actual?.label ?: "待分析"}")
    }, style = style)
    var details by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { details = !details }, enabled = analysis != null) {
        Text(if (details) "详细分析数据　⌃" else "详细分析数据　⌄")
    }
    if (details && analysis != null) {
        fun decimal(value: Double?) = value?.let { String.format(Locale.ROOT, "%.2f", it) } ?: "—"
        fun percent(value: Double) = "${decimal(value * 100)}%"
        analysis.metrics?.let { m ->
            Text("背景亮度中位数 ${m.backgroundMedian ?: "—"} · P10 ${m.backgroundP10 ?: "—"} · P90 ${m.backgroundP90 ?: "—"}", style = style)
            Text("背景标准差 ${decimal(m.backgroundStddev)} · 亮度差 ${m.backgroundRange ?: "—"} · 色偏 ${decimal(m.backgroundChroma)}", style = style)
            Text("全局亮度 P10 / P50 / P90 / P95 / P99：${m.globalP10} / ${m.globalP50} / ${m.globalP90} / ${m.globalP95} / ${m.globalP99}", style = style)
            Text("近白 ${percent(m.nearWhite)} · 近黑 ${percent(m.nearBlack)} · 中间灰度 ${percent(m.middleGray)}", style = style)
            Text("黑白合计 ${percent(m.binaryExtremes)} · 彩色 ${percent(m.colored)} · 有效背景 ${percent(m.backgroundCoverage)}", style = style)
            Text("潜在阴影 ${m.shadowCandidateTiles} 块 · 最大连续区域 ${m.largestShadowRegionTiles} 块", style = style)
            val exclusions = analysis.tileExclusions.filterNotNull().groupingBy { it }.eachCount()
            if (exclusions.isNotEmpty()) {
                Text("排除原因：" + exclusions.entries.joinToString(" · ") { "${it.key.label} ${it.value} 块" }, style = style)
            }
        }
        Text("规则可信程度：${analysis.confidence.label} · 分析耗时 ${analysis.durationMs} ms · 算法 v${ImageStateAnalyzer.VERSION}", style = style)
    }
}

@Composable
private fun BorderCleanupControls(c: LabConfig, enabled: Boolean, vm: LabViewModel) {
    val options = c.border
    val strengthLabels = com.kitsunescan.restoration.BorderCleanupStrength.entries.zip(listOf("保守", "平衡", "强力"))
    fun update(change: (com.kitsunescan.restoration.BorderCleanupOptions) -> com.kitsunescan.restoration.BorderCleanupOptions) =
        vm.updateConfig { it.copy(border = change(it.border)) }
    val summary = listOfNotNull(
        strengthLabels.first { it.first == options.strength }.second.takeIf { options.removeBorder },
        "阴影补偿".takeIf { options.compensateShadow }
    ).joinToString(" · ").ifEmpty { "关闭" }
    Group("边缘清理", summary, false) {
        Toggle("自动去黑边", options.removeBorder, enabled) { v -> update { it.copy(removeBorder = v) } }
        Choice("去黑边强度", options.strength, strengthLabels, enabled && options.removeBorder) { v ->
            update { it.copy(strength = v) }
        }
        Toggle("边缘阴影补偿", options.compensateShadow, enabled) { v -> update { it.copy(compensateShadow = v) } }
        if (options.removeBorder) {
            Toggle("动态纸张边界检测", options.boundary.enabled, enabled) { v ->
                update { it.copy(boundary = it.boundary.copy(enabled = v)) }
            }
            if (options.boundary.enabled) {
                Toggle("边缘浅色残留净化", options.boundary.cleanupResidual, enabled) { v ->
                    update { it.copy(boundary = it.boundary.copy(cleanupResidual = v)) }
                }
            }
        }
        Toggle("边缘杂质诊断（实验）", options.boundary.diagnoseNoise, enabled) { v ->
            update { it.copy(boundary = it.boundary.copy(diagnoseNoise = v)) }
        }
        if (options.enabled) Group("高级参数", "${options.searchPercent}% · ${options.transitionPixels} px", false) {
            if ((options.removeBorder && options.boundary.enabled) || options.boundary.diagnoseNoise) {
                EnhancementSlider("动态最大搜索范围", (options.boundary.maxSearchPercent * 100).roundToInt(),
                    200..800 step 10, enabled, "%", decimal = true) { v ->
                    update { it.copy(boundary = it.boundary.copy(maxSearchPercent = v / 100.0)) }
                }
            }
            Toggle("旧版连通检测", options.boundary.connected, enabled && options.removeBorder) { v ->
                update { it.copy(boundary = it.boundary.copy(connected = v)) }
            }
            EnhancementSlider("旧版边缘检测范围", (options.searchPercent * 100).roundToInt(), 50..500 step 5,
                enabled, "%", decimal = true) { v -> update { it.copy(searchPercent = v / 100.0) } }
            EnhancementSlider("黑边亮度阈值", options.darkThreshold, 30..200, enabled && options.removeBorder) { v ->
                update { it.copy(darkThreshold = v) }
            }
            EnhancementSlider("过渡宽度（短边 1000 px 时）", options.transitionPixels, 1..10, enabled, " px") { v ->
                update { it.copy(transitionPixels = v) }
            }
            Toggle("文字及细线保护", options.protectStrokes, enabled && options.removeBorder) { v ->
                update { it.copy(protectStrokes = v) }
            }
            Toggle("彩色内容保护", options.protectColor, enabled) { v -> update { it.copy(protectColor = v) } }
            Toggle("纸张边缘轮廓追踪", options.profile.enabled, enabled && options.removeBorder) { v ->
                update { it.copy(profile = it.profile.copy(enabled = v)) }
            }
            if (options.removeBorder && options.profile.enabled) {
                Toggle("轮廓自适应亮度", options.profile.adaptiveLuma, enabled) { v ->
                    update { it.copy(profile = it.profile.copy(adaptiveLuma = v)) }
                }
                EnhancementSlider("轮廓最大断点", options.profile.maxGap, 0..16, enabled, " px") { v ->
                    update { it.copy(profile = it.profile.copy(maxGap = v)) }
                }
                EnhancementSlider("轮廓距外边最大距离", options.profile.maxInset, 0..8, enabled, " px") { v ->
                    update { it.copy(profile = it.profile.copy(maxInset = v)) }
                }
            }
        }
    }
}

@Composable
private fun EnhancementControls(c: LabConfig, enabled: Boolean, vm: LabViewModel) {
    val options = c.enhancement
    fun update(change: (com.kitsunescan.restoration.ColorEnhancementOptions) -> com.kitsunescan.restoration.ColorEnhancementOptions) =
        vm.updateConfig { it.copy(enhancement = change(it.enhancement)) }

    EnhancementSlider("背景估计长边", options.backgroundEdge, 160..640 step 10, enabled, " px") {
        update { e -> e.copy(backgroundEdge = it) }
    }
    EnhancementSlider("黑点截断", (options.blackClip * 100).roundToInt(), 0..40, enabled, decimal = true) {
        update { e -> e.copy(blackClip = it / 100.0) }
    }
    EnhancementSlider("白点截断", (options.whiteClip * 100).roundToInt(), 70..100, enabled, decimal = true) {
        update { e -> e.copy(whiteClip = it / 100.0) }
    }
    EnhancementSlider("Gamma", (options.gamma * 100).roundToInt(), 50..300, enabled, decimal = true) {
        update { e -> e.copy(gamma = it / 100.0) }
    }
    Toggle("精细锐化", options.sharpen, enabled) { update { e -> e.copy(sharpen = it) } }
    if (options.sharpen) {
        EnhancementSlider("锐化强度", (options.amount * 100).roundToInt(), 0..150, enabled, decimal = true) {
            update { e -> e.copy(amount = it / 100.0) }
        }
    }
    Group("高级参数", "闭运算 ${options.closingKernel} · 背景平滑 ${options.smoothingKernel}", false) {
        EnhancementSlider("椭圆闭运算核", options.closingKernel, 3..41 step 2, enabled) {
            update { e -> e.copy(closingKernel = it) }
        }
        EnhancementSlider("高斯背景平滑核", options.smoothingKernel, 3..51 step 2, enabled) {
            update { e -> e.copy(smoothingKernel = it) }
        }
        if (options.sharpen) {
            EnhancementSlider("最小 Sigma", (options.minimumSigma * 100).roundToInt(), 30..200, enabled, decimal = true) {
                update { e -> e.copy(minimumSigma = it / 100.0) }
            }
            EnhancementSlider("Sigma 分辨率除数", options.sigmaDivisor, 800..3200 step 50, enabled) {
                update { e -> e.copy(sigmaDivisor = it) }
            }
        }
    }
}

@Composable
private fun EnhancementSlider(
    label: String,
    value: Int,
    range: IntProgression,
    enabled: Boolean,
    suffix: String = "",
    decimal: Boolean = false,
    onChange: (Int) -> Unit
) {
    val display = if (decimal) String.format(Locale.ROOT, "%.2f", value / 100.0) else value.toString()
    Text("$label　$display$suffix", style = MaterialTheme.typography.bodySmall)
    Slider(value.toFloat(), { position ->
        onChange(range.first + ((position - range.first) / range.step).roundToInt() * range.step)
    }, enabled = enabled, valueRange = range.first.toFloat()..range.last.toFloat(),
        modifier = Modifier.semantics { contentDescription = label; stateDescription = display + suffix })
}

@Composable
private fun Group(title: String, summary: String, defaultOpen: Boolean, content: @Composable ColumnScope.() -> Unit) {
    var open by rememberSaveable(title) { mutableStateOf(defaultOpen) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(10.dp)) {
            TextButton(onClick = { open = !open }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    Text(summary, style = MaterialTheme.typography.bodySmall)
                }
                Text(if (open) "−" else "+")
            }
            if (open) Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
        }
    }
}

@Composable
private fun <T> Choice(label: String, value: T, options: List<Pair<T, String>>, enabled: Boolean,
                       selectedLabelOverride: String? = null, onChange: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        Text(label, style = MaterialTheme.typography.bodySmall)
        Box {
            OutlinedButton(enabled = enabled, onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
                Text(selectedLabelOverride ?: options.firstOrNull { it.first == value }?.second ?: value.toString(), Modifier.weight(1f))
                Text("⌄")
            }
            DropdownMenu(expanded = expanded && enabled, onDismissRequest = { expanded = false }) {
                options.forEach { (option, name) ->
                    DropdownMenuItem(text = { Text(name) }, onClick = { expanded = false; onChange(option) })
                }
            }
        }
    }
}

@Composable
private fun Toggle(label: String, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, enabled = enabled, onCheckedChange = change)
        Text(label, Modifier.weight(1f))
    }
}

@Composable
private fun ResultPage(vm: LabViewModel, save: () -> Unit, export: () -> Unit) {
    if (!vm.hasResult) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (vm.busy) "正在处理…" else "尚无处理结果")
                TextButton(onClick = { vm.navigate(0) }) { Text("返回处理配置") }
            }
        }
        return
    }
    if (vm.fullscreen) {
        ComparisonArea(vm, Modifier.fillMaxSize().padding(4.dp))
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize().padding(8.dp)) {
        val controlsMaxHeight = maxHeight * 0.42f
        if (maxWidth > maxHeight) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ComparisonArea(vm, Modifier.weight(1f).fillMaxHeight())
                Column(Modifier.width(280.dp).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) { ResultControls(vm, save, export) }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                ComparisonArea(vm, Modifier.weight(1f).fillMaxWidth())
                Column(Modifier.height(controlsMaxHeight).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) { ResultControls(vm, save, export) }
            }
        }
    }
}

@Composable
private fun ComparisonArea(vm: LabViewModel, modifier: Modifier) {
    val (left, right) = vm.pair
    // Both panes use the committed source grid, even when both displayed
    // masks alternate between rounded 1200/1600 px previews.
    val comparisonGrid = vm.comparisonGrid
    val labels = vm.comparisonNames[vm.compareIndex].split(" / ")
    Column(modifier) {
        Choice("比较图像（同一坐标网格）", vm.compareIndex, vm.availableComparisons.map { it.ordinal to it.label }, true, onChange = vm::selectComparison)
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(labels.first(), style = MaterialTheme.typography.labelSmall)
                ComparisonImage(left, labels.first(), vm, Modifier.weight(1f).fillMaxWidth(), comparisonGrid)
            }
            Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(labels.last(), style = MaterialTheme.typography.labelSmall)
                ComparisonImage(right, labels.last(), vm, Modifier.weight(1f).fillMaxWidth(), comparisonGrid)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${String.format(Locale.ROOT, "%.1f", vm.zoom)}×")
            Slider(vm.zoom, { vm.updateViewport(it, vm.centerX, vm.centerY) }, valueRange = 1f..8f, modifier = Modifier.weight(1f))
            TextButton(onClick = vm::resetZoom) { Text("复位") }
            TextButton(onClick = { vm.showFullscreen(!vm.fullscreen) }) { Text(if (vm.fullscreen) "退出" else "全屏") }
        }
    }
}

@Composable
private fun ComparisonImage(bitmap: Bitmap?, label: String, vm: LabViewModel, modifier: Modifier,
                            grid: Pair<Int, Int>?) {
    if (bitmap == null) {
        Box(modifier, contentAlignment = Alignment.Center) { Text("未生成", style = MaterialTheme.typography.bodySmall) }
        return
    }
    val gridWidth = grid?.first ?: bitmap.width
    val gridHeight = grid?.second ?: bitmap.height
    BoxWithConstraints(modifier.clipToBounds().pointerInput(gridWidth, gridHeight) {
        detectTransformGestures { _, pan, zoomChange, _ ->
            if (size.width <= 0 || size.height <= 0) return@detectTransformGestures
            val fit = min(size.width.toFloat() / gridWidth, size.height.toFloat() / gridHeight)
            val next = (vm.zoom * zoomChange).coerceIn(1f, 8f)
            val dw = gridWidth * fit * next
            val dh = gridHeight * fit * next
            val cx = ComparisonPan.clampCenter(vm.centerX, size.width.toFloat(), dw)
            val cy = ComparisonPan.clampCenter(vm.centerY, size.height.toFloat(), dh)
            vm.updateViewport(next, ComparisonPan.clampCenter(cx - pan.x / dw, size.width.toFloat(), dw),
                ComparisonPan.clampCenter(cy - pan.y / dh, size.height.toFloat(), dh))
        }
    }) {
        val vw = constraints.maxWidth.toFloat()
        val vh = constraints.maxHeight.toFloat()
        if (vw > 0 && vh > 0) {
            val fit = min(vw / gridWidth, vh / gridHeight)
            val zoom = vm.zoom
            val dw = gridWidth * fit * zoom
            val dh = gridHeight * fit * zoom
            val cx = ComparisonPan.clampCenter(vm.centerX, vw, dw)
            val cy = ComparisonPan.clampCenter(vm.centerY, vh, dh)
            val density = LocalDensity.current
            val fittedWidth = with(density) { (gridWidth * fit).toDp() }
            val fittedHeight = with(density) { (gridHeight * fit).toDp() }
            Image(bitmap.asImageBitmap(), contentDescription = label, contentScale = ContentScale.FillBounds,
                modifier = Modifier.align(Alignment.Center).size(fittedWidth, fittedHeight).graphicsLayer {
                    scaleX = zoom; scaleY = zoom
                    translationX = (0.5f - cx) * dw; translationY = (0.5f - cy) * dh
                })
        }
    }
}

@Composable
private fun ResultControls(vm: LabViewModel, save: () -> Unit, export: () -> Unit) {
    HorizontalDivider()
    if (vm.preprocessingOnly) {
        Text(vm.status, style = MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { vm.navigate(0) }) { Text("返回配置") }
            OutlinedButton(enabled = vm.canExport, onClick = export) { Text("实验 ZIP") }
            Button(enabled = vm.canSave, onClick = save) { Text("保存 PNG") }
        }
        return
    }
    vm.runAnalysisSummary?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    val policy = vm.selectedPolicy
    Group("01 基础合成", vm.compositionSummary, true) {
        Choice("输出模式", vm.modeIndex, listOf(0 to "完整修复 FULL", 1 to "掩膜修复 MASKED",
            2 to "直接擦白 HARD_ERASE", 3 to "混合擦除 HYBRID"), vm.canAdjust, onChange = vm::changeMode)
        Text("手写分数阈值：${String.format(Locale.ROOT, "%.2f", policy.handwritingThreshold)}" +
            if (vm.modeIndex == 0) "（FULL 不生效）" else "（分数，非概率）")
        Slider(policy.handwritingThreshold, { vm.changeThreshold((it * 20).roundToInt()) },
            onValueChangeFinished = vm::finishThreshold, enabled = vm.canAdjust && vm.modeIndex != 0, steps = 19, valueRange = 0f..1f)
        if (policy.mode == AiOutputMode.HYBRID) {
            Text("强制擦白阈值：${String.format(Locale.ROOT, "%.2f", policy.hardEraseThreshold)}")
            Slider(policy.hardEraseThreshold, { vm.changeHardThreshold((it * 20).roundToInt()) },
                onValueChangeFinished = vm::finishThreshold, enabled = vm.canAdjust, steps = 19, valueRange = 0f..1f)
        }
    }
    val expansionSummary = when {
        policy.mode == AiOutputMode.FULL -> "FULL 不适用"
        !policy.hasMaskExpansion -> "无扩张"
        policy.expansionMode == AiMaskExpansionMode.HYSTERESIS_CONNECTED -> "连通扩张 ${policy.connectedMaxDistance}px"
        else -> "椭圆扩张 ${policy.dilationRadius}px"
    }
    fun distanceLabel(n: Int) = "$n px（推理网格；约 ${vm.inputDistance(n)?.let { String.format(Locale.ROOT, "%.2f", it) } ?: "—"} 输入 px）"
    fun areaLabel(n: Int) = "$n px²（推理网格；约 ${vm.inputArea(n)?.let { String.format(Locale.ROOT, "%.1f", it) } ?: "—"} 输入 px²）"
    Group("02 AI 掩膜处理", expansionSummary, false) {
        val enabled = vm.canAdjust && policy.mode != AiOutputMode.FULL
        Choice("扩张方式", policy.expansionMode, listOf(AiMaskExpansionMode.NONE to "无扩张",
            AiMaskExpansionMode.MORPHOLOGICAL to "普通形态学扩张",
            AiMaskExpansionMode.HYSTERESIS_CONNECTED to "高低阈值连通扩张"), enabled, onChange = vm::changeExpansion)
        if (policy.expansionMode == AiMaskExpansionMode.MORPHOLOGICAL) {
            Text("扩张半径：${distanceLabel(policy.dilationRadius)}")
            Slider(policy.dilationRadius.toFloat(), { vm.changeRadius(it.roundToInt()) },
                onValueChangeFinished = vm::finishThreshold, enabled = enabled, steps = 7, valueRange = 0f..8f)
        }
        if (policy.expansionMode == AiMaskExpansionMode.HYSTERESIS_CONNECTED) {
            P2ScoreSlider("种子阈值", policy.connectedSeedThreshold, enabled, vm::finishThreshold) { n ->
                vm.changeP2(drag = true) { it.copy(connectedSeedThreshold = n, connectedCandidateThreshold = minOf(n, it.connectedCandidateThreshold)) }
            }
            P2ScoreSlider("候选阈值", policy.connectedCandidateThreshold, enabled, vm::finishThreshold) { n ->
                vm.changeP2(drag = true) { it.copy(connectedCandidateThreshold = n, connectedSeedThreshold = maxOf(n, it.connectedSeedThreshold)) }
            }
            P2IntSlider("最大扩张距离：${distanceLabel(policy.connectedMaxDistance)}", policy.connectedMaxDistance, 1, 12, enabled, vm::finishThreshold) { n ->
                vm.changeP2(drag = true) { it.copy(connectedMaxDistance = n) }
            }
            Toggle("限制在原始黑色笔画 1px 邻域内", policy.connectedRestrictNearOriginalInk, enabled) { value ->
                vm.changeP2 { it.copy(connectedRestrictNearOriginalInk = value) }
            }
        }
        if (policy.mode == AiOutputMode.HYBRID && policy.hasMaskExpansion) {
            Choice("扩张目标", policy.expansionTarget, listOf(
                AiMaskExpansionTarget.REPLACEMENT_ONLY to "仅 AI 修复掩膜",
                AiMaskExpansionTarget.HARD_ERASE_ONLY to "仅强制擦白掩膜",
                AiMaskExpansionTarget.BOTH to "双掩膜分别扩张"), enabled, onChange = vm::changeExpansionTarget)
        }
    }
    val residual = policy.residualCleanup
    Group("03 残留笔画清理", if (residual.enabled) "已启用" else "关闭", false) {
        Toggle("启用残留笔画清理（可能误擦印刷内容）", residual.enabled, vm.canAdjust) { n ->
            vm.changeP2 { it.copy(residualCleanup = it.residualCleanup.copy(enabled = n)) }
        }
        if (residual.enabled) {
            P2ScoreSlider("最低候选分数", residual.minCandidateScore, vm.canAdjust, vm::finishThreshold) { n ->
                vm.changeP2(drag = true) { it.copy(residualCleanup = it.residualCleanup.copy(minCandidateScore = n)) }
            }
            P2IntSlider("邻域距离：${distanceLabel(residual.maxNeighborDistance)}", residual.maxNeighborDistance, 1, 12, vm.canAdjust, vm::finishThreshold) { n ->
                vm.changeP2(drag = true) { it.copy(residualCleanup = it.residualCleanup.copy(maxNeighborDistance = n)) }
            }
            P2IntSlider("最大连通区域面积：${areaLabel(residual.maxComponentArea)}", residual.maxComponentArea, 1, 5000, vm.canAdjust, vm::finishThreshold) { n ->
                vm.changeP2(drag = true) { it.copy(residualCleanup = it.residualCleanup.copy(maxComponentArea = n)) }
            }
            P2ScoreSlider("分数证据比例", residual.minScorePixelRatio, vm.canAdjust, vm::finishThreshold) { n ->
                vm.changeP2(drag = true) { it.copy(residualCleanup = it.residualCleanup.copy(minScorePixelRatio = n)) }
            }
        }
    }
    val noise = policy.noiseCleanup
    Group("04 小噪点清理", if (noise.enabled) "已启用" else "关闭", false) {
        Toggle("启用小噪点清理（可能误擦标点）", noise.enabled, vm.canAdjust) { n ->
            vm.changeP2 { it.copy(noiseCleanup = it.noiseCleanup.copy(enabled = n)) }
        }
        if (noise.enabled) {
            P2IntSlider("最大噪点面积：${areaLabel(noise.maxNoiseArea)}", noise.maxNoiseArea, 1, 200, vm.canAdjust, vm::finishThreshold) { n ->
                vm.changeP2(drag = true) { it.copy(noiseCleanup = it.noiseCleanup.copy(maxNoiseArea = n)) }
            }
            P2ScoreSlider("最低平均分数证据", noise.minScoreEvidence, vm.canAdjust, vm::finishThreshold) { n ->
                vm.changeP2(drag = true) { it.copy(noiseCleanup = it.noiseCleanup.copy(minScoreEvidence = n)) }
            }
            Toggle("要求靠近 AI 已擦除区域", noise.requireNearAiErased, vm.canAdjust) { n ->
                vm.changeP2 { it.copy(noiseCleanup = it.noiseCleanup.copy(requireNearAiErased = n)) }
            }
            if (noise.requireNearAiErased) {
                P2IntSlider("邻域距离：${distanceLabel(noise.maxNeighborDistance)}", noise.maxNeighborDistance, 1, 12, vm.canAdjust, vm::finishThreshold) { n ->
                    vm.changeP2(drag = true) { it.copy(noiseCleanup = it.noiseCleanup.copy(maxNeighborDistance = n)) }
                }
            }
        }
    }
    vm.qualityStatistics?.let {
        Text("实际擦除 ${it.actualErasedBlackPixels} / 原始黑像素 ${it.originalBlackPixels}；新增墨迹 ${it.addedInkPixels}", style = MaterialTheme.typography.bodySmall)
        it.maskPixels[QualityImage.RESIDUAL_CLEANUP_MASK]?.let { count -> Text("残留清理：$count 墨迹像素", style = MaterialTheme.typography.bodySmall) }
        it.maskPixels[QualityImage.NOISE_CLEANUP_MASK]?.let { count -> Text("噪点清理：$count 墨迹像素", style = MaterialTheme.typography.bodySmall) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(enabled = vm.canClear, onClick = vm::clearResult, modifier = Modifier.weight(1f)) { Text("清理") }
        OutlinedButton(enabled = vm.canExport, onClick = export, modifier = Modifier.weight(1f)) { Text("实验 ZIP") }
        Button(enabled = vm.canSave, onClick = save, modifier = Modifier.weight(1f)) { Text("保存 PNG") }
    }
}

@Composable
private fun P2ScoreSlider(label: String, value: Float, enabled: Boolean, finish: () -> Unit, change: (Float) -> Unit) {
    Text("$label：${String.format(Locale.ROOT, "%.2f", value)}")
    Slider(value, { change((it * 100).roundToInt() / 100f) }, enabled = enabled,
        onValueChangeFinished = finish, valueRange = 0f..1f)
}

@Composable
private fun P2IntSlider(label: String, value: Int, low: Int, high: Int, enabled: Boolean,
                        finish: () -> Unit, change: (Int) -> Unit) {
    Text(label)
    Slider(value.toFloat(), { change(it.roundToInt()) }, enabled = enabled,
        onValueChangeFinished = finish, steps = if (high-low <= 20) high-low-1 else 0,
        valueRange = low.toFloat()..high.toFloat())
}

@Composable
private fun ExperimentPage(vm: LabViewModel) {
    val rounds = vm.benchmarkRounds
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("连续10轮测试", style = MaterialTheme.typography.titleLarge)
        Text("同图同配置，首轮冷启动，后续复用 Session。")
        Button(enabled = vm.canRun && vm.config.reuseSession, onClick = { vm.start(10) }) { Text("开始性能测试") }
        if (vm.hasCache) {
            Text("清理当前画质结果后可开始新实验。")
            OutlinedButton(enabled = vm.canClear, onClick = { vm.clearResult(false) }) { Text("清理当前结果") }
        }
        if (!vm.config.reuseSession) Text("请在运行环境开启 Session 复用。")
        if (vm.benchmarkRequested > 0) {
            Text("完成 ${rounds.size}/${vm.benchmarkRequested} 轮", style = MaterialTheme.typography.titleMedium)
            val stats = labBenchmarkSummary(rounds)
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    stats.forEach { Text(it) }
                }
            }
            CopyText("复制本次压测摘要", stats.joinToString("\n") + "\n\n" + RepeatBenchmark.summary(rounds, vm.benchmarkRequested))
            rounds.forEachIndexed { i, r -> Text("#${i + 1} ${if (r.sessionHit) "复用" else "新建"} · ${r.totalMs} ms · ORT ${r.runMs} ms · ${r.peakPssMiB} MiB") }
        }
    }
}

@Composable
private fun DiagnosticPage(vm: LabViewModel, export: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("环境检测", style = MaterialTheme.typography.titleLarge)
        SelectionContainer { Text(vm.environment) }
        Text("所选后端：${vm.backends[vm.config.backendIndex].label}")
        OutlinedButton(enabled = vm.available && vm.unavailableSavedBackend == null, onClick = vm::probe) { Text("测试所选后端（无需照片或模型）") }
        OutlinedButton(enabled = vm.available, onClick = vm::releaseModelSession) { Text("释放模型 Session") }
        HorizontalDivider()
        Text("运行概要与中间产物", style = MaterialTheme.typography.titleMedium)
        if (vm.modelHash.isNotEmpty()) SelectionContainer { Text("模型 SHA256：${vm.modelHash}") }
        OutlinedButton(enabled = vm.hasResult, onClick = { vm.navigate(1) }) { Text("在结果查看器中查看诊断图") }
        Button(enabled = vm.canExport, onClick = export) { Text("导出画质实验 ZIP") }
        HorizontalDivider()
        Text("运行日志", style = MaterialTheme.typography.titleMedium)
        CopyText("复制最近诊断日志", vm.lastReport.ifBlank { vm.status })
        SelectionContainer { Text(vm.status + if (vm.lastReport.isNotBlank() && vm.lastReport != vm.status) "\n\n" + vm.lastReport else "") }
    }
}

@Composable
private fun CopyText(label: String, content: String) {
    val context = LocalContext.current
    OutlinedButton(onClick = {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("KitsuneScan Lab", content))
        Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
    }) { Text(label) }
}
