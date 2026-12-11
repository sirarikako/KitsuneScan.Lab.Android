# 画质调节公开 API（已正式化，待联合验收冻结）

本次为功能协作型接口正式化；P1/P2 算法不变。STRnet2、ONNX 输入输出契约、Tile/Halo/Margin/edge 填充、分块融合及默认 FULL 管线不变；当前正式主 App 不应启用 `@ExperimentalRestorationApi`。冻结须经过真机画质、兼容性和内存验收，按 [ENGINE_DELIVERY.md](ENGINE_DELIVERY.md) 执行。没有更换模型或引入新的权重。

## 参数

| 职责 | 参数 | 合法值 / 默认值 | 修改后 |
|---|---|---|---|
| 预处理 | ProcessingProfile.window | 奇数 11–151 / 101 | 重新推理 |
| 预处理 | ProcessingProfile.offset | 0–30 / 10 | 重新推理 |
| 预处理 | scale / interpolation / scaleWindow | 1/1.5/2/2.5×，BICUBIC/LANCZOS4，是否随倍率调整窗口 / 1×、BICUBIC、false | 重新推理 |
| 推理 | RestorationOptions.mirror（正式） | NONE / HORIZONTAL_FLIP；默认 NONE | 重新推理 |
| 预处理 | RestorationOptions.binarizationEnabled（正式） | true / false；默认 true | 重新推理 |
| 预处理 | color.enabled | false / true；默认 false | 重新推理 |
| 预处理 | color.colors | RED / BLUE / RED_BLUE；默认 RED_BLUE | 重新推理 |
| 预处理 | color.method | HSV / RGB / LAB / LOCAL / COMBINED；默认 COMBINED | 重新推理 |
| 预处理 | color.strength | 0–100 / 50 | 重新推理 |
| 预处理 | color.dilation | 0–3 / 0，推理网格像素 | 重新推理 |
| 合成 | QualityComposition.mode | FULL / MASKED / HARD_ERASE / HYBRID；默认 FULL | 仅重新合成 |
| 合成 | handwritingThreshold | 有限 Float32 0–1 / 0.5；Lab 步长 0.05 | 仅重新合成 |
| 运行时 | RuntimeConfig | 原有 Backend/threads/session/strict 等 | 新推理 |
| 实验 | blendMode / sampleEvery | 原有默认 NATIVE / 8 | 新推理 |

模型文件、SHA256、Tile、输入图（内容或几何变换）变化也须重新推理。1200 万推理像素硬上限不变。FULL 不受阈值影响；MASKED 阈值越低允许修改区域越大。分数是未经校准的模型输出，不表示概率。彩笔识别强度拓宽检测条件，不改变修复透明度；高强度与扩张可能误删印刷内容。

## 算法与 Windows 差异

处理顺序：推理倍率 → 可选彩笔预擦除 → 可选灰度/高斯自适应二值化（默认开启） → STRnet2 分块 → 可选镜像输出均值 → 分块加权融合 → FULL/MASKED → OutputGrid 还原到输入尺寸。

