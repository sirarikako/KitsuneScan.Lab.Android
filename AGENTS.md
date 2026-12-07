# 开发规则

## 项目定位与许可边界

KitsuneScan 及其 Lab 仅供开发者本人使用，主 App 是通用文档扫描及图像处理工具，不出售、不向他人提供、不公开发行或上架。扫描与去手写等能力不绑定教育、办公或其他行业，不依据文档内容、类型或实际用途审查或限制功能及 AI 后端。正常图像处理、设备/模型兼容性验证及隐私保护不受此约束。开发者及实际使用者仍须遵守适用第三方许可；通用工具定位、个人及离线使用不构成许可豁免。

- 不将公众发行、商业化、下游用户许可或应用商店要求作为当前开发门禁。许可允许的技术开发、基准测试和个人构建按实际适用条款执行，实际用途及许可冲突的疑问独立记录，不擅自宣布已解决。
- Standard 用于 CPU/模拟器回归，QNN HTP 为个人使用目标。现行变体、构建与分发控制不在本次规约调整中变更；后续个人 QNN 构建须具备许可依据、保留版权与对应 NOTICE，限定本地或确认仅本人可访问的渠道，不上传未经授权的公开 APK/Artifact，不向他人提供受限运行时或模型。
- 保留 CI、数据保护、固定签名、真机证据与引擎版本追溯；内部验收 tag 不是公开发行。不为假设的第三方消费者增加交付流程。
- 纯文档修改只检查必要文档与差异，无需 Android 构建。

## 工程规则
- 开发前检查 main、未合并分支与 PR。从最新 main 创建分支。合并、正式引擎 tag 和对外发布须经所有者确认。
- 模型、后端、算法、性能和画质优化遵循算法实验型流程，原则上在 Lab 专项实机验收并冻结引擎后接入主 App。
- 接口、辅助输出及跨仓功能遵循功能协作型流程。Lab 功能 PR 和精确候选 SHA 均跑完整 Lab CI，主 App 开发分支随后固定引用该 SHA，生成固定签名 APK 验收。可复用主 App 真机证据，按影响选择验收项目。固定签名候选仍须完成实际验收、所有者确认及冻结后才可进入主 App main。见 [引擎交付](docs/ENGINE_DELIVERY.md#跨仓开发与验收)。
- 不提交个人扫描图、第三方权重、密钥或实际处理结果。
- 区分合成验证、模拟器验证、真实模型与真机性能；不得虚构测量值。
- 保留原图，记录实际参数、后端及错误，不静默降级。
- 每次 Android/CI 改动生成 APK 后，最终回复必须提供：当前分支、完整提交 SHA、CI 结果及实际 Actions 运行链接、实际 `versionName`/`versionCode`，并附本次验证通过的 APK 下载链接：
  - `qnnExperimental` 私有 Release（仓库 `sirarikako/KitsuneScan.PrivateReleases`；`main` 对应 `lab-qnn-main`，同仓 PR/分支对应 `lab-qnn-dev`）：附 Release 页面链接（`https://github.com/sirarikako/KitsuneScan.PrivateReleases/releases/tag/<tag>`）及 Release 优先、Debug 随附的 `.apk` 直接下载链接（`https://github.com/sirarikako/KitsuneScan.PrivateReleases/releases/download/<tag>/kitsunescan-lab-qnnExperimental-release.apk` 与 `kitsunescan-lab-qnnExperimental-debug.apk`）。
  - `standard` 公开 Artifact：附本次运行未过期 Artifact 的直接下载链接（`https://github.com/sirarikako/KitsuneScan.Lab.Android/actions/runs/<run_id>/artifacts/<artifact_id>`）。
