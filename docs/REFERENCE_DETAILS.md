# 参考照片细节复刻

## 数据与界面

- 在「跟拍」导入一张单人参考照时，先按原流程提取人物姿势与轮廓。随后在同一张已按 EXIF 校正方向的参考图上运行手部与面部模型。两类模型仅在导入参考照片时初始化和运行，不加入实时相机帧分析。
- 单人存在时，用可见手腕位置关联候选手，每只手只匹配一次；全身照中手很小时，对未匹配的可见手腕局部重试。手部细节由真实模型的 21 个关节生成手掌及五指连接线。多人姿势检测结果不自动选择其中一人的细节。
- 面部以可见鼻尖附近的候选脸为目标；如果无法可靠获得姿势，仅接受唯一检测到的脸。根据模型实际关键点绘制脸部轮廓、眼睛、眉毛、鼻梁、鼻翼、嘴唇。符合阈值的 blendshape 给出可见口形、闭眼、抬眉等物理动作提示，不推断人物情绪或身份。小脸可按头部局部裁图重试。
- 参考轮廓和骨架模式均叠加细节线，原图模式保持原图。所有细节沿用现有模板位置、缩放、镜像、透明度和等比 FIT 变换；无有效点时不绘制假轮廓。旧模板可直接加载，新增细节随模板及摄影配方保存。
- 手或脸模型初始化/推理异常、遮挡、过小、低置信度时，退回原姿势模型的实际可见手腕、手指端点及粗略面部点；不补造不可见手指或面部表情。当前细节仅提供可视化参考，不参与自动指导分数和实时表情匹配。照片处理继续在本机完成。

## 模型与许可证

固定未修改的官方 float16 v1 模型包，沿用 MediaPipe Tasks Vision 0.10.32；APK 资产不做运行时下载。

|资产|官方下载|SHA-256|许可证依据|
|---|---|---|---|
|`hand.task`|[Google Storage](https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task)|`fbc2a30080c3c557093b5ddfc334698132eb341044ccee322ccf8bcf3607cde1`|[Google 官方文档](https://developers.google.com/edge/mediapipe/solutions/vision/hand_landmarker#models) 链接的 [模型卡](https://huggingface.co/litert-community/MediaPipe-HandLandmarker-Full) 标明同一 SHA-256 和 Apache-2.0|
|`face.task`|[Google Storage](https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task)|`64184e229b263107bc2b804c6625db1341ff2bb731874b0bcc2fe6544e0bc9ff`|[Google 官方文档](https://developers.google.com/edge/mediapipe/solutions/vision/face_landmarker#models) 链接的 [模型卡](https://huggingface.co/litert-community/MediaPipe-FaceLandmarker) 标明同一 SHA-256 和 Apache-2.0|

APK 附带现有 Apache-2.0 文本及扩展的模型归属 NOTICE。MediaPipe 项目协作者公开说明模型默认许可为 Apache 2.0，除非另有标记：[官方项目说明](https://github.com/google-ai-edge/mediapipe/issues/6355)。

## 验证边界

源码 SHA-256 检查同时验证 Pose、Hand、Face 三个模型。Android APK 门禁同时比较三份打包模型与已验证的源资产。
独立 Linux CPU 冒烟：MediaPipe 0.10.32 加载上述确切文件，在 [官方 thumb_up.jpg](https://storage.googleapis.com/mediapipe-assets/thumb_up.jpg) 输出 1 只手、21 个点，在 [官方 portrait.jpg](https://storage.googleapis.com/mediapipe-assets/portrait.jpg) 输出 1 张脸、478 个关键点和 52 项 blendshape。样张未纳入仓库、未使用用户照片。同一 Linux CPU 环境另外用 [官方 pose.jpg](https://storage.googleapis.com/mediapipe-assets/pose.jpg)（1000×667）复现全身照手太小的情况：全幅手检测返回 0；使用与应用一致的手腕及肩宽裁剪公式，分别在两个 128×128 局部图中各识别一只手，手腕位置与姿势模型的归一化距离约 0.0010、0.00675，均小于该样张的关联阈值 0.0559。此结果验证模型文件可加载、模型输出契约及局部重试的实际价值，不替代 Android 实机的位置精度、导入耗时或低内存测试。
新增 `ReferenceDetailsTest` 覆盖旧 JSON、细节几何持久化、镜像/缩放/平移与裁切、候选关联、模型失败可见点回退及物理动作阈值。最终 Android 构建结果见本次整体验收记录。

### 设备复测

1. 选单人全身、半身、近景、有遮挡、不同衣袖和手势的自有/获授权参考照；确认轮廓和骨架模式显示可信五指与面部，无关人物、漏检区域不出现假细节。
2. 调镜像、透明度、平移、缩放，横竖屏切换和前后摄；细节与参考图形位置一致。保存模板与配方，进程重启、移除原照片后仍可使用几何；原图小图仍为可选。
3. 多人照应提示裁剪为单人；只可见部分面部或手时允许少量确定信息。测量导入用时、内存峰值及恢复实时取景后 20 分钟分析性能。记录实际机型、系统、照片类型及版本。