- 手写分数：mask 三通道均值后裁剪至 [0,1]；分块按现有权重融合，完整浮点分数最终除以权重后再判断 `score >= threshold`，绝不按 tile 阈值化。镜像按正常/水平翻转输入两次运行，同一 Session；翻转回输出坐标，先计算 RGB 浮点均值及各方向归约后的 score 均值，再进入原有融合算法。仍使用现有 RGB 量化及边界规则，不移植 Windows upstream preset 的其他变化。
- FULL：原有融合修复图；MASKED：以本次实际送入模型的图为基础（默认二值图，关闭二值化时为 RGB），只替换达到阈值的像素；Windows 的彩色（或预擦除彩色）底图不是 Android 合成基础。独立彩笔掩膜不与 AI 阈值掩膜混用。
- 彩笔：移植 Windows hue/saturation/value、signed RGB difference、Lab axis 和 512 最长边局部色差背景（11×11 median），组合条件沿用 Windows；椭圆核扩张、Telea 3px inpaint，掩膜外像素保留。Android 对全部方法都拒绝覆盖大于 40% 的掩膜（Windows HSV 仅禁止全覆盖），为主动的保守安全差异。不是可靠的手写/彩色印刷分类器。默认关闭。
- 不修改调用方原图。启用二值化时 BinaryReference 继续从同一次二值化生成，使用现有 KBR1 和 pixel-center-any-ink 映射；正式输出强制输入宽高。关闭时直接使用 RGB Float32 [0,1] 三通道推理，`binaryReference == null`、`whiteBackground == null`，不生成 KBR1 与二值纸面值；P1/P2 仅以输入亮度 <192 判定墨迹证据，不对推理图像二值化。模型声明的二值输入契约不变，RGB 模式实际画质待主 App 联合真机验收。

## 正式主 App 接口（不需要 opt-in）

ProcessingProfile 主构造器正式支持 scale、interpolation、scaleWindow 与 SUPPORTED_SCALES；原六参数位置调用和默认 101/10、1×、BICUBIC、false、NONE 保持。RestorationOptions(mirror, composition, binarizationEnabled = true) 正式承载镜像、可选二值化及 P1/P2 合成配置，保留原双参数位置调用，彩笔默认关闭。`RestorationOptions.binarizationEnabled` 与 `EffectiveConfig.binarizationEnabled` 均无需 opt-in，默认 true；正式一次性与快照入口都记录本次实际配置，重合成沿用原推理配置。候选待主 App 联合真机验收后冻结。QualityComposition、其枚举及 ResidualCleanupOptions、NoiseCleanupOptions 和有效参数属性均正式化。

```kotlin
val profile = ProcessingProfile(scale = 1.5, scaleWindow = true)
val options = RestorationOptions(composition = QualityComposition(AiOutputMode.HYBRID))
val snapshot = engine.restoreRecomposable(model, input, profile, runtime, options)
try {
    val policy = snapshot.initialComposition.copy(handwritingThreshold = 0.4f)
    val preview = snapshot.copyComposedPreview(policy, maxEdge = 1200)
    try { /* show preview */ } finally { preview.recycle() }
    val committed = snapshot.recompose(policy)
    try { /* save committed.output.bitmap */ } finally { committed.output.bitmap.recycle() }
} finally {
    snapshot.close()
    snapshot.initialOutput.bitmap.recycle()
}
```

多页等一次性处理使用 engine.restore(model, input, profile, runtime, options)，旧六参数入口不变。正式预览与实验 COMPOSED 预览共享全网格评估及最近中心采样，不能替代输入尺寸的正式结果。空间合成仍可能耗时，主 App 应在后台执行并取消过期任务；所有输出位图归调用方。快照不依赖 Session；关闭引擎后仍可使用。输入、倍率、镜像、二值化开关等变化须重推理。正式 RecompositionOutput 记录 composition 和 recompositionMs，output.execution 仍为原推理记录。

仍隔离：ColorPreeraseOptions、InkColors、InkDetection、QualityInferenceOptions、ExperimentalRestorationOptions、RestorationDiagnostics、BlendMode/sampleEvery、QualityImage、QualityStatistics、QualityDiagnosticsContract、applicableMasks() 和快照的 inferenceOptions、copyInferenceImage、copyPreviewImage、renderBatch、recomposeWithPreviews、writeScores，以及带 experimental/诊断的推理入口。实验 restoreRecomposable 必须显式传 experimental。

## API 示例（仅 Lab / 合法候选测试）

