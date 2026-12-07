# 开发规则

## 项目定位与许可边界

KitsuneScan 及其 Lab 仅供开发者本人使用，主 App 是通用文档扫描及图像处理工具，不出售、不向他人提供、不公开发行或上架。扫描与去手写等能力不绑定教育、办公或其他行业，不依据文档内容、类型或实际用途审查或限制功能及 AI 后端。正常图像处理、设备/模型兼容性验证及隐私保护不受此约束。开发者及实际使用者仍须遵守适用第三方许可；通用工具定位、个人及离线使用不构成许可豁免。

- 不将公众发行、商业化、下游用户许可或应用商店要求作为当前开发门禁。许可允许的技术开发、基准测试和个人构建按实际适用条款执行，实际用途及许可冲突的疑问独立记录，不擅自宣布已解决。
- Standard 用于 CPU/模拟器回归，QNN HTP 为个人使用目标。现行变体、构建与分发控制不在本次规约调整中变更；后续个人 QNN 构建须具备许可依据、保留版权与对应 NOTICE，限定本地或确认仅本人可访问的渠道，不上传未经授权的公开 APK/Artifact，不向他人提供受限运行时或模型。
- 保留 CI、数据保护、固定签名、真机证据与引擎版本追溯；内部验收 tag 不是公开发行。不为假设的第三方消费者增加交付流程。
- 纯文档修改只检查必要文档与差异，无需 Android 构建。

## 工程规则
- 开发前检查 main、未合并分支与 PR；从最新 main 创建分支。合并、正式引擎 tag 和对外发布须经所有者确认。
- 跨仓开发与验收按变更性质区分两类流程（细则见 [docs/ENGINE_DELIVERY.md](docs/ENGINE_DELIVERY.md)）：
  - **算法实验型**（模型、后端、算法、性能与画质优化）：原则上保留 Lab 专项真机实验、验收，合入 Lab `main` 并冻结不可变 `engine-v*` tag 与 `docs/releases/<tag>.md` 后，再正式接入主 App。
  - **功能协作型**（接口扩展、辅助输出及需要主 App 配合验收的功能）：同仓 Lab 功能 PR 的 `Android Lab P0` 自动按精确 PR head SHA 检出并执行完整三作业（`standard`、`qnnExperimental`、`android-native-smoke`）及合并兼容性检查 `pr-merge-compat`，无需所有者手动触发 `workflow_dispatch`（`workflow_dispatch` 保留为备用方式）。通过后由主 App 开发分支及 PR 固定引用该候选 commit SHA 执行集成 CI 并交付固定签名 APK（`standard` 与私有 `qnn`），禁止浮动分支引用及未经 Lab CI 验证的候选提交；已通过验证的固定候选 SHA 不因 PR 后续追加提交而无故失效。
- 验收与冻结规则：允许使用主 App 的真机测试结果作为引擎验收证据，不强制重复使用 Lab App 执行同一轮真机测试；按实际改动影响范围决定验收项，不强制每次重复完整 10 轮性能测试。功能协作型 Lab PR 真机验收通过后，经授权以 **Merge commit** 合并到 Lab `main`（保留实际验收的候选 SHA，不采用 Squash/Rebase 改写该 SHA），如实补充验收档案并由维护者冻结不可变 `engine-v*` tag，且必须确保冻结 tag 的实际引擎代码与已验收代码一致。
- 不提交个人扫描图、第三方权重、密钥或实际处理结果。
- 区分合成验证、模拟器验证、真实模型与真机性能；不得虚构测量值。
- 保留原图，记录实际参数、后端及错误，不静默降级。
- 每次 Android/CI 改动生成 APK 后，最终回复必须提供：当前分支、完整提交 SHA、CI 结果及实际 Actions 运行链接、实际 `versionName`/`versionCode`，并附本次验证通过的 APK 下载链接：
  - `qnnExperimental` 私有 Release（仓库 `sirarikako/KitsuneScan.PrivateReleases`；`main` 对应 `lab-qnn-main`，同仓 PR/分支对应 `lab-qnn-dev`）：附 Release 页面链接（`https://github.com/sirarikako/KitsuneScan.PrivateReleases/releases/tag/<tag>`）及 Release 优先、Debug 随附的 `.apk` 直接下载链接（`https://github.com/sirarikako/KitsuneScan.PrivateReleases/releases/download/<tag>/kitsunescan-lab-qnnExperimental-release.apk` 与 `kitsunescan-lab-qnnExperimental-debug.apk`）。
  - `standard` 公开 Artifact：附本次运行未过期 Artifact 的直接下载链接（`https://github.com/sirarikako/KitsuneScan.Lab.Android/actions/runs/<run_id>/artifacts/<artifact_id>`）。
