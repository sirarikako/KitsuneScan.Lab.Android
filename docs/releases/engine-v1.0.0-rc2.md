# 内部引擎验收档案：`engine-v1.0.0-rc2`

本档案用于为 KitsuneScan 主 App 冻结 PR #26 局部修整笔刷配套的 `:engine-android` 引擎版本（正式输出单通道无损 KBR1 二值化参照与显式白底值，及半像素中心回映射）。本仓库及主 App 仅供开发者本人使用，内部验收 tag 不是公开发行。

## 1. 版本与契约标识

| 字段 | 值 |
|---|---|
| 目标不可变 Tag | `engine-v1.0.0-rc2` |
| 已测候选提交 | `438a383e71053a0505781a5851490f8e6980dd94`（Lab PR #16 已以 Merge commit `f6aae10364b9f0f9e8eb13699cb96add643cb318` 合入 Lab `main`） |
| `engineId` | `kitsunescan-android` |
| 已测 / 冻结 `engineVersion` | 已测候选 `1.0.0-pr26` → 冻结版本 `1.0.0-rc2`（冻结仅变更 `engine-android/build.gradle.kts` 默认版本字符串，其余引擎源码、Native、R8 规则及依赖与已测提交完全一致） |
| `pipelineVersion` | `null`（个人自用阶段冻结；10 轮 OpenCV 4.12 性能量化基准按需另行安排至 `engine-v1.0.0`） |
| `pipelineVariant` | `strnet2-l2-candidate-v1` |
| `experimental` | `true` |
| 支持的 Schema 版本 | `modelSchema = [1]`、`profileSchema = [1]`、`runtimeSchema = [1]` |
| 默认处理配置 | `profileId = "strnet2-l2-default"`、`profileVersion = 1`（`window = 101`、`offset = 10`、`scale = 1.0`、`tile = 512/256`、`halo = 64`、`OutputGrid.restoreToInput` 强制回原尺寸；新增单通道 1-bit KBR1 二值化参照与显式白底值输出） |

## 2. 工具链、ABI 与解析依赖清单

构建基线与运行时依赖较 `engine-v1.0.0-rc1` 无任何变更：Gradle `9.9.2`、AGP `9.5.3`、Kotlin `2.4.21`、`compileSdk 37.1`、`minSdk 33`、JVM target `17`、CI JDK `21`、NDK `27.2.12479018`、CMake `3.22.1`。

依赖与哈希证据见 Lab PR #16 [Run #47737718973](https://github.com/sirarikako/KitsuneScan.Lab.Android/actions/runs/47737718973) 的 `native-runtime-evidence-standard` 与 `native-runtime-evidence-qnnExperimental`：

- `standard` 变体（`arm64-v8a`、`x86_64`；未压缩 16 KiB 对齐）：
  - `com.microsoft.onnxruntime:onnxruntime-android:1.22.0`（AAR SHA-256 `04a4617a9c797cf49225595e45b5546081cb34c86ac817581141577d3b7dbfe2`，MIT）
  - `org.opencv:opencv:4.12.0`（AAR SHA-256 `f71846a313388d9da667a59be1e921669fcf792d1ba264b3898253ca789bc3f0`，Apache-2.0；唯一 `libc++_shared.so` 来源）
- `qnnExperimental` 变体（`arm64-v8a`；`jniLibs.useLegacyPackaging = true`；仅私有 Release 交付）：
  - `com.microsoft.onnxruntime:onnxruntime-android-qnn:1.23.2`（AAR SHA-256 `66f16d022a0d9532af73c473b002db53b3d3c46ad400bbf3e40a1e81a647b6ae`，MIT）
  - `com.qualcomm.qti:qnn-runtime:2.37.1`（AAR SHA-256 `9a8129b7ffe52c40a8100f0e71d72c047ad0570f6e8b25fd38fd11b5021f0ec3`；严格版本约束；AI Stack License）
  - `org.opencv:opencv:4.12.0`（同上）

## 3. 自动验证证据（合成、模拟器、16 KiB 与 R8）

- **Lab PR #16 精确检出 CI**：[Run #47737718973](https://github.com/sirarikako/KitsuneScan.Lab.Android/actions/runs/47737718973)（精确候选 SHA `438a383e71053a0505781a5851490f8e6980dd94`）4/4 通过：
  - `android (standard, Standard)`、`android (qnnExperimental, QnnExperimental)`、`android-native-smoke` 均通过 `Verify exact candidate checkout`、单测（含 KBR1 编解码、同网格逐像素、奇数尺寸半像素回映射及 1px 细线/小数点回归）、Lint、R8 Release、`verify_native.py` 16 KiB 对齐及 API 36 模拟器测试；
  - `pr-merge-compat` 通过合并树一致性验证。
- **主 App PR #27 集成与跨版本覆盖 CI**：`sirarikako/KitsuneScan` [PR #27](https://github.com/sirarikako/KitsuneScan/pull/27) [Run #47741576590](https://github.com/sirarikako/KitsuneScan/actions/runs/47741576590) 全绿通过：
  - 集成 `438a383e71053a0505781a5851490f8e6980dd94` 通过 `standard` 单测、Lint、16 KiB、API 36 仪器测试（含单页/批量参照绑定、S36 笔刷合成与旧结果兼容）；
  - `sign-and-verify` 自动识别 Room Schema `v4 -> v5` 变更，验证 `main` 基线 [Run #47737623206](https://github.com/sirarikako/KitsuneScan/actions/runs/47737623206)（`4e6fbc355736a241bae888ddcdda8710c7dd4989`，`vc1111`）并通过真实跨版本覆盖安装及同版本覆盖安装测试；
  - `qnn-verify-and-private-release` 通过 ARM64 / 16 KiB 宿主 ELF 校验并交付固定签名私有 QNN APK（`0.1.0-dev-qnn+b113.ef9618d` / `vc1131`）。

## 4. 真机验收与未覆盖项

- **已完成**：所有者于 2026-12-06 在本人 ARM64 真机安装主 App PR #27 固定签名候选包（`0.1.0-dev-qnn+b113.ef9618d` / `vc1131`，集成候选引擎提交 `438a383e71053a0505781a5851490f8e6980dd94`）完成本次接口扩展与局部修整功能真机验收并确认通过。
- **未覆盖项与原因**：本次为功能协作型接口扩展（新增二值化参照与显式白底输出，未修改推理算子、缩放插值或运行时依赖），按规约不重复执行 10 轮 OpenCV 4.12 性能/PSS 量化基准，相关量化专项保留至后续性能/算法迭代按需执行。

## 5. 个人使用许可审查

- 详见 [QNN_LICENSE_REVIEW.md](../QNN_LICENSE_REVIEW.md)。本项目仅供开发者本人使用、不公开发行、不向第三方提供受限运行时或权重；QNN 固定签名 APK 仅通过所有者私有仓库 `sirarikako/KitsuneScan.PrivateReleases` 交付，不上传公开 Artifact。

## 6. 冻结结论

```text
Owner approval: confirmed
Personal-use license review: confirmed
ARM64 real-device acceptance: passed
Tested engine commit: 438a383e71053a0505781a5851490f8e6980dd94
Acceptance evidence: KitsuneScan PR #27 (0.1.0-dev-qnn+b113.ef9618d / vc1131, CI run 47741576590; owner ARM64 real-device acceptance passed 2026-12-06)
```
