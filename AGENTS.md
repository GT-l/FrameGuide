# FrameGuide

Android 原生 Kotlin + Jetpack Compose，JDK 17。保持相机和参考照片在本地处理。用 ./gradlew testDebugUnitTest assembleDebug 验证。不要提交 local.properties、签名密钥或用户照片。

优先验证后置相机取景、图像旋转、骨架坐标对齐、保存结果、生命周期与持续预览性能。尚未真机测试的功能请明确标注。后续按优先级实现模板持久化和轮廓提取、实时图像分析性能优化、用户标定的相机取景框和背景对齐。姿势偏差与构图建议分开呈现。
