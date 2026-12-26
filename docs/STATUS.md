# 当前执行进度

## 2026-12-26 · M1 实时分析（工作区，未发布）

从 `origin/main` 的 `ee701568d17754f4cd043b4e82beecf238b8f490` 克隆。应用版本仍为 0.2.0（versionCode 2），本轮未触发 GitHub 发布。

### 本轮变更

- **FG-102** 由 `CameraSession` 绑定后置 Preview、ImageAnalysis、ImageCapture，三者共享 PreviewView 的 ViewPort。按 ImageProxy 的 cropRect 裁剪再旋转，转正后的关键点经 PreviewTransform 映射到预览。画面外的点不参与提示。
- **FG-102** 移除截图轮询。PoseAnalyzer 使用 KEEP_ONLY_LATEST，和参考图共用单线程模型。每帧在 finally 中关闭。每次绑定独立比较相机时间戳，拒绝重复和倒序帧。使用单调时钟从开始分析起计时，500 ms 后丢弃或清除结果，不混用相机和系统的时钟。
- **FG-103 部分实现** 暂停时解绑并清除点位，返回前台复查权限。系统不再询问时可跳转设置。相机未就绪时禁用快门，绑定失败或分析异常时可重试。分析异常时若相机仍就绪，保留拍照能力。

### 自动验证 · Codex Cloud

在 Linux x86_64 工作区使用 JDK 17、SDK 35、Build Tools 35.0.0 和 Gradle 8.9。FG-102 自动验证通过。FG-103 仍在开发。本轮未运行 GitHub Actions。

|命令|结果|APK SHA256|
|---|---|---|
|`bash scripts/setup-cloud.sh`|通过，37 项测试|`e29628d51f3ac4f0be0704a5d61e773325154d921b28ec7d72c87c4f328f9143`|
|`bash scripts/cloud-build.sh --offline clean`|通过，37 项测试|`e94a88526c220c9bec41d50566433921450e83d5b232c756f045e1d441e3d1d0`|

两轮均为 0 失败、0 错误、0 跳过。模型 SHA256、Release 构建、签名、对齐、压缩完整性和三项系统权限检查均通过。两次 APK 哈希不同，压缩包内 CRC 不同的条目为 classes2.dex 和 assets/dexopt/baseline.prof。以离线 clean 产物为本轮自测包。FG-002 已完成独立云端复跑并在工作区归档日志、XML 和 APK，严格的全新检出初始化仍待复验。

新增 FrameResultTest 5 项、PoseAnalyzerTest 2 项；原有 GuideTest 6 项、PreviewTransformTest 10 项、GithubUpdateCheckerTest 14 项。测试报告和产物位置见 [CLOUD.md](CLOUD.md)。首轮编译中接口变更导致旧类与新测试不匹配，源码稳定后已重跑。环境缺少 platform-tools，未进行 adb 设备检查。

### 后续优先级

1. FG-003 / FG-102 在 Android 10 和主力机型上执行 [T05–T07、T14、T17–T20](TEST_MATRIX.md)，记录边缘裁剪、关节对齐、锁屏重连、保存结果、帧率和延迟。未连接真机，以上均待测。没有实测性能结论。
2. FG-103 补齐前置镜像、方向切换和异常恢复回归。完成前保留后置竖屏。
3. M2 从 FG-201 导入与低置信度处理开始，之后再做轮廓、模板持久化和模板库。

## 历史基线

- 基线 70ad6af。0.1 的 M0 已在旧会话完成离线 clean、6 项 JVM 测试、APK 签名、压缩完整性、对齐与无联网权限检查（当时的限制是不允许 INTERNET 权限）。
- **0.2.0（2026-12-26）**
  - FG-101 完成（自动验证通过）：`PreviewTransform` 纯几何映射（旋转 → FILL/FIT 居中缩裁 → 镜像 → 归一化 + 严格逆变换），`Guide.project` 改为基于它的 fit 策略；新增 `PreviewTransformTest`（四角、四向旋转、镜像两次回原位、极端宽高比、往返误差 < 1px）。
  - 检查更新功能（仿 bookkeeper-app）：`core/update/GithubUpdateChecker`（版本比较、releases/latest 解析、双通道下载、Range 断点续传、200ms 节流进度、速率与剩余时间）、`core/update/UpdateInstaller`（FileProvider 拉起系统安装器、本地 APK 安装、遗留包清理）、`UpdateUi`（关于弹窗状态机 + 弹窗 UI），带 `GithubUpdateCheckerTest` 14 项。
  - 权限模型调整：新增 INTERNET（仅「检查更新」使用）与 REQUEST_INSTALL_PACKAGES，`scripts/cloud-build.sh` 改为白名单权限门禁；`assembleRelease` 产出 `app-release.apk`，CI 复制为 `frameguide-release.apk` 发 Release。
  - 发布工程：固定自用签名 `keystore/frameguide-debug.p12`（同 bookkeeper 的 stableDebug 思路）、`.github/workflows/android.yml` 云端构建测试并发布 v0.2.0、`docs/RELEASE_NOTES.md`。
  - **未做真机验证**：相机预览、姿势识别、拍照、关于弹窗与检查更新全流程（含下载安装、覆盖安装）均待真机验收。
