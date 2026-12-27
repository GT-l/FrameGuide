# FrameGuide v0.2.0 真机冒烟测试报告

- 测试时间：2026-12-27 10:44–10:52（GMT+8）
- 代码基线：`main` 分支提交 `ee70156`（2026-12-26 14:42 UTC，Fix 270-degree corner expectations in PreviewTransformTest）
- 构建方式：本机 Gradle 8.14 + JDK 17 + SDK 35（`assembleRelease` 与 `testDebugUnitTest` 同时执行，BUILD SUCCESSFUL）。注：仓库 `scripts/cloud-build.sh` 在 Windows 上因检查 Linux 风格 `apksigner` 与非 ASCII 路径无法直接执行，未修改仓库脚本，改用等价 gradle 命令加 `-Pandroid.overridePathCheck=true`。
- 安装包：`frameguide-release.apk`（由 `app-release.apk` 复制，75,782,133 字节，SHA256 `eb8b21ee48a2162b540e9c4623be4f3da601913f9446c32fedaf6dbcc56a0285`）
- 设备：**realme 真我 GT Neo 闪速版（RMX3350）**，Android 13（API 33）
- 安装方式：`adb install -r`（Streamed Install，Success；安装耗时约 67 秒；安装前设备上未装过本应用，非覆盖已有旧包）

> 注：表中括号里的编号（如 01_home_no_perm）指本地证据目录 `device-test-results/` 下的同名截图/快照文件；按仓库约定不提交用户照片与环境截图，未入库。

## 一、构建与静态门禁（全部通过）

| 项目 | 结果 |
|---|---|
| 单元测试 | 30/30 通过：GuideTest 6、PreviewTransformTest 10、GithubUpdateCheckerTest 14 |
| APK 签名校验（apksigner） | 通过，签名证书 CN=Android Debug（与仓库固定自用 keystore 对应） |
| zipalign -c 4 对齐校验 | 通过 |
| 模型文件 pose.task SHA256 | `59929e1d…574a`，与 README 声明一致 |
| 权限门禁 | 仅 CAMERA / INTERNET / REQUEST_INSTALL_PACKAGES（外加 AndroidX 自动生成的同名自定义签名权限），无多余权限 |

## 二、真机测试结果

| # | 场景 | 结果 | 证据/备注 |
|---|---|---|---|
| 1 | 安装（adb install -r）与版本号 | 通过 | `dumpsys package` 显示 versionName=0.2.0（versionCode 2） |
| 2 | 未授予相机权限时冷启动 | 通过 | 显示「开启相机」按钮、「可先导入参考照」提示、三分构图线；不崩溃（01_home_no_perm） |
| 3 | 拒绝相机权限后不崩溃、主界面仍可用 | 通过 | 出现系统权限弹窗（含「拒绝」项），后续界面正常（04、05） |
| 4 | 授予权限后相机预览正常 | 通过 | 相机预览出图，权限下不再显示「开启相机」按钮，姿态提示随画面变化（03、06） |
| 5 | 拍照落盘、相册图无辅助线 | 通过 | 生成 `FrameGuide_1798339616214.jpg`（4.43 MB，2446×4096），拉回查看无任何九宫格/骨架/提示文字（thumb_capture） |
| 6 | 关于弹窗 | 通过 | 标题「FrameGuide v0.2.0」，隐私说明、安装本地 APK / 检查更新 / 关闭按钮齐全（11_about_clean） |
| 7 | 检查更新全流程（仅检查） | 通过 | 点击后约 3 秒「正在检查 GitHub 更新…」，约 6 秒返回「已是最新版本 v0.2.0」；手机可正常访问 GitHub Releases（12_update_result） |
| 8 | Home 切后台再返回 ×3 | 通过 | 每次均回到主界面，相机预览正常，无崩溃（08） |
| 9 | 锁屏再解锁恢复 | 通过 | 解锁后界面正常恢复（09） |
| 10 | 崩溃与 ANR 检查 | 通过 | `logcat -b crash` 无本应用记录，测试中未见 ANR |

关于第一轮脚本中「关于 / 检查更新」3 项 FAIL 的说明：当时刚撤销相机权限冷启动，脚本点击「关于」瞬间系统弹出「允许 FrameGuide 使用摄像头?」权限框顶掉了界面，脚本未识别该弹窗就去点「检查更新」，属测试脚本时序问题。在干净状态下单独重跑「关于 → 检查更新」全部通过（上表第 6、7 项），App 行为正确。

## 三、发现的问题（建议记入 issue/后续版本）

1. **P2 界面：标题「FrameGuide」折行**
   - 现象：顶部左侧标题被挤成两行，显示为 `FrameGui` 换行 `de`（见 01、03、11 截图）。原因是标题 `Text` 使用 `Modifier.weight(1f)`，右侧三个按钮占位后剩余宽度不足。
   - 影响：观感像显示异常（非功能故障）。
   - 建议：`maxLines = 1` + `softWrap = false` 或缩小标题字号、压缩按钮 padding。

2. **P1/P2 拍照输出：成片尺寸为 2446 × 4096，EXIF Orientation = 0**
   - 现象：拍出的 JPEG 为 2446×4096（宽高比约 0.597，非标准 4:3 的 3072×4096），EXIF Orientation 标签值为 0（未定义，通常应为 1）。像素本身方向正常、无辅助线。
   - 关联：README 已写明「手机相机比例和最终输出裁剪需要真机验证」，本机实测印证了这个点需要明确目标比例（CameraX ImageCapture 未设置 TargetAspectRatio，默认取到的是与预览相近的非标比例）。
   - 建议：明确期望的输出比例（如 4:3 或 3:4）并在 `ImageCapture` 上配置，同时确认写出的 EXIF 方向值规范。

## 四、本次未覆盖（仍记为「待测」，不标为通过）

- 导入参考照 → 提取骨架 → 骨架叠加/镜像/缩放/复位/透明度调节（T05 的手动部分、T03、T04）
- 姿势提示准确性：偏差方向、手腕/脚踝遮挡提示（T09）
- 「检查更新 → 下载 APK → 拉起系统安装器 → 覆盖安装」完整链路（本次只测了检查环节，本机已是当前最新版）
- 长时间预览发热与内存（T14 的 20 分钟项）、不同光照与复杂背景、其他厂商机型兼容性
- 永久拒绝权限后从系统设置页恢复授权的路径（T02 未完全覆盖）
