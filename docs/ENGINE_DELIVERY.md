# `:engine-android` 跨仓交付契约

## 职责与模块边界
- `:engine-android`（包名 `com.kitsunescan.restoration`）是 Android 本地复原算法的唯一源码位置，仅包含模型加载、配置解析、前处理、推理、C++ JNI 分块融合、后处理、输出网格还原与 Session 管理。
- `:lab-tools`（包名 `com.kitsunescan.lab.tools`）负责画质诊断 ZIP（`DiagnosticExport`）、连续稳定性统计（`RepeatBenchmark`）与硬件探针/本进程原生日志（`BackendDiagnostics`），不挂载到主仓。
- `:app`（包名 `com.kitsunescan.lab`）是独立实验 App，负责实验 UI、基础最长边解码实验、模型及私有加密模型包导入。
- Windows 仅保留在手动可选工作流 `pc-experiment.yml`；日常 Android CI 使用本仓独立的合成 ONNX 与参考实现生成测试样本，不依赖其他实验仓库。
- 不提交第三方模型权重、密钥或个人扫描素材；模型授权与运行时授权分别独立审查。

## 跨仓源码交付（`git submodule` 钉死验收 Tag）
- 不发布 GitHub Packages Maven 制品，不配置跨仓 Packages Token / PAT，也不维护独立的外部消费者工程。
- 主仓库 `KitsuneScan` 通过 `external/engine`（`git submodule`）钉死已完成真机验收的不可变 tag `engine-vX.Y.Z`，在 `settings.gradle.kts` 中仅挂载 `external/engine/engine-android` 为 `:engine` 从源码编译：
  ```kotlin
  include(":engine")
  project(":engine").projectDir = file("external/engine/engine-android")
  ```
- 每个 `engine-vX.Y.Z` tag 必须对应本仓内已提交的 `docs/releases/engine-vX.Y.Z.md` 真机验收档案，已发布 tag 禁止覆盖或移动。日常实验分支与未验收提交不打正式 `engine-v*` tag。

## 工具链、Flavor 与 ABI 约定
- 工具链对齐主仓：Gradle `9.9.2`、AGP `9.5.3`（内置 Kotlin 支持，子模块不声明 `org.jetbrains.kotlin.android` 插件且不硬编码插件版本）、Kotlin `2.4.21`、`compileSdk 37.1`、JVM target `17`、CI JDK `21`、NDK `27.2.12479018`、CMake `3.22.1`。`:engine-android` 保持 `minSdk = 33`，兼顾实验设备并满足主仓 `minSdk 36` 合并要求。
- `:engine-android` 通过 `runtime` Product Flavor 隔离运行依赖与 ABI：
  - `standard`（默认）：`com.microsoft.onnxruntime:onnxruntime-android:1.22.0` + `org.opencv:opencv:4.12.0`，支持 `arm64-v8a` 与 `x86_64`（保障 API 36 `x86_64` 模拟器运行真实合成模型 smoke）。主仓通过 `missingDimensionStrategy("runtime", "standard")` 固定消费合规变体。
  - `qnnExperimental`：`com.microsoft.onnxruntime:onnxruntime-android-qnn:1.23.2`（严格约束 `com.qualcomm.qti:qnn-runtime:2.37.1`）+ `org.opencv:opencv:4.12.0`，仅构建 `arm64-v8a`。在再分发许可未确认前仅限 Lab 实验使用。
- 生产 Release APK 与固定签名真机 Debug APK 由宿主 App 按构建类型/构建参数收缩为仅 `arm64-v8a`，不在 `:engine-android` 写死全局单 ABI 过滤。
- QNN 当前通过 `nativeLibraryDir` 查找物理后端库，仅 `qnnExperimental` 变体启用 `jniLibs.useLegacyPackaging = true`；`standard` 变体保持未压缩页对齐打包并通过 `zipalign -c -P 16 -v 4` 校验。

## Native 16 KiB 与 R8 门禁（含 OpenCV 4.12 升级依据）
- NDK r27 开启 `-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON`；`scripts/verify_native.py` 强制拦截 AAR 与 APK 中任何未达到 16 KiB `PT_LOAD` 对齐的 Android 宿主 ELF64（`--experimental-qnn-dsp` 仅在实验 QNN 检查中识别已知 Hexagon `EM_HEXAGON=164` DSP skeleton 固件，所有宿主 ELF 仍严格强制验收；`standard` 不豁免任何库）。
- **OpenCV `4.11.0` → `4.12.0` 升级说明**：`org.opencv:opencv:4.11.0` 携带的 `libc++_shared.so` 其 4 个 `PT_LOAD` 段对齐均为 `4096`（OpenCV 4.11 Android 包基于 NDK 26 构建，上游已于 [opencv#27310](https://github.com/opencv/opencv/issues/27310) / [PR #26057](https://github.com/opencv/opencv/pull/26057) 在 `4.12.0` 修复）。升级 Android 侧依赖至 `org.opencv:opencv:4.12.0` 后，`standard` 与 `qnnExperimental` 的全部宿主 ELF 均达到 `16384` 对齐，且由 `scripts/audit_runtime.py` 确认每个 ABI 仅存在唯一 `libc++_shared.so` 来源（不使用 `pickFirst`）。合成测试对照基线仍保持原 `opencv-python-headless==4.11.0.86` 零改动，以检验预处理与分块结果逐像素无漂移；ARM64 真机画质与性能仍须独立实测验收。
- `engine-android/consumer-rules.pro` 保留 JNI 绑定与 ORT/OpenCV 必要符号；由 Lab `:app` Release（开启 R8 混淆压缩）构建、模拟器 R8 仪器测试以及主仓真实集成构建直接验证。

## 发布验收档案模板（`docs/releases/engine-vX.Y.Z.md`）
打 `engine-vX.Y.Z` tag 前，须由维护者在 `docs/releases/engine-vX.Y.Z.md` 如实记录：来源 commit、`engineVersion`、`pipelineVersion` / `pipelineVariant`、支持的各独立 `schemaVersion` 与 `profileId/profileVersion`、解析依赖及 ABI/哈希清单、真机设备/系统/模型 SHA256/配置、画质与耗时/PSS/连续 10 轮/取消实测结果、16 KiB 与 R8 CI 链接、许可证审查结论。仅在真实审核与实机测试通过后方可填写：
```text
Owner approval: confirmed
Redistribution review: confirmed
ARM64 real-device acceptance: passed
```

## 当前验收状态
- 合成 ONNX 推理、OpenCV 4.11 参考对照、分块融合一致性、模拟器 CPU smoke、R8 混淆执行与宿主 ELF/ZIP 16 KiB 门禁由 CI 自动验证（以对应 PR Actions 结果为准）。
- ARM64 真机画质、内存、耗时与连续运行（含 OpenCV 4.12.0 升级后回归）：待真机实测验收。
- QNN Runtime 与 STRnet2 权重再分发许可：未确认（见 [QNN_LICENSE_REVIEW.md](QNN_LICENSE_REVIEW.md)），禁止公开再分发。
