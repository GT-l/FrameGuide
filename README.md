# FrameGuide · Android 0.2.0

[变更记录](docs/RELEASE_NOTES.md) · [执行进度](docs/STATUS.md) · [完整开发计划](docs/DEVELOPMENT_PLAN.md) · [云端构建](docs/CLOUD.md) · [验收矩阵](docs/TEST_MATRIX.md)

导入一张人像参考照，在本机提取骨架并叠加到相机预览上，跟拍时实时提示如何对齐姿势，拍出不带辅助线的照片。Android 原生 Kotlin + Jetpack Compose，最低 Android 10，使用后置摄像头。

安装包版本 **v0.2.0**（versionCode 2，首个安装包：从 [Releases](../../releases) 下载 `frameguide-release.apk`）。

## 下载与更新

- 安装包：本仓库 GitHub Releases 的 `frameguide-release.apk`（Android 10+），`adb install -r frameguide-release.apk`。
- 每次 push 到 `main`，GitHub Actions（`.github/workflows/android.yml`）自动跑单元测试、`assembleRelease`、签名/对齐/权限校验，并把 APK 发布到对应 Release。
- **检查更新**（右上角「关于」→「检查更新」，实现仿 bookkeeper-app）：读取 GitHub Releases 最新 tag，与当前版本比较；有新版本自动下载（支持断点续传、实时速率与剩余时间），下载完拉起系统安装器。失败时可改用「浏览器下载」或「安装本地 APK」。
- **签名说明**：CI 使用仓库内固定自用密钥库（`keystore/frameguide-debug.p12`，口令公开、仅用于自用、不能上架，不是发布密钥），后续版本可覆盖安装。早期 0.1 调试包签名不同，首次需先卸载旧包再装本版。
- **网络说明**：只有用户主动点「检查更新」时才会访问 GitHub Releases；其余功能（相机、骨架提取、拍照）全部在本机离线完成。

## 体验步骤

1. 首次进入后点击开启相机，允许摄像头权限。拒绝权限时仍可导入参考照。系统禁止再次询问时，点「前往设置授权」恢复权限，返回后自动重连。
2. 导入一张单人全身照。模型在本机提取骨骼。可拖动、双指缩放、镜像、隐藏原图或调节透明度。模板仅在当前页面存活，结束后清除。
3. 让模特对齐黄绿色骨架，青色点代表当前人物。提示根据头部、双腕和脚踝中可见点的最大二维偏差计算。提示方向以屏幕为准。换姿势或换机位都可能减小误差。
4. 切换至三分构图查看九宫格与面部水平位置提示。拍照写入 Pictures/FrameGuide，不包含辅助线。手机相机比例和最终输出裁剪需要真机验证。

## 实现边界

当前工作区已接入 FG-102，尚未发布。后置相机通过 CameraX 同时预览、分析和拍照。分析器忙时只保留最新一帧，参考照和实时画面共用单线程 MediaPipe 模型。切到后台时解绑相机，返回前台重新检查权限。分析失败可点「重试」，相机就绪时仍可拍照。

取景、分析和拍照共用预览裁剪范围。实际画面边缘、骨架对齐、识别帧率和温升待真机验证，详见[验收矩阵](docs/TEST_MATRIX.md)。当前仍限定后置竖屏，尚无模板持久化、人体分割轮廓或镜头标定。

模型来源 Google MediaPipe Pose Landmarker Lite float16 v1
https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_lite/float16/1/pose_landmarker_lite.task

SHA256 59929e1d1ee95287735ddd833b19cf4ac46d29bc7afddbbf6753c459690d574a

## 构建

使用 JDK 17、Android SDK 35、Build Tools 35.0.0。构建与测试统一在 GitHub Actions 云端执行：`bash scripts/cloud-build.sh` 会跑 `:app:testDebugUnitTest :app:assembleRelease`，并校验模型 SHA256、`apksigner` 签名、`zipalign` 对齐、压缩包完整性与权限门禁（只允许 CAMERA / INTERNET / REQUEST_INSTALL_PACKAGES）。

## 真机验收

检查拒绝相机权限、无人物照片、照片方向、手腕和脚踝遮挡、双指缩放、左右镜像、切换后台再返回、拍照结果无骨架、长时间预览，以及「关于 → 检查更新 → 下载 → 系统安装器 → 覆盖安装」。调试包用于自测。所有真机项当前均为待测，未标为已通过。
