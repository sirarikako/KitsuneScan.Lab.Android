# 内部引擎验收档案 · `engine-v1.0.0-rc5`

## 版本与来源

- [Lab #35](https://github.com/sirarikako/KitsuneScan.Lab.Android/pull/35) 提供正式纸面模式、自动分析、边缘清理、彩笔预擦除及对齐的 RGB 修整参照。原调用和 KBR1 继续兼容。该 PR 已以 `da7fad989b8dbe682fcff6679772855221d62229` 合入 main，合并树与实测候选相同，后续补录验收档案。
- 实测 `engineVersion` 为 `1.0.0-rc4`。冻结为 `1.0.0-rc5` 时仅调整引擎默认版本字符串。工具链和依赖沿用 [rc4](engine-v1.0.0-rc4.md)。
- [Lab 候选验证](https://github.com/sirarikako/KitsuneScan.Lab.Android/actions/runs/48985147370) 通过 Standard、qnnExperimental、native smoke、R8 与合并兼容检查。
- [主 App #56](https://github.com/sirarikako/KitsuneScan/pull/56) 在 `facfd2c3ab7ff5031411fa17a508fbe83f53de3f` 固定引用下列实测 SHA。[集成验证](https://github.com/sirarikako/KitsuneScan/actions/runs/48988674224) 通过 API 36 仪器测试、Room v5 → v6 覆盖安装与固定签名交付。

## 联合真机验收

2026-12-12 所有者确认本轮主 App 图像预处理和通用局部修整真机验收完成。对应交付为 versionCode `2851`，ARM64 私有 QNN 版 `0.1.0-dev-qnn+b285.facfd2c`，Standard 版 `0.1.0-dev-standard+b285.facfd2c`。新任务固定 BALANCED，使用一次性 restore。

所有者未逐项报告安装变体、设备型号、系统版本、模型、纸面参数或实际执行后端。本次按功能协作验收记录，不推断 NPU 命中、打印精度或性能数值。十轮耗时和 PSS 量化按需另测。

沿用[个人使用许可审查](../QNN_LICENSE_REVIEW.md)及其待澄清事项。仅限所有者个人使用，受限 APK 仅经私有仓库交付。

## 校验字段

```text
Owner approval: confirmed
Personal-use license review: confirmed
ARM64 real-device acceptance: passed
Tested engine commit: 7ffe8c8e5d789be1b2a774729a3a870d48c75031
Acceptance evidence: Owner confirmed joint device acceptance on 2026-12-12 for KitsuneScan PR #56 vc2851 (CI 48988674224), Lab PR #35 (CI 48985147370).
```
