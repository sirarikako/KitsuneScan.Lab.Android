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
- **后端选择与执行元数据**：
  - `BackendSelection.AUTO` 优先尝试已具备 HTP 条件的 `Backend.NPU`，首块通过 ORT profiling 验证实际 EP；仅在尚未发出分块进度前，允许对明确的 `OrtException` / `BackendVerificationException` 执行整页 `Backend.CPU` 回退并记录 `wholeRunFallbackReason`。手动显式指定 `Backend.NPU` 或 `strict = true` 严禁静默回退。
  - `ExecutionMetadata` 独立记录 `requestedBackend`、`actualBackend`、`actualProviders`（算子调用次数与耗时）、`wholeRunFallbackReason`、`fallbackOccurred`、`mixedExecution` 及 `verificationScope`（`current_session_first_tile` / `cached_session_first_tile`）。
  - `EngineIdentity` 提供 `ID = "kitsunescan-android"`、`version = BuildConfig.ENGINE_VERSION`、`pipelineVersion = null`（首个真机验收版本冻结前保持 `null`）、`PIPELINE_VARIANT = "strnet2-l2-candidate-v1"`、`EXPERIMENTAL = true` 及支持的各独立 Schema 版本集合。
- **`@ExperimentalRestorationApi` 编译期隔离**：
  - `BlendMode` 对照、`sampleEvery`、推理尺度诊断图像回调（`RestorationDiagnostics`：`inferenceOriginal` / `modelInput` / `inferenceRaw` / `score`）以及未冻结多倍率实验构造 `ProcessingProfile.experimental(...)` 均标记 `@ExperimentalRestorationApi`（`RequiresOptIn.Level.ERROR`）。主仓不启用该注解，从编译期阻断实验旋钮误入正式链路。

## 跨仓源码交付（两类流程与 `git submodule` 固定引用）
- 不发布 GitHub Packages Maven 制品，不配置跨仓 Packages Token / PAT，也不维护独立的外部消费者工程。
- 主仓库 `KitsuneScan` 通过 `external/engine`（`git submodule`）仅挂载 `external/engine/engine-android` 为 `:engine` 从源码编译，禁止浮动分支引用（`.gitmodules` 不配置跟踪分支）：
  ```kotlin
  include(":engine")
  project(":engine").projectDir = file("external/engine/engine-android")
  ```
- 按引擎改动性质区分两类跨仓开发与验收流程：
  - **算法实验型**（模型、后端、算子/算法、性能及画质优化）：原则上保留 Lab 专项真机实验与验收，合入 Lab `main`、提交 `docs/releases/engine-vX.Y.Z.md` 并冻结不可变 `engine-vX.Y.Z` tag 后，主 App 再正式升级子模块。
  - **功能协作型**（公开 API 扩展、辅助输出及需要主 App 配合验收的功能）：允许 Lab 功能 PR 完整通过 Lab CI（`Android Lab P0` 的 `android (standard, Standard)`、`android (qnnExperimental, QnnExperimental)` 与 `android-native-smoke` 全部通过）后，主 App 开发分支与 PR 固定引用该通过 Lab CI 的候选 commit SHA，执行主仓完整集成 CI 并交付固定签名 `standard` 与私有 `qnn` APK 供本人集中真机验收。未经 Lab CI 验证的候选提交不得被主仓开发分支引用。
- **主 App 真机验收证据与按影响范围验收**：允许直接使用主 App 真机测试结果作为引擎验收证据，不强制在 Lab App 重复同一轮真机测试；按实际改动影响范围决定真机验收项目，不强制每次改动重复完整 10 轮性能测试。
- **开发验证通过与允许合并的边界**：主 App 开发分支与 PR 引用通过 Lab CI 的候选 commit 可通过开发集成 CI 并交付固定签名 APK；但主 App 合入 `main` 前仍受正式引擎合并门禁约束——必须先将实际验收证据记入 `docs/releases/engine-vX.Y.Z.md`、合并 Lab 功能 PR、在 Lab 冻结不可变 `engine-vX.Y.Z` tag（禁止覆盖或移动已发布 tag），且确保冻结版本的实际引擎代码与已测试代码一致，再将主仓 PR 切换至该正式 tag 通过合并门禁。

## 工具链、Flavor 与 ABI 约定
- 工具链对齐主仓：Gradle `9.9.2`、AGP `9.5.3`（内置 Kotlin 支持，子模块不声明 `org.jetbrains.kotlin.android` 插件且不硬编码插件版本）、Kotlin `2.4.21`、`compileSdk 37.1`、JVM target `17`、CI JDK `21`、NDK `27.2.12479018`、CMake `3.22.1`。`:engine-android` 保持 `minSdk = 33`，兼顾实验设备并满足主仓 `minSdk 36` 合并要求。
- `:engine-android` 通过 `runtime` Product Flavor 隔离运行依赖与 ABI：
  - `standard`（默认）：`com.microsoft.onnxruntime:onnxruntime-android:1.22.0` + `org.opencv:opencv:4.12.0`，支持 `arm64-v8a` 与 `x86_64`（保障 API 36 `x86_64` 模拟器运行真实合成模型 smoke）。主仓 `standard` 变体固定消费该变体作为 CPU/模拟器回归基线。
  - `qnnExperimental`：`com.microsoft.onnxruntime:onnxruntime-android-qnn:1.23.2`（严格约束 `com.qualcomm.qti:qnn-runtime:2.37.1`）+ `org.opencv:opencv:4.12.0`，仅构建 `arm64-v8a`。主仓 `qnn` 个人变体通过 `matchingFallbacks += "qnnExperimental"` 消费该变体，固定签名 APK 仅推送至所有者私有仓库 `sirarikako/KitsuneScan.PrivateReleases`（`app-qnn-main` / `app-qnn-dev`）。许可允许范围内可进行开发、基准及个人构建；实际使用许可疑问独立记录，未经授权不向他人提供 APK 或运行时。Lab CI 对 `qnnExperimental` 不再上传公开 Actions Artifact（仅保留不含二进制的文本依赖/哈希审计清单），改为在同仓 `main` `push`、同仓 `pull_request`（排除 Fork PR）或 `workflow_dispatch` 时强制要求有效私有仓配置与固定签名，按目标渠道串行化并由 `scripts/private_release.py` 校验目标仓库确为私有且新 `versionCode` 严格大于既有 Release 后推送固定签名 Release/Debug APK 至所有者私有仓库 Release（`main` 更新 `lab-qnn-main`，同仓 PR/分支更新 `lab-qnn-dev` 预发布；Release 与校验文件同时记录来源 PR/分支 SHA、实际构建 checkout SHA 及递增版本号）。
