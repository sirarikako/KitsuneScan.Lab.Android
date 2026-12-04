# Lib.Android 跨仓交付契约（草案）

## 职责与边界
- :lib-android 是 Android 算法唯一源码；:app 是实验 UI、图片导入、私有模型包解密、诊断 ZIP、后端探针与基准测试。
- Windows 仅保留手动可选 PC 实验。正式 CI 使用本仓独立合成 fixture oracle。pipelineVersion 仅标识 Android 自身冻结规范；当前为 null、pipelineVariant=strnet2-l2-candidate-v1、experimental=true，等待真机验收。
- 不提交第三方模型权重或个人试卷。模型授权和引擎授权分别审查。

## 公开 API
AndroidRestorationEngine.restore 接收 ModelPackage（id/version/SHA256/file/tile）、ProcessingProfile（id/version/schemaVersion 与算法参数）、RuntimeConfig（执行选项）及已定向、白底不透明的 base bitmap。
调用为阻塞式，必须放在后台串行 worker；进度回调不得重入引擎，取消在分块边界生效，不打断 ORT。releaseSession/close 等待正在执行的 restore，调用者不应在回调内释放。输入属于调用者，返回 Bitmap 属于调用者。诊断模式才生成中间 Bitmap。默认不启用诊断。
实际 Provider 为首次分块 profiling 或已验证 Session 的缓存结果，不等于每一块都采样。无选定 EP 时失败，严格模式禁止 CPU 回退。
L1 输入是几何校正后的原尺寸不透明图像。正式 L2 images.result 始终恢复输入宽高；推理尺度 raw/pre/score 仅诊断输出。逆缩放使用显式同一插值，半像素映射 x_in=(x_inference+0.5)/scaleX-0.5；scaleX/Y 使用整数实际宽高计算。尺寸恢复不保证模型内容未变形，alignment=INPUT_GRID_RESTORED_CONTENT_UNVERIFIED。主仓仅校验、适配与持久化。
引擎版本、算法版本、模型版本、Profile schema 和配置版本相互独立。实验任意调参不代表冻结的 profile；导出必须带完整有效参数。

## ABI、依赖与 Native
标准 ORT 1.22.0、Android OpenCV 4.12.0（PC 对照仍为 4.11.0），JVM 17、Kotlin 2.0.21、minSdk 33。CPU AAR 同时提供 arm64-v8a/x86_64 自研 JNI；生产 APK 可仅保留 arm64-v8a。Lab QNN 构建仍用 ORT QNN 1.23.2，仅 arm64-v8a；两套 ORT 不得同时解析，QNN 未确认再分发许可不得发布到 Packages。
QNN 当前通过 nativeLibraryDir 查找物理文件，消费端若未来启用须配置 jniLibs.useLegacyPackaging=true 并验证路径。CPU Lab 与独立消费者不使用 libc++_shared.so pickFirst，存在重复来源必须显式解决。QNN 实验同样不使用 pickFirst；如重复来源导致失败须解析实际依赖再解决，不可作为正式交付依据。QNN 候选校验只识别已知 Hexagon DSP skeleton，所有 Android 宿主 ELF 仍严格验收；CPU 门禁不豁免任何库。
NDK r27 开启 flexible page sizes；发布门禁检查 AAR 与最终 APK 的所有 ELF PT_LOAD 对齐及适用的 ZIP 16KB 对齐。consumer-rules.pro 保留 JNI，独立消费者 release 启用 R8 并真实运行合成 ONNX 推理。

