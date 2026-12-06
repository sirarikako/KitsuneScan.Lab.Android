# 内部引擎基线档案：`engine-v1.0.0-rc1`

本档案用于为 KitsuneScan 主 App 冻结当前已验证可用的 `:engine-android` 基线版本，隔离后续 Lab 新算子/插值/模型实验。本仓库及主 App 仅供开发者本人使用，内部验收 tag 不是公开发行。

## 1. 版本与契约标识

| 字段 | 值 |
|---|---|
| 目标不可变 Tag | `engine-v1.0.0-rc1` |
| 来源基线提交 | `993faca`（Lab `main`，PR #14 已合并；本档案随 PR #15 合入后在 `main` 合并提交上打 tag） |
| `engineId` | `kitsunescan-android` |
| `engineVersion` | `1.0.0-rc1` |
| `pipelineVersion` | `null`（候选基线，未宣称完成 10 轮 OpenCV 4.12 量化冻结） |
| `pipelineVariant` | `strnet2-l2-candidate-v1` |
| `experimental` | `true` |
| 支持的 Schema 版本 | `modelSchema = [1]`、`profileSchema = [1]`、`runtimeSchema = [1]` |
| 默认处理配置 | `profileId = "strnet2-l2-default"`、`profileVersion = 1`（`window = 101`、`offset = 10`、`scale = 1.0`、`tile = 512/256`、`halo = 64`、`OutputGrid.restoreToInput` 强制回原尺寸） |

## 2. 工具链、ABI 与解析依赖清单

构建基线：Gradle `9.9.2`、AGP `9.5.3`、Kotlin `2.4.21`、`compileSdk 37.1`、`minSdk 33`、JVM target `17`、CI JDK `21`、NDK `27.2.12479018`、CMake `3.22.1`。

以下制品与哈希直接取自 Lab `main` [Run #47643578037](https://github.com/sirarikako/KitsuneScan.Lab.Android/actions/runs/47643578037) 的 `native-runtime-evidence-standard` 与 `native-runtime-evidence-qnnExperimental`：

### 2.1 `standard` 变体（ABI：`arm64-v8a`、`x86_64`；未压缩 16 KiB 对齐）
- `com.microsoft.onnxruntime:onnxruntime-android:1.22.0`
  - AAR SHA-256：`04a4617a9c797cf49225595e45b5546081cb34c86ac817581141577d3b7dbfe2`
  - POM License：MIT
- `org.opencv:opencv:4.12.0`
  - AAR SHA-256：`f71846a313388d9da667a59be1e921669fcf792d1ba264b3898253ca789bc3f0`
  - POM License：Apache-2.0
  - 唯一 `libc++_shared.so` 来源：`arm64-v8a` (`4397241b...`)、`x86_64` (`db960924...`)

### 2.2 `qnnExperimental` 变体（ABI：`arm64-v8a`；`jniLibs.useLegacyPackaging = true`；仅私有 Release 交付）
- `com.microsoft.onnxruntime:onnxruntime-android-qnn:1.23.2`
  - AAR SHA-256：`66f16d022a0d9532af73c473b002db53b3d3c46ad400bbf3e40a1e81a647b6ae`
  - POM License：MIT
- `com.qualcomm.qti:qnn-runtime:2.37.1`（严格版本约束）
  - AAR SHA-256：`9a8129b7ffe52c40a8100f0e71d72c047ad0570f6e8b25fd38fd11b5021f0ec3`
  - 包内 `LICENSE.pdf` SHA-256：`ec1dccfdcba5c6e64126e84199b8362bf4999107bfa567ebe831dbb4c461692b`（AI Stack License, QTI）
  - 包内 `NOTICE.txt` SHA-256：`c8a22fa8b9ed3e9266c4a3366965474cef5cb147ee2a1f33e488bbb24a071c09`
  - `jni/arm64-v8a/libQnnHtp.so` SHA-256：`703f1ac08c518a92caa41793e388b9b0c0570ab8d690782713e5e3386fb97227`
- `org.opencv:opencv:4.12.0`
  - AAR SHA-256：`f71846a313388d9da667a59be1e921669fcf792d1ba264b3898253ca789bc3f0`
  - 唯一 `libc++_shared.so` 来源：`arm64-v8a` (`4397241b...`)

## 3. 自动验证证据（CI、16 KiB 与 R8）

- **Lab `main` CI**：[Run #47643578037](https://github.com/sirarikako/KitsuneScan.Lab.Android/actions/runs/47643578037) 3/3 通过：
  - `android (standard, Standard)`：单测、Lint、R8 Release、`zipalign -c -P 16 -v 4` 与 `verify_native.py` 全部通过；
  - `android (qnnExperimental, QnnExperimental)`：单测、Lint、R8 Release、宿主 ELF 16 KiB 对齐（`--experimental-qnn-dsp`）、固定签名校验与私有 Release `lab-qnn-main` 推送通过，公开 Artifact 零 QNN APK；
  - `android-native-smoke`：API 36 `x86_64` 模拟器合成 ONNX、OpenCV 4.11 参考逐像素对照、输出网格还原、回退/严格模式、取消与空闲释放、R8 混淆 Release 冒烟测试全部通过。
- **主 App 集成 CI**：`sirarikako/KitsuneScan` [PR #23](https://github.com/sirarikako/KitsuneScan/pull/23)（`standard` API 36 仪器测试 + Debug → Release → Debug 覆盖安装数据一致性 + `qnn` ARM64 16 KiB 与私有 Release 交付）全绿并已合入 `main`。

## 4. 真机验证状态（如实记录，不虚构数值）

- **已完成**：所有者在本人 ARM64 真机上安装主 App `qnn` 固定签名版（`0.1.0-dev+b97.007beb8` / `vc971`，集成同一版 `:engine-android` 源码），实测选择 NPU（QNN HTP）执行本地去手写**运行可用**，覆盖安装保留既有数据与模型。
- **尚未单独补跑**：OpenCV 4.12.0 + 新 `:engine-android` 契约下的 Lab 连续 10 轮耗时/PSS/画质对比与取消专项量化实测（此前 OpenCV 4.11.0 / `0.2.5` 的 S25 10 轮历史数据见 `README.md`）。因此本 tag 明确标注为 `1.0.0-rc1`（个人自用稳定基线），待后续需要升级至正式 `engine-v1.0.0` 时再补齐完整量化实测并冻结 `pipelineVersion = 1`。

## 5. 个人使用许可审查

- 详见 [QNN_LICENSE_REVIEW.md](../QNN_LICENSE_REVIEW.md)。本项目仅供开发者本人使用、不公开发行、不向第三方提供受限运行时或权重。
- `qnnExperimental` 与主 App `qnn` 变体固定签名 APK 均仅推送至所有者私有仓库 `sirarikako/KitsuneScan.PrivateReleases`，不上传公开 Actions Artifact；STRnet2/STRAIDR 权重不入仓，由本人从合法来源手动导入。

## 6. 冻结结论

```text
Owner approval: confirmed (2026-12-06, personal-use baseline freeze before further Lab experiments)
Personal-use license review: confirmed (private-only QNN delivery; see docs/QNN_LICENSE_REVIEW.md)
ARM64 real-device acceptance: smoke-passed-for-personal-use (KitsuneScan qnn NPU verified on device; formal 10-round OpenCV 4.12 Lab benchmark deferred to engine-v1.0.0)
```
