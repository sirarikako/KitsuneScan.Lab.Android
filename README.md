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
