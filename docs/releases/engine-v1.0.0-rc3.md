# 内部引擎验收档案：`engine-v1.0.0-rc3`

本档案用于为 KitsuneScan 主 App 冻结画质调节与免重新推理正式公开 API 对应的 `:engine-android` 引擎版本（正式开放 `ProcessingProfile` 多倍率/插值/窗口随倍率、`RestorationOptions` 镜像与 P1/P2 合成参数、正式 `restore(..., options)`、`restoreRecomposable(...)`、`RecomposableRestoration.recompose` / `copyComposedPreview` / `close`，并将 `ResidualCleanupOptions.maxNeighborDistance` 上限对齐至 `12` 推理网格像素；彩笔预擦除与 Lab 诊断 API 继续保持 `@ExperimentalRestorationApi` 隔离）。本仓库及主 App 仅供开发者本人使用，内部验收 tag 不是公开发行。

## 1. 版本与契约标识

| 字段 | 值 |
|---|---|
| 目标不可变 Tag | `engine-v1.0.0-rc3` |
| 已测候选提交 | `4179c825e749194cbbf005cceaf83b6818d9accd`（Lab PR #26 精确候选；经 Merge commit 合入 Lab `main` 后保留祖先链） |
| `engineId` | `kitsunescan-android` |
| 已测 / 冻结 `engineVersion` | 已测候选 `1.0.0-rc2` → 冻结版本 `1.0.0-rc3`（冻结仅变更 `engine-android/build.gradle.kts` 默认版本字符串，其余引擎源码、Native、R8 规则及构建依赖与已测提交完全一致） |
| `pipelineVersion` | `null`（个人自用阶段冻结；10 轮 OpenCV 4.12 性能量化基准按需另行安排至 `engine-v1.0.0`） |
| `pipelineVariant` | `strnet2-l2-candidate-v1` |
| `experimental` | `true` |
| 支持的 Schema 版本 | `modelSchema = [1]`、`profileSchema = [1]`、`runtimeSchema = [1]` |
| 默认处理契约 | 既有 6 参数 `restore()` 与默认 `ProcessingProfile()`（`window = 101`、`offset = 10`、`scale = 1.0`、`BICUBIC`、`scaleWindow = false`）、默认 `FULL` 管线、KBR1 二值化参照、显式白底值与 `OutputGrid.restoreToInput` 强制回原尺寸契约完全不变 |

## 2. 工具链、ABI 与解析依赖清单

构建基线、NDK/CMake 工具链及 `standard` / `qnnExperimental` 运行时依赖与上一冻结版本 [engine-v1.0.0-rc2](engine-v1.0.0-rc2.md) 完全一致，无任何依赖或工具链变更。

依赖与哈希证据见 Lab PR #26 [Run #48274219923](https://github.com/sirarikako/KitsuneScan.Lab.Android/actions/runs/48274219923) 的 `native-runtime-evidence-standard` 与 `native-runtime-evidence-qnnExperimental`。

## 3. 自动验证证据（合成、模拟器、16 KiB 与 R8）

- **Lab PR #26 精确检出 CI**：[Run #48274219923](https://github.com/sirarikako/KitsuneScan.Lab.Android/actions/runs/48274219923)（精确候选 SHA `4179c825e749194cbbf005cceaf83b6818d9accd`）全部通过：
  - `android (standard, Standard)`、`android (qnnExperimental, QnnExperimental)`、`android-native-smoke` 均通过 `Verify exact candidate checkout`、无 `@ExperimentalRestorationApi` opt-in 生产契约编译测试（`ProductionContractApiTest`）、12px 残留清理边界、全倍率镜像 P1/P2 正式与实验路径一致及关闭 Session/引擎后快照可用回归、Lint、R8 混淆 Release（含正式与实验双路径 `R8SmokeHarness`）、`verify_native.py` 16 KiB 对齐及 API 36 模拟器测试；
  - `pr-merge-compat` 与 `Required verification` 通过；
  - 交付私有固定签名 Lab QNN APK（`lab-qnn-pr-26`，`0.2.8-engine-contract+b83.4179c82` / `vc840`）。
- **主 App PR #45 集成与覆盖安装 CI**：`sirarikako/KitsuneScan` [PR #45](https://github.com/sirarikako/KitsuneScan/pull/45) [Run #48289261591](https://github.com/sirarikako/KitsuneScan/actions/runs/48289261591) 8/8 通过：
  - `Engine integration provenance` 校验固定引用 `4179c825e749194cbbf005cceaf83b6818d9accd` 通过；
  - `verify`、`instrument-standard (0/1)` 通过 Standard 构建、单测、Lint、16 KiB、Room v5 无变更校验及 API 36 模拟器全量仪器/Compose 测试（三预设持久化与恢复、S18 全参数调参、S11 统一弹窗与 12MP 预检、真实合成 ONNX 单页与批量三模式回归）；
  - `sign-and-verify` 通过固定签名与 API 36 覆盖安装数据保留验证；
  - `qnn-verify-and-private-release` 通过 ARM64 / 16 KiB 宿主 ELF 校验并交付固定签名私有 QNN APK（`app-qnn-pr-45`，`0.1.0-dev-qnn+b203.1b9fd7e` / `vc2031`）。

## 4. 真机验收与未覆盖项

- **已完成**：
  - Lab P1（PR #24）与 P2（PR #25）均已在所有者 ARM64 真机（S25）完成实机验收并合入 `main`；
  - 所有者于 2026-12-09 在本人 ARM64 真机（S25）安装主 App PR #45 固定签名私有 QNN Release APK（`0.1.0-dev-qnn+b203.1b9fd7e` / `vc2031`，集成候选引擎提交 `4179c825e749194cbbf005cceaf83b6818d9accd`）完成本次正式 API、三预设、S18 全参数调参、S11 统一弹窗与自动倍率联合真机验收并确认通过。
- **未覆盖项与原因**：本次冻结面向功能协作型正式 API 接入与参数上限对齐，未改动推理算子、缩放插值或运行时依赖；10 轮 OpenCV 4.12 性能/PSS 量化基准仍保留至后续性能专项按需执行。

## 5. 个人使用许可审查

- 详见 [QNN_LICENSE_REVIEW.md](../QNN_LICENSE_REVIEW.md)。本项目仅供开发者本人使用、不公开发行、不向第三方提供受限运行时或权重；QNN 固定签名 APK 仅通过所有者私有仓库 `sirarikako/KitsuneScan.PrivateReleases` 交付，不上传公开 Artifact。

## 6. 冻结结论

```text
Owner approval: confirmed
Personal-use license review: confirmed
ARM64 real-device acceptance: passed
Tested engine commit: 4179c825e749194cbbf005cceaf83b6818d9accd
Acceptance evidence: KitsuneScan PR #45 (0.1.0-dev-qnn+b203.1b9fd7e / vc2031, CI run 48289261591; Lab PR #26 CI run 48274219923; owner S25 ARM64 real-device joint acceptance passed 2026-12-09)
```