```kotlin
@OptIn(ExperimentalRestorationApi::class)
fun experiment(engine: AndroidRestorationEngine, model: ModelPackage, input: Bitmap) {
    val opts = ExperimentalRestorationOptions(
        quality = QualityInferenceOptions(
            mirror = MirrorEnhancement.NONE,
            color = ColorPreeraseOptions(enabled = false)
        ),
        composition = QualityComposition(AiOutputMode.FULL, 0.5f)
    )
    val cache = engine.restoreRecomposable(
        model, input, ProcessingProfile.experimental(), RuntimeConfig(),
        experimental = opts
    )
    try {
        engine.releaseSession() // cache 不依赖 Session
        val policy = QualityComposition(AiOutputMode.MASKED, 0.35f)
        val adjusted = cache.recompose(policy)
        try {
            // adjusted.output.bitmap 是输入尺寸；adjusted.composition / recompositionMs
            // 记录本次合成；output.execution 仍记录原始推理，不代表本次执行 ORT。
            val mask = cache.copyInferenceImage(QualityImage.THRESHOLD_MASK, policy)
            try { /* consume mask on inference grid */ } finally { mask.recycle() }
        } finally { adjusted.output.bitmap.recycle() }
    } finally {
        cache.close()
        cache.initialOutput.bitmap.recycle()
    }
}
```

只需要一次性处理时可使用实验 `restore(..., experimental = opts)`；FULL 默认不创建全页 Float32 缓存，MASKED 只在本次执行内使用中间结果。原有正式 `restore(model, source, profile, runtime, ...)` 不需要改调用方式。诊断回调可选（彩笔诊断位图仅在开启彩笔且请求诊断时提供）；接收者负责 dispose。

### 快照生命周期、线程与失效

- `RecomposableRestoration` 是一次推理的不可替换快照，不是按文件路径自动命中的全局缓存。内部独占二值字节数组、修复 ARGB 数组及 Float32 分数数组；关闭二值化时额外保留实际 RGB 颜色数组（每推理像素 4 字节）。不暴露可变数组或 ORT 对象。
- 模型、profile、runtime、图像网格与原始推理执行信息由 initialOutput 携带；inferenceOptions/initialComposition 记录该次配置。调用方必须在更换输入或推理配置时关闭旧快照，不能把旧结果标为新配置。Lab 锁定推理相关控件，点击清理结果解锁；换图/换模型/重新处理自动清理。
- 快照可反复合成、释放引擎 Session 或关闭引擎后仍可使用。close 幂等，释放数组引用；不回收调用方输入、initialOutput.bitmap、其他返回位图。所有返回位图由调用方回收。
- 快照方法串行同步；在后台 worker 调用，不在取消回调重入快照。每行检查取消，OpenCV 调用本身不可中断；关闭等待当前调用结束。不要与另一个线程同时回收使用中的 Bitmap。
- `copyInferenceImage` 返回完整推理网格；`copyPreviewImage` 最近像素中心采样，仅为预览，不能代替正式合成。score 灰度 PNG 仅用于显示；`writeScores` 写出原始 Float32 little-endian row-major（无头，尺寸来自 effectiveConfig/metadata），不关闭输出流。

### 内存与性能

1200 万像素：二值 ByteArray 12 MB、ARGB IntArray 48 MB、Float32 分数 48 MB，快照数组约 108 MB（十进制，约 103 MiB）；关闭二值化时额外颜色数组约 48 MB，实际峰值需真机验收。另有原图、输出、Lab 诊断 Bitmap、重合成临时位图、滑动融合带、ORT 和 Native 内存；不能把 108 MB 当作总峰值。仅按需启用快照；Lab 彩笔检测使用逐行 Java 数组，LOCAL 使用 OpenCV Float32 背景，及时释放临时 Mat；HSV/Lab 按 64 行分条转换，避免全图色彩转换与全图 float32 背景同时分配。对比视图静态预览最长边 1600、拖动动态预览 1200，避免全尺寸对比位图上传 GPU；实际保存和 ZIP 合成始终用全分辨率。8-bit 分数量化会引入最大约 0.5/255（0.00196）的绝对误差，阈值附近可能错误选择像素，本次不采用量化缓存。Float32 实际消耗及低内存安全性需真机测试；遇到内存不足应降低基础长边/倍率。镜像模型执行次数为分块数×2，实际耗时和收益待测。模型运行次数及 ORT 时间表示最终成功执行路径，自动回退前失败尝试单独按现有 fallback reason 记录。PSS 是离散采样而非连续峰值。

