# FrameGuide · Android 0.1

使用 JDK 17、Android SDK 35、Build Tools 35.0.0。Android Studio 打开项目根目录，或运行 ./gradlew testDebugUnitTest assembleDebug。Windows 使用 gradlew.bat。APK 位于 app/build/outputs/apk/debug/。最低 Android 10，使用后置摄像头。

## 体验步骤

1. 首次进入后点击开启相机，允许摄像头权限。拒绝权限时仍可导入参考照。系统禁止再次询问时可从应用设置中恢复。
2. 导入一张单人全身照。模型在本机提取骨骼。可拖动、双指缩放、镜像、隐藏原图或调节透明度。模板仅在当前页面存活，结束后清除。
3. 让模特对齐黄绿色骨架，青色点代表当前人物。提示根据头部、双腕和脚踝中可见点的最大二维偏差计算。提示方向以屏幕为准。换姿势或换机位都可能减小误差。
4. 切换至三分构图查看九宫格与面部水平位置提示。拍照写入 Pictures/FrameGuide，不包含辅助线。手机相机比例和最终输出裁剪需要真机验证。

## 实现边界

未接入云端服务。每隔约 220 ms 在上一次识别完成后读取预览，使用单线程运行 MediaPipe。实际帧率、热量、横竖屏、生命周期及低端机稳定性待测。后续考虑替换为 ImageAnalysis + 坐标变换，增加人体分割轮廓、模板持久化、镜头标定和锁定背景。当前不含自动审美评价和真实光圈模拟。

模型来源 Google MediaPipe Pose Landmarker Lite float16 v1
https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_lite/float16/1/pose_landmarker_lite.task

SHA256 59929e1d1ee95287735ddd833b19cf4ac46d29bc7afddbbf6753c459690d574a

## 真机验收

检查拒绝相机权限、无人物照片、照片方向、手腕和脚踝遮挡、双指缩放、左右镜像、切换后台再返回、拍照结果无骨架，以及长时间预览。调试包用于自测。

## 项目交接

- [完整开发计划](docs/DEVELOPMENT_PLAN.md)
- [云端构建与部署](docs/CLOUD.md)
- [验收矩阵](docs/TEST_MATRIX.md)
- [执行进度](docs/STATUS.md)