- 生产 Release APK 与固定签名真机 Debug APK 由宿主 App 按构建类型/构建参数收缩为仅 `arm64-v8a`，不在 `:engine-android` 写死全局单 ABI 过滤。
- QNN 当前通过 `nativeLibraryDir` 查找物理后端库，仅 `qnnExperimental` 变体启用 `jniLibs.useLegacyPackaging = true`；`standard` 变体保持未压缩页对齐打包并通过 `zipalign -c -P 16 -v 4` 校验。

## Native 16 KiB 与 R8 门禁（含 OpenCV 4.12 升级依据）
- NDK r27 开启 `-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON`；`scripts/verify_native.py` 强制拦截 AAR 与 APK 中任何未达到 16 KiB `PT_LOAD` 对齐的 Android 宿主 ELF64（`--experimental-qnn-dsp` 仅在实验 QNN 检查中识别已知 Hexagon `EM_HEXAGON=164` DSP skeleton 固件，所有宿主 ELF 仍严格强制验收；`standard` 不豁免任何库）。
- **OpenCV `4.11.0` → `4.12.0` 升级说明**：`org.opencv:opencv:4.11.0` 携带的 `libc++_shared.so` 其 4 个 `PT_LOAD` 段对齐均为 `4096`（OpenCV 4.11 Android 包基于 NDK 26 构建，上游已于 [opencv#27310](https://github.com/opencv/opencv/issues/27310) / [PR #26057](https://github.com/opencv/opencv/pull/26057) 在 `4.12.0` 修复）。升级 Android 侧依赖至 `org.opencv:opencv:4.12.0` 后，`standard` 与 `qnnExperimental` 的全部宿主 ELF 均达到 `16384` 对齐，且由 `scripts/audit_runtime.py` 确认每个 ABI 仅存在唯一 `libc++_shared.so` 来源（不使用 `pickFirst`）。合成测试对照基线仍保持原 `opencv-python-headless==4.11.0.86` 零改动，以检验预处理与分块结果逐像素无漂移；ARM64 真机画质与性能仍须独立实测验收。
- `engine-android/consumer-rules.pro` 保留 JNI 绑定与 ORT/OpenCV 必要符号；由 Lab `:app` Release（开启 R8 混淆压缩）构建、模拟器 R8 仪器测试以及主仓真实集成构建直接验证。

## 内部引擎验收档案模板（`docs/releases/engine-vX.Y.Z.md`）
打 `engine-vX.Y.Z` tag 前，须由维护者在 `docs/releases/engine-vX.Y.Z.md` 如实记录：来源 commit（若经功能协作型验收，同时记录已测候选 commit 并确认冻结版本的引擎代码与已测代码一致）、`engineVersion`、`pipelineVersion` / `pipelineVariant`、支持的各独立 `schemaVersion` 与 `profileId/profileVersion`、解析依赖及 ABI/哈希清单、真机设备/系统/模型 SHA256/配置、按实际影响范围执行的真机验收结果（可直接使用主 App 真机实测记录，不强制对非算法改动重复 10 轮性能测试）、Lab 与主 App CI（含 16 KiB 与 R8）链接、以及与该构建实际依赖和使用范围相关的许可证审查结论（无需不存在的公众发行审批）。仅在真实审核与实机测试通过后方可填写：
```text
Owner approval: confirmed
Personal-use license review: confirmed
ARM64 real-device acceptance: passed
```

## 当前验收状态
- 合成 ONNX 推理、OpenCV 4.11 参考对照、1×/1.5×/2×/2.5× 输出网格还原、自动回退/严格模式、取消与空闲释放、R8 混淆执行及宿主 ELF/ZIP 16 KiB 门禁由 CI 自动验证（以对应 PR Actions 结果为准）。
- `engine-v1.0.0-rc1` 个人自用固定基线档案见 [docs/releases/engine-v1.0.0-rc1.md](releases/engine-v1.0.0-rc1.md)（已通过主 App 真机 QNN HTP 冒烟可用确认，供主仓钉死版本以隔离后续 Lab 实验）。
- ARM64 真机连续 10 轮量化耗时/PSS/画质对比（OpenCV 4.12.0 与 `OutputGrid.restoreToInput` 正式 `engine-v1.0.0` 冻结项）：后续按需补测。
- 缩回输入网格插值候选（Bicubic / Lanczos4 对比 OpenCV `INTER_AREA`）：列为后续独立画质实验项，不在本次契约冻结中变更算子。
- QNN Runtime 与 STRnet2 权重实际使用许可分别审核（见 [QNN_LICENSE_REVIEW.md](QNN_LICENSE_REVIEW.md)），仍有未确认事项；不公开分发受限制品，不以公众发行授权阻塞许可允许的开发。
