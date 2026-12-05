# QNN 1.23.2 / 2.37.1 授权核查 — 未批准公开再分发

日期：2026-12-04

## 已核对证据
- `com.microsoft.onnxruntime:onnxruntime-android-qnn:1.23.2`（POM SHA-256 `d944dffb8469226c8710e7308f978b9ce596960ed31fd7e291de61dcb164a274`、AAR SHA-256 `66f16d022a0d9532af73c473b002db53b3d3c46ad400bbf3e40a1e81a647b6ae`）声明 MIT，并传递依赖 `com.qualcomm.qti:qnn-runtime:2.37.1`；ORT 的 MIT 声明不覆盖 Qualcomm 二进制运行时。
- `com.qualcomm.qti:qnn-runtime:2.37.1` 实际解析制品已通过 `scripts/audit_runtime.py` 校验：
  - POM SHA-256：`0d9bd2ba4df884c6dc51675588787c73a83e82029b4de154d414ec818252cc41`（声明 `Qualcomm AI Hub Model License`）
  - AAR SHA-256：`9a8129b7ffe52c40a8100f0e71d72c047ad0570f6e8b25fd38fd11b5021f0ec3`
  - 包内 `LICENSE.pdf` SHA-256：`ec1dccfdcba5c6e64126e84199b8362bf4999107bfa567ebe831dbb4c461692b`
  - 包内 `NOTICE.txt` SHA-256：`c8a22fa8b9ed3e9266c4a3366965474cef5cb147ee2a1f33e488bbb24a071c09`
- [Qualcomm AI Hub Model License PDF](https://softwarecenter.qualcomm.com/api/download/software/licenses/ai_model_hub/v1/LICENSE.pdf) §1 附条件许可开发/演示/基准测试及应用内目标码分发，禁止独立再分发；§2(c) 含教育与职业培训等用途限制，§2(b) 要求保留声明。个人开发者身份不能自动豁免用途限制；通用扫描与试卷复习处理场景是否落入限制须取得 Qualcomm 明确书面澄清，且不能以其他版本协议替代实际包内条款。

## 工程隔离结论
- `:engine-android` 通过 `runtime` Product Flavor 严格隔离 `standard`（CPU ORT `1.22.0`）与 `qnnExperimental`（QNN ORT `1.23.2` + `qnn-runtime:2.37.1`），两套 ORT 绝不同时解析或打包，且不将 Qualcomm 二进制嵌入仓库源码。
- 主仓库 `KitsuneScan` 默认固定消费 `standard` 变体（`missingDimensionStrategy("runtime", "standard")`）；在教育/试卷场景用途限制澄清、APK 声明合规及真机 HTP 验收全部确认前，禁止在正式公开 Release 中启用或分发 `qnnExperimental`。
- STRnet2 / STRAIDR 模型权重授权与运行时授权相互独立，未经授权同样不得进入仓库、APK 或公开下载清单。
