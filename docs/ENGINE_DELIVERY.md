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
  - `RestorationOutput.binaryReference` 来自生成模型输入的同一次二值化。`whiteBackground` 由该次阈值算子记录为 8-bit 纸面值。参照以 `KBR1` 格式交接，12 字节头记录格式和 L1 尺寸，随后是按行、低位先行的 1-bit 像素。置位表示黑色。
  - 等尺寸保留原二值值。放大推理时，每个 L1 像素采用覆盖范围内的推理像素中心，只要含黑即保留黑色。合成回归覆盖奇数尺寸、单像素竖线、分数线和孤立小数点。实机纸面、放大回映射品质及连续运行内存作为冻结前的验收项目。
- **后端选择与执行元数据**：
  - `BackendSelection.AUTO` 优先尝试已具备 HTP 条件的 `Backend.NPU`，首块通过 ORT profiling 验证实际 EP；仅在尚未发出分块进度前，允许对明确的 `OrtException` / `BackendVerificationException` 执行整页 `Backend.CPU` 回退并记录 `wholeRunFallbackReason`。手动显式指定 `Backend.NPU` 或 `strict = true` 严禁静默回退。
  - `ExecutionMetadata` 独立记录 `requestedBackend`、`actualBackend`、`actualProviders`（算子调用次数与耗时）、`wholeRunFallbackReason`、`fallbackOccurred`、`mixedExecution` 及 `verificationScope`（`current_session_first_tile` / `cached_session_first_tile`）。
  - `EngineIdentity` 提供 `ID = "kitsunescan-android"`、`version = BuildConfig.ENGINE_VERSION`、`pipelineVersion = null`（首个真机验收版本冻结前保持 `null`）、`PIPELINE_VARIANT = "strnet2-l2-candidate-v1"`、`EXPERIMENTAL = true` 及支持的各独立 Schema 版本集合。
- **`@ExperimentalRestorationApi` 编译期隔离**：
  - `BlendMode` 对照、`sampleEvery`、推理尺度诊断图像回调（`RestorationDiagnostics`：`inferenceOriginal` / `modelInput` / `inferenceRaw` / `score`）以及未冻结多倍率实验构造 `ProcessingProfile.experimental(...)` 均标记 `@ExperimentalRestorationApi`（`RequiresOptIn.Level.ERROR`）。主仓不启用该注解，从编译期阻断实验旋钮误入正式链路。

## 跨仓开发与验收

- **算法实验型**覆盖模型、后端、算法、性能和画质优化。原则上先在 Lab 做专项真机实验，取得验收证据并冻结引擎后接入主 App。真实验收也可使用主 App 取得的同版本、同后端证据。
- **功能协作型**覆盖接口扩展、辅助输出以及需要主 App 联合验证的功能。同仓 Lab 功能 PR 触发 `Android Lab P0` 时，三个完整作业（`android (standard, Standard)`、`android (qnnExperimental, QnnExperimental)`、`android-native-smoke`）直接检出精确 PR head SHA 并执行 `Verify exact candidate checkout` 证明实际 checkout 与候选 SHA 一致，同时由 `pr-merge-compat` 校验与 `main` 的合并兼容性（树一致时秒级复用，仅在 `main` 分叉时补跑合并提交编译、单测与 Lint），避免同一提交重复两轮完整 CI，正常开发无需所有者手动触发 Actions。`workflow_dispatch`（支持 `verification_only` 跳过私有 APK 上传）保留为备用方式。已通过验证的固定候选 SHA 只要仍属于该同仓 PR 提交历史，不因 PR 后续追加提交而无故失效；Fork PR 不参与候选证明与私有交付。
- 主 App 通过 `external/engine` 子模块 gitlink 固定完整 SHA，在 `settings.gradle.kts` 仅挂载 `external/engine/engine-android` 为 `:engine`。开发分支与 PR 可引用有上述通过证据的候选 SHA，执行完整集成 CI，并按现有签名授权生成 Standard 或私有 QNN APK。候选流程固定 Lab 源仓与工作流。有需修改的 Lab 验证工作流时，先单独合入 Lab main，再用其验证候选。现行交付为源码子模块。
- 主 App 的开发验证和正式合并分别检查。合并到主 App main 前，GitHub 必须通过 `Formal engine for main`，验证合并候选的 gitlink 精确对应 Lab main 上不可变的注释 `engine-vX.Y.Z` tag 及验收档案。主 App main 构建再次校验。Lab `main` 应要求通过全部 4 项 `Android Lab P0` 检查并保持分支最新，同时保护 `engine-v*` tag 的更新与删除（实际仓库规则配置状态以仓库设置为准）。
- 功能协作型先由所有者使用固定签名主 App 真机验收。通过后记录实际证据，经授权以 **Merge commit** 合并 Lab 功能 PR（保留实际验收的候选 SHA 在 Lab `main` 历史中，不采用 Squash/Rebase 改写该 SHA），为包含验收档案的 Lab `main` 提交打注释 tag。核对冻结提交与实测候选的 `engine-android` 内容及共享构建输入（`gradle/`、`build.gradle.kts`、`gradle.properties`、`settings.gradle.kts`）一致，包含 Native、R8 消费规则和依赖。冻结允许追加验收档案、同步文档及仅更新引擎 Gradle 的默认 `engineVersion` 字符串。影响运行行为的改动应在新候选 SHA 上重新执行对应验收。主 App PR 改钉该 tag 对应的提交，重新跑 CI 和 Review 后由所有者确认合并。

