# Qualcomm QNN Runtime 授权专项调查

调查于 2026-12-06 完成，范围为 KitsuneScan.Lab.Android。**正式 QNN APK 未获批准公开分发**。

四个指定 Maven 版本均存在，四个 AAR 实际附带同一份 **AI Stack License**，授权方为 **Qualcomm Technologies, Inc.（QTI）**。对应的四个 Qualcomm QAIRT Community SDK ZIP 内，许可证及第三方声明与对应 Maven AAR 逐字节相同。Maven POM 则指向由 **Qualcomm Innovation Center, Inc.（QuIC）** 授权的 **AI Model Hub License**。两份协议对教育及职业培训的处理不同。个人试卷复习的适用性和本项目公开 APK 的分发条件，仍需 Qualcomm 书面确认。 [Maven Central 版本元数据][runtime-metadata] · [QAIRT Community SDK 官方目录][sdk-catalog] · [POM 链接的官方 PDF][hub-pdf]

## 项目定位及本报告执行边界（2026-12-06 补充）

KitsuneScan 及其 Lab 仅供开发者本人使用，主 App 是通用文档扫描及图像处理工具，不出售、不向他人提供、不公开发行或上架。扫描与去手写等能力不绑定教育、办公或其他行业，不依据文档内容、类型或实际用途审查或限制功能及 AI 后端。正常图像处理、设备/模型兼容性验证及隐私保护不受此约束。开发者及实际使用者仍须遵守适用第三方许可；通用工具定位、个人及离线使用不构成许可豁免。

下文制品哈希、许可证条款比较及尚待确认的问题为原始调查证据，保留以供追溯。公开 APK、商业销售、应用商店及下游再许可不属于当前需求；相关问题仅在未来改变项目定位时重新评估，不作为当前开发门禁。POM 与包内许可冲突、官方 SDK 附加条款及实际个人使用权限仍待澄清，不能以通用工具定位推定获得授权。App 不实施基于文档内容、类型或用途的审查或后端限制；实际使用者自行遵守许可。现阶段仅在适用许可允许范围内推进技术开发、基准及个人构建，保留实际制品声明；未经授权不分发受限制品。当前构建策略保持不变。

## 1. Maven Central 制品核验

从 Maven Central 下载 `com.qualcomm.qti:qnn-runtime` 各版本的原始 POM 和 AAR，校验发布的 `.sha1`，再对原始文件和 AAR 根目录解压出的 `LICENSE.pdf`、`NOTICE.txt` 分别计算 SHA-256。四个 AAR 均通过 ZIP 成员 CRC 检查。下表每个版本的链接均指向原始 POM 与 AAR 所在目录。 [Maven Central 版本元数据][runtime-metadata]

| 版本 | POM SHA-256 | AAR SHA-256 | `LICENSE.pdf` SHA-256 | `NOTICE.txt` SHA-256 |
| --- | --- | --- | --- | --- |
| [2.37.1][m-237] | `0d9bd2ba4df884c6dc51675588787c73a83e82029b4de154d414ec818252cc41` | `9a8129b7ffe52c40a8100f0e71d72c047ad0570f6e8b25fd38fd11b5021f0ec3` | `ec1dccfdcba5c6e64126e84199b8362bf4999107bfa567ebe831dbb4c461692b` | `c8a22fa8b9ed3e9266c4a3366965474cef5cb147ee2a1f33e488bbb24a071c09` |
| [2.42.0][m-242] | `7f6943de0b5aacb0fb8d6639aab9c6d534cfc178ae902000ec9590970afdf974` | `ecb69bd6a7b1be4717ef10805199fb49ec6b60ca3f481d3068ed9605fba91d5b` | `ec1dccfdcba5c6e64126e84199b8362bf4999107bfa567ebe831dbb4c461692b` | `c8a22fa8b9ed3e9266c4a3366965474cef5cb147ee2a1f33e488bbb24a071c09` |
| [2.49.0][m-249] | `d5209c73b0b871e510ad382c6dd2d30b17b3d9c89bf6ce2ced0a24f23ddea623` | `fbb55c5680da8c44398fd78dfbaa50473b17a1cb35a10126d85fd93ea47787b0` | `ec1dccfdcba5c6e64126e84199b8362bf4999107bfa567ebe831dbb4c461692b` | `0c5e8aad3506d0ab881cabaf0dae8de64e1784dc1ee6c873caf24a78fbf01924` |
| [2.52.0][m-252] | `d8850c60fc051bc353755d59d8d034a914d9fee10a501f3f6fdcee42a1f3f85a` | `02fb79bc70368e86a27c4d26f54cb030f51575f18ee1cc9bd5f2fdf195b30f6c` | `ec1dccfdcba5c6e64126e84199b8362bf4999107bfa567ebe831dbb4c461692b` | `0c5e8aad3506d0ab881cabaf0dae8de64e1784dc1ee6c873caf24a78fbf01924` |

