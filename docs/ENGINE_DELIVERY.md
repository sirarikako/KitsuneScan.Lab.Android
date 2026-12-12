# `:engine-android` 跨仓交付与公开 API 契约

KitsuneScan 及其 Lab 仅供开发者本人使用，主 App 是通用文档扫描及图像处理工具，不出售、不向他人提供、不公开发行或上架。扫描与去手写等能力不绑定教育、办公或其他行业，不依据文档内容、类型或实际用途审查或限制功能及 AI 后端。正常图像处理、设备/模型兼容性验证及隐私保护不受此约束。开发者及实际使用者仍须遵守适用第三方许可；通用工具定位、个人及离线使用不构成许可豁免。

本文件的公开 API 指模块间可调用接口，正式/生产 Release 与内部验收 tag 指本人使用的稳定基线，不代表向公众发行。保留跨仓版本固定、可复现构建、真机验收及数据兼容；不以商业发行、应用商店或下游用户审批作为开发门禁。

## 职责与模块边界
- `:engine-android`（包名 `com.kitsunescan.restoration`）是 Android 本地复原算法的唯一源码位置，仅包含模型加载、配置解析、前处理、推理、C++ JNI 分块融合、后处理、输出网格还原与 Session 管理；内部实现（`Engine`、`Tiles`、`TileBlend`、`NativeBlend`、`SessionCache`、`InferenceScaleAdapter`、`ContentProtection`）全部收紧为 `internal`，公开 API 不暴露任何 `com.kitsunescan.lab` 或 `LabResult` 类型。
- `:lab-tools`（包名 `com.kitsunescan.lab.tools`）负责画质诊断 ZIP（`DiagnosticExport`）、连续稳定性统计（`RepeatBenchmark`）与硬件探针/本进程原生日志（`BackendDiagnostics`），不挂载到主仓。
- `:app`（包名 `com.kitsunescan.lab`）是独立实验 App，负责实验 UI、基础最长边解码实验、模型及私有加密模型包导入，并统一调用 `AndroidRestorationEngine.restore()`。
- Windows 仅保留在手动可选工作流 `pc-experiment.yml`；日常 Android CI 使用本仓独立的合成 ONNX 与参考实现生成测试样本，不依赖其他实验仓库。
- 不提交第三方模型权重、密钥或个人扫描素材；模型授权与运行时授权分别独立审查。

## 公开 API、输出网格对齐与实验隔离
- **执行入口与线程模型**：
  - `AndroidRestorationEngine.restore(model, source, profile, runtime, cancelled, progress)` 接收 `ModelPackage`（含 SHA-256 校验与 `ModelCapabilities`）、`ProcessingProfile`（含 `profileId`、`profileVersion`、`schemaVersion`）、`RuntimeConfig`（`BackendSelection.AUTO`/`EXPLICIT`、`Backend`、线程数、Session 复用、`nativeLibraryDir`、可选 `cacheDir`）及调用方持有的原尺寸不透明输入 `Bitmap`。
  - `ModelCapabilities` 在构造期即按当前 STRnet2 Tensor 契约校验（仅支持 3 通道、`RGB_BINARY_FLOAT01` 与 `supportsScoreOutput = true`），避免声明与引擎实际能力不一致；`AndroidRestorationEngine.validateModel(model)` 提供独立于推理的完整性与 ONNX 输入/输出契约（`image` / `restored` / `mask` FP32 形状）校验，使用临时 CPU Session 并在结束时立即释放，不影响已缓存的运行 Session。
  - 首块 ORT profiling 临时目录写入 `RuntimeConfig.cacheDir`（未指定时回退至进程 `java.io.tmpdir`），绝不向调用方持有的模型文件所在目录写入临时文件。
  - 调用为阻塞式，由调用方置于后台串行 worker；引擎实例内部对 `restore` / `validateModel` / `releaseSession` / `signal(LifecycleSignal)` / `close` 加锁串行化，默认 120 秒空闲自动释放 Session 且绝不打断在途 Native/ORT 调用；禁止在进度或诊断回调内重入或释放引擎。
  - 调用方持有输入 `source`（引擎只读、不修改、不回收）与返回的 `RestorationOutput.bitmap`。
