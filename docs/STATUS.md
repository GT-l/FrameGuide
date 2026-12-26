# 当前执行进度

- 基线 70ad6af。0.1 的 M0 已在旧会话完成离线 clean、6 项 JVM 测试、APK 签名、压缩完整性、对齐与无联网权限检查（当时的限制是不允许 INTERNET 权限）。
- **0.2.0（本轮，2026-12-26）**
  - FG-101 完成（自动验证通过）：`PreviewTransform` 纯几何映射（旋转 → FILL/FIT 居中缩裁 → 镜像 → 归一化 + 严格逆变换），`Guide.project` 改为基于它的 fit 策略；新增 `PreviewTransformTest`（四角、四向旋转、镜像两次回原位、极端宽高比、往返误差 < 1px）。
  - 检查更新功能（仿 bookkeeper-app）：`core/update/GithubUpdateChecker`（版本比较、releases/latest 解析、双通道下载、Range 断点续传、200ms 节流进度、速率与剩余时间）、`core/update/UpdateInstaller`（FileProvider 拉起系统安装器、本地 APK 安装、遗留包清理）、`UpdateUi`（关于弹窗状态机 + 弹窗 UI），带 `GithubUpdateCheckerTest` 14 项。
  - 权限模型调整：新增 INTERNET（仅「检查更新」使用）与 REQUEST_INSTALL_PACKAGES，`scripts/cloud-build.sh` 改为白名单权限门禁；`assembleRelease` 产出 `app-release.apk`，CI 复制为 `frameguide-release.apk` 发 Release。
  - 发布工程：固定自用签名 `keystore/frameguide-debug.p12`（同 bookkeeper 的 stableDebug 思路）、`.github/workflows/android.yml` 云端构建测试并发布 v0.2.0、`docs/RELEASE_NOTES.md`。
  - **未做真机验证**：相机预览、姿势识别、拍照、关于弹窗与检查更新全流程（含下载安装、覆盖安装）均待真机验收。
- 下一项仍为 **FG-102**（ImageAnalysis + PoseAnalyzer 替换 PreviewView.bitmap 轮询、帧时间戳丢弃过期结果、生命周期与故障统一）；FG-103 待做。
- 独立 Codex Cloud 环境未再复跑（构建统一由 GitHub Actions 执行，证据见 Actions 运行记录）。