## 2. 包内许可与 POM 不一致的独立验证

- **四个版本各自的 POM** 均把许可声明为 `Qualcomm AI Hub Model License`，并链接到同一份官方 PDF。本次直接从该链接取回 PDF。其首页标题为 **AI Model Hub License**，首段授权主体为 **Qualcomm Innovation Center, Inc.（QuIC）**，SHA-256 为 `2d20d88391972aa355c2d2ac0d03e7d4805b9a1c2398649d861c7dfd10dd5f83`。另外单独下载 `com.qualcomm.qti:qnn-litert-delegate:2.49.0`，其 AAR 根目录 `LICENSE.pdf` 与该官方 PDF 逐字节相同。 [官方 AI Model Hub License][hub-pdf] · [LiteRT delegate 对照制品][delegate]
- **四个版本各自的 AAR** 内 `LICENSE.pdf` 首页标题均为 **AI Stack License**，首段授权主体为 **Qualcomm Technologies, Inc.（QTI）**。`NOTICE.txt` 的开头也指向与 QTI 的单独许可，列出第三方组件的声明。两组 NOTICE 字节不同，应按实际交付版本取用。 [2.37.1][m-237] · [2.42.0][m-242] · [2.49.0][m-249] · [2.52.0][m-252]
- **DroidRunner #82** 提供了核查线索。本次从 Maven Central 和 Qualcomm 独立获取原文件及对照文件，重现了矛盾。Issue 后续评论也修正了其早期对两份许可等同的判断。本报告以 AAR 所附 AI Stack 条款分析该二进制，并保留 POM 指向条款的法律地位、是否叠加适用及冲突优先级待确认。 [DroidRunner #82][issue-82]

## 3. 两份许可的条款对比

以下条款编号及页码来自上述两份三页 PDF。§1 的开发和分发许可均以遵守整份协议为条件。 [AI Stack License 所在 AAR][m-252] · [AI Model Hub License 原文][hub-pdf]