- **强制输入输出网格对齐（无开关）**：
  - `:engine-android` 内部不提供 `maxEdge` 预缩小逻辑；若目标推理像素数超过 `OutputGrid.MAX_INFERENCE_PIXELS`（`12,000,000`），直接抛异常失败。
  - 当 `profile.scale > 1.0` 时，内部放大推理完成后无条件调用 `OutputGrid.restoreToInput(...)` 还原至 `source.width × source.height`，因此 `RestorationOutput.bitmap` 宽高恒等于输入图像宽高。
  - `EffectiveConfig.mapping` 记录实际整数宽高比（`inferenceScaleX` / `inferenceScaleY`）、半像素中心约定（`half_pixel`）与 `AlignmentSemantics.INPUT_GRID_RESTORED_CONTENT_UNVERIFIED`（尺寸还原不代表模型内容零形变）。`ContentProtection` 仅保留 L2 P2 原卷保护边界（默认 `NONE`），不与 `OutputGrid` 混用。
  - 启用二值化时，`RestorationOutput.binaryReference` 来自生成模型输入的同一次二值化。`whiteBackground` 由该次阈值算子记录为 8-bit 纸面值。参照以 `KBR1` 格式交接，12 字节头记录格式和 L1 尺寸，随后是按行、低位先行的 1-bit 像素。置位表示黑色。
  - 等尺寸保留原二值值。放大推理时，每个 L1 像素采用覆盖范围内的推理像素中心，只要含黑即保留黑色。合成回归覆盖奇数尺寸、单像素竖线、分数线和孤立小数点。实机纸面、放大回映射品质及连续运行内存作为冻结前的验收项目。
- **后端选择与执行元数据**：
  - `BackendSelection.AUTO` 优先尝试已具备 HTP 条件的 `Backend.NPU`，首块通过 ORT profiling 验证实际 EP；仅在尚未发出分块进度前，允许对明确的 `OrtException` / `BackendVerificationException` 执行整页 `Backend.CPU` 回退并记录 `wholeRunFallbackReason`。手动显式指定 `Backend.NPU` 或 `strict = true` 严禁静默回退。
  - `ExecutionMetadata` 独立记录 `requestedBackend`、`actualBackend`、`actualProviders`（算子调用次数与耗时）、`wholeRunFallbackReason`、`fallbackOccurred`、`mixedExecution` 及 `verificationScope`（`current_session_first_tile` / `cached_session_first_tile`）。
  - `EngineIdentity` 提供 `ID = "kitsunescan-android"`、`version = BuildConfig.ENGINE_VERSION`、`pipelineVersion = null`（首个真机验收版本冻结前保持 `null`）、`PIPELINE_VARIANT = "strnet2-l2-candidate-v1"`、`EXPERIMENTAL = true` 及支持的各独立 Schema 版本集合。
- **`@ExperimentalRestorationApi` 编译期隔离**：
  - `BlendMode` 对照、`sampleEvery`、推理尺度诊断图像回调（`RestorationDiagnostics`：`inferenceOriginal` / `modelInput` / `inferenceRaw` / `score`）以及兼容 Lab 的 `ProcessingProfile.experimental(...)` 工厂 均标记 `@ExperimentalRestorationApi`（`RequiresOptIn.Level.ERROR`）。主仓不启用该注解，从编译期阻断实验旋钮误入正式链路。

