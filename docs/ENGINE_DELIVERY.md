# Lib.Android 跨仓交付契约（草案）

## 职责与边界
- :lib-android 是 Android 算法唯一源码；:app 是实验 UI、图片导入、私有模型包解密、诊断 ZIP、后端探针与基准测试。
- Windows 独立实现，继续使用固定 PC baseline。未冻结的算法标记 experimental=true、pipelineVersion=null，不冒用共通规范版本。
- 不提交第三方模型权重或个人试卷。模型授权和引擎授权分别审查。

## 公开 API
AndroidRestorationEngine.restore 接收 ModelPackage（id/version/SHA256/file/tile）、ProcessingProfile（id/version/schemaVersion 与算法参数）、RuntimeConfig（执行选项）及已定向、白底不透明的 base bitmap。
调用为阻塞式，必须放在后台串行 worker；进度回调不得重入引擎，取消在分块边界生效，不打断 ORT。releaseSession/close 等待正在执行的 restore，调用者不应在回调内释放。输入属于调用者，返回 Bitmap 属于调用者。诊断模式才生成中间 Bitmap。默认不启用诊断。
实际 Provider 为首次分块 profiling 或已验证 Session 的缓存结果，不等于每一块都采样。无选定 EP 时失败，严格模式禁止 CPU 回退。
放大输出位于推理尺度；主仓 Adapter 负责几何映射与持久化，不允许误标 aligned。
引擎版本、算法版本、模型版本、Profile schema 和配置版本相互独立。实验任意调参不代表冻结的 profile；导出必须带完整有效参数。

## ABI、依赖与 Native
标准 ORT 1.22.0、OpenCV 4.11.0，JVM 17、Kotlin 2.0.21、minSdk 33。CPU AAR 同时提供 arm64-v8a/x86_64 自研 JNI；生产 APK 可仅保留 arm64-v8a。Lab QNN 构建仍用 ORT QNN 1.23.2，仅 arm64-v8a；两套 ORT 不得同时解析，QNN 未确认再分发许可不得发布到 Packages。
QNN 当前通过 nativeLibraryDir 查找物理文件，消费端若未来启用须配置 jniLibs.useLegacyPackaging=true 并验证路径。libc++_shared.so 的现有 pickFirst 只是实验兼容手段，正式发布前须检查来源、ABI、版本/符号兼容，不允许掩盖未知冲突。
NDK r27 开启 flexible page sizes；发布门禁检查 AAR 与最终 APK 的所有 ELF PT_LOAD 对齐及适用的 ZIP 16KB 对齐。consumer-rules.pro 保留 JNI，独立消费者 release 启用 R8 并真实运行合成 ONNX 推理。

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