| 审查事项 | AI Stack License（QTI） | AI Model Hub License（QuIC） |
| --- | --- | --- |
| Grant of License（§1，第 1 页） | 在 QTI 及其关联方的版权和商业秘密权利范围内，授予非独占、不可转让、可撤销、免版税及费用的有限许可。包含为开发自己的应用而使用和复制软件、以目标码演示 AI 用例、为开发应用修改源代码部分、应用内目标码分发及再许可、基准测试。 | §1 具有相同的五项授权结构，权利主体为 QuIC 及其关联方。两份 §3(b) 均明确限制专利及其他权利的授予。 |
| 应用内二进制与独立分发（§1(iv)，第 1 页） | **有条件允许**将目标码纳入自己的应用后分发并再许可。§1 末句明确排除独立分发、独立再许可的授权，例如自行镜像原始 AAR 或把单独的 `.so` 打包供下游下载。 | 同样授予受条件约束的应用内目标码分发及再许可权，并排除独立分发、独立再许可。两份 §9(a) 都把应用下载网站或商店发布引发的相关索赔纳入赔偿条款。 |
| Prohibited Use Cases（第 1 页） | **明确禁止** §2(d) 所列用途。包括不公平、操控或欺骗行为，利用年龄、残障或社会经济弱点，预测性警务、社会评分、在职场或教育中进行情绪识别、为执法在公共可达空间实时远程生物识别、按敏感特征进行生物分类、抓取互联网或 CCTV 图像建立人脸识别库。 | **明确禁止** §2(c) 所列用途。包括教育及职业培训、就业和劳动者管理、关键基础设施管理运营、执法、人员情绪评估或识别、生物识别及基于生物特征的系统，以及该款列明的公共与基本服务、司法和民主程序、社交媒体推荐等用途。 |
| High-Risk Use Cases（第 1 页） | §2(e) 将教育及职业培训、就业、关键基础设施等列为**不建议或高风险用途**，并劝阻使用软件或其衍生物。职场或教育中的情绪识别另由 §2(d) 明确禁止。§2(e) 最后一句使用 `QuIC`，而协议首段和 §1 的授权方均是 QTI，应请 Qualcomm 确认该处称谓。 | 该版本的教育及职业培训位于 §2(c) 的禁止清单。全文未设与 AI Stack §2(e) 对应的高风险劝阻条款。 |
| 个人身份与个人用途（首段、§1、§2、末页确认） | 个人可成为协议当事人。下载或使用触发协议接受文字，末页要求确认年龄超过 18 岁及实体代表权限。用途仍受 §1 和 §2 约束，未找到针对离线、非商业、仅本人使用或个人试卷复习的通用豁免。 | 同样以个人或所代表实体为当事人，并保留下载或使用及末页年龄和代表权限确认。个人身份不解除 §2(c) 的教育用途限制。 |
| 版权、专有声明及第三方 NOTICE（§2(b)、§10(h)，第 1、3 页） | 必须保留软件内或软件上的版权、专有信息和受限权利声明，且不得删除或改动 `Notice File`。使用者须遵守适用的第三方许可。 | 对原软件声明及第三方 `Notice File` 写有相同类型的义务。APK/AAB 中的放置位置、随包交付方式、界面可见性及下游告知机制需取得确认。 |

两份 PDF §8 均规定终止及删除副本，§10(b) 均要求书面且由双方获授权代表签署的弃权、修改或修订。项目如需额外权利或条款例外，应请求适用的书面许可。 [AI Stack License 所在 AAR][m-252] · [AI Model Hub License 原文][hub-pdf]

## 4. 官方 QAIRT Community SDK 下载渠道及包内许可

通过 Qualcomm Software Center 官方下载地址，对各 ZIP 使用 HTTP Range（`206 Partial Content`）读取中央目录和指定成员。解压并通过成员 CRC 校验后，将实际 `LICENSE.pdf`、`NOTICE.txt` 与对应 AAR 的原始文件逐字节比较。下表中的 ZIP 未全量下载，因此只记录实际提取成员的哈希对应关系，不报告 ZIP SHA-256。四个 ZIP 的目录也均包含 `lib/aarch64-android/libQnnHtp.so` 和 `lib/aarch64-android/libQnnSystem.so`。 [Qualcomm Community SDK 目录][sdk-catalog] · [Qualcomm 官方 QAIRT 下载 FAQ][sdk-faq]

| Maven 版本 | Qualcomm 官方 Community SDK ZIP | ZIP 内成员路径 | 实际许可及文件哈希 |
| --- | --- | --- | --- |
| 2.37.1 | [2.37.1.250807][s-237] | `qairt/2.37.1.250807/{LICENSE.pdf,NOTICE.txt}` | AI Stack License（QTI），两份成员 SHA-256 均与 §1 表中 2.37.1 对应值一致 |
| 2.42.0 | [2.42.0.251225][s-242] | `qairt/2.42.0.251225/{LICENSE.pdf,NOTICE.txt}` | AI Stack License（QTI），两份成员 SHA-256 均与 §1 表中 2.42.0 对应值一致 |
| 2.49.0 | [2.49.0.260730][s-249] | `qairt/2.49.0.260730/{LICENSE.pdf,NOTICE.txt}` | AI Stack License（QTI），两份成员 SHA-256 均与 §1 表中 2.49.0 对应值一致 |
| 2.52.0 | [2.52.0.261104][s-252] | `qairt/2.52.0.261104/{LICENSE.pdf,NOTICE.txt}` | AI Stack License（QTI），两份成员 SHA-256 均与 §1 表中 2.52.0 对应值一致 |