- **已正式化、待主 App 联合验收的功能协作型 API**：`ProcessingProfile` 多倍率构造、`SUPPORTED_SCALES`、`RestorationOptions`（镜像、可选二值化与 P1/P2 合成）、必传 options 的七参数 `restore` 重载、正式 `restoreRecomposable`、`RecomposableRestoration` 的初始输出/合成、`recompose`、`copyComposedPreview` 与 `close`、`RecompositionOutput`。残留清理邻域上限 12 推理网格像素。旧六参数入口、默认 FULL、KBR1/OutputGrid 契约不变；主 App 不需 opt-in。候选 SHA 须通过完整 Lab CI 后方可固定接入。
- `RestorationOptions.binarizationEnabled` 与 `EffectiveConfig.binarizationEnabled` 已正式化（默认 `true`，待主 App 联合真机验收冻结）；正式一次性与可重合成入口均透传该设置，输出记录本次实际设置。关闭时跳过高斯二值化，直接使用缩放后的 RGB / Float32 [0,1] 三通道输入（实验入口仍可额外使用彩笔预擦除），保留未选中区域的 RGB。该模式超出模型声明的二值输入语义，但不修改模型契约；真实模型效果待验收。关闭时 `binaryReference == null`、`whiteBackground == null`，不生成 KBR1 或二值纸面值；P1/P2 的墨迹证据与统计统一使用模型输入亮度 <192（不对实际推理图像二值化）。切换需重新推理，快照保留实际输入。RGB 模式额外保留每像素 4 字节的颜色数组，真机内存待验收。`QualityInferenceOptions` 仍为实验 API；旧六参数入口和默认二值化行为不变。
- 实验入口及诊断（包括 `QualityImage`、原始分数、批量诊断预览和统计）仍保持 `@ExperimentalRestorationApi`。快照所有权、失效、取消、分数精度及验收见 [QUALITY_TUNING_API.md](QUALITY_TUNING_API.md)。未经联合真机验收不得冻结。

## 正式预处理（engine-v1.0.0-rc5）

`RestorationOptions.preprocessing` 为空时按旧 `binarizationEnabled` 执行。新的 `PreprocessingOptions` 仅由一次性 restore 接受，可重合成入口显式拒绝非空预处理请求。传入后，只有 `PaperMode.GAUSSIAN_BINARY` 启用二值化。AUTO 与 Lab 共用 [版本化分析](IMAGE_STATE_ANALYSIS.md)，只有 RAW_LIKE 执行保色增强，分析失败记为 ANALYSIS_FAILED 并保守跳过。取消和明确处理失败向调用者传播。Halo 沿用默认值。

在 L1 执行分析和可选保色增强，再用原图和当前图成对执行[边缘清理](DOCUMENT_BORDER_CLEANUP.md)，随后缩放、彩笔预擦除、可选高斯、推理、合成及 OutputGrid 还原。边缘与彩笔独立，扩张以推理网格像素计。仅 Lab 可以开启杂质诊断。每页 EffectiveConfig.preprocessing 保存请求、实际方式、分析版本及依据、边缘跳过原因、是否改图和彩笔掩膜像素数。

黑白输出沿用 KBR1。RGB 增强、边缘实际改图或彩笔实际修补时，调用者另持有并负责释放 RestorationOutput.rgbReference，来自该次模型 RGB 输入，使用相同 OutputGrid 还原。其余 RGB 页（含只缩放）借助宿主的 L1 几何来源恢复，无额外参照或二值白底。普通调用无需诊断和可重合成快照。

## 跨仓开发与验收