## Lab 操作与 ZIP

1. 选模型、图像，调整推理参数。默认 FULL、镜像关闭、彩笔关闭、高斯自适应二值化。选图后可在「图像预处理」查看 [背景分析并试用自动判断](IMAGE_STATE_ANALYSIS.md)。
2. 开始处理，最后一轮保留快照。完成后 FULL/MASKED 与阈值可直接调整，拖动期间只运行最长边 1200 的可取消、序号校验预览，不阻断滑条；松手/切模式或键盘调整稳定后才全尺寸合成，未提交及合成期间禁止保存/导出。清理结果后才允许改变推理配置。
3. 默认对比二值模型输入/AI 原始结果。可切换二值/当前合成、原始 AI/当前合成、彩色原图/彩笔预擦除、分数/阈值掩膜、彩笔掩膜/预擦除。左右共享缩放与平移；合成/掩膜交互预览为最近中心采样，细节验收用完整 ZIP。
4. 保存 PNG 是本次合成的输入尺寸结果；导出 ZIP 不重新推理。现有 original.png、model_input.png、ai_raw.png、score.png、base_original.png（>1×）、metadata.json、run_log.txt 语义保持。增加 color_result.png/color_mask.png（开启时），ai_threshold_mask.png、composed_inference.png、result.png（输入尺寸）、score_f32le.bin。metadata 记录原始推理参数、当前合成策略、缓存合成耗时及网格。自动识别实验另记 `image_state_analysis` 并按可用结果输出 `input_background_analysis.png`。ZIP 含私人原始图，用户显式本地导出，不自动上传。

## 自动验证与 S25 真机计划

新增 JVM 测试：阈值边界、NaN/Inf、单调性、FULL 独立、融合分数精度、镜像坐标及双输出均值。
新增 Android 合成模型测试：1/1.5/2/2.5×、奇数非方形页、独立 Float32 参考掩膜/合成及输出网格、KBR1 默认回归、关闭 Session/引擎后多次合成、释放与取消、镜像次数与 Kotlin/Native 一致性；新增彩笔合成图测试与 R8 候选接口 smoke。可选二值化正式化补充无 opt-in 编译契约、正式与实验路径逐像素对照、默认 KBR1/白底值回归及 R8 RGB smoke；真实画质与内存仍待主 App 联合验收。既有合成参考、默认 FULL、1200 万上限、正式入口、CI 门禁仍执行。实际通过状态以对应 PR Actions 为准，不在此预宣告。

| 组 | 对照 |
|---|---|
| A | 原默认 FULL，101/10、1×，同模型和后端 |
| B | MASKED 0.2 / 0.35 / 0.5 / 0.65 / 0.8 |
| C | NONE / HORIZONTAL_FLIP（保持其他参数一致） |
| D | 彩笔关闭/开启，红/蓝/红蓝与检测方法 |
| E | 强度 25/50/75 |
| F | 扩张 0/1/2/3 |
| G | 同快照连续调整、Session 释放后调整、重合成耗时与连续 PSS |
| H | 低分辨率与 1200 万上限附近，比较 Float32 内存；离线用 8-bit 重建分数与 Float32 阈值掩膜差异 |

固定相同输入、模型 SHA、后端及倍率，观察黑笔/铅笔/彩笔残留、印刷文字/数学符号/几何线条/表格/彩印误擦、淡笔及偏色纸、重叠区域、连续处理稳定性。先 CPU/合成回归，再 S25 HTP 私有候选 APK 真机；GPU/NPU、真实模型质量、12MP 内存压力与连续实测未执行，不标记为通过。保存真实验收证据后按规范冻结。主 App 在候选 SHA 完成 Lab CI 后接入新的画质配置与快照所有权、页面状态失效、后台重合成和对比 UI；不重复维护算法。

