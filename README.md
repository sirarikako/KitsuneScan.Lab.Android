# KitsuneScan.Lab.Android

STRnet2 Android 可行性验证工程，非正式扫描 App。

## P0
- Windows Actions 从固定 PC Lab 提交 9ac9ba678699fa12810faa092a20c0b9a1369ae8 获取原始代码和模型，验证 Paddle FP32 与 ONNX FP32 的修复图、分数、Mask、整页融合输出。
- Android arm64 CPU 实验 APK，Android 13+。导入独立 ONNX 文件、选择图片，使用高斯自适应二值化（窗口101、偏移10）、512分块、64 halo、edge 填充、加权融合、完整输出。可选 256/512 分块和原始/2400/1600 长边。暂不提供 GPU/NPU 或 INT8，不能将 CPU 结果当作 GPU/NPU 实测。
- 不含网络权限，不修改原图。仅合成样本用于 CI。真实图片及真机性能待验收。
- 上游未确认再分发许可，公开 Actions 不上传真实 ONNX、权重或 APK 内嵌权重。Windows 只上传数值报告。合法取得权重后可使用本仓库导出脚本在受控环境中转换，并将 ONNX 通过系统文件选择器导入；暂未提供无需电脑的真实模型交付方案。
- UI 暂用简单 Kotlin 原生控件，后续再做 Compose。APK 当前使用 runner 默认调试签名，尚未设置跨运行固定签名，不保证覆盖安装。

## Windows 本地（可选；CI 自动执行）
使用 Python 3.11。克隆 PC Lab 并 checkout 固定提交，运行 `python setup_ai.py --model strnet2`，在其 .venv-ai 环境中安装本仓库 scripts/requirements-export.txt，然后运行：
```powershell
.\.venv-ai\Scripts\python.exe ../KitsuneScan.Lab.Android/scripts/export_verify.py --pc . --out ../KitsuneScan.Lab.Android/out
```
输出 strnet2-256.onnx、strnet2-512.onnx、report.json。导出校验失败不得使用模型。记录下载权重 SHA256 是本地完整性记录，不是作者签名。

## APK
在 GitHub Actions 的 Android build 作业获取 artifact。选择与导入模型匹配的分块尺寸；模型输入输出为 NCHW float32，固定尺寸，输入 image，输出 restored 与 mask。模型导入后仅临时保存在 App 私有缓存。图片结果可通过系统文件选择器保存 PNG。第一阶段只支持单张处理；取消在分块边界生效。

## 真机验收
三星 S25、小米 13 Pro：相同图片、分辨率、分块、模型 SHA；记录加载、预处理、推理、总时间、分块数、Java/native/PSS 采样峰值和手机系统。逐步增加分辨率，确认印刷细节，连续10页观察温度与稳定性。P1 再验证 GPU/NPU、精度、自动批量对比。
