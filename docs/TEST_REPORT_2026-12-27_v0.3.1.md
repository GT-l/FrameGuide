# FrameGuide v0.3.1「照着拍」真机测试报告

- 测试时间：2026-12-27 12:07–13:25（GMT+8）
- 代码基线：`main` 提交 **`35f42f017de98e9e888c9714dc9d895dd213ce55`**（Release 照着拍 (FrameGuide) v0.3.1 with adaptive camera guidance and verified updates，2026-12-27 03:57 UTC）
- 测试设备：**realme 真我 GT Neo 闪速版（RMX3350）**，Android 13（API 33），分辨率 1080×2400，竖屏，测试了后置与前置摄像头
- 安装包：本机源码构建的 release 包 `frameguide-v0.3.1-release.apk`（75.8 MB 的 0.2.0 → 113.25 MB 的 0.3.1）
  - 字节数：113,251,753；SHA256：`d0dd5cc4d43164e0869f5787eb39a1d42afccbc8a91c34abc50ecc191e495c1c`
  - 对照：GitHub Release v0.3.1 官方 CI 包大小 113,251,821，SHA256 `9d7306829fed09518e0acf3f00f085bc6e73d3e3b3c0825b45f6feb5ee9106db`；签名证书 SHA256 两者一致（`be1b4f4dbe4b6f4017d1b10282e121e4e4490ca8615bd2c806e78f36500759df`）。远端 CI 对 `35f42f0` 的 Actions 运行（run 52053670718）结果为 success。

## 一、拉取最新代码与本机构建门禁

### 拉取方式
- 沙箱代理对 git 传输层 `github.com` 的 fetch 持续挂起/502，codeload tarball 不支持断点续传且中途超时。改用 `api.github.com` 的 Git Trees / Git Blobs 接口下载提交 `35f42f0` 全部 67 个 blob 文件，写入工作区时**逐一用 git blob SHA1 核对与远端 tree 完全一致**，并清除了上一版残留文件。首测时的临时诊断日志已在诊断后完整还原（当时 `PoseAnalyzer.kt` 哈希与远端一致）；本报告后续修复见第三节与第五节。

### 构建与静态门禁（本机 Windows，全部通过）
- 构建命令：`gradle --no-daemon -Pandroid.overridePathCheck=true :app:testDebugUnitTest :app:assembleRelease`（Gradle 8.14 + JDK 17，非 wrapper 8.9；显式加了 `-Dhttp/https.proxyHost=127.0.0.1` 等代理参数，否则 Gradle 不读 `HTTPS_PROXY` 环境变量，直连 Maven 会在下载 121 MB OpenCV AAR 时挂死）。
- **单元测试：74/74 通过，0 失败、0 错误、0 跳过**（10 个测试类：FinderUiTest 6、FrameResultTest 5、GuideTest 7、LibraryTest 3、PoseAnalyzerTest 3、PreviewTransformTest 10、ReplayTest 1、SamplingTest 3、StudioTest 21、GithubUpdateCheckerTest 15）。
- `apksigner verify` 通过，证书与旧版一致（保证可覆盖安装）。
- `zipalign -c -P 16 4` 通过。
- `scripts/check-apk.py` 通过：12 个 64 位原生库 16 KiB PT_LOAD 对齐全部 OK，包内 `pose.task` 与源码一致（SHA256 `59929e1d…574a`）。
- ZIP 完整性校验通过；权限白名单精确只有 `CAMERA`、`INTERNET`、`REQUEST_INSTALL_PACKAGES`（`ACCESS_NETWORK_STATE` 已被 manifest 合并规则剔除）。
- 应用名：`application-label:'照着拍'`，`versionCode=4`，`versionName=0.3.1`。

## 二、真机实测通过/验证的项目

> 按仓库约定，只把实际执行过的检查点写为通过，所属 T 编号整行未测完的部分均标「部分」。截图、界面快照与成片保留在本地目录 `device-test-results-v031/`（含手机桌面和环境画面），不入库。