Qualcomm 官方 SDK 是已验证可公开取得 Android QNN Runtime 的渠道。对接受并符合 AI Stack 全部条件的开发者，§1 为通用、非教育场景的文档扫描和合法图像清理提供了开发、基准测试及应用内目标码分发的许可路径。该渠道仍有同一份 AI Stack 的高风险条款。本次未发现明确覆盖个人试卷复习的独立授权，正式产品的具体用途、下游许可方式以及可能适用的门户或附加条款仍需确认。 [QAIRT Community SDK 官方目录][sdk-catalog] · [2.52.0.261104 包内许可来源][s-252]

## 5. ONNX Runtime QNN Plugin EP 的 MIT 与 Android 支持

- **插件本身**。`onnxruntime/onnxruntime-qnn` 的 `v2.8.0` 源码许可证为 MIT，版权声明为 Qualcomm Technologies, Inc. 和/或其子公司以及 Microsoft Corporation。MIT 覆盖插件代码和相应二进制的使用、修改、复制和分发等，随所有副本或软件实质部分保留版权及许可声明。 [v2.8.0 MIT 许可证][ep-license] · [v2.8.0 发布说明][ep-release]
- **Android 制品**。核对 Maven 元数据时 Android 插件最新版本为 `com.qualcomm.qti:onnxruntime-android-qnn:2.8.0`，实取 POM 声明 MIT。该 AAR 中唯一的 `.so` 为 `jni/arm64-v8a/libonnxruntime_providers_qnn.so`，其余运行时库由应用另行提供。POM 无 `<dependencies>`。上游对 Android ARM64 验证的组合是 `com.microsoft.onnxruntime:onnxruntime-android:1.29.0` 与 `com.qualcomm.qti:qnn-runtime:2.52.0`，插件通过 ORT 插件机制注册。POM SHA-256 为 `569e96e589d60cbbb2690ee0485f6a66eba315079975b3569185597438b85fc0`，AAR SHA-256 为 `de3206faf3e64f72eab0282e3697ff975ef61d4144aa4d3681892ef21cd638a2`。这里的 ARM64 支持来自该制品和上游版本文档。本次为静态取证，未做本项目真机运行验证。 [Android 插件版本元数据][ep-metadata] · [Android 插件制品][ep-artifact] · [版本固定的 Android 说明][ep-android]
- **Qualcomm Runtime 边界**。运行时后端及相关 Qualcomm `libQnn*.so`、HTP stub 和 DSP skeleton 依其随包许可。EP 的 MIT 授权无法授权这些文件，也无法替代 APK、AAB 或按需下发所带入的运行时许可和用途审查。 [v2.8.0 MIT 许可证][ep-license] · [QNN Runtime 2.52.0 包内许可来源][m-252]
- **本项目现有栈**。`qnnExperimental` 使用 `com.microsoft.onnxruntime:onnxruntime-android-qnn:1.23.2`。重新下载核对的旧版 POM SHA-256 为 `d944dffb8469226c8710e7308f978b9ce596960ed31fd7e291de61dcb164a274`，它声明 MIT 并传递依赖 `qnn-runtime:2.37.1`。上一轮记录的旧版 ORT AAR SHA-256 为 `66f16d022a0d9532af73c473b002db53b3d3c46ad400bbf3e40a1e81a647b6ae`。`standard` 使用 CPU ORT `1.22.0`，主仓以 `missingDimensionStrategy("runtime", "standard")` 固定消费该变体。 [旧版 ORT QNN 制品][legacy-ort] · [工程交付记录][delivery] · [上一版调查][prior-review]

## 6. 本项目场景的四种结论