## 16 KB 缺陷修正依据
首轮 CI 47347002141 的 consumer ARM64 Release 已通过 R8 编译，失败点为 libc++_shared.so 的 4 个 PT_LOAD 均为 4096，其余宿主库均为 16384。OpenCV 官方确认 4.11 Android 使用 NDK 26，修复进入 4.12（[issue #27310](https://github.com/opencv/opencv/issues/27310)、[PR #26057](https://github.com/opencv/opencv/pull/26057)、[issue #26724](https://github.com/opencv/opencv/issues/26724)）。因此仅升级 Android OpenCV；不改变 NDK、ORT、模型、算法参数或 PC 参考版本。重新验证真实合成推理、预处理逐像素一致性、ARM64/x86_64 ELF 与 ZIP 对齐、R8 消费者。ARM64 真机回归仍须独立验收。

## 后端与生命周期
BackendSelection.AUTO 优先尝试已具备 HTP 条件的 NPU，首块验证实际 provider，允许在未发出进度前对明确 ORT/Provider 验证失败执行整页 CPU 重试；手动 NPU 不静默回退。混合算子不等于整页回退。requestedBackend/actualBackend/actualProviders/wholeRunFallbackReason/mixedExecution/verificationScope 单独记录。capabilities 是可用性候选而非真实模型验证。Session 兼容配置串行复用；120 秒空闲计时器与 restore 共用锁；生命周期 signal 和 close 等待当前调用，回调内禁止重入/释放。模型输入固定 image float32 NCHW、输出 restored/mask 同形状；模型 SHA 与 schema 校验。ContentProtection 只保留输入网格恢复边界，不实现 P2。

## Maven
CPU 坐标：io.github.sirarikako.kitsunescan:restoration-android:<version>。
Lab App 使用 project(":lib-android")；主 App 固定版本引用 Maven，不用动态版本。
GitHub registry: https://maven.pkg.github.com/sirarikako/KitsuneScan.Lab.Android
主仓 Actions 需要 packages: read，显式传入 GITHUB_TOKEN/GITHUB_ACTOR；仓库级 Package 访问权限若不支持跨仓读取，使用授权 PAT Classic read:packages 的 Actions Secret。开发者可在用户级 ~/.gradle/gradle.properties 配置 gpr.user/gpr.key，禁止提交凭证。实际权限尚待验证。
主 App 薄 Adapter 将 Flow 进度/取消/Session 及有效元数据映射到自己的接口；业务/DB/几何不进入 Library。
仅手动 workflow 在 main、明确版本、验收记录与 owner approval 后发布。日常 CI 不消耗版本号，不覆盖已有版本。PR 中仅生成 staging Maven 产物。
正式发布前确认 engine-release 环境保护及包访问权限。

## 验收状态（首次候选）
现有合成测试、PC 对照、真机 APK 和加密模型交付继续保留。CI 结果以 PR 实际结果为准。
- ARM64 真机画质/内存/耗时/连续运行：待用户实测。
- QNN/STRnet2 权重再分发：未确认，禁止公开交付。
- ORT/OpenCV/其他实际传递依赖及 libc++ 冲突许可/兼容：待人工审核。
- GitHub Packages 真实跨仓下载：待实际授权并发布后验证。
- 主仓集成及 R8/ABI 最终 APK：待后续主仓升级 PR。
没有完成的门禁不得标记通过。

## 发布记录模板
docs/releases/<version>.md 由维护者记录 commit、EngineVersion、PipelineVersion/experimental、ProfileSchemaVersion、依赖及 ABI、真机设备/系统/模型 SHA/配置、画质和内存/耗时对照、连续运行和取消、16KB/R8/消费者 CI 链接、许可证核查证据，以及 owner approval。只有实际审核通过才能填写：
Owner approval: confirmed
Redistribution review: confirmed
ARM64 real-device acceptance: passed

## V0.2.1 后续验收
独立消费者包含旧工具链实际 R8 ONNX 测试及主仓 AGP 9.5.3、Gradle 9.9.2、Kotlin 2.4.21、JDK21、SDK37.1、minSdk36 Release 构建。CI 产物包含源提交、SHA 和已解析 Maven 依赖清单。QNN 许可见 [QNN_LICENSE_REVIEW.md](QNN_LICENSE_REVIEW.md)。PC 实验及私有加密权重交付仅在可选手动 workflow，非正式门禁。

QNN 候选 Maven 制品在 CI 本地 staging 验证，不发布；实际解析 AAR/POM/NOTICE 哈希及 C++ 来源记录作为证据，发现重复 C++ 或 ORT 版本不符直接失败。实际权利审查仍未通过。

### 70f4b2a CI 故障复盘
- Android Native Smoke 成功。CPU Maven 消费者 ARM64/x86_64 的 R8 构建、ELF 16 KiB、ZIP 对齐均通过。
- Lab Standard/QNN 的 writeRuntimeArtifacts 错误：直接 resolvedConfiguration.resolvedArtifacts 请求本地 :lib-android 多种 secondary variant，未指定 artifactType 而产生歧义。审计目标是外部 Maven 制品，改为 incoming.artifactView.componentFilter(ModuleComponentIdentifier)，保留传递依赖，排除本地 project 产物；自研 JNI 仍由独立 ELF 检查验收。不得使用 lenient 解析。
- Consumer KVM 初始化错误：udevadm trigger 不支持 --match-subsystem。使用同次已通过 Android Native Smoke 的 --name-match=kvm。
- QNN consumer 已完成 Maven staging、mergeReleaseNativeLibs、R8，packageRelease 的 IncrementalSplitterRunnable 只输出包装异常，没有底层 cause，不能断定根因。独立 Gradle 工程缺少原 Lab 2 GiB JVM 与 AndroidX 配置，现复用原 Lab gradle.properties；不改变 QNN native 解压契约、依赖及 R8。QNN 制品审计置于打包前，后续打包失败保留审计证据及 --stacktrace；仍要求所有门禁通过。