| 关联矩阵 | 检查点 | 结果 | 实测数据与证据 |
|---|---|---|---|
| T33 / FG-701（部分） | 从 0.2.0 覆盖安装到 0.3.1 | 通过 | 手机原已装 0.2.0（versionCode 2）；`adb install -r` 直接覆盖成功（约 6 秒），版本变为 0.3.1（versionCode 4），包名与签名一致 |
| T31 / 旧问题回归 | 桌面名称与图标、顶部标题折行修复 | 通过 | 桌面显示自适应绿色图标和中文名「照着拍」（截图 `v031_40_scene.png`）；主界面顶部为一行 `构图 跟拍 复刻 镜头 更多`，不再出现 0.2.0 的 `FrameGui`+`de` 折行（`v031_01_home.png`） |
| T30（核心项） | 默认 4:3 成片比例、EXIF 与无辅助线（0.2.0 问题回归） | 通过 | 实测 **3072×4096**（宽高比 **0.75**，旧版为 0.597），**EXIF Orientation = 1**（旧版为 0）；照片内无网格、无骨架、无提示文字（缩略图 `v031_4x3_default_…_thumb.jpg`）；同时实测预览画面区域宽高比为 **0.7505**，与 4:3 成片一致 |
| T30（部分） | 16:9 与铺满比例成片 + 重启保留选择 | 通过 | `16:9` 成片 **2304×4096**（0.5625）EXIF=1；`铺满` 成片 **2516×4096** EXIF=1；切换后重启应用，`铺满` 选项仍保持选中（FilterChip 父节点 `checked=true`）；最后已恢复为默认 `4:3` |
| T10（部分） | 构图模式 三分/中心/留白 切换 | 通过 | 三个 FilterChip 的选中状态 `checked` 依次正确切换 |
| T21（部分） | 前后镜头切换、前置镜像与 EXIF、快速往返 | 通过 | `切前置` 后按钮变 `切后置`；前置照片 **1728×2304**，**EXIF Orientation = 2**（前置水平镜像标记被 `normalizeExif` 正确保留在 1–8 合法区间，像素方向正）；连续 5 次「后置↔前置」快速往返切换后正常回到后置预览，无崩溃 |
| T05 / T09（部分） | 内置示例套用与跟拍骨架工具条 | 通过 | 无模板时点「跟拍」自动打开模板库；套用 `示例 · 自然站姿` 后自动进入跟拍模式并绘制绿色骨架叠加；工具条出现 `骨架 / 镜像 / 撤销 / 复位` 与透明度滑块，实时提示如「请露出双肩和髋部」（无人画面提示合理）；点「镜像」后「撤销」变为可用，撤销/复位正常（截图 `v031_11_pose_preset.png`） |
| T31（部分） | 微调模板按钮（右移/缩放）与撤销 | 通过 | 「更多 → 微调模板」点 `右移` 后返回主界面，EditBar 的「撤销」变为可用，点撤销可回退 |
| T08 / T23（部分） | 自定义模板保存、杀进程重载、收藏筛选、删除/清空 | 通过 | 在跟拍套用示例后通过「更多 → 保存模板」保存自定义模板 `TESTSTAND`（站姿），**强制杀进程并重启应用后**，模板库出现 `站姿 · TESTSTAND  套用`；行内点「收藏」后变为「取消收藏」，顶部「收藏」分类筛选能正确过滤出该项；行内「删除」弹二次确认「确认删除」，「清空自定义」+ 确认可清空全部自定义项且不删内置示例（结束后已把测试模板全部清空） |
| T27（部分） | 器材面板与手机视场计算 | 通过 | 「镜头」→「器材与标定」打开「镜头与标定」面板（预置 `哈苏 X2D · 55 mm`）；输入同单位平面宽度 `120` cm、距离 `200` cm 后点「计算手机视场」，得到手机水平视场 **33.40°**，与理论值 `2·atan(120/400) = 33.398°` 精确一致（截图 `v031_p3_gear_after_calc` 前一步同面板） |
| 关于与更新 | 关于弹窗与检查更新（仅检查环节） | 通过 | 标题正确显示 `照着拍 v0.3.1`（不再折行），隐私说明与按钮齐全；点「检查更新」后返回 **`已是最新版本 v0.3.1`**（手机可正常访问 GitHub Releases，v0.3.1 Release 已存在） |
| T06 / T19（部分） | Home 往返与锁屏解锁 | 通过 | Home 切后台再启动 5 次、锁屏（`KEYCODE_SLEEP`）唤醒解锁（`KEYCODE_WAKEUP` + `dismiss-keyguard`）2 次，均恢复相机预览与界面，无崩溃 |
| T28（部分） | 飞行模式离线拍照 | 通过 | 开启飞行模式（状态栏出现飞机图标，`airplane_mode_on=1`）后离线拍照成功，成片 3072×4096、EXIF=1；测试后已自动恢复关闭飞行模式（确认 `airplane_mode_on=0`） |
| T12 / T26（部分） | 复刻模式锁定无人背景、解除锁定与重试兜底 | 通过 | 首测发现锁定后必现暂停实时分析（P0，详见第三节）；修复后真机复测：持续锁定 25 秒背景特征匹配正常且分析不中断、5 次锁定/解锁往返全部成功、锁定中切模式与开关模板库弹窗正常、解锁后拍照写入相册正常（详见第五节） |
| 稳定性 | 全程无崩溃 / ANR 与内存记录 | 通过 | 整个测试过程 `logcat -b crash` 始终为空，主缓冲区无 `ANR in com.frameguide`；进程始终存活；全项测试结束后 `dumpsys meminfo` 总 PSS 约 **193.6 MB**。测试中点「清空记录」性能样本计数从 19 组清零后，因在打开面板的几秒内又继续采样到 3 组（符合每 2 秒采一组的实现） |