### Review 补强

初始输出位图在 Lab 快照关闭前保留；当前结果与初始位图按身份判重释放。诊断对象始终携带实际推理参数及初始合成策略，一次性 restore 的 ZIP 同样写入真实参数和 result.png，但不虚构 Float32 文件。日志区分初始与后续合成；首个正向模型执行后验证 provider（镜像额外执行不计入首次 profiling）。两种合成模式及缓存合成都经过 ContentProtection 边界（当前仅 NONE）。新增 Windows 检测规则的完整掩膜哈希对照、取消和源图不变性、一次性 MASKED、CLASSIC 镜像与 R8 彩笔路径测试；黄金哈希由 Python OpenCV 4.13 按 Windows 检测规则计算，Android 4.12 实际一致性由 CI 检查。真实图像峰值 PSS、prepMs、颜色误擦及交互仍需真机验收。

补充：ZIP 的阈值掩膜、推理网格合成及 Float32 存储语义仅在快照导出时存在；`result.png` 始终导出，因此保留 final_result_semantics。对比平移中心限制为实际可视范围，清理时复位倍率和中心。Lab 对参数拒绝与用户取消不再额外释放 Session；引擎内部执行失败（含在 Session block 内取消）仍按原有规则清理缓存，预处理拒绝/取消可保留已验证 Session，空闲及显式释放规则不变。


## P1：统一合成、混合擦除与 AI 掩膜扩张（未冻结）

默认正式 FULL、原 MASKED 与原始 Float32 阈值语义不变；P1 合成参数已正式化，诊断 API 仍为实验 API。P1 不包含连通扩张、残留笔画或孤立噪点清理，不修改彩笔算法。

| 参数 | 默认 / 范围 | 行为 |
|---|---|---|
| mode | FULL / FULL、MASKED、HARD_ERASE、HYBRID | FULL 原 AI；MASKED 达阈值替换；HARD_ERASE 达阈值纯白；HYBRID 低阈值修复、高阈值擦白优先 |
| handwritingThreshold | 0.50 / 有限 0..1 | 低阈值；FULL 不生效 |
| hardEraseThreshold | 0.80 / 有限 0..1 | 仅 HYBRID；不得低于低阈值 |
| expansionMode | NONE / NONE、MORPHOLOGICAL | 完整推理网格 OpenCV 椭圆核 |
| dilationRadius | 0 / 0..8 | 推理网格像素，0 不扩张；约输入 px = radius / 实际倍率 |
| expansionTarget | REPLACEMENT_ONLY / HARD_ERASE_ONLY、BOTH | HYBRID 分别扩张修复区/擦白区；MASKED/HARD_ERASE 只作用于本模式的有效掩膜；FULL 忽略 |

HYBRID 无扩张时，基础修复掩膜为低阈值至高阈值（不含高阈值），擦白掩膜为高阈值及以上。启用 AI 修复掩膜扩张时，以全部 score>=handwritingThreshold 的像素（包括高置信度强制擦白像素）作为种子；最终修复掩膜扣除有效擦白掩膜。两种目标独立扩张，REPLACEMENT_ONLY 不扩大强制擦白范围，擦白始终优先，两种有效掩膜互斥。所有参数仅重新合成，不重新推理或执行彩笔预处理。没有空间处理时按像素直接合成；扩张仅为选中目标临时分配单通道全图数组和 Mat，不在快照常驻。预览/输出/ZIP 共用单次空间评估；批量渲染逐张交付并由调用者释放，避免同时保留全尺寸诊断 Bitmap。拖动无空间参数保留 70ms/1200px 预览（仅渲染当前对比项所需 0–2 张动态图，坐标网格固定为已提交的推理网格或输入网格）；启用空间处理时松手后全网格精确计算，再生成 1600px 预览。过时任务不得覆盖最新参数。

