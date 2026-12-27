# 当前执行进度

- 基线 70ad6af。0.1 的 M0 已在旧会话完成离线 clean、6 项 JVM 测试、APK 签名、压缩完整性、对齐与无联网权限检查（当时的限制是不允许 INTERNET 权限）。
- **0.2.0（本轮，2026-12-26）**
  - FG-101 完成（自动验证通过）：`PreviewTransform` 纯几何映射（旋转 → FILL/FIT 居中缩裁 → 镜像 → 归一化 + 严格逆变换），`Guide.project` 改为基于它的 fit 策略；新增 `PreviewTransformTest`（四角、四向旋转、镜像两次回原位、极端宽高比、往返误差 < 1px）。
  - 检查更新功能（仿 bookkeeper-app）：`core/update/GithubUpdateChecker`（版本比较、releases/latest 解析、双通道下载、Range 断点续传、200ms 节流进度、速率与剩余时间）、`core/update/UpdateInstaller`（FileProvider 拉起系统安装器、本地 APK 安装、遗留包清理）、`UpdateUi`（关于弹窗状态机 + 弹窗 UI），带 `GithubUpdateCheckerTest` 14 项。
  - 权限模型调整：新增 INTERNET（仅「检查更新」使用）与 REQUEST_INSTALL_PACKAGES，`scripts/cloud-build.sh` 改为白名单权限门禁；`assembleRelease` 产出 `app-release.apk`，CI 复制为 `frameguide-release.apk` 发 Release。
  - 发布工程：固定自用签名 `keystore/frameguide-debug.p12`（同 bookkeeper 的 stableDebug 思路）、`.github/workflows/android.yml` 云端构建测试并发布 v0.2.0、`docs/RELEASE_NOTES.md`。
  - **真机验证部分完成（2026-12-27，RMX3350，详见下节）**：相机预览、权限拒绝/授予、拍照落盘且无辅助线、关于弹窗、检查更新（检查环节）、前后台与锁屏恢复已完成真机冒烟；导入参考照与骨架叠加、下载安装覆盖链路、长时稳定性仍待真机验收。
- 下一项仍为 **FG-102**（ImageAnalysis + PoseAnalyzer 替换 PreviewView.bitmap 轮询、帧时间戳丢弃过期结果、生命周期与故障统一）；FG-103 待做。
- 独立 Codex Cloud 环境未再复跑（构建统一由 GitHub Actions 执行，证据见 Actions 运行记录）。

## 真机冒烟测试记录（2026-12-27，RMX3350）

- 基线：main `ee70156`（含「Fix 270-degree corner expectations in PreviewTransformTest」）。设备：**realme 真我 GT Neo 闪速版（RMX3350）**，Android 13（API 33），竖屏，后置摄像头。
- 安装：`adb install -r` 本机构建的 release 包（versionName 0.2.0 / versionCode 2，75,782,133 字节，SHA256 `eb8b21ee48a2162b540e9c4623be4f3da601913f9446c32fedaf6dbcc56a0285`），Streamed Install Success（约 67 秒）。
- 本机构建说明：本次构建在本机 Windows 上以 Gradle 8.14 + JDK 17 执行 `:app:testDebugUnitTest :app:assembleRelease`（非 wrapper 8.9）；`scripts/cloud-build.sh` 在 Windows 上因 `-x` 检查 Linux 风格 `apksigner` 及 AGP 非 ASCII 路径检查无法直接执行，未改动仓库脚本，改用等价 gradle 命令加 `-Pandroid.overridePathCheck=true`。单测 30/30 通过（GuideTest 6、PreviewTransformTest 10、GithubUpdateCheckerTest 14），apksigner、zipalign、模型 SHA256 与权限门禁通过。
- 通过的真机项：未授权冷启动界面、拒绝相机权限后不崩溃且界面可用、授予权限后预览正常、拍照写入 `Pictures/FrameGuide` 且成片无九宫格/骨架/提示文字、关于弹窗内容与版本号、检查更新返回「已是最新版本 v0.2.0」（手机可访问 GitHub Releases）、Home 往返 3 次、锁屏解锁恢复、全程无 crash 日志与 ANR。
- 首轮自动化脚本里「关于 / 检查更新」曾报失败，原因是点击瞬间系统相机权限弹窗顶掉界面、脚本未识别该弹窗；在干净状态下单独复测通过，判定为脚本时序问题而非 App 缺陷。
- 新发现的问题（未修）：
  1. 顶部标题 `FrameGuide` 在 RMX3350 上被右侧三个按钮挤压折行为 `FrameGui` + `de`（`MainActivity.kt` 标题 `Text` 为 `weight(1f)` 且未限制行数）。建议限制 `maxLines = 1` 或压缩按钮横向间距。
  2. 拍照成片实测为 2446×4096（宽高比约 0.597，非标准 4:3），EXIF Orientation 标签值为 0（像素方向本身正确，仅标签不规范）。对应 README「相机比例和最终输出裁剪需要真机验证」，建议在 `ImageCapture` 明确目标比例并规范 EXIF 方向值。
- 仍未真机验证：导入参考照 → 骨架叠加/镜像/缩放/复位、姿势提示方向与遮挡场景、检查更新「下载 APK → 拉起安装器 → 覆盖安装」全链路、20 分钟预览发热与内存、永久拒绝后从系统设置恢复授权。
- 完整记录见 `docs/TEST_REPORT_2026-12-27.md`。
- 云端构建证据：GitHub Actions 对提交 `8a09790` 的 `scripts/cloud-build.sh` 运行结果 **success**（全部步骤通过并发布/覆盖 `v0.2.0` Release 附件）：https://github.com/GT-l/FrameGuide/actions/runs/52047719782
本机测试截图/照片/日志保留在本地，按仓库约定（不提交用户照片）未入库。