## 三、首测发现的关键缺陷（P0：已在本次会话修复并复测通过）

### P0：锁定无人背景必现 `Can't copy a recycled bitmap`，导致实时姿势分析全局暂停

- **首测环境**：基线提交 `35f42f0` 原始代码（versionName 0.3.1，versionCode 4）。
- **真机现象**：进入「复刻」模式（未锁定时一切正常，提示「固定机位，让人物离开画面」），点击「锁定无人背景」后 **2 秒内必现**（连续两轮测试均复现）：
  - 取景画面顶部出现横幅 **`姿势分析暂停，仍可拍照`**，下方出现 **`重试`** 按钮；
  - 「解除锁定」变灰禁用（因 `s.error` 非空）；切换到「镜头」「构图」等其他模式，暂停横幅仍残留，全局分析 FPS 掉到 `0.00`，相机拍照仍正常。
- **根因（临时诊断包加日志抓到的精确堆栈）**：
  ```
  java.lang.IllegalStateException: Can't copy a recycled bitmap
      at android.graphics.Bitmap.checkRecycled(Bitmap.java:415)
      at android.graphics.Bitmap.copy(Bitmap.java:702)
      at com.frameguide.SceneTracker.analyze(Vision.kt:51)
      at com.frameguide.CameraSession$bind$1$1.invoke(CameraSession.kt:119)
      at com.frameguide.PoseAnalyzerKt.detectFrame(PoseAnalyzer.kt:54)
      at com.frameguide.PoseAnalyzer.analyze(PoseAnalyzer.kt:25)
  ```
- **代码链路**：
  1. `detectFrame` 先执行 `read(upright)`（`PoseReader.read` 中 `BitmapImageBuilder(bitmap).build().use { ... }` 关闭 MediaPipe `MPImage` 时会把传入的位图回收，与 `PoseReader.kt` 导入参考图时特意传 `photo.copy(...)` 的原因一致），之后才回调 `onImage(upright, joints)`。
  2. 锁定背景首帧无人时，`SceneTracker.analyze` 执行 `ghost = image.copy(Bitmap.Config.ARGB_8888, false)`（位于 `compare` 的 `try/catch` 之外），对已回收的 `upright` 拷贝抛出 `IllegalStateException`。
  3. 异常冒泡到 `PoseAnalyzer.analyze` 的 `catch (_: Exception)`：置 `failed = true` 并 `analysis.clearAnalyzer()`，导致所有模式的实时分析停摆，且原代码不打任何日志，排障时 logcat 看不到原因。

## 五、P0 修复实现与真机复测结果（2026-12-27 下午）

### 代码改动（与本文档同一提交推送到 main）
- `app/src/main/java/com/frameguide/PoseAnalyzer.kt`：
  - `detectFrame` 把 `upright` 的独立副本 `input` 传给 `readPose(input)`（默认调用 `read`），MediaPipe 回收的是 `input`；`finally` 中仅在 `!input.isRecycled` 时回收副本，`upright` 保持存活供 `onImage` 使用，最终仍由 `detectFrame` 的 `finally` 统一回收。
  - 新增可选参数 `readPose: (Bitmap) -> List<Joint> = { read(it) }`（放在 `onImage` 前，保持原调用方尾随 lambda 写法不变），便于注入模拟回收输入的测试桩。
  - `PoseAnalyzer` 的 `catch (e: Exception)` 增加 `e.printStackTrace()`（输出到 logcat 的 `System.err`，不引入纯 JVM 单测不支持的 `android.util.Log` mock 依赖）。
- `app/src/main/java/com/frameguide/Vision.kt`：`SceneTracker.analyze` 整个方法体包入 `try/catch`，背景首帧 `image.copy` 或后续 `compare` 抛任何 `Exception` 都只打印堆栈并回退到 `fallback()` 提示，不再冒泡中断实时姿势分析。
- 按仓库「开发阶段不改发版标签」约定，保持 `versionName 0.3.1` / `versionCode 4` / `RELEASE_TAG v0.3.1` 不变。