灰度判定：整数 BT.601 luma=(77R+150G+29B+128) ushr 8，INK_LUMA_THRESHOLD=192；二值模型输入的黑像素为 0。实际擦除 = 原黑且结果 luma>=192；新增墨迹 = 原非黑且结果 luma<192；remaining_black_pixels 是结果全部墨迹，满足 original-erased+added=remaining。这不是识别准确率或印刷体保护率。

快照 ZIP 继续输出原 ai_threshold_mask.png（score>=handwritingThreshold），增加 ai_replacement_mask.png（有效修复且不被擦白覆盖）、ai_hard_erase_mask.png（有效强制擦白）、ai_expanded_mask.png（所选扩张目标的扩张后并集，含种子）、actual_erased_mask.png、added_ink_mask.png。掩膜白色=命中；前 3 项仅适用模式/启用扩张时输出。metadata 记录 hard_erase_threshold、ai_mask_expansion_mode、ai_mask_dilation_requested_radius（请求值）、ai_mask_dilation_radius（生效值）、ai_mask_dilation_grid、ai_mask_dilation_approx_input_px（X）、ai_mask_dilation_approx_input_px_y、ai_mask_expansion_target、postprocess_algorithm_version、ink_luma_threshold、active_postprocess_stages、postprocess_stage_ms、mask_coverage、original_black_pixels、remaining_black_pixels、actual_erased_black_pixels、added_ink_pixels 及掩膜语义。关闭扩张、半径为 0 或 FULL 时，生效半径及 X/Y 输入像素换算均为 0，请求值单独保留。postprocess_algorithm_version 为 p1-v2（HYBRID 修复扩张种子语义修订），ink_luma_threshold 与引擎共用 QualityDiagnosticsContract 常量。统计均在推理网格、OutputGrid 前；不重新推理。旧版持久化整数读入后以稳定名称保存；默认仍 FULL/0.50/无扩张。

### P1 真机实验计划（另立编号，原 A–H 计划仍保留）

| 组 | 固定同一模型、输入、后端、倍率的对照 |
|---|---|
| P1-A | 原 FULL |
| P1-B | 原 MASKED，阈值扫点 |
| P1-C | HARD_ERASE，不扩张 |
| P1-D | HARD_ERASE，普通椭圆扩张，0–8px 扫点 |
| P1-E | HYBRID，不扩张，独立扫双阈值 |
| P1-F | HYBRID，普通椭圆扩张，分别比较三种目标 |

记录原图、二值输入、分数、实际擦除掩膜、结果、重合成耗时及 PSS；重点观察印刷内容误擦、交叠处与数学符号。S25 实机、真实画质、12MP 连续内存峰值均待实际验证。不得据此声称改善或冻结引擎。


## P2：连通扩张、残留笔画与小噪点清理（未冻结）

P2 合成参数已正式化，均只重新合成；不调用 ORT、不新建 Session、不再次彩笔预处理。P2 默认关闭；FULL 忽略扩张，但显式启用任一清理时捕获 artifacts，允许在原 AI 图上执行该阶段。所有默认关闭时保持 P1 像素结果与无空间处理的快路径。

| 参数 | 默认 / 合法范围 |
|---|---|
| expansionMode | NONE；可选 MORPHOLOGICAL 或 HYSTERESIS_CONNECTED（互斥） |
| connectedSeedThreshold | 0.8 / 有限 0..1 |
| connectedCandidateThreshold | 0.1 / 有限 0..1，连通模式下 ≤ seed |
| connectedMaxDistance | 4 / 1..12 推理像素 |
| connectedRestrictNearOriginalInk | true；候选自身或 8 邻域含原始黑像素 |
| residualCleanup.enabled | false |
| residualCleanup.minCandidateScore | 0.15 / 有限 0..1 |
| residualCleanup.maxNeighborDistance | 2 / 1..12 推理像素 |
| residualCleanup.maxComponentArea | 400 / 1..5000 推理像素² |
| residualCleanup.minScorePixelRatio | 0.35 / 有限 0..1 |
| noiseCleanup.enabled | false |
| noiseCleanup.maxNoiseArea | 16 / 1..200 推理像素² |
| noiseCleanup.minScoreEvidence | 0.15 / 有限 0..1，域内平均分数 |
| noiseCleanup.requireNearAiErased | true |
| noiseCleanup.maxNeighborDistance | 4 / 1..12 推理像素 |

