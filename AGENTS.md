# 开发规则

## 项目定位与许可边界

KitsuneScan 及其 Lab 仅供开发者本人使用，主 App 是通用文档扫描及图像处理工具，不出售、不向他人提供、不公开发行或上架。扫描与去手写等能力不绑定教育、办公或其他行业，不依据文档内容、类型或实际用途审查或限制功能及 AI 后端。正常图像处理、设备/模型兼容性验证及隐私保护不受此约束。开发者及实际使用者仍须遵守适用第三方许可；通用工具定位、个人及离线使用不构成许可豁免。

- 不将公众发行、商业化、下游用户许可或应用商店要求作为当前开发门禁。许可允许的技术开发、基准测试和个人构建按实际适用条款执行，实际用途及许可冲突的疑问独立记录，不擅自宣布已解决。
- Standard 用于 CPU/模拟器回归，QNN HTP 为个人使用目标。现行变体、构建与分发控制不在本次规约调整中变更；后续个人 QNN 构建须具备许可依据、保留版权与对应 NOTICE，限定本地或确认仅本人可访问的渠道，不上传未经授权的公开 APK/Artifact，不向他人提供受限运行时或模型。
- 保留 CI、数据保护、固定签名、真机证据与引擎版本追溯；内部验收 tag 不是公开发行。不为假设的第三方消费者增加交付流程。
- 纯文档修改（仅 `.md`）由 `Android Lab P0` 的 `Required verification` 自动跳过 Android 构建，只检查必要文档、差异与脚本单测。

## 工程规则
- 开发前检查 `main`、未合并分支与 PR；从最新 `main` 创建分支。仓库开启合并后自动删除已合并 PR 分支（`Automatically delete head branches`），Lab `main` Ruleset 仅允许 **Merge commit** 并以 `Required verification` 作为必需门禁。
- **三档承认与合并机制**（通用原则：用户已明确承认的事项，不因进入下一开发阶段、切换 AI、创建新 PR 或重跑 CI 而再次要求承认，除非超出已批准范围）：
  1. **1 档（全自动）**：纯文档同步、测试补充、纯内部重构、不改算法/契约行为的明确小 Bug 或常规 CI 修复。用户提出明确要求后，开发、Review、范围内修复、CI 与合并自动完成，不二次请示。
  2. **2 档（一次验收完结）**：引擎接口扩展、辅助输出、模型/算法/性能改动。交付验证产物或完成主 App 真机验收、用户确认一次（如“验收通过，继续”）后，后续在原 Lab PR 追加验收档案、CI 验证、Merge commit 合并、冻结前校验及打不可变 `engine-v*` tag 自动完结。
  3. **3 档（特别承认）**：固定签名与私钥流程、隐私/私有分发边界、第三方许可审查、`AGENTS.md` 与 GitHub Ruleset/合并门禁变更、以及任何超出既定范围或对外发布变更，须明确人工授权。
- **Auto-merge 与差分 Review 规则**：
  - 独立 Review 绑定具体 head SHA；首次提交检查完整变更，后续仅做差分 Review（Review 指摘修复查修复点及影响面、追加验收档案查真实性与一致性、仅改引擎版本号查版本与代码一致性、同步 `main` 查合并差异与冲突）。如发生实质运行时改动或验收失败，暂停自动合并。
  - Review 与必要验收完成前**严禁**开启 GitHub `Auto-merge`；CI 已全绿且 Review/验收已通过时优先核对 SHA 直接 `gh pr merge --merge`；仅在 Review/验收已完成、只差最终 CI 跑完时使用 `gh pr merge --auto --merge`。开启 `--auto` 后不得继续推送提交，如需追加提交须先取消 `--auto` 并补做差分 Review。
- 跨仓开发与验收按变更性质区分两类流程（细则见 [docs/ENGINE_DELIVERY.md](docs/ENGINE_DELIVERY.md)）：
  - **算法实验型**（模型、后端、算法、性能与画质优化）：原则上保留 Lab 专项真机实验、验收，合入 Lab `main` 并冻结不可变 `engine-v*` tag 与 `docs/releases/<tag>.md` 后，再正式接入主 App。
  - **功能协作型**（接口扩展、辅助输出及需要主 App 配合验收的功能）：同仓 Lab 功能 PR 的 `Android Lab P0` 自动按精确 PR head SHA 检出并执行完整三作业（`standard`、`qnnExperimental`、`android-native-smoke`）及 `pr-merge-compat`（由 `Required verification` 统一汇总），无需手动触发 `workflow_dispatch`（保留为备用）。通过后由主 App 开发分支及 PR 固定引用该候选 commit SHA 执行集成 CI 并交付固定签名 APK（`standard` 与私有 `qnn`），禁止浮动分支引用及未经 Lab CI 验证的候选提交；已通过验证的固定候选 SHA 不因 PR 后续追加提交而无故失效。
- 验收与冻结规则：允许使用主 App 的真机测试结果作为引擎验收证据，不强制重复使用 Lab App 执行同一轮真机测试；按实际改动影响范围决定验收项，不强制每次重复完整 10 轮性能测试。功能协作型真机验收通过后，**直接在原 Lab 功能 PR 中追加精简验收档案 `docs/releases/<tag>.md` 及版本标识更新**（不再单开独立冻结 PR），通过 `Required verification` 后以 **Merge commit** 合并到 Lab `main`（保留实际验收的候选 SHA 在 `main` 祖先历史中），运行 `python3 scripts/verify_engine_freeze.py --tag <tag> --target <merge_sha>` 校验通过后再创建并推送不可变注释 `engine-v*` tag。
- 不提交个人扫描图、第三方权重、密钥或实际处理结果。
- 区分合成验证、模拟器验证、真实模型与真机性能；不得虚构测量值。
- 保留原图，记录实际参数、后端及错误，不静默降级。
- 每次 Android/CI 改动生成 APK 后，最终回复必须提供：当前分支、完整提交 SHA、CI 结果及实际 Actions 运行链接、实际 `versionName`/`versionCode`，并附本次验证通过的 APK 下载链接：
  - `qnnExperimental` 私有 Release（仓库 `sirarikako/KitsuneScan.PrivateReleases`；`main` 对应 `lab-qnn-main`，同仓开放 PR 对应 `lab-qnn-pr-<PR号>`）：附 Release 页面链接（`https://github.com/sirarikako/KitsuneScan.PrivateReleases/releases/tag/<tag>`）及 Release 优先、Debug 随附的 `.apk` 直接下载链接（`https://github.com/sirarikako/KitsuneScan.PrivateReleases/releases/download/<tag>/kitsunescan-lab-qnnExperimental-release.apk` 与 `kitsunescan-lab-qnnExperimental-debug.apk`）。
  - `standard` 公开 Artifact：附本次运行未过期 Artifact 的直接下载链接（`https://github.com/sirarikako/KitsuneScan.Lab.Android/actions/runs/<run_id>/artifacts/<artifact_id>`）。