## 工具链、Flavor 与 ABI 约定
- 工具链对齐主仓：Gradle `9.9.2`、AGP `9.5.3`（内置 Kotlin 支持，子模块不声明 `org.jetbrains.kotlin.android` 插件且不硬编码插件版本）、Kotlin `2.4.21`、`compileSdk 37.1`、JVM target `17`、CI JDK `21`、NDK `27.2.12479018`、CMake `3.22.1`。`:engine-android` 保持 `minSdk = 33`，兼顾实验设备并满足主仓 `minSdk 36` 合并要求。
- `:engine-android` 通过 `runtime` Product Flavor 隔离运行依赖与 ABI：
  - `standard`（默认）：`com.microsoft.onnxruntime:onnxruntime-android:1.22.0` + `org.opencv:opencv:4.12.0`，支持 `arm64-v8a` 与 `x86_64`（保障 API 36 `x86_64` 模拟器运行真实合成模型 smoke）。主仓 `standard` 变体固定消费该变体作为 CPU/模拟器回归基线。
  - `qnnExperimental`：`com.microsoft.onnxruntime:onnxruntime-android-qnn:1.23.2`（严格约束 `com.qualcomm.qti:qnn-runtime:2.37.1`）+ `org.opencv:opencv:4.12.0`，仅构建 `arm64-v8a`。主仓 `qnn` 个人变体通过 `matchingFallbacks += "qnnExperimental"` 消费该变体，固定签名 APK 仅推送至所有者私有仓库 `sirarikako/KitsuneScan.PrivateReleases`（`app-qnn-main` / `app-qnn-dev`）。许可允许范围内可进行开发、基准及个人构建；实际使用许可疑问独立记录，未经授权不向他人提供 APK 或运行时。Lab CI 对 `qnnExperimental` 不再上传公开 Actions Artifact（仅保留不含二进制的文本依赖/哈希审计清单），改为在同仓 `main` `push`、同仓 `pull_request`（排除 Fork PR）或未选择 `verification_only` 的 `workflow_dispatch` 时强制要求有效私有仓配置与固定签名，按目标渠道串行化并由 `scripts/private_release.py` 校验目标仓库确为私有且新 `versionCode` 严格大于既有 Release 后推送固定签名 Release/Debug APK 至所有者私有仓库 Release（`main` 更新 `lab-qnn-main`，同仓 PR/分支更新 `lab-qnn-dev` 预发布；Release 与校验文件同时记录来源 PR/分支 SHA、实际构建 checkout SHA 及递增版本号）。