流程：基础阈值掩膜 → 互斥的掩膜扩张 → 基础合成 → 残留清理 → 小噪点清理 → 最终统计 → ContentProtection（NONE）→ OutputGrid。连通扩张以目标基础掩膜与种子阈值交集为种子，HYBRID 修复目标包含高分擦白种子，强制擦白优先；保留未成为种子的基础掩膜，但不把它们当成额外的零距离种子。8 邻域 BFS 按层推进，最多指定步数，不能越过不合格候选；无种子时保持基础掩膜。每层用 ByteArray 编码距离与基础标志，不分配全图 IntArray 队列。种子扫描同步记录初始活跃包围盒，后续每层仅扫描上一层前沿的包围盒，并在发现下一层像素时更新其四条边界；不增加数组、队列或全图扫描次数。包围盒内仍严格按当前层距离判断，结果与完整网格 BFS 一致。清理共同使用从原始二值黑、原 AI 输出 luma≥192 的种子生成的有限邻域距离+1；清理本身不产生新种子。残留清理要求面积、邻域、分数证据比例同时满足；噪点清理在残留阶段后按面积、平均分数及可选邻域约束判断。8 连通域使用 parent-direction 字节实现无栈遍历，仅保留不超过面积上限的待擦除索引，大连通域完整遍历后保留。两个阶段共用单字节清理标志；各自临时访问数组作用域独立。分数与距离只是启发式，不是印刷体保护或手写概率。

距离约输入像素 = 推理距离 / 实际轴倍率；面积约输入像素² = 推理面积 / (scaleX * scaleY)，等比时约除以倍率平方。Lab 滑条拖动期间有任何生效空间阶段时不执行近似算法，提交后精确计算；同一次空间评估提供所有预览与统计。ZIP 保留 P1 输出，按开关增加 residual_cleanup_mask.png、noise_cleanup_mask.png（白色为各阶段擦白的墨迹像素，两个清理阶段互斥；不等同于原黑像素数，可能包含 AI 新增墨迹）。metadata 增加 connected_*、residual_cleanup、noise_cleanup、active_postprocess_stages 与 postprocess_stage_ms 中邻域/阶段计时、residual_cleanup_erased_ink_pixels、noise_cleanup_erased_ink_pixels；实际擦除掩膜及墨迹守恒针对最终合成。连通扩张生效时 connected_effective_max_distance 非零，P1 的 effective dilation radius 保持 0；P2 生效时算法版本 p2-v1，否则 p1-v2。原持久化 JSON 缺字段时全部采用默认值。

### P2 真机对照组（同一图片、模型、推理配置，固定 P1 基线）

| 组 | 对照内容 |
|---|---|
| P2-G | 仅连通扩张；分别扫种子/候选阈值、步数与原墨邻域限制，对照 P1-F |
| P2-H | 仅残留笔画清理；扫邻域、面积和比例阈值 |
| P2-I | 仅小噪点清理；扫面积、均值与邻域约束 |
| P2-J | 组合连通扩张、残留和小噪点清理；含 FULL + 独立清理对照 |

重点观察数学公式、小数点、日文浊点/半浊点、中文标点、表格线、几何顶点与印刷断笔；记录各阶段掩膜和耗时、12MP 峰值 PSS、重复调参及取消。以上默认参数未被真机验证为最佳；S25 实测和真实画质验收待执行。