- **算法实验型**覆盖模型、后端、算法、性能和画质优化。原则上先在 Lab 做专项真机实验，取得验收证据并冻结引擎后接入主 App。真实验收也可使用主 App 取得的同版本、同后端证据。
- **功能协作型**覆盖接口扩展、辅助输出以及需要主 App 联合验证的功能。同仓 Lab 功能 PR 触发 `Android Lab P0` 时，由 `Detect changed scope` 基于完整 PR 差异（`HEAD^1..HEAD`）分类：纯 `.md` 文档 PR 跳过 Android 构建，其余（含无法判断时 fail-closed）按精确 PR head SHA 执行三个完整作业（`android (standard, Standard)`、`android (qnnExperimental, QnnExperimental)`、`android-native-smoke`）及 `pr-merge-compat`（树一致时秒级复用，仅在 `main` 分叉时补跑合并提交编译、单测与 Lint），最终由 `Required verification` 统一汇总门禁。三个候选作业名、`pr-merge-compat` 与 `Verify exact candidate checkout` 步骤名作为跨仓契约保持稳定。`workflow_dispatch`（支持 `verification_only` 跳过私有 APK 上传）保留为备用方式。已通过验证的固定候选 SHA 只要仍属于该同仓 PR 提交历史，不因 PR 后续追加提交而无故失效；Fork PR 不参与候选证明与私有交付。
- 主 App 通过 `external/engine` 子模块 gitlink 固定完整 SHA，在 `settings.gradle.kts` 仅挂载 `external/engine/engine-android` 为 `:engine`。开发分支与 PR 可引用有上述通过证据的候选 SHA，执行完整集成 CI，并按现有签名授权生成 Standard 或私有 QNN APK。候选流程固定 Lab 源仓与工作流。有需修改的 Lab 验证工作流时，先单独合入 Lab main，再用其验证候选。现行交付为源码子模块。
- 主 App 的开发验证和正式合并分别检查。合并到主 App `main` 前，GitHub 必须同时通过主仓 `Required verification` 与独立的 `Formal engine for main`（验证合并候选的 gitlink 精确对应 Lab `main` 上不可变的注释 `engine-vX.Y.Z` tag、验收档案及已测 SHA 祖先链）。Lab `main` Ruleset 要求通过 `Required verification`、保持分支最新、仅允许 **Merge commit**，并保护 `engine-v*` tag 的更新与删除。
- 功能协作型先由所有者使用固定签名主 App 真机验收。用户确认通过后即授权后续完结流程：**直接在原 Lab 功能 PR 中追加精简验收档案 `docs/releases/<tag>.md` 与默认 `engineVersion` 字符串更新**（不再单开独立冻结 PR），通过 `Required verification` 后以 **Merge commit** 合并到 Lab `main`（确保实测候选 SHA 留在 `main` 祖先历史中，即使自动删除 PR 分支也不丢失）。打 tag 前必须运行 `python3 scripts/verify_engine_freeze.py --tag <tag> --target <merge_sha>` 校验目标提交位于 `main`、tag 尚不存在、默认 `engineVersion` 与 tag 一致、实测 SHA 为目标提交祖先且 `engine-android` 及共享构建输入（`gradle/`、`build.gradle.kts`、`gradle.properties`、`settings.gradle.kts`）与实测候选等价，通过后再创建并推送注释 `engine-v*` tag。影响运行行为的改动应在新候选 SHA 上重新执行对应验收。主 App PR 改钉该 tag 对应的提交，完成最终 CI 与差分 Review 后合入。