| 状态 | 本次判定 |
| --- | --- |
| **明确禁止** | AI Stack §2(d) 列出的用途，例如教育中的情绪识别、欺骗性处理，以及 AI Model Hub §2(c) 所覆盖的教育及职业培训用途。两份 §1 都明确未授予独立分发或再许可权，两份 §2(b) 与 §10(h) 禁止移除或改动适用声明。这里的教育禁令以 AI Model Hub 对相关制品和用途确实适用为前提。 |
| **不建议或高风险用途** | AI Stack §2(e) 明列教育及职业培训，劝阻使用。面向学校、教师、培训机构或考试流程的功能，以及评分、招生、认证等对个人有实质影响的决策，应按该条评估。命中 §2(d) 的具体行为仍依禁止条款。 |
| **有条件允许** | 两份 §1 均明示应用开发、AI 目标码演示和基准测试，及把目标码纳入自己的应用后分发和再许可的途径。对通用扫描、去阴影、裁切及通用手写痕迹清理，限于具备合法输入、无欺骗用途、未进入禁止或高风险场景且满足协议其余条件时，AI Stack 为采用 QNN 的开发提供了依据。插件 MIT 代码可依 MIT 保留声明的条件分发。 |
| **尚未确认** | 通用扫描或手写清理处理教育材料时的边界。仅在本人设备用已完成试卷生成练习副本进行自我复习的场景，虽不评分、不监考、不用于机构决策，但可能与教育相关，仍需明确 §2(e) 适用性，以及若 AI Model Hub 同时适用时 §2(c) 的范围。POM 矛盾的法律效力、用户能否自行取得并载入运行时、正式 APK/AAB 的交付和下游许可条件，也均待确认。 |

条款依据见上文两份 PDF。项目执行层面，正式 QNN APK 公开分发继续处于未批准状态。 [AI Stack License 所在 AAR][m-252] · [AI Model Hub License 原文][hub-pdf]

## 7. 需要 Qualcomm 书面确认的问题

1. 对四个 Maven 坐标及其 AAR SHA-256，哪份协议适用？QTI 能否确认包内 AI Stack License 是运行时的适用协议，并说明 POM 的 QuIC 链接是否为元数据错误、是否产生额外义务，以及是否会修正？四个 Community SDK 下载是否叠加门户、Responsible AI License 或其他条款？ [Maven Central 元数据][runtime-metadata] · [Qualcomm Responsible AI License][rail]
2. AI Stack §2(e) 末句的 `QuIC` 是否应指 `QTI`？已知授权主体差异下，应由哪家实体出具解释？如同时适用其他 AI 条款，请注明对应版本、范围和冲突时的优先级。 [AI Stack License 所在 AAR][m-252] · [AI Model Hub License 原文][hub-pdf]
3. 请分别确认普通文件扫描与去手写痕迹、通用功能处理教育材料、用户离线擦除本人已做完试卷的手写答案以便自我复习，以及面向学校或培训机构的同类功能。哪些归入教育及职业培训，哪些许可条款适用？对自我复习可否提供书面豁免或单独授权？
4. 如果 §1(iv) 覆盖本项目，在 APK、AAB、Play 动态功能模块或企业内测中，哪些 Android 宿主库、HTP stub 与 DSP skeleton 可以嵌入自己的 App 并向用户再许可？应用商店分发、侧载和私下分发测试 APK 各自是否有额外限制？用户自行从官方渠道获取、同意对应许可后由应用加载的方式是否被允许？
5. 对开发者、应用发行方与最终用户，分别需要接受哪份条款？末页年龄声明如何适用于下游和未成年用户？请确认 `LICENSE.pdf`、`NOTICE.txt`、第三方归属及必要的许可文字如何随 APK/AAB 交付、展示和传递，以及升级或终止后对既有用户的义务。
6. 若公开条款无法明确涵盖个人试卷复习，可否为该场景提供签署的补充许可，注明适用版本和二进制，以及允许的用途、渠道、下游权利和声明要求？

## 8. 推荐方案

