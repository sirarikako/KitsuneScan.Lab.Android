# KitsuneScan.Lab.Android

STRnet2 Android 可行性验证工程，非正式扫描 App。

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