### 构建与静态门禁（修复版）
- 单元测试：**77/77 通过，0 失败、0 错误、0 跳过**（11 个测试类；新增 `DetectFrameTest` 3 项：模拟 MediaPipe 回收输入位图后回调位图仍存活且背景锁定可拷贝、推理抛异常时仍回收位图并透传异常、画面有人物时拒绝锁定提示正确）。
- `apksigner verify`（证书 SHA-256 `be1b4f4d…059df`，与原版一致）、`zipalign -c -P 16 4`、`scripts/check-apk.py`（12 个原生库 16 KiB 对齐、pose.task 哈希一致）全部通过。
- 修复版 release APK 字节数与哈希：SHA-256 `76c7cd08cf10a085796dbe16deee4db16b7d55787d2283c7d8f37cb89f37631e`；在已装旧 0.3.1 的手机上用 `adb install -r` 覆盖安装成功（数据保留）。

### 真机复测（realme RMX3350，修复版安装包）
| 复测项 | 结果 | 实测证据 |
|---|---|---|
| 锁定后 3 秒状态 | 通过 | 按钮变为 `解除锁定` 可用，顶部横幅显示 `背景大致对齐`（真实 ORB 特征匹配成功），无「姿势分析暂停」 |
| 持续锁定 25 秒 | 通过 | 25 秒后仍保持 `解除锁定` 与 `背景大致对齐`，黄色虚线对齐框正常绘制，实时分析未中断 |
| 锁定中切模式（复刻→镜头→复刻） | 通过 | 按 `Studio.select` 设计自动解除锁定，回到 `锁定无人背景`，无暂停横幅 |
| 连续 5 次锁定 / 解除锁定往返 | 通过 | 5/5 轮全部成功切换，锁定与解锁状态下均无暂停横幅 |
| 锁定中打开再关闭「模板库」弹窗 | 通过 | 弹窗正常开合，锁定状态保持（`解除锁定`），无暂停横幅 |
| 解锁后快门拍照 | 通过 | `/sdcard/Pictures/FrameGuide` 新增 1 张正常 JPEG（测试后已清理本次新增照片，原有照片未动） |
| 应用进程日志与进程稳定性 | 通过 | `logcat --pid=<com.frameguide PID>` 中 `System.err` 分析异常、`AndroidRuntime` 崩溃、`Can't copy a recycled bitmap` 均为 **0**，测试前后进程 PID 不变未重启 |

### 测试期间排除的两条非应用异常（如实记录）
- 一条 `FATAL EXCEPTION` 属于系统进程 `com.heytap.cloud`（ColorOS 云服务打不开自身 `h5_offline_record.db`），与 `com.frameguide` 无关。
- 应用进程内两条 `OplusStatistics-- IllegalArgumentException: Unknown URL content://com.oplus.statistics.provider/track_event`，源于 ColorOS 对该进程禁用自家统计 provider（前一行 `Failed to find provider info for com.oplus.statistics.provider`），非业务代码抛出。

### 测试环境收尾状态
- 手机上当前安装的是**包含本 P0 修复**的 0.3.1（versionCode 4）release 包（签名与 Release 自测证书一致）。
- 已切回「构图」模式、后置镜头、4:3 比例，背景处于未锁定状态，自定义模板库为空（`尚未保存自定义模板`）。测试脚本与截图留在本地测试目录，未入库。

## 四、本次未覆盖（如实记为「待测」，未标通过）

- **真人全身参考照导入与分割轮廓**：需使用用户授权的真人照片，本次只用内置手绘示例模板与桌面物品场景；未测原图/轮廓/骨架三层显示、多人提示裁剪、无人透明参考（T03、T04、T22、FG-304 真实误提示率）。
- **3 秒 / 5 秒自动自拍倒数**：需要真人面部、双肩、髋部稳定入镜才能进入倒数，当前镜头前无真人配合，T11/T25 未测。
- **四边标尺物理对齐**：T17（四边放置非隐私标记核验成片四边与预览一致）和 T30 要求的「前后镜头 × 4:3/16:9/铺满 × 横竖方向各拍一遍标尺」只完成了后置竖屏三种比例拍摄与预览宽高比核验，横拍（Activity 固定 portrait 但物理旋转手机）与四边像素级偏差未测。
- **应用内更新「下载 APK → 校验 SHA-256 → 拉起系统安装器 → 覆盖安装」链路**（当前已是最新 0.3.1，检查环节返回已最新），以及错误包名/错误摘要拦截（T33 后半段）未实测。
- **20 分钟连续预览温升/内存长测与 CSV 导出文件内容检查**（T14 长时项、T32 导出 SAF 文件未落盘验证）。
- **相机被其他应用占用恢复（T06 子项）、存储不足写入失败保护（T24）、权限永久拒绝后跳系统设置恢复（T02 子项）、TalkBack / 大字体实机（T16/T31 读屏项）**。
- **Android 10 最低版本设备、其他厂商机型、16 KB 页大小物理设备**（本机为 Android 13 / RMX3350，16 KiB 仅验证了 ELF 加载段静态门禁）。