1. 当前默认构建继续使用 `standard`，作为 CPU/模拟器验证基线；不代表个人日用目标仅限 CPU。`qnnExperimental` 维持现有 Lab 隔离及锁定版本，仅在可适用许可下开展范围明确的开发和基准验证。涉及未明确许可的实际使用仍待澄清；公开分发不属于项目需求。个人 QNN 接入在适用许可允许范围内另行实施，不为文档用途设计 App 限制。 [工程交付记录][delivery]
2. 若后续评估个人日用 QNN 构建，优先取得以具体制品和用途为对象的书面答复，复核最终 APK/AAB 的运行时清单及声明，完成 ARM64 真机 HTP 验收，并保证含受限制品的 APK 仅经合法本地或确认仅本人可访问的渠道交付。Maven 与官方 SDK 均可作为候选来源。Plugin EP 可作为后续技术选项，运行时授权议题仍独立处理。
3. STRnet2 / STRAIDR 权重独立审核。只有在权重授权另行落实后，才可考虑纳入仓库、APK 或公开下载清单。 [上一版调查][prior-review]

[runtime-metadata]: https://repo.maven.apache.org/maven2/com/qualcomm/qti/qnn-runtime/maven-metadata.xml
[m-237]: https://repo.maven.apache.org/maven2/com/qualcomm/qti/qnn-runtime/2.37.1/
[m-242]: https://repo.maven.apache.org/maven2/com/qualcomm/qti/qnn-runtime/2.42.0/
[m-249]: https://repo.maven.apache.org/maven2/com/qualcomm/qti/qnn-runtime/2.49.0/
[m-252]: https://repo.maven.apache.org/maven2/com/qualcomm/qti/qnn-runtime/2.52.0/
[delegate]: https://repo.maven.apache.org/maven2/com/qualcomm/qti/qnn-litert-delegate/2.49.0/
[hub-pdf]: https://softwarecenter.qualcomm.com/api/download/software/licenses/ai_model_hub/v1/LICENSE.pdf
[issue-82]: https://github.com/m96-chan/DroidRunner/issues/82
[sdk-catalog]: https://softwarecenter.qualcomm.com/catalog/item/Qualcomm_AI_Runtime_Community
[sdk-faq]: https://docs.qualcomm.com/bundle/publicresource/topics/80-62010-1/qnn-faqs.html
[s-237]: https://softwarecenter.qualcomm.com/api/download/software/sdks/Qualcomm_AI_Runtime_Community/All/2.37.1.250807/v2.37.1.250807.zip
[s-242]: https://softwarecenter.qualcomm.com/api/download/software/sdks/Qualcomm_AI_Runtime_Community/All/2.42.0.251225/v2.42.0.251225.zip
[s-249]: https://softwarecenter.qualcomm.com/api/download/software/sdks/Qualcomm_AI_Runtime_Community/All/2.49.0.260730/v2.49.0.260730.zip
[s-252]: https://softwarecenter.qualcomm.com/api/download/software/sdks/Qualcomm_AI_Runtime_Community/All/2.52.0.261104/v2.52.0.261104.zip
[ep-license]: https://github.com/onnxruntime/onnxruntime-qnn/blob/v2.8.0/LICENSE
[ep-release]: https://github.com/onnxruntime/onnxruntime-qnn/releases/tag/v2.8.0
[ep-metadata]: https://repo.maven.apache.org/maven2/com/qualcomm/qti/onnxruntime-android-qnn/maven-metadata.xml
[ep-artifact]: https://repo.maven.apache.org/maven2/com/qualcomm/qti/onnxruntime-android-qnn/2.8.0/
[ep-android]: https://github.com/onnxruntime/onnxruntime-qnn/blob/v2.8.0/docs/execution_providers/QNN-ExecutionProvider.md#pre-built-packages
[legacy-ort]: https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime-android-qnn/1.23.2/
[delivery]: https://github.com/sirarikako/KitsuneScan.Lab.Android/blob/fe36dce3cc3ce7480bd2dac9e4a2b7aebd732280/docs/ENGINE_DELIVERY.md
[prior-review]: https://github.com/sirarikako/KitsuneScan.Lab.Android/blob/fe36dce3cc3ce7480bd2dac9e4a2b7aebd732280/docs/QNN_LICENSE_REVIEW.md
[rail]: https://www.qualcomm.com/site/responsible-ai-license
