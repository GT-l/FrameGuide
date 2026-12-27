# 当前执行进度

## 2026-12-27 · 0.3.0 内部自测

开发分支 `dev/frameguide-studio` 从本地 `8b7cc16` 继续。包名 `com.frameguide`，versionCode 3。本轮未推送，未运行远端 GitHub Actions，未发布。当前以本节为准，后文保留原始交接记录。

### 已接入的功能

|任务|工作区结果|待验证|
|---|---|---|
|FG-002、103|新检出构建。支持前后镜头、镜像保存、方向和预览尺寸改变时重绑。退出前台清除旧帧、倒数和背景|相机占用、真实取景、保存方向及切后台复测|
|FG-201–204|ImageDecoder 按 EXIF 解码，限制长边。单人分割轮廓、骨架、原图共享变换。Room 保存模板参数，可附小图。搜索、分类、收藏、预置、删除和清空|实拍照片、模型、低存储和进程重启|
|FG-301–304|按躯干归一化，用位置、大小、关节误差和可选重力水平度给出单条建议。显示分项、虚线方向和提示冷却。支持三分、中心、留白|授权样片误提示率|
|FG-401–402|锁定无人背景，ORB 特征与 RANSAC 匹配，弱纹理回退透明图。稳定 800 ms 后倒数 3 或 5 秒，单次触发。掉帧、出框和锁屏保护|实景对齐、语音与真实快门|
|FG-501–503|保存器材和视场标定，显示裁切范围、景深、超焦距和手动 EV100 曝光建议|手机与相机实景标定|
|FG-601–602|导入、编辑和四个取景模式。增加窗口绘制与分析帧率、分析 P95、内存和热状态采样|TalkBack、大字体、多厂商及 20 分钟性能回归|
|FG-701–702|保留内部安装包、版本说明、[测试报告](INTERNAL_TEST.md)和 [T01–T29 验收矩阵](TEST_MATRIX.md)。工作流仅在 main 上发布并核对标签|真机 P0、分发许可和发布验收|

### 构建证据

- 从全新本地克隆的 `8b7cc16` 执行 `bash scripts/setup-cloud.sh --offline`，通过 37 项测试，保留 XML。基线 APK SHA256 为 `86ae94df702d938fc14544d672e60281cc57f826a0683d4ca06649d589a81833`。
- 从干净源文件目录执行 `bash scripts/setup-cloud.sh --offline`，65 项通过。后续检查发现旧依赖存在 4 KB 加载段，已替换旧依赖，不交付该中间包。
- 最终版本执行 `bash scripts/cloud-build.sh --offline clean`。65 项测试通过，0 失败、0 错误、0 跳过。Release 构建、模型源文件及包内校验、签名、ZIP 对齐、12 个 64 位原生库的 16 KB 加载段、压缩完整性及 Android 系统权限白名单均通过。
- APK 大小 108.0 MiB，SHA256 为 `1cec5aa4b90aad585bfd99da3b1c3ba592a199a6aafc07cf665a4dfe6ec12c5d`。与本次从 0.2.0 源码构建的基线包证书相同，SHA256 为 `be1b4f4dbe4b6f4017d1b10282e121e4e4490ca8615bd2c806e78f36500759df`。已核对工作流版本，未实测系统覆盖安装。
- 使用固定自用签名，保留附件名 `frameguide-release.apk`。不要把 APK、原图或环境配置提交到 Git。

### 剩余工作

目前没有连接真实 Android 设备或授权的样片集。FG-003、304、601、602、701 中依赖实际设备、样片或许可复核的部分仍未完成。优先在 Android 10、常用机和 16 KB 设备上验证相机、模型、自拍和数据保存，再做长时测试、覆盖安装及许可复核。暂不作为正式发行版。

---

## 2026-12-26 · M1 实时分析（历史记录）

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

### 当时的后续优先级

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
