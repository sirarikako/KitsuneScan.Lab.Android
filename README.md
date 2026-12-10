# KitsuneScan.Lab.Android

STRnet2 Android 可行性验证及主 App 共用引擎工程，非主扫描 App。仅供开发者本人使用，不出售、不向他人提供或公开发行。主 App 为通用文档图像处理工具，不按文档内容、类型或目的限制功能/AI 后端；实际使用仍须遵守适用许可。详见 [开发规则](AGENTS.md)、[引擎交付](docs/ENGINE_DELIVERY.md)和[QNN 授权调查](docs/QNN_LICENSE_REVIEW.md)。

以下 P0/P1 与版本记录为历史实验基线，当前构建及验收方针见 [引擎交付](docs/ENGINE_DELIVERY.md#跨仓开发与验收)。同仓功能 PR 自动按精确 head SHA 检出并验证候选，同时核对合并兼容性；`workflow_dispatch`（支持 `verification_only`）保留为备用方式。含受限运行时或权重的产物只在许可允许且仅本人可访问的渠道交付，不能以固定签名或加密代替授权，不上传未经授权的公开 Artifact。当前 CI 中 `standard` Debug APK 继续作为公开 Actions Artifact 交付，`qnnExperimental` APK 仅在同仓受信任触发（`main` `push`、同仓 `pull_request` 或 `workflow_dispatch`，排除 Fork PR）且配置 `PRIVATE_RELEASE_TOKEN` 与 `PRIVATE_RELEASE_REPO` 后推送至所有者私有仓库 Release（`lab-qnn-main` / `lab-qnn-pr-<PR号>`，每次 CI 自动递增 `versionCode` 并带构建号与短 SHA，公开 Artifact 仅保留文本审计清单）。

## P0
- Windows Actions 从固定 PC Lab 提交 9ac9ba678699fa12810faa092a20c0b9a1369ae8 获取原始代码和模型，验证 Paddle FP32 与 ONNX FP32 的修复图、分数、Mask、整页融合输出。
- Android arm64 CPU 实验 APK，Android 13+。导入独立 ONNX 文件、选择图片，使用高斯自适应二值化（窗口101、偏移10）、512分块、64 halo、edge 填充、加权融合、完整输出。可选 256/512 分块和原始/2400/1600 长边。暂不提供 GPU/NPU 或 INT8，不能将 CPU 结果当作 GPU/NPU 实测。
- 不含网络权限，不修改原图。仅合成样本用于 CI。真实图片及真机性能待验收。
- 上游未确认再分发许可，公开 Actions 默认只上传数值报告，不上传真实 ONNX、权重或内嵌权重 APK。仅在所有者确认个人使用及转换条件、配置私有 Secret 后，可生成本人解密的 AES-256 模型包（不向他人分享密码）。
- UI 暂用简单 Kotlin 原生控件，后续再做 Compose。未配置 Secret 时使用 runner 临时调试签名，配置后使用所有者固定签名。不得把私钥提交到仓库。

## Windows 本地（可选；CI 自动执行）
使用 Python 3.11。克隆 PC Lab 并 checkout 固定提交，运行 `python setup_ai.py --model strnet2`，在其 .venv-ai 环境中安装本仓库 scripts/requirements-export.txt，然后运行：
```powershell
.\.venv-ai\Scripts\python.exe ../KitsuneScan.Lab.Android/scripts/export_verify.py --pc . --out ../KitsuneScan.Lab.Android/out
```
输出 strnet2-256.onnx、strnet2-512.onnx、report.json。导出校验失败不得使用模型。记录下载权重 SHA256 是本地完整性记录，不是作者签名。

## APK
在 GitHub Actions 的 Android build 作业获取 artifact。选择与导入模型匹配的分块尺寸；模型输入输出为 NCHW float32，固定尺寸，输入 image，输出 restored 与 mask。模型导入后仅临时保存在 App 私有缓存。图片结果可通过系统文件选择器保存 PNG。第一阶段只支持单张处理；取消在分块边界生效。

## 所有者手机交付（可选）
在仓库 Settings → Secrets and variables → Actions 添加 repository secret `LAB_PRIVATE_CONFIG`，值为所有者保存的 JSON：`{"signing_keystore_b64":"<PKCS12 base64>","model_password":"<43+ URL-safe random characters>"}`。PKCS12 别名 kitsunelab，存储/密钥密码 android；保密性来自私钥文件和 Secret，不能公开 JSON 或模型密码。配置只在本仓库 PR 或手动工作流中使用，不在 fork PR 使用；仅上传加密模型 ZIP，保留7天。保留配置备份，否则后续 APK 无法维持签名。
重新运行完整工作流后下载 android-lab-debug-fixed 和 strnet2-encrypted-models 两个 artifact。解开 GitHub 外层 ZIP，安装 APK；选择 512（或256）分块，点击“导入加密模型 ZIP”，选择对应内层 ZIP，输入 model_password。仅在本地解密；不需要电脑。旧临时签名 APK 需先卸载才能安装固定签名版。
加密模型包只用于所有者个人实验，不是上游再分发许可。若不能确认使用条件，不启用此功能。

## 自动验证
- Windows 使用真实 STRnet2 权重与合成图片验证 Paddle / ONNX 一致性。
- Android x86_64 模拟器通过实际 ONNX Runtime 和 OpenCV 执行人工构造的非恒等图，逐像素比较 PC 分块融合和预处理参考，检查进度、取消、模型尺寸不符和 AES 导入。此测试不代表真实 STRnet2 或 ARM64 真机已经验证。
- ARM64 APK 单独构建，检查签名；固定签名版与临时版 artifact 名称不同。

## 真机验收
三星 S25、小米 13 Pro：相同图片、分辨率、分块、模型 SHA；记录加载、预处理、推理、总时间、分块数、Java/native/PSS 采样峰值和手机系统。逐步增加分辨率，确认印刷细节，连续10页观察温度与稳定性。P1 再验证 GPU/NPU、精度、自动批量对比。

## P1 性能实验
- 原标准 APK 保持 ORT Android 1.22.0；另构建 QNN APK（ORT Android QNN 1.23.2），同 applicationId 和固定签名，版本 0.2.0，可覆盖安装。两个 artifact 名称区分 standard / qnn。QNN APK 仅在实际包含 GPU/HTP 本地库时显示对应候选。库存在不代表手机支持。
- CPU FP32 为基准，XNNPACK 采用单 ORT CPU 线程 + XNNPACK 指定线程数；QNN GPU 使用 FP32 ONNX 输入，未保证内部 FP32/FP16 精度；HTP 尝试 FP16 计算，仍使用原始 FP32 ONNX，未量化。后端不支持时显示错误，不自动重新运行 CPU。允许显式混合 CPU 分图；可勾选严格禁止 CPU 回退。
- 首块 ORT profiling 提取实际执行 provider 的 kernel_time 事件数和时间（融合后的节点事件，不是原始算子占比）。若目标后端无执行记录则报错。首块带 profiling，额外开销计入总时间；其余分块不再 profiling。记录 ORT.run、首块、输入准备、输出复制/融合和采样 PSS。GPU/HTP 的真实支持、画质与速度只由真机判断。模型文件、二值化101/10、halo64、blend 不变。
- 重用直接输入缓冲与 ONNX tensor；增加最长边1200；后续重启可恢复已有缓存模型（重新校验 SHA256；旧版没有记录时需重新导入一次）。
- 建议相同图片和分辨率分别运行 CPU、XNNPACK、QNN GPU、HTP（不支持则记录错误），从1600开始，再测试原始分辨率。至少记录首次与第二次处理，避免把初始化开销当作稳定性能。GPU FP16 模型转换、INT8、空白分块跳过及自动选后端暂不实施。

### P1 0.2.1：硬件初始化诊断
- S25 实测 QNN GPU、HTP 均未分配算子，QNN AAR 不支持 XNNPACK。新增可选厂商原生库声明 libOpenCL.so / libcdsprpc.so，设置 ADSP_LIBRARY_PATH；候选后端按 ORT 注册 EP 和实际库过滤。不是硬件已验证的声明。
- 独立硬件探针为本项目生成的 1x1 identity Conv + Relu，固定输入 1x3x16x16，严格禁止 CPU 回退（CPU 基准除外），检查实际 EP 及输出最大误差。无需真实模型或照片。探针通过但 STRnet2 失败时再检查模型分图与算子；探针失败先查运行时初始化。
- 失败时尽力读取本进程相关原生日志，提供复制按钮，不自动上传。系统可能限制 logcat。保留原模型及预处理、签名和原有全量测试。

### CI 下载稳定性
Android CI 优先使用 Google Cloud 托管 Maven Central 镜像，保留原 Maven Central / Google Maven / Plugin Portal，依赖版本不变；本地默认不启用镜像。Standard/QNN 矩阵串行，减少同一时段下载压力；同仓库 PR 允许 Gradle 缓存写入（GitHub PR scope），fork PR 保持只读。原有限次 429 重试与全部编译/测试/签名检查仍保留。签名私钥仅在 RUNNER_TEMP 中，不在 Gradle 缓存目录。

### P1 0.2.2：融合热路径
S25 实测 QNN GPU 3000×4000、512、88块，总计56753ms，ORT.run 23811ms，输出及融合26537ms，首块 QNN EP 1次247ms。优化输出：复用两个 FloatArray、批量读取张量、预计算融合权重、连续索引与展开 RGB 累加，保持原有浮点计算顺序与舍入。新增与旧循环逐元素零误差单元测试，保留 PC 合成参考及真机探针。分别计时输出读取、融合、内存采样；采样频率不变，便于比较。实际提速需真机测量。仍使用原 FP32 模型、原始分辨率与全部分块，不量化、不跳块。

### P1 0.2.3：S25 原生融合实验
0.2.2 S25 HTP 同图实测47667ms，ORT.run 7415ms，输出读取606ms、融合26534ms、90次内存采样6039ms；较0.2.1单次32857ms变慢，不能据单次对比确定全部根因。新增同 APK 三种融合模式（原始 FloatBuffer / 批量 Kotlin / C++ JNI），默认 C++ 实验，保持原权重、浮点计算顺序、ties-to-even、非有限值检查。JNI 数组获取可能复制，实际提速待测。默认每8块采样，并在第一块、最后一块及加载前后采样；可选每块用于诊断，采样峰值不是连续峰值。新增两种尺寸全页逐像素零误差及 native 累加零误差模拟器测试，原有 PC 基准仍保留。固定 NDK 27.2.12479018 / CMake 3.22.1。先只验证 S25 HTP，使用相同模型及原图分别比较三种模式；GPU和小米13 Pro 后续再测。不量化、不跳块、不改 Session 生命周期。

### P1 0.2.4：单 Session 复用
S25 0.2.3 HTP/C++ 3000×4000、88块，总计15008ms，模型加载4595ms、ORT.run7149ms、融合761ms、15次内存采样718ms。新增单 Session 复用（默认开，可关闭以测冷启动，或手动释放）。仅相同模型身份/路径/文件属性、tile、线程、后端、严格模式与库目录且首次 EP 验证通过才复用；重新导入、硬件探针、运行失败、取消或 Activity 销毁释放。首次 profile 保留为会话历史记录，不冒充后续页实时 EP。无后台预加载、不持久化 QNN context、不改变模型/融合/采样。新增冷/热逐像素零误差、线程及模型身份失效、取消失效测试。首张预期仍约15秒，后续有机会约10–11秒（未实测），常驻 Session 会增加空闲内存。仅先验收 S25。

### P1 0.2.5：S25 连续稳定性验证
0.2.4 S25 HTP/C++ 同图原始3000×4000、88块：冷启动15938ms（加载5497ms），复用9473ms（加载1ms），PSS采样峰值1005/1009MiB。新增连续10轮入口：同一已解码原图、首轮主动释放缓存后新建、后续复用；每轮重新预处理并完整推理，不跳块；中间结果图不交给UI，及时回收，仅最后一轮可保存。报告包含每轮总耗时、ORT、PSS采样峰值、冷/热状态及热轮中位数和完整原始日志；取消或失败保留已完成轮记录。需勾选Session复用。该测试用于观察重复推理、发热与内存趋势，不替代不同图片连续扫描验收；未增加主动冷却或后台运行。当前冻结模型、推理及融合算法，暂不实施空白跳块或小米13 Pro适配。

## S25 阶段性性能验收（2026-12-04）
**引擎基线：0.2.5，提交 `4253b9aec730c237ded6a62a8d7d80920c2aa14c`。** [CI #14](https://github.com/sirarikako/KitsuneScan.Lab.Android/actions/runs/47264934094) 四项作业成功。基于所有者提供的真机日志，建议冻结核心算法并允许正式 App 开工；不代表最终产品验收或小米13 Pro 已适配。

- SM-S9310 / Android 16，QNN HTP FP16计算实验（FP32 ONNX 模型），ORT QNN 1.23.2；模型 SHA256 `d156a43d6755f95726cbc28047a86156699b33d75a66b859f69faa07284120a2`。
- 原始 3000×4000，tile512、halo64、blend、threads4、高斯自适应窗口101 / 偏移10；C++ 原生融合；内存每8块采样；Session复用；strict=false。首次 profile QNNExecutionProvider 1次87ms，后续轮显示历史已验证 EP，不是逐轮独立 profiling。
- 同一已解码数学试卷，10/10轮成功，880块。未记录温度、功耗或不同图片批量处理结果。仅保留数值，不提交私人扫描图。

| 轮次 | Session | 总计(ms) | ORT(ms) | Java(MiB) | Native(MiB) | PSS(MiB) |
|---|---|---:|---:|---:|---:|---:|
|1|新建|15479|7210|198|646|934|
|2|复用|10399|7176|314|646|1035|
|3|复用|10484|7161|191|646|1034|
|4|复用|10602|7216|191|646|1035|
|5|复用|10286|7262|191|646|1035|
|6|复用|10386|7271|191|646|1035|
|7|复用|10382|7292|191|646|1034|
|8|复用|10597|7304|191|646|1035|
|9|复用|10455|7317|191|646|1035|
|10|复用|10315|7297|192|646|1045|

复用轮中位数10399ms，最小10286ms，最大10602ms；加载0–1ms；每轮采样15次，复用轮诊断采样1031–1142ms。此前0.2.4单次复用实测9473ms；本轮连续中位数未严格达到10秒目标，扣除诊断开销仅是估算，并非关闭诊断的实测。Native采样峰值稳定，PSS第二轮后趋稳，未观察到明显持续降速；不是连续内存峰值或无泄漏证明。当前结果仍存在勾号残留及几何线条误擦，不能称作完全无损去手写。正式 App 优先复用该引擎，按设备实际 EP 验证后优先 HTP，保留 GPU/CPU 备选、显式记录失败及回退；注意 Session 生命周期与模型授权。不同图片、连续批量、后台/前台切换、长时温度和小米13 Pro 为后续验收，不阻塞主 App 开工。暂不量化、不跳过空白分块。

## 0.2.6：原卷保真度画质诊断

完成单张处理后点击「导出画质实验 ZIP」，确认隐私提示并选择系统保存位置。连续10轮仅导出最后一轮图像，日志保留完整轮次。无需重新推理，仍可单独保存原有结果 PNG。建议先用原始尺寸、窗口101、偏移10及已验证 HTP 参数复现问题。

| 文件 | 内容 |
|---|---|
| original.png | 实际处理尺寸的解码彩色原图（方向已校正，透明区域铺白） |
| model_input.png | 实际输入模型的二值化图（RGB 三通道相同） |
| ai_raw.png | 完整分块融合后 AI 修复图，与现有结果 PNG 相同，尚无额外后处理 |
| score.png | 分块融合后的手写分数灰度图，8位量化0–255；不是二值 Mask 或校准概率 |
| metadata.json | 模型 SHA256、处理尺寸、预处理、后端、融合、Session、轮次及耗时 |
| run_log.txt | 对应运行的完整诊断日志 |

四张 PNG 像素尺寸与坐标一致；缩小处理时不包含未缩小的原文件。当前引擎没有保留全页浮点分数或逐块原始张量，不伪造 score.npy；8位分数用于初期误删分析和近似阈值实验。差分图可以离线根据四张图计算。导出在推理完成后执行，不计入推理耗时，不修改模型、分块、预处理或融合算法，不额外复制全页 Bitmap。选新图、导入新模型或开始新运行后清除旧导出状态；修改界面参数不会改变已完成运行的记录。ZIP 含未擦除手写，未加密，仅用户显式保存，不自动上传，不包含模型权重或密码。导出临时 ZIP 在本地缓存创建并在正常结束或异常时清理；复制目标失败时可能需要手动删除不完整文件。真实画质及手机导出性能待实测。

## 0.2.7：低分辨率推理尺度实验

- 新增原始（1×，默认）、1.5×、2×、2.5×，OpenCV Bicubic（默认）/ Lanczos4 插值。先按原有最长边选项解码基础图、透明铺白，再显式放大彩色图，随后执行原有二值化和 STRnet2。1× 不复制或重新插值。超出1200万推理像素直接报错，不静默降级。
- 高斯窗口默认固定；可勾选随倍率调整（乘倍率后四舍五入，偶数再加1；基础输入仍限11–151奇数，实际窗口可大于151），偏移不变。101在1.5×/2×/2.5×分别为153/203/253。固定窗口101与随倍率调整分别验证。
- 模型、分块、融合、后端及 Session 复用逻辑不变。放大只做一次，独立记录耗时（不计入原有 Engine 耗时或连续10轮计时）。放大阶段峰值内存不在 Engine 的采样峰值内；总内存、真机质量和性能需实测。
- 诊断 ZIP 四张 PNG 仍为推理尺寸且坐标一致；放大时额外保存放大前的基础图 base_original.png（不一定等于原文件尺寸，若选择最长边则已缩小）。metadata.json 增加基础/推理尺寸、倍率、插值、基础/实际窗口及放大耗时。保存结果 PNG 保留推理尺寸，暂不自动缩回；插值不增加真实扫描细节。
- 建议同一低分辨率图片先运行1×、1.5×、2×、2.5×，固定窗口101/偏移10、512、HTP、Bicubic；再针对最佳倍率比较 Lanczos4 与窗口调整。每次导出独立 ZIP。尚未证明放大能提高真实去手写准确性。

## V0.2.1：正式引擎契约与输入网格强制对齐

- 模块化与唯一源码：拆分为 `:engine-android`（`com.kitsunescan.restoration`，主仓唯一挂载源码模块）、`:lab-tools`（`com.kitsunescan.lab.tools`，画质诊断 ZIP、连续基准与硬件探针）与 `:app`（实验界面及私有模型包导入）。内部算子、分块融合、缩放与 Session 缓存收紧为 `internal`，实验调参与推理尺度诊断通过 `@ExperimentalRestorationApi` 与正式契约隔离。
- 统一调用 `AndroidRestorationEngine.restore()`：内置默认 120 秒空闲自动释放 Session（与推理互斥，不打断在途 Native/ORT 调用）、`LifecycleSignal` 生命周期释放、`BackendSelection.AUTO`（首块前允许对明确 HTP 初始化/验证异常回退 CPU 并记录原因；显式加速后端或严格模式不静默回退）及结构化 `ExecutionMetadata` / `EffectiveConfig`。
- **结果 PNG 与诊断 ZIP 尺寸约定变更**：
  - 库内不提供 `maxEdge` 预缩小（“基础图像最长边”仅保留在 Lab App 解码输入阶段）；超出 1200 万推理像素直接报错。
  - 无论选择 `1×`、`1.5×`、`2×` 或 `2.5×` 推理倍率，`restore()` 返回的正式复原图（以及点击「保存结果 PNG」导出的 `kitsunescan-result.png`）均通过 `OutputGrid.restoreToInput` **强制还原为输入基础图尺寸**，与正式 App 的 L1/L2 坐标契约完全一致。
  - 「导出画质实验 ZIP」（`kitsunescan-quality.zip`）继续通过实验诊断接口保存**推理分辨率**下的 `original.png`、`model_input.png`、`ai_raw.png`、`score.png`（倍率大于 `1×` 时附带输入尺寸 `base_original.png`），并在 `metadata.json` 同时记录推理尺寸、输入/输出尺寸、引擎及配置版本与实际 EP 统计。
  - 缩回输入网格时的插值候选（当前 Bicubic / Lanczos4 对比 OpenCV `INTER_AREA`）保留为后续独立画质实验，不在本次契约重构中变更算子。

私有 QNN APK 按开放 PR 独立交付，PR 关闭/合并后自动清理，main 固定链接不变。手动触发非 main 分支时，仅在可唯一关联同仓开放 PR 时上传；否则仅验证。详见 [私有 APK 交付生命周期](docs/PRIVATE_RELEASE_LIFECYCLE.md)。

## 画质调节实验候选

新增 FULL/MASKED、Float32 手写分数阈值与免推理重合成、水平镜像增强、彩笔预擦除及强度/扩张配置，默认保持原 FULL 管线。Lab 可对比二值模型输入与修复/合成结果并导出完整诊断 ZIP。接口、内存、Windows 差异与验收计划见 [QUALITY_TUNING_API.md](docs/QUALITY_TUNING_API.md)。该候选尚未真机冻结，早期版本历史记录的 8 位分数及输出尺寸语义不适用于此新增候选能力。

### Lab UI 工作台

- 处理页包含图片与模型、图像尺寸、图像预处理、AI 推理、运行环境五组折叠配置。导入时使用所选分块验证临时模型，成功后才替换模型文件；推理固定使用已加载模型的分块。
- ImageDecoder 尺寸信息与同一 labGrid 取整/12MP 检查用于预览和实际执行。最终输出保留基础图像尺寸。
- 初次安装默认 FULL / 0.50，之后使用上次成功合成策略；推理成功进入结果页，结果页保留六种推理网格比较及基础原图/最终输出比较。MASKED 阈值拖动时预览，结束后无模型重合成；未完成时禁止保存/导出。FULL 不应用阈值于修复输出。
- ViewModel 独占引擎、执行器、诊断、画质缓存和配置；Activity 重建与 Tab 切换不应释放这些数据。全屏比较在当前 Compose 页面内完成，横屏采用分栏。清理画质结果与释放模型 Session 相互独立。进程被杀后不承诺恢复大图及内存缓存。
- 实验页显示连续10轮的已完成实测数据及可复制摘要，包含首轮、复用轮均值/中位/最大、PSS 采样峰值与 Session 命中率；诊断页保留后端探针、日志和实验 ZIP。
- 本次只改 app 层 UI 与生命周期组织，不修改引擎算法、契约、签名或发布流程。模拟器合成验证不代表真实模型画质、NPU 性能或真机 UI 验收。


### 持久化与使用体验

- 「AI 推理」可设置分块 Halo（像素）：64（默认）、96、106、128、192。256 分块支持 64、96、106，512 分块支持全部选项。设置会自动保存，切换到不兼容的模型后须重新选择才能运行。推理日志和画质实验 ZIP 的 `metadata.json` 记录实际 Halo。
- 模型保存至应用内部 filesDir/models（按 SHA256 与分块命名），旧 cacheDir/strnet2.onnx 在验证成功后自动迁移；清除缓存、重启、同签名覆盖安装不会正常删除模型，清除应用数据/卸载除外。删除模型需显式操作。
- 相册使用系统 Photo Picker，文件入口继续使用 OpenDocument。若能取得持久读取权限则恢复上次图片，权限失效后要求重新选择，不保存图片副本。
- 实验配置自动保存，后端按名称恢复；不可用时明确提示。成功合成策略与比较类型亦记忆，下次推理采用该策略；默认仍 FULL/0.50。恢复默认参数不删除图片/模型。密码及画质快照不持久化。
- 实验页可原地清理结果，竖屏合成控制区限制高度并可滚动；系统安全区及边到边模式待 S25 真机验收。