## 工具链、Flavor 与 ABI 约定
- 工具链对齐主仓：Gradle `9.9.2`、AGP `9.5.3`（内置 Kotlin 支持，子模块不声明 `org.jetbrains.kotlin.android` 插件且不硬编码插件版本）、Kotlin `2.4.21`、`compileSdk 37.1`、JVM target `17`、CI JDK `21`、NDK `27.2.12479018`、CMake `3.22.1`。`:engine-android` 保持 `minSdk = 33`，兼顾实验设备并满足主仓 `minSdk 36` 合并要求。
- `:engine-android` 通过 `runtime` Product Flavor 隔离运行依赖与 ABI：
  - `standard`（默认）：`com.microsoft.onnxruntime:onnxruntime-android:1.22.0` + `org.opencv:opencv:4.12.0`，支持 `arm64-v8a` 与 `x86_64`（保障 API 36 `x86_64` 模拟器运行真实合成模型 smoke）。主仓 `standard` 变体固定消费该变体作为 CPU/模拟器回归基线。
  - `qnnExperimental`：`com.microsoft.onnxruntime:onnxruntime-android-qnn:1.23.2`（严格约束 `com.qualcomm.qti:qnn-runtime:2.37.1`）+ `org.opencv:opencv:4.12.0`，仅构建 `arm64-v8a`。主仓 `qnn` 个人变体通过 `matchingFallbacks += "qnnExperimental"` 消费该变体，固定签名 APK 仅推送至所有者私有仓库 `sirarikako/KitsuneScan.PrivateReleases`（`app-qnn-main-vc<versionCode>` / `app-qnn-pr-<PR号>-vc<versionCode>`）。许可允许范围内可进行开发、基准及个人构建；实际使用许可疑问独立记录，未经授权不向他人提供 APK 或运行时。Lab CI 对 `qnnExperimental` 不再上传公开 Actions Artifact（仅保留不含二进制的文本依赖/哈希审计清单），改为在同仓 `main` `push`、同仓 `pull_request`（排除 Fork PR）或未选择 `verification_only` 的 `workflow_dispatch` 时强制要求有效私有仓配置与固定签名，按目标渠道串行化并由 `scripts/private_release.py` 验证目标仓库为私有、渠道版本未回退且草稿资产完整后发布固定签名 Release/Debug APK 至所有者私有仓库 Release（`main` 发布 `lab-qnn-main-vc<versionCode>`，同仓开放 PR 发布 `lab-qnn-pr-<PR号>-vc<versionCode>` 预发布；Release 说明记录来源 PR/分支 SHA、实际构建 checkout SHA 和递增版本号，校验文件记录 APK 哈希）。
- 生产 Release APK 与固定签名真机 Debug APK 由宿主 App 按构建类型/构建参数收缩为仅 `arm64-v8a`，不在 `:engine-android` 写死全局单 ABI 过滤。
- QNN 当前通过 `nativeLibraryDir` 查找物理后端库，仅 `qnnExperimental` 变体启用 `jniLibs.useLegacyPackaging = true`；`standard` 变体保持未压缩页对齐打包并通过 `zipalign -c -P 16 -v 4` 校验。

