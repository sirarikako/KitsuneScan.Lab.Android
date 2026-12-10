# 内部引擎验收档案：`engine-v1.0.0-rc4`

本档案用于为 KitsuneScan 主 App 冻结可选二值化正式公开 API 对应的 `:engine-android` 引擎版本（在正式 `RestorationOptions` 与 `EffectiveConfig` 新增默认 `true` 的 `binarizationEnabled`，并由正式 `restore(..., options)` 与 `restoreRecomposable(..., options)` 透传；关闭时跳过高斯自适应二值化，直接使用缩放后的 RGB Float32 `[0,1]` 三通道推理且 `binaryReference == null`、`whiteBackground == null`；既有 6 参数 `restore()`、默认 `binarizationEnabled = true` 的 KBR1 / 白底值 / `OutputGrid` 契约，以及彩笔与 Lab 诊断 API 的 `@ExperimentalRestorationApi` 隔离保持不变）。本仓库及主 App 仅供开发者本人使用，内部验收 tag 不是公开发行。

## 1. 版本与契约标识

| 字段 | 值 |
|---|---|
| 目标不可变 Tag | `engine-v1.0.0-rc4` |
| 已测候选提交 | `355783a3e19ae76745fd435f067d8cc24059da19`（Lab PR #29 精确候选；经 Merge commit 合入 Lab `main` 后保留祖先链） |
| `engineId` | `kitsunescan-android` |
| 已测 / 冻结 `engineVersion` | 已测候选 `1.0.0-rc3` → 冻结版本 `1.0.0-rc4`（冻结仅变更 `engine-android/build.gradle.kts` 默认版本字符串，其余引擎源码、Native、R8 规则及构建依赖与已测提交完全一致） |
| `pipelineVersion` | `null`（个人自用阶段冻结；10 轮 OpenCV 4.12 性能量化基准按需另行安排至 `engine-v1.0.0`） |
| `pipelineVariant` | `strnet2-l2-candidate-v1` |
| `experimental` | `true` |
| 支持的 Schema 版本 | `modelSchema = [1]`、`profileSchema = [1]`、`runtimeSchema = [1]` |
| 默认处理契约 | 既有 6 参数 `restore()` 与默认 `ProcessingProfile()` / `RestorationOptions()`（`binarizationEnabled = true`、`window = 101`、`offset = 10`、`scale = 1.0`、`BICUBIC`、`scaleWindow = false`）、默认 `FULL` 管线、KBR1 二值化参照、显式白底值与 `OutputGrid.restoreToInput` 强制回原尺寸契约完全不变 |

## 2. 工具链、ABI 与解析依赖清单

构建基线、NDK/CMake 工具链及 `standard` / `qnnExperimental` 运行时依赖与上一冻结版本 [engine-v1.0.0-rc3](engine-v1.0.0-rc3.md)（延用 [engine-v1.0.0-rc2](engine-v1.0.0-rc2.md)）完全一致，无任何依赖或工具链变更。

依赖与哈希证据见 Lab PR #29 [Run #48509616081](https://github.com/sirarikako/KitsuneScan.Lab.Android/actions/runs/48509616081) 的 `native-runtime-evidence-standard` 与 `native-runtime-evidence-qnnExperimental`。

## 3. 自动验证证据（合成、模拟器、16 KiB 与 R8）

- **Lab PR #29 精确检出 CI**：[Run #48509616081](https://github.com/sirarikako/KitsuneScan.Lab.Android/actions/runs/48509616081)（精确候选 SHA `355783a3e19ae76745fd435f067d8cc24059da19`）全部通过：
  - `android (standard, Standard)`、`android (qnnExperimental, QnnExperimental)`、`android-native-smoke` 均通过 `Verify exact candidate checkout`、无 `@ExperimentalRestorationApi` opt-in 生产契约编译测试（`ProductionContractApiTest`）、1.0×/1.5× 奇数非方形图正式/实验路径逐像素一致与默认 KBR1/白底值回归（`RestorationContractTest`）、Lint、R8 混淆 Release（含无 opt-in 正式 RGB 路径 `R8SmokeHarness`）、`verify_native.py` 16 KiB 对齐及 API 36 模拟器测试；
  - `pr-merge-compat` 与 `Required verification` 通过；
  - 交付私有固定签名 Lab QNN APK（`lab-qnn-pr-29`，`0.2.8-engine-contract+b96.355783a` / `vc970`）。
- **主 App PR #48 集成与覆盖安装 CI**：`sirarikako/KitsuneScan` [PR #48](https://github.com/sirarikako/KitsuneScan/pull/48) [Run #48515884904](https://github.com/sirarikako/KitsuneScan/actions/runs/48515884904) 8/8 通过：
  - `Engine integration provenance` 校验固定引用 `355783a3e19ae76745fd435f067d8cc24059da19` 通过；
  - `verify`、`instrument-standard (0/1)` 通过 Standard 构建、单测、Lint、16 KiB、Room v5 无变更校验及 API 36 模拟器全量仪器/Compose 测试（新平衡默认与覆盖升级一次性迁移、S11 二值化开关与扫描/拍照自动默认及手动记忆、S13 简化比较、真实合成 ONNX 单页与批量开启/关闭二值化回归、RGB 结果 S31 可用与 S36 笔刷安全禁用）；
  - `sign-and-verify` 通过固定签名与 API 36 覆盖安装数据保留验证；
  - `qnn-verify-and-private-release` 通过 ARM64 / 16 KiB 宿主 ELF 校验并交付固定签名私有 QNN APK（`app-qnn-pr-48`，`0.1.0-dev-qnn+b213.45a2134` / `vc2131`）。

## 4. 真机验收与未覆盖项

- **已完成**：
  - 所有者于 2026-12-10 在本人 ARM64 真机安装主 App PR #48 固定签名私有 QNN Release APK（`0.1.0-dev-qnn+b213.45a2134` / `vc2131`，集成候选引擎提交 `355783a3e19ae76745fd435f067d8cc24059da19`）完成可选二值化正式 API、平衡新默认与覆盖升级、S11/S13/S18 流程调整联合真机验收并确认通过。
- **未覆盖项与原因**：本次冻结面向功能协作型可选二值化正式 API 接入，未改动模型契约、缩放插值或运行时依赖；10 轮 OpenCV 4.12 性能/PSS 量化基准仍保留至后续性能专项按需执行。

## 5. 个人使用许可审查

- 详见 [QNN_LICENSE_REVIEW.md](../QNN_LICENSE_REVIEW.md)。本项目仅供开发者本人使用、不公开发行、不向第三方提供受限运行时或权重；QNN 固定签名 APK 仅通过所有者私有仓库 `sirarikako/KitsuneScan.PrivateReleases` 交付，不上传公开 Artifact。

## 6. 冻结结论

```text
Owner approval: confirmed
Personal-use license review: confirmed
ARM64 real-device acceptance: passed
Tested engine commit: 355783a3e19ae76745fd435f067d8cc24059da19
Acceptance evidence: KitsuneScan PR #48 (0.1.0-dev-qnn+b213.45a2134 / vc2131, CI run 48515884904; Lab PR #29 CI run 48509616081; owner ARM64 real-device joint acceptance passed 2026-12-10)
```