- 生产 Release APK 与固定签名真机 Debug APK 由宿主 App 按构建类型/构建参数收缩为仅 `arm64-v8a`，不在 `:engine-android` 写死全局单 ABI 过滤。
- QNN 当前通过 `nativeLibraryDir` 查找物理后端库，仅 `qnnExperimental` 变体启用 `jniLibs.useLegacyPackaging = true`；`standard` 变体保持未压缩页对齐打包并通过 `zipalign -c -P 16 -v 4` 校验。

## Native 16 KiB 与 R8 门禁（含 OpenCV 4.12 升级依据）
- NDK r27 开启 `-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON`；`scripts/verify_native.py` 强制拦截 AAR 与 APK 中任何未达到 16 KiB `PT_LOAD` 对齐的 Android 宿主 ELF64（`--experimental-qnn-dsp` 仅在实验 QNN 检查中识别已知 Hexagon `EM_HEXAGON=164` DSP skeleton 固件，所有宿主 ELF 仍严格强制验收；`standard` 不豁免任何库）。
- **OpenCV `4.11.0` → `4.12.0` 升级说明**：`org.opencv:opencv:4.11.0` 携带的 `libc++_shared.so` 其 4 个 `PT_LOAD` 段对齐均为 `4096`（OpenCV 4.11 Android 包基于 NDK 26 构建，上游已于 [opencv#27310](https://github.com/opencv/opencv/issues/27310) / [PR #26057](https://github.com/opencv/opencv/pull/26057) 在 `4.12.0` 修复）。升级 Android 侧依赖至 `org.opencv:opencv:4.12.0` 后，`standard` 与 `qnnExperimental` 的全部宿主 ELF 均达到 `16384` 对齐，且由 `scripts/audit_runtime.py` 确认每个 ABI 仅存在唯一 `libc++_shared.so` 来源（不使用 `pickFirst`）。合成测试对照基线仍保持原 `opencv-python-headless==4.11.0.86` 零改动，以检验预处理与分块结果逐像素无漂移；ARM64 真机画质与性能仍须独立实测验收。
- `engine-android/consumer-rules.pro` 保留 JNI 绑定与 ORT/OpenCV 必要符号；由 Lab `:app` Release（开启 R8 混淆压缩）构建、模拟器 R8 仪器测试以及主仓真实集成构建直接验证。

## 内部引擎验收档案模板（`docs/releases/engine-vX.Y.Z.md`）
打 `engine-vX.Y.Z` tag 前，在 `docs/releases/engine-vX.Y.Z.md` 如实记录来源 commit、引擎／流水线／Schema／配置版本、ABI 和依赖哈希、许可审查，以及实际验收 App 版本（若冻结时更新了引擎版本标识，分别记录已测与正式版本）、设备、系统、模型哈希、配置、实际后端、检查结果及 CI 链接。可用主 App 或 Lab App 真机证据。根据实际影响选画质、延迟、PSS、连续运行、取消或历史兼容等项目，并记录未覆盖项及原因。十轮量化作为需要比较性能或稳定性时的专项，不是每次接口变更的固定门禁。合成与模拟器检查分别记录。

维护者确认实际验收通过后按以下字段登记。测试引擎提交写完整 SHA，验收证据引用真实报告或记录。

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
- ARM64 真机连续 10 轮量化耗时/PSS/画质对比（OpenCV 4.12.0 与 `OutputGrid.restoreToInput` 正式 `engine-v1.0.0` 冻结项）：后续按需补测。
- 缩回输入网格插值候选（Bicubic / Lanczos4 对比 OpenCV `INTER_AREA`）：列为后续独立画质实验项，不在本次契约冻结中变更算子。
- QNN Runtime 与 STRnet2 权重实际使用许可分别审核（见 [QNN_LICENSE_REVIEW.md](QNN_LICENSE_REVIEW.md)），仍有未确认事项；不公开分发受限制品，不以公众发行授权阻塞许可允许的开发。