## Native 16 KiB 与 R8 门禁（含 OpenCV 4.12 升级依据）
- NDK r27 开启 `-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON`；`scripts/verify_native.py` 强制拦截 AAR 与 APK 中任何未达到 16 KiB `PT_LOAD` 对齐的 Android 宿主 ELF64（`--experimental-qnn-dsp` 仅在实验 QNN 检查中识别已知 Hexagon `EM_HEXAGON=164` DSP skeleton 固件，所有宿主 ELF 仍严格强制验收；`standard` 不豁免任何库）。
- **OpenCV `4.11.0` → `4.12.0` 升级说明**：`org.opencv:opencv:4.11.0` 携带的 `libc++_shared.so` 其 4 个 `PT_LOAD` 段对齐均为 `4096`（OpenCV 4.11 Android 包基于 NDK 26 构建，上游已于 [opencv#27310](https://github.com/opencv/opencv/issues/27310) / [PR #26057](https://github.com/opencv/opencv/pull/26057) 在 `4.12.0` 修复）。升级 Android 侧依赖至 `org.opencv:opencv:4.12.0` 后，`standard` 与 `qnnExperimental` 的全部宿主 ELF 均达到 `16384` 对齐，且由 `scripts/audit_runtime.py` 确认每个 ABI 仅存在唯一 `libc++_shared.so` 来源（不使用 `pickFirst`）。合成测试对照基线仍保持原 `opencv-python-headless==4.11.0.86` 零改动，以检验预处理与分块结果逐像素无漂移；ARM64 真机画质与性能仍须独立实测验收。
- `engine-android/consumer-rules.pro` 保留 JNI 绑定与 ORT/OpenCV 必要符号；由 Lab `:app` Release（开启 R8 混淆压缩）构建、模拟器 R8 仪器测试以及主仓真实集成构建直接验证。

## 内部引擎验收档案模板（`docs/releases/engine-vX.Y.Z.md`）
打 `engine-vX.Y.Z` tag 前，在 `docs/releases/engine-vX.Y.Z.md` 以精简结构化形式如实记录必要信息，避免与 PR 描述和 CI 日志重复复制大段文本：
- **核心元信息**：目标 tag、已测/冻结 `engineVersion`、来源 PR 与已测候选 SHA、相关 CI 运行链接。
- **工具链与依赖**：未变更时直接引用上一冻结版本档案（仅在依赖/工具链变化时列出差异及 AAR SHA-256）。
- **实机验收与未覆盖项**：实际验收 App 版本（`versionName`/`versionCode`）、设备/系统、模型与配置、实际后端、验收结果及未覆盖项原因（十轮量化按需专项执行）。
- **许可审查**：指向 [QNN_LICENSE_REVIEW.md](../QNN_LICENSE_REVIEW.md) 及个人私有分发约束。
- **机器校验结论字段**（须原样保留，供 `verify_engine_freeze.py` 与主仓 `verify_engine.py` 校验）：

```text
Owner approval: confirmed
Personal-use license review: confirmed
ARM64 real-device acceptance: passed
Tested engine commit: <40-character SHA>
Acceptance evidence: <record or report reference>
```

## 当前验收状态
- 合成 ONNX 推理、OpenCV 4.11 参考对照、1×/1.5×/2×/2.5× 输出网格还原、自动回退/严格模式、取消与空闲释放、R8 混淆执行及宿主 ELF/ZIP 16 KiB 门禁由 CI 自动验证（以对应 PR Actions 结果为准）。
- `engine-v1.0.0-rc1` 个人自用固定基线档案见 [docs/releases/engine-v1.0.0-rc1.md](releases/engine-v1.0.0-rc1.md)（已通过主 App 真机 QNN HTP 冒烟可用确认，供主仓钉死版本以隔离后续 Lab 实验）。
- `engine-v1.0.0-rc2` 局部修整二值化参照与显式白底值验收档案见 [docs/releases/engine-v1.0.0-rc2.md](releases/engine-v1.0.0-rc2.md)（基于 PR #16 候选 `438a383`，经主 App PR #27 `vc1131` 真机验收通过后冻结）。
- `engine-v1.0.0-rc3` 画质调节与免重新推理正式公开 API 验收档案见 [docs/releases/engine-v1.0.0-rc3.md](releases/engine-v1.0.0-rc3.md)（基于 PR #26 候选 `4179c82`，经主 App PR #45 `vc2031` 真机联合验收通过后冻结）。
- `engine-v1.0.0-rc4` 可选二值化正式公开 API 验收档案见 [docs/releases/engine-v1.0.0-rc4.md](releases/engine-v1.0.0-rc4.md)（基于 PR #29 候选 `355783a`，经主 App PR #48 `vc2131` 真机联合验收通过后冻结）。
- `engine-v1.0.0-rc5` 正式预处理及对齐 RGB 参照见[联合验收档案](releases/engine-v1.0.0-rc5.md)（Lab PR #35 候选 `7ffe8c8`，主 App PR #56 `vc2851`）。
- ARM64 真机连续 10 轮量化耗时/PSS/画质对比（OpenCV 4.12.0 与 `OutputGrid.restoreToInput` 正式 `engine-v1.0.0` 冻结项）：后续按需补测。
- 缩回输入网格插值候选（Bicubic / Lanczos4 对比 OpenCV `INTER_AREA`）：列为后续独立画质实验项，不在本次契约冻结中变更算子。
- QNN Runtime 与 STRnet2 权重实际使用许可分别审核（见 [QNN_LICENSE_REVIEW.md](QNN_LICENSE_REVIEW.md)），仍有未确认事项；不公开分发受限制品，不以公众发行授权阻塞许可允许的开发。
