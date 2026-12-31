# 当前执行进度

## 0.3.13（16）发布中

基于 0.3.12（ff61261）叠加手势与样式打磨、滤镜扩展与景物建议扩展，从 main 通过 GitHub Actions 云端打包发版。

- [更新说明](releases/v0.3.13.md)。长按缩放条不抬指直接拖动拨盘（withTimeoutOrNull 判定长按，Initial pass 消费事件）；自绘 RoundSlider 连续轨道贯穿拇指；变焦倍率单数字高亮保持正圆；新增玫瑰/沙丘/晨雾 3 款经样张验证的滤镜；景物建议（推荐焦段/构图）扩展到默认拍照模式（Studio.coach，人像与关闭指导除外）。
- 本地全量单测 304 项，302 通过；2 项失败为 PendingPhotos.keep 在 Windows 环境的既有问题。

## 0.3.12（15）发布中

基于 0.3.11（56f7b5d）叠加交互打磨与视频专业选项，从 main 通过 GitHub Actions 云端打包发版。继续使用原有自用证书，差分来源由 scripts/release-deltas.py 自动选择。

- [更新说明](releases/v0.3.12.md)。滑动条按压反馈与触觉、专业刻度盘切换过渡、变焦条展开过渡、专业快门就绪态；录像新增 120fps 与码率三档（标准/高 1.6×/极高 2.4×，按分辨率基准注入目标编码码率）。
- 本地全量单测 304 项，302 通过；2 项失败（DepthTest、VirtualCaptureTest 各 1）均为 PendingPhotos.keep 的 File.renameTo 在 Windows 环境失败的既有环境问题，Linux CI 不受影响。

## 0.3.11（14）发布记录

基于已发布的 4848e80，按用户指示从 main 通过 GitHub Actions 云端打包。以 [Release 及其 SHA256SUMS](https://github.com/GT-l/FrameGuide/releases/tag/v0.3.11) 和 [发布工作流](https://github.com/GT-l/FrameGuide/actions/workflows/android.yml) 为最终状态和文件依据。继续使用原有自用证书。差分来源选中已发布 v0.3.10 和 v0.3.8，完整包始终保留。

- [专业模式调研、截图、性能与限制](PRO_0311.md) · [更新说明](releases/v0.3.11.md)。专业取景直接操作一行参数和单一标尺，固定快门和取景区域，格式与物理镜头单独选择。可变光圈按能力请求，后摄普通 JPEG 可选择模拟景深。
- 提交前云端 cloud-build.sh 用时 7 分 2 秒，51 类 304 项测试无失败、错误或跳过。Lint 0 错误、6 警告。签名、模型、对齐、权限、压缩完整性与版本检查通过。另有 10 项构建与差分脚本测试通过。
- 首轮定位并修复小屏末项截断、从景物切入专业后返回照片仍选中景物、缺少方向标签的 JPEG 被改写。复验原图逐字节不变。取景与快门坐标在 4 种布局中展开标尺前后一致。图像证据来自合成场景与 Robolectric。
- 下一步按 [T103–T106](TEST_MATRIX.md) 复核手机专业参数回报、边缘质量、预览延迟、温升和系统安装。T97–T102 中未实测的相册与长录像等仍需设备验收。

## 0.3.10（13）已发布，以下为当时的候选记录

正式发布于 4848e80，GitHub APK 的 SHA-256 为 bd4cea403bc781ba8badebe7adc26a93672ace1cb7aa6a16713648091830e245。下列内部构建摘要与正式附件不同。

工作分支 work/v0.3.10，基线 a8e2a29。未合并 main，未创建标签或公开发布，旧候选与 v0.3.8 发布包的本地副本摘要均复核通过。

- [整改与复验证据](CANDIDATE_0310.md) · [T97–T102](TEST_MATRIX.md) · [增量更新](DELTA_UPDATES.md)。下一步先按 T98、T99、T101 验收专业模式、底部可达性与实况播放，再做 T97、T100、T102。
- 已接入保守的后摄美食辅助、物理焦距建议、专业相机 CSV、参考线与滤镜快捷操作、失效回看处理、原精度 LUT 后期、实况切段保护、录像轨道偏移检查、断点与空间校验和发布草稿附件验证。
- 最终 cloud-build.sh 离线构建耗时 7 分 11 秒。48 类 297 项 Android JVM 与 Robolectric 测试，失败、错误、跳过均为 0。Lint 0 错误、6 条警告，涉及 Modifier 顺序、备份规则、资源目录、单色图标和两处可分配空间建议。模型、签名、对齐、权限、APK 压缩完整性和版本身份通过。
- Python 27 项通过。GLES 48 组混合参数对照通过，CPU 1200 万像素后期回退主机中位数 1414 ms。合成有声 20 分钟和独立 4K/60 一秒检查通过。实际设备性能、拍摄质量、录音同步、目标相册原生识别、系统安装和 GitHub 草稿发布没有验收。
- 内部签名包 `frameguide-0.3.10-test.apk` 共 131741287 字节，SHA-256 `918bbfa81562c3f6d5cf86b682ab80e1230d180f34c28bc7cf33af38f3fa0ace`。仅供自用测试，不能作为生产签名分发。

## 0.3.9（12）开发候选 · 待真机验证

工作分支 work/v0.3.9，以 a3f450c 为基线。0.3.8 的发布标签仍在 6ed1a5c。后续实况录音、OLive 与取景修正已合入本候选，未覆盖旧版本。
- [验收清单和实况原件对照](CANDIDATE_039.md) · [差分更新验证](DELTA_UPDATES.md) · [设备用例 T90–T96](TEST_MATRIX.md)。
- 相机增加最近媒体回看、独立导入参考照、景物和美食辅助、按镜头能力提供专业参数，后期与 LUT 共用预览和成片表。配方首次读取不锁关闭按钮。
- 离线 cloud-build.sh 耗时 7 分 32 秒，47 类 289 项全部通过。Lint 0 错误、5 警告。签名、对齐、模型、权限、压缩包及版本检查通过。另有 22 项 Python 测试通过。两次完整回归中发现录音权限检查、配方加载及调色异步等待问题，修复后重新执行全量门禁。
- 内部签名包 `frameguide-0.3.9-test.apk` 共 126255869 字节，SHA-256 `7522c0faa14f0e77184f2844ab0a11cec207c5a0c38e7ae6cd5e7dcae6574f65`。基于 0.3.8 发布原件的本地验证补丁为 3487838 字节，Kotlin 重构逐字节相同。未发布新标签或替换 GitHub Release。
- 下一步先在 realme 后摄依次核对刚开启、已就绪、分段轮换三种状态的 MP.jpg，撤销麦克风后再拍。接着核对横屏大字最后一行、专业参数实测与 EXIF、4K/60 实际轨道、连续有声录像 20 分钟及更新覆盖安装。以上没有真机结论。

## 0.3.8（11）已发布，以下为当时的候选记录

本地工作分支 work/v0.3.8。独立测试包 `frameguide-0.3.8-test.apk`，126100781 字节，SHA-256 `8e110276e53bf2dd749c30d5666deb3c58228b1b39c72c68ef07dd48500645c1`。未公开发布。0.3.7 远程候选分支 candidate/v0.3.7，提交 9c667205918e7a0a4207b9589022537f6226f523，原包校验保持一致。

- [阶段清单、基准与真机步骤](CANDIDATE_038.md)。冷启动不再等待色彩库，专业相机移到更多。回看仅打开当前页最近成功保存的照片或视频，未扩大媒体权限。无姿势需求时减少分析，CPU 调色精确缓存可自动旁路。
- 云工作区离线 cloud-build.sh 通过，耗时 8 分 5 秒。44 类 275 项全部通过，无失败和跳过。Lint 0 错误、4 警告（ModifierParameter、DataExtractionRules、ObsoleteSdkInt、MonochromeLauncherIcon）。通过内部签名、对齐、权限、模型摘要、24 个原生库和 ZIP 检查。FFmpeg 6 项、性能报表 5 项、设备采样解析 2 项及桌面 GL 测试通过。
- 仍待实机。优先 T51、T79、T83–T89，另测首次快门与连续拍摄时延、4K/60 实际轨道、20 分钟有声录像、调色峰值及热降频。0.3.8 版本代码高于 0.3.7，先做旧版对照再升级，不要为降级卸载应用。


## 0.3.7（10）实况与取景候选，待真机验证

内部签名测试包 `frameguide-0.3.7-test.apk`，126081021 字节，SHA-256 `9c2c7a03121edff3269810cf58e60d27e218236b675e3f87de6a86d5edc77ca8`。云工作区离线 cloud-build.sh 通过，269 项测试全部通过，Lint 0 错误、4 警告。签名、对齐、权限、模型、原生库及 ZIP 校验通过。未发布。

本轮配对样片只记录结构，不入库。系统 JPEG 包含 GainMap 及 2,834,472 字节 MP4，另有 435 字节尾部。解码得到 HEVC 27 帧和 AAC 21 帧。Google 和 OpCamera 的 XMP 封面时间与 lpex.coverFramePts 均为 811096 微秒。照着拍样片为 4,992,700 字节的普通 JPEG，结束标记后无数据，无实况 XMP。仅由该文件不能区分未领取预录段、录制失败、封装回退或未启用实况。

- 预录切段时保留最近结束的有效未领取段，最长 750 毫秒。新段有进度后清理旧段，切后台清空未领取历史。首帧前可先拍照，等待录制结果，停止过程中允许领取。失败重试一次，缺少有效视频仍保存静态照片。切段采用旧片段时可能只包含快门前的画面。
- OLive v2 新写入的 lpex 使用快门微秒值，和两组 XMP 对齐。沿用 Google 标准回退，不合成厂商尾部、音轨或 GainMap。60 帧 H.264 合成样片经 check-motion.py 检查，封装前后逐帧解码摘要相同。
- 下一步在 GT5 Pro 开启实况，选择仅原图、自动格式。分别在刚开启、预录稳定、约 3 秒切段、切后台恢复后拍摄。记录提示、文件后缀和 FrameGuideLive 日志。先检查 MP.jpg 有无可解码视频，再检查原厂相册标记、播放、封面时刻及方向。若仅生成 _original.jpg，优先查预录和保存回退。另测 Google 标准作对照。
- 首页默认照片。自动指导只在画幅内检测到持续稳定且较大的人物时给人像建议。人物消失即撤回，景物或不确定时保留手动拍摄。更多中可选择自动、人像、景物或关闭指导。详见 UI_REDESIGN.md。


## 多品牌实况格式候选 · 历史断点

历史测试包 `/workspace/FrameGuide-MotionProfiles/frameguide-0.3.6-profiles.apk`，版本 0.3.6（9），SHA-256 `f964bc0e8167775fcaddce36d49ad2e4969bfff2da633ab0cf5960be9a5075e8`。沿用内部签名，未提交或发版。旧候选包没有格式选择，请按摘要区分。

- 相机 → 开启实况照片 → 实况格式。自动仅匹配 BRAND 或 MANUFACTURER 为 OPPO、realme、OnePlus 的设备，忽略大小写与首尾空白。其他品牌使用 Google 标准。手动选择优先，存入本机偏好，快门领取预录段时锁定，不联动独立 MP4。
- MotionProfile 负责可选增强，GoogleMotion 保持标准写入，OplusMotion 提供配套 XMP 属性和等长 MP4 前缀。准备失败或 XMP 超限时同时放弃两者。未来新增厂商策略需提供真实样本与结构测试。
- 定向 35 项全部通过（含界面切换与持久化），Lint 0 错误、4 警告。两种策略处理同一 60 帧合成视频，通过 check-motion.py 及逐帧摘要比对。标准模式视频逐字节不变。assembleRelease、签名、ZIP、权限和原生库校验通过。未跑全量套件。
- 待测：在同一设备下切换标准和兼容格式拍摄新实况，分别确认 MP.jpg 的原厂识别和播放。GT5 Pro 仅有原件结构证据，OPPO、realme、OnePlus 未逐机型验证。Google 标准不保证所有厂商相册支持。

## realme GT5 Pro 实况兼容候选 · 历史断点

以 8419008 及发布后工作区为基础，版本仍为 0.3.6（9）。候选文件 `/workspace/FrameGuide-OLive/frameguide-0.3.6-olive-test.apk`，SHA-256 `ec30d624e3f69fd88819f18fdcbb57fb8763425fb7e346a4890f84de537531d3`。同一内部证书，仅供本机覆盖测试，不推送更新。未提交或发布。

证据来自 Windows 本机对两张原件的脱敏字节分析。此处没有读取或保存用户原件。所有偏移均从零计，结束位置不含末字节之后的内容。

|样本|主图 EOI 后|附图长度|MP4 起点|MP4 箱长度|独立尾部|Google 视频项长度|
|---|---:|---:|---:|---:|---:|---:|
|原厂|4028424|295892|4324316|8148000|435|8148435|
|照着拍|4499461|0|4499461|4532156|0|4532156|

原厂含 Oplus XMP 和 moov 直接子箱 lpex，原版照着拍仅含 Google / MicroVideo。原厂 hvc1 + mp4a，应用 avc1 无声。两者 mdat 均位于 MP4 内 3216，首视频 chunk 均为 3232。未证明这些差异中哪一项决定识别。

- 只对 realme 或 OPPO 生成实况原图时尝试 OLive v2。保留 Google 字段，OCamera 使用样本的命名空间、版本和格式所有者常量，VideoLength 为实际视频长度。没有制造 GainMap、水印、设备参数、尾部、音轨或变更编码。
- 使用实际估计快门微秒值同时写入两组 XMP。lpex 使用观测到的 coverFramePts=-1 哨兵，videoOrientation 根据 tkhd 矩阵转换为顺时针角度。非零值和厂商字段解释待实测。只扩展内嵌视频，独立短片不变。
- 0° 合成样例中 moov 从 1286 增至 1457，free 从 1906 缩至 1735。mdat、stco/co64 及视频总长度保持不变。验证所有轨道的 chunk 位置。预留不足、结构不符、时间或矩阵不确定时回退 Google 封装，现有匹配扩展不会重复写入。
- 定向运行 MotionPhotoTest、LiveBufferFailureTest、MediaRecoveryTest、ReviewRegressionTest，32 项全通过。Lint 0 错误 4 警告，assembleRelease、内部签名、对齐、权限、模型、原生库和 ZIP 校验通过。未跑整套测试。用合成 H.264 无声视频走 MotionPhoto.build 和 scripts/check-motion.py，60 帧解码摘要相同。另用带 AAC 静音轨及旋转矩阵的合成视频验证数据与解码摘要，使用 FFmpeg 单独核对，标准检查脚本会拒绝音轨。
- T79 待复验。覆盖安装后新拍，关闭 HDR、滤镜和独立短片，选择仅原图，等待实况预录中，竖横各拍一张，原厂相册核对 MP.jpg 的实况标志和播放，记录实际主图时刻与方向。若失败，先查候选原件是否含 OCamera 与 lpex，再区分触发回退及相册兼容性。旧照片不自动重写。

## v0.3.6 发布后反馈 · 历史断点

- 用户反馈「恢复默认画幅」「关于与更新」在底部裁切。增加弹窗底部保护空间及滚动尾距。360×792dp 仿真验证两个末项滚动后完整可见、底部间距至少 40dp，点击结果正确。真机系统栏、手势及窗口尺寸待确认。
- 用户反馈原厂相册无法识别实况。双输出时静态成片先入库、实况原件后入库，提示 MP.jpg、无有效预录和封装失败。尚未变更厂商封装。仅收到聊天静态预览，需原厂实况与照着拍同次拍摄全部文件的未转码 ZIP，核对 XMP、JPEG 尾、视频轨道、厂商标记及 T79 原厂播放。
- 定向回归 25/25 通过，未做整包与真机验证，未发布。已发布版本仍为 8419008。


## v0.3.6 · 内测发布（版本代码 9）

本地完整门禁通过，255 项测试零失败、零跳过，Lint 0 错误、4 警告。已核对自测签名、模型、原生库、权限、对齐和版本递增。

在已发布的 v0.3.5 主线之上整合 UI 与整改工作区。下方两个 v0.3.5 工作区记录属于历史开发版本。安装包与摘要以 [GitHub Release](https://github.com/GT-l/FrameGuide/releases/tag/v0.3.6) 为准。详见 [版本说明](releases/v0.3.6.md)。本版本仍需设备复测，不沿用旧版真机结果。

## UI 改造 · v0.3.5 工作区

已在整改候选基础上改造共享面板、模板与配方、镜头标定、色彩、取景录像和设置。详见 [界面改造清单与复测步骤](UI_REDESIGN.md)。下方整改候选的摘要仅适用于这一轮改动前的包，已在本机 `/workspace/scratch/fg/pre-ui035.apk` 留存。版本未递增，无暂存、提交或发布。

完整门禁通过。40 个测试类，247 项通过，零失败、零跳过。Lint 0 错误、4 警告。内部签名、权限、模型、原生库、对齐和 v0.3.5 版本校验通过。UI 工作区 APK SHA-256 为 `8b4680db70bfdd72a39d83b72d70b08ab71e364f9efc7dfa58891768b98331a2`。完整门禁日志位于 `/workspace/scratch/fg/ui-gate035.log`。当前保留本地 UI 改动，未验证实体手机或折叠屏铰链。下一步核对 T78、T85、T88、T89。

## 本地整改断点 · v0.3.5 内测候选（版本代码 8）

- 工作区为 `fix/review-034`，基线 `d90b02a`。全部变更含新增文件保留在本地，未暂存、未提交、未推送、未发版。下文旧版本的自测结论仅供历史对照。
- [整改报告](REMEDIATION.md) 汇总 FG-01 至 FG-21、[Issue #1](https://github.com/GT-l/FrameGuide/issues/1) 的 T51 标定复测和 [Issue #2](https://github.com/GT-l/FrameGuide/issues/2) 的 P0、P1 与 P2 分组。两个 Issue 均保留开放状态。
- 重点修复仅成片失败时公开原图、实况乱序及低内存、横屏倒数被遮挡、读屏原色对比无法退出、镜头标定串用和录制过程中色彩变化。兼容 MP4 改为主动开启。新增待恢复照片，仅在本机保留静态原件和快门时参数，24 小时后过期。
- 复测发现连续运行配方与标定测试会跨 Robolectric 应用复用旧 Room 连接。已在测试结束时关闭并重置连接。定向重测配方、标定、横屏与无障碍、媒体恢复和面板共 19 项，0 失败、0 跳过。构建脚本和长测规则各 5 项、Mesa 软件 GL 检查通过。
- 首轮集中验证 244 项中 243 项通过。Robolectric 4.14 的默认区域解码器返回空白位图，令红蓝色块断言失败。该用例改为在测试中完整解码小 JPEG，再按生产代码给出的区域取像素，保留全部颜色和尺寸断言。单例复测通过，未修改生产解码路径。
- 最终完成 Compose Lint 修复、取景测试分组和模板按钮启用同步。完整串行运行 `bash scripts/cloud-build.sh --offline --max-workers=1` 与 `python3 scripts/check-release.py v0.3.5` 通过。40 类 244 项全部通过，零跳过，Lint 0 错误 4 警告。内部签名、权限、模型、原生库、对齐及版本检查通过。摘要见整改报告。当前断点为真机验收。
- 下一步依 [测试矩阵](TEST_MATRIX.md) 做 T83、T84、T88、T89，随后原机 T51、T71–T74、T78–T82、T85–T87。缺少实体手机和本版原始媒体，4K/60、相册实况识别、20 分钟有声录像、热状态和峰值内存均未通过真机验收。生产签名、R8 精简、旧版降级和设备兼容保留限制。后续 UI 工作见顶部最新记录。

## v0.3.5 发版准备（2026-12-30）

- 版本：`versionName` 0.3.5、`versionCode` 8，工作流 `RELEASE_TAG=v0.3.5`，新建 `docs/releases/v0.3.5.md`；`RELEASE_NOTES.md`、`CLOUD.md` 同步更新。基于 v0.3.4（基线 `84825478`，Release 资产 SHA-256 `4e0fe712…4b63c`）修复 P0-1 横屏托盘裁切、P0-2 TalkBack 按住对比卡死，以及 P1-7/P1-8/P1-9 稳定性问题。
- **已发布**：提交 `8b41302e`，CI run [52703699021](https://github.com/GT-l/FrameGuide/actions/runs/52703699021) success，Release [v0.3.5](https://github.com/GT-l/FrameGuide/releases/tag/v0.3.5) 三资产齐全；官方 APK 125,929,549 B，SHA-256 `c758a7370d1162e13d8e48557a6824a55e240e4015d904ecb85dfa949904c19e`（与同源码本地离线构建 `dbb4482ee974472ce5261b527288d02ab738d043984dd9ba81543123c3a3155c` 因构建环境不同存在二进制差异，以发布页 SHA256SUMS 为准）。
- 发布说明已包含公开自测签名禁止上架、Room v2 不可降级与勿卸载、四项权限用途、本机处理不上传与离线手脸导入推理、模型许可归属与真机待验。上架前阻塞项（正式 keystore、隐私政策与 Play 数据安全表单等）留作团队内部待办。
- 门禁与真机：33 套件 / 211 项单测 0 失败 0 跳过；apksigner / zipalign 16 KiB / check-apk.py（3 模型 + 12 库 16 KiB ELF）/ unzip -tq / 四项权限白名单全通过。真机 RMX3350 关键回归 34 PASS / 2 PART / 0 FAIL，0 FATAL / 0 ANR；现场已恢复基线。遗留人工：真人 TalkBack 双击播报、原厂相册实况识别、输入法与 160% 字号横屏托盘。

## v0.3.4 发版候选（2026-12-29）

- 发版版本名称 0.3.4、versionCode 7，工作流 RELEASE_TAG 与 docs/releases/v0.3.4.md 配套。基于 v0.3.3 main 02150c8 的五项体验整改；已独立验证的开发包沿用版本号 0.3.3，详细记录见下。正式 APK 由本次 GitHub Actions 重新构建与校验，哈希以新 Release 的 SHA256SUMS 为准。
- 不覆盖历史 v0.3.3 Release；原厂相册是否直接识别实况、真实手机 FPS/长时热状态及手脸几何准确性仍须实机核验。

## 续接入口 · 2026-12-29 v0.3.3 真机反馈整改

- **基线**：main 02150c8414c3396f1ae68b770502a17f21409b1b。此节记录整改时独立验证的 0.3.3（versionCode 6）开发包，未覆盖原发布包。
- **底部弹窗**：根据实际可用窗口空间、系统栏及输入法约束高度；标题固定、正文滚动，紧凑布局保留关闭和最后一项操作。取景托盘先给模式行留空间。横屏、160% 字体、超短视口、末尾组件完整显示/点击三项仿真通过。真机输入法和手势导航遮挡仍待复验。
- **实况照片**：重写标准 JPEG APP1 XMP 的插入及合并，保留原 JFIF/EXIF/ICC 和其他 XMP，不重复生成元数据；MVIMG_ 前缀及 MP.jpg 后缀、主图边界、MP4 完整性和时间戳检查。有效实况额外保存相同时间标识的标准 MP4 作为不识别标准实况的相册播放保底。厂商相册的原生实况分类不能由软件解码推断，仍须用原厂相机未转码样片比对及实机检查。修复 CameraX RAW+JPEG 完成回调遗漏其中一张文件。
- **滤镜**：88×88 提升至 192×192，共享 GPU 原色采样、异步 PBO 读回与无等待 fence，限制一帧待处理；原色 GPU 直通、精确颜色缓存和两路着色并发、复用 LUT 上传缓冲，以负载自适应 67–250ms 采样（目标约 4–15Hz，非真机 FPS）。失败时优先降级小窗，主取景仍可用。退出关闭采样并使旧结果失效。
- **照片提取 LUT**：从系统多选照片（1–12 张）逐张有界解码、等权聚合 SDR 颜色统计，自动命名或自定义命名并防重名，生成 17 阶 .cube 入库应用，保留原 .cube 导入和现场参考配色。该方法只近似整体风格，不反推原摄影师精确 LUT。原图不保存、不上传。
- **参考复刻**：增加官方 MediaPipe Hand/Face Landmarker 离线模型（模型 SHA-256/许可证见 NOTICE 和 REFERENCE_DETAILS.md），仅导入照片时推理，关联可见手腕/鼻尖，手部 21 点、面部 478 点及选定五官路径/物理口形动作提示；全身小手局部重试、低置信度回退、不虚构遮挡部位。轮廓和骨架图层均显示细节，模板可持久化并读取旧模板。旧版程序可能无法读取新细节字段，不建议降级。
- **验证**：JDK 17、Gradle 8.9、SDK 35。首次全量 203 项中 1 项照片文件 URI 测试失败，补齐直读及流式有界解码回退后执行 bash scripts/cloud-build.sh --offline，31 套件 **203 项通过，0 失败、0 错误、0 跳过**。Release、签名、12 个原生库 16 KiB 对齐、ZIP、3 个模型和四项权限白名单全部通过。APK SHA-256：cf1746b8699c1f74bca01e7a543364dcbc2eea99d57368dddc5079060b9db40f。
- **独立验证**：6 项视频、4 项性能测试和 Mesa 真实 GLES 着色/PBO 读回通过；调用编译后的 MotionPhoto 实现将合成 JPEG 和 640×480 H.264 MP4 封装，JPEG 和 MP4 全部实际解码（60 帧、30fps、2 秒、主图 900000 µs）。Linux MediaPipe 0.10.32 对公开测试样片实际输出 1 手×21 点、1 脸×478 点及 52 项 blendshapes；全身照腕部 ROI 重试成功发现双手。详见 REFERENCE_DETAILS.md。
- **真机待验**：T78–T82（弹窗、厂商相册、滤镜真实帧率、相册选图/色彩效果、手脸精度与导入时间）及之前 T71–T77，未连接 Android 真机。请核对实际包摘要和机型，不能将仿真、Linux 模型推理或软件解码标为实机通过。

## 发版记录 · v0.3.3（2026-12-29）

- **版本与标签**：`versionName` 0.3.3、`versionCode` 6，标签 `v0.3.3`，工作流 `RELEASE_TAG` 与发布说明 `docs/releases/v0.3.3.md` 同步更新。基线为 `19cbfb11`（整合 `38020b8` 的拍照规格设置及实况预录、录像核验、实时滤镜小窗、黄金分割与动作模板库）。
- **构建与发布**：由 GitHub Actions `android.yml` 在 `main` 上执行 `scripts/cloud-build.sh`，通过后自动创建 `v0.3.3` Release 并上传 `frameguide-release.apk`、`icon.png` 与 `SHA256SUMS`。权限白名单由三项扩为四项（新增 `RECORD_AUDIO`）。
- **真机范围**：按 [T71–T77](TEST_MATRIX.md) 验收实况播放与抢拍、4K/60fps、20 分钟有声录像、各物理镜头与 RAW/HDR、大图调色内存、滤镜小窗与构图，并回归 T69–T70 变焦与相册；以实际包 SHA-256 与机型实测为准。

## 续接入口 · 2026-12-29 拍摄联调

基于 `38020b8` 开发。最新代码与旧版 v0.3.2 发布附件有差异，版本代码仍为 5，未更新标签。操作、来源及文件检查见 [CAPTURE.md](CAPTURE.md)。

- 已完成实况前台无声预录、时钟估计与双回调结算、静态保底、IO 入库。轮换和首次启动期间按快门会保存静态照片。修复镜头回退时仍用原选择器、RAW 发布失败残留和实况仅原图产生额外成片的问题。
- 录像保留经授权的声音设置，支持录制期间保持亮屏、捏合变焦、音频异常提示。目标与上次文件规格分开显示，未知帧率不代填。麦克风列入 CI 必需权限。
- 新增拍照和录像的实时小窗，12 款内置 LUT、12 个可收藏的动作模板和黄金分割构图，兼容原配方。大图走 CPU 条带调色，增加调色耗时和采样峰值 PSS 导出。
- 首次扩充滤镜后，界面测试按文字滚动查找黑白滤镜时循环。已改为按预设顺序定位后按名称点击，保留功能断言。最终在云工作区运行 JDK 17、Gradle 8.9 和 `bash scripts/cloud-build.sh --offline clean`，27 套件 184 项全部通过，无跳过。Release、签名、模型、ZIP、12 个 64 位原生库对齐和四项权限检查通过。自测包 SHA-256 为 `669cd659d88f07cac3874de37e142f8712f3e4ebde7241374493225ea875046d`。独立 GitHub Actions 构建请按对应提交核对结果和摘要。
- 合成验证通过视频 6 项、性能 4 项及 Mesa GLES 三档混合。直接调用编译后的 MotionPhoto.build 封装合成画面，check-motion.py 解码 1280×720、30fps、2 秒、60 帧无声片段，主图时间戳 900000 微秒。4032×3024 可写图片 CPU 原地调色用时 892 ms，测试 JVM 进程 RSS 从 512580 KiB 到采样峰值 513452 KiB，仅计已解码图片的调色阶段。
- **未完成真机验收**。本轮云端未连接手机。下一步在 RMX3888、RMX3350 先测 [T71–T77](TEST_MATRIX.md) 实况播放与抢拍、4K/60fps、20 分钟有声录像、各物理镜头与 RAW/HDR、大图调色内存、滤镜与构图，再回归 T69–T70 变焦和相册。记录具体包摘要、机型、Android 版本、实际文件读数、声音及异常，避免沿用旧版成绩。

## 发版记录 · v0.3.2（2026-12-28）

- **版本与标签**：`versionName` 0.3.2、`versionCode` 5，标签 `v0.3.2`，工作流 `RELEASE_TAG` 与发布说明 `docs/releases/v0.3.2.md` 同步更新。基线为 `702c4f97`（含参考配色、静音录像、离线 LUT、画幅裁切、摄影配方、CameraX 变焦与 T51 标定代码修复）。`702c4f97` 首次云端运行 `FinderUiTest` 出现 3 项时序性失败，重跑失败任务（run 52191702225 attempt 2）已通过。
- **构建与发布**：由 GitHub Actions `android.yml` 在 `main` 上执行 `scripts/cloud-build.sh`（单测、`assembleRelease`、模型、签名、ZIP/ELF 16 KB 对齐与三项权限门禁），通过后自动创建 `v0.3.2` Release 并上传 `frameguide-release.apk`、`icon.png` 与 `SHA256SUMS`。APK 哈希以 Release 的 `SHA256SUMS` 为准，旧 `v0.3.1` 附件保持不变。
- **真机范围**：T51 标定修复（Issue #1）已合入代码，同机复测未完成；变焦 T64–T70、新系统照片选择器 T70、长时温升与 160% 大字号等仍按矩阵标注待测。历史报告中的失败与版本号保留原记录。

## 续接入口 · 切档稳定性及相册选图（2026-12-28）

- **真机反馈**　RMX3350（Android 13）运行 `13d8cbf`，拍照页在前台且已授权相机。USB 摘要未识别倍率控件，切换和恢复均跳过。操作者反馈手动变焦时取景抽动，图片按钮打开下载目录。此摘要未包含视频或镜头切换数据。
- **定位与修复**　旧实现的中间倍率读数增加一行。Robolectric API 35、125% 字号下，从 1× 到 1.4×，预览底边由 389 px 移至 379 px，宽度从 380 px 缩至约 373 px。固定倍率条、按钮与读数占位后，0.6× 到 5× 取样时取景边界及 2× 按钮位置不变。快捷切档改为按跨度缓入缓出、重复请求去重并精确停在目标值。为倍率控件添加可供 UIAutomator 识别的标识。
- **照片入口**　参考照和配色改用系统单图选择器。缺少照片选择器的旧设备优先使用图库，保留文档兜底。未新增权限。
- **验证**　9 项针对性测试通过。JDK 17 执行 `bash scripts/cloud-build.sh --offline clean`，22 套件共 158 项通过，失败、错误及跳过均为 0。Release 签名、模型、ZIP 和 ELF 对齐、权限检查通过。工作区 APK SHA-256 为 `70f426671a5618f200928793eef3497d849f961096eb7bf25ed5c1a07c721705`。沿用 0.3.1（4）自测签名。
- **独立构建复查**　GitHub Actions 首次运行 [52190558129](https://github.com/GT-l/FrameGuide/actions/runs/52190558129) 在新用例启动 MainActivity 的初始组合阶段抛出空指针，随后 3 项等待空闲超时。6 项单控件用例改用独立 ComponentActivity，不再先建完整相机界面再替换。保留所有断言，集成用例仍由 MainActivity 启动。调整后单独跑通 28 项界面测试，再执行 `bash scripts/cloud-build.sh --offline clean`，22 套件 158 项通过，0 失败、错误或跳过，签名、模型、ZIP、ELF 与权限验证通过。USB 复测包仍对应应用提交 `2c93254`，测试隔离改动未涉及应用代码。

**下次继续**　用新构建在同机执行 [T69、T70](TEST_MATRIX.md)，复核手动变焦、倍率读回、系统相册入口及选图取消。当前只复现并修复了应用层布局抖动，设备实际切镜、预览帧和厂商相册行为仍待核验。T64–T68、T51、T45 真机回归仍保留。

## 续接入口 · D2 相机变焦（2026-12-28）

- **当前实现**　基于 `5e5a639`，拍照、LUT 预览和静音录像接入 CameraX 的倍率控制。可用档位按当前相机范围显示，支持双指、点按平滑切档、长按拨盘、触感和等效焦距估算。前后摄在本次运行中独立记忆倍率。配方保存倍率，旧配方默认 1×。 [操作示意](UI_FLOWS.md) · [技术方案](FRAMING_AND_COLOR.md)
- **交互边界**　变焦取消自动自拍、背景锁定与旧就绪提示。跟拍时单指移动参考图，双指调整镜头。进入微调后双指缩放模板。镜头标定使用 1× 和默认 4:3，变焦仅换算当前视场。
- **自动检查**　独立测试副本使用 0.6–10× 模拟相机，Robolectric API 35 渲染拍照、跟拍、拨盘与录像控件。自动测试覆盖范围、会话交接、延迟和失败回调、模板手势、配方兼容、标定换算。性能和视频脚本各 4 项通过，Mesa llvmpipe 的 LUT 编译、链接及三档混合检查通过。
- **构建**　首次全量测试的摄影配方界面用例等待超时。测试改为等待保存按钮启用并按名称核对已保存条目，限定倍率断言范围以排除内置示例。26 项界面测试单独通过。随后 JDK 17 执行 `bash scripts/cloud-build.sh --offline clean`，22 套件共 155 项通过，失败、错误、跳过均为 0。Release、签名、ZIP 和 ELF 对齐、模型、权限检查通过。工作区 APK SHA-256 为 `6e00ced050db6fa45505d6169d9aada9de9e78fb5c43422149851e22675bd9e4`。沿用 0.3.1（4）公开自测签名，原发布标签保持不变。

**下次继续**　按 [T64–T68](TEST_MATRIX.md) 在 RMX3888、RMX3350 分别记录前后摄开放的倍率范围和保存结果，复查 T51 标定、T54 视频、T59 画面边界和 T45 长时表现。当前未连接手机，尚未验证相机硬件、物理镜头切换、实拍画质、触感、录制中连续变焦或实际帧率。示例图的 0.6× 和 5× 不代表特定设备支持光学切换。

## 续接入口 · T51 标定修复与 T45 性能诊断（2026-12-28）

以 `89574ef` 的 [RMX3350 真机报告](TEST_REPORT_2026-12-28_b3008a5.md) 为依据。[Issue #1](https://github.com/GT-l/FrameGuide/issues/1) 已有代码修复，待同机复测。历史报告保留原结果。

- **T51**　前后摄分别保存 4:3 基准水平视场和标定方向。切换比例、器材、配方和横竖屏时保留原读数。以取景和裁切宽度换算有效视场，详见 [成像与画幅说明](FRAMING_AND_COLOR.md)。升级时从同镜头旧键选取最接近默认比例的有效角度，不使用空值、非有限值或越界值。旧格式无法精确恢复测量方向，特别是非标准比例，需要对照标尺核验。清空标定不会写入字符串 `null` 或再次导入旧记录。
- **T45**　旧版无按人脸或人数降频的策略。应用根据处理时长和热状态调整采样，不能从无人桌面 7.28 FPS 推断瓶颈。普通 ARGB 取景少一次位图复制，背景锁定和参考配色仍用独立推理输入。新增 CSV 分解指标与向后兼容的汇总工具。未改动热保护、最新帧策略和超时门限，未宣称达到 10 FPS。
- **回归**　针对标定的 6 项测试通过。全套首次执行出现一次 Compose 初始化空指针及后续界面等待超时，补充 Activity 启动、替换及退出时的空闲同步，保留原断言。随后全量测试和独立干净构建均通过，仍需关注测试时序稳定性。
- **仿真**　`VirtualCaptureTest` 使用合成关键点和 JPEG，覆盖 80 轮抖动与中断、8 组自拍中断、5 档全图 LUT、72 组方向与裁切。裁切验证坐标、尺寸、EXIF 与原文件，区域解码的颜色和实际相册发布仍需设备。Robolectric API 35 不经过相机 HAL 和真实 MediaPipe 检测。
- **云端验证**　JDK 17 执行 `bash scripts/cloud-build.sh --offline clean`，21 套件 148 项通过，失败、错误、跳过均为 0。Release、签名、ZIP 和 ELF 对齐、模型与权限门禁通过。性能脚本 4 项、视频脚本 4 项、Mesa llvmpipe 着色器混合检查通过。工作区自测 APK SHA-256 为 `3cbf262ed23680b9a763e3d5da6d619ac280265d07d000dc7d385cc4cc72b477`，沿用 0.3.1（4）公开自测签名，原发布标签不变。

**下次继续**　按 [T51 复测和 T45 长时记录步骤](TEST_MATRIX.md) 在 RMX3350 上覆盖安装，验证 65° → 电影宽幅 → 前置 58° → 后置 65°、转屏、清空和重启。分别对比无人和单人分析耗时，验证 T43 背景锁定、T52 参考配色及 20 分钟表现。RMX3888 的 USB 授权检查不计作 RMX3350 的复测。

## 2026-12-28 · 真机测试（`b3008a5` 新版取景器 / 参考配色 / 静音录像）

- 在 realme RMX3350（Android 13）上以同签名 `adb install -r` 覆盖安装 `b3008a52` 完成真机实测，FrameGuide 全程 0 FATAL / 0 ANR，详细报告见 [b3008a5 真机测试与问题报告](TEST_REPORT_2026-12-28_b3008a5.md)。
- **确认 1 项应用问题（T51）**：手机镜头水平视场标定 key 含画幅裁切宽高比 `s.aspect`（`MainActivity.kt` `calibrationKey`），切换画幅或套用「电影宽幅」配方后标定读数变空，需解耦（已建 GitHub Issue 跟踪）。
- 参考配色（默认 75%、17 阶「参考配色」入库、取消清空、偏移裁切与已有 LUT 下匹配、重启复用与随配方恢复）、静音录像（无音轨 720×1280、标签切原色/恢复、BACK 先停录、Home 后台停录、转屏结束本段）、LUT 元数据/收藏/重启/副本独立、按住对比、工具互斥、T43 压力与复刻锁定稳定性均真机通过。上一节的 T51 标定问题在 `b3008a52` 仍存在。
- 未覆盖：shell 无 `WRITE_SETTINGS` 故字号 160% 与动画缩放未改；shell 无 `REVOKE_RUNTIME_PERMISSIONS` 且设置页自动化未完成拒绝点击，新界面拒绝权限分支建议手测；真人姿态自动自拍、20 分钟长测与故障注入未做。

## 续接入口 · D1 取景界面与操作流程（2026-12-27）

**当前节点**　基于 `08a77f2` 完成主分支界面改版。[流程审查和界面对照说明](UI_FLOWS.md) · [八屏总览](brand/finder.png) · [验收矩阵](TEST_MATRIX.md)。旧章节的入口描述仅对应历史版本。

- **拍摄**　底部模式栏直接切换复刻、跟拍、构图、镜头和视频。顶部为自拍、当前画幅、色彩、摄影配方、更多。横屏分列两侧。手动拍摄保留白色快门，稳定后在提示和快门上同时显示薄荷绿对勾。
- **减少步骤**　图片按钮直接打开系统选择器。首次跟拍直接选模板。微调在取景页完成。画幅和保存共用一个详细面板。器材、标定、景深与曝光切换时保留输入。诊断和更新独立于拍摄操作。
- **动效与布局**　CameraDesign.kt、FinderControls.kt 统一图标、颜色、快门反馈、模式切换、工具过渡和取景布局。Panels.kt 支持底部面板和下拉关闭。工具改变高度时仅缩放显示图层，拍照坐标不随动画重算。
- **版本**　本轮沿用开发构建 0.3.1（4）与公开自测签名，未修改正式标签及原下载附件。沿用 Room v2，旧版本无法读取升级后的模板库，不建议装回旧包或卸载清数据。

### 本轮验证

- JDK 17、Android SDK 35，使用 `bash scripts/cloud-build.sh --offline clean`（Gradle JVM 堆上限 3 GiB）。19 个测试套件共 136 项，其中 FinderUiTest 23 项，失败、错误、跳过均为 0。Release 组装、签名校验、ZIP、12 个原生库的 16 KiB ELF 对齐、模型及三项权限检查通过。
- 首次 [GitHub Actions](https://github.com/GT-l/FrameGuide/actions/runs/52113122604) 在删除模板后修复配方的测试中出现 LazyColumn 测量越界。当时配方库正在从 5 项变为 6 项。修复后等首次读取结束再显示列表，读取失败可重试，配方和模板的列表项均在组合时确定。新增已存配方连续打开四次的回归测试，保留原修复流程的所有断言。
- 修复后重新运行 `bash scripts/cloud-build.sh --offline`，19 个套件共 137 项通过，其中 FinderUiTest 24 项，失败、错误和跳过均为 0。Release APK 与上述全部门禁通过。
- 修复后的云工作区自测 APK 的 SHA-256 为 `df22df4c6902efef3703ea048dda7bfde1c9431ca3d79254754a60b9554f6b69`。该摘要仅对应这次工作区输出，GitHub Actions 独立打包。
- `scripts/test-video.py` 4 项、`scripts/test-performance.py` 3 项通过。`scripts/check-lut-gl.py` 使用 Mesa llvmpipe 通过着色器编译、链接和三档混合检查。
- 工作区独立副本用 Robolectric API 35 的原生绘制运行 15 组界面场景，图册选取 56 个状态。合成姿势、计时和空取景区仅用于布局检查。测试注入和图册脚本未加入应用。
- 暂无连接的 Android 设备。真机的触感、辅助功能、预览坐标、相机管线、录像和长时性能仍待核验，历史设备记录不作为本次结果。

### 下次继续

1. 按 [CLOUD.md](CLOUD.md) 恢复环境，核对本节、`git status -sb` 与 main 最新提交。先跑 T58–T63，尤其关注微调时的脚部、四角标尺和手势，横屏、键盘、动画关闭和 TalkBack。
2. 在真实设备完成 T34–T38、T41–T43、T52–T57，对照实际成片与工具展开前后的预览。沿用 FG-304、FG-601、FG-602、FG-701 的实测和发布要求。
3. 新增结果写回本节，保留失败样例与设备信息。自测 APK 未上架，发布包仍为原 v0.3.1。

## 历史进度 · C3 参考配色与静音录像（2026-12-27）

**当前节点**　以 `3abaf63` 为基线，已完成 C3 的本机参考配色和静音录像开发。测试包沿用 `com.frameguide`、版本代码 4 和仓库自测签名。v0.3.1 的发布包保持原样。[使用说明](../README.md) · [技术约定](FRAMING_AND_COLOR.md) · [真机验收](TEST_MATRIX.md)

|范围|入口与实现|验证边界|
|---|---|---|
|参考配色|「色彩 → 参考配色」，选图后对准场景点「匹配当前画面」。ColorMatch.kt、CameraSession.kt 与 LutStore.kt 处理下一帧原色、前置镜像、画幅偏移、17 阶色表和色彩库|合成冷暖、黑白、明暗、透明和裁切用例。不同场景、真实肤色、相机白平衡待测|
|静音录像|「更多 → 静音录像 · 16:9」。VideoUi.kt、VideoSession.kt 和 LutPreview.kt 共用 CameraX 预览与录像效果，写入 Movies/FrameGuide。保留手动开启，支持录制前对比与超时恢复|状态机、效果目标、模拟界面和保存提示已测。相机、EGL 驱动、编码器、相册与生命周期须实测|
|验收工具|scripts/check-video.py 检查 MP4 和 PTS。scripts/check-performance.py 汇总照片取景性能 CSV|脚本使用合成输入自测。读取日志不能证明真机持续预览帧率|

### 本轮验证

- 参考配色阶段 124 项、接入视频后 129 项、增加预览和录像目标检查后 131 项全部通过。使用 JDK 17 执行 `bash scripts/cloud-build.sh --offline clean '-Dorg.gradle.jvmargs=-Xmx3g -XX:TieredStopAtLevel=1 -XX:ReservedCodeCacheSize=384m'` 从头构建，用时 2 分 42 秒。**19 个测试类共 131 项，零失败、错误或跳过**。Release 构建、签名、ZIP 对齐、12 个原生库 16 KiB 加载段、模型、压缩和权限检查均通过。工作区开发包 SHA-256 为 `00bd9df0f5b04cc5638c96ac5b823401d58fc9ad8a4251c3acd5ec214a020f5d`，GitHub 独立构建的摘要可能不同。
- `python3 scripts/test-video.py` 在 FFmpeg 7.1.5 下 4 项通过。两个合成样片各 45 帧，30 FPS，分别为横屏和带 90° 旋转标记的竖屏。带音轨、方向不符和截断文件按预期被拒绝。`python3 scripts/test-performance.py` 的 3 项合成 CSV 测试通过。`python3 scripts/check-lut-gl.py` 使用 Mesa llvmpipe 离屏验证生产着色器的 0%、50%、100% 强度通过。
- 工作区没有连接 Android 设备，未把软件模拟或合成视频记为真机实拍。未实现带声音的录像。当前权限仅相机、主动检查更新联网、请求安装更新。
- 从旧版覆盖安装后，首次使用配方或模板会升级到 Room v2。旧包无法读取升级后的库，卸载会删除私有数据。不要靠卸载来回退需要保留模板及色表的设备。

### 下次继续

1. 先核对 `git status -sb`、`git log -3 --oneline` 与本节，保留工作区改动后拉取 main。环境见 [CLOUD.md](CLOUD.md)。
2. 在设备上运行 T52–T57，优先看后置镜头原色与 LUT 的实拍对照、前置镜像、转屏、锁屏、相册完整解码与 20 分钟持续录制。复查 T34–T51 的画幅、拍摄时机、色彩库、配方及数据库升级。记录具体设备及证据。
3. FG-304 需要授权样片回放，FG-601 需要 TalkBack 与单手操作验收，FG-602 需要连续实测，FG-701 需要核验 P0、许可和分发。没有真机验收结论前，保留实验功能说明。带声录制另行评估录音授权、音频中断、音画同步与权限门禁。

## 摄影配方与器材预设（2026-12-27，历史记录）

**当前节点**　基于 main 的 `582ad85` 开发。开发包使用原有测试签名与版本代码 4，没有修改 v0.3.1 发布标签。[使用说明](../README.md) · [技术约定](FRAMING_AND_COLOR.md) · [验收矩阵](TEST_MATRIX.md) · [构建环境](CLOUD.md)

|任务|实现|文件|
|---|---|---|
|C1 持久化|Room v1 → v2 新增 recipes 表，保留旧模板。配方格式 v1，未入库姿势和配方在同一事务中保存|StudioDatabase.java、app/schemas、Recipe.kt|
|C1 拍摄|「更多」或「模板」进入摄影配方，三个示例可直接套用。支持新建、收藏、更新、删除。恢复画幅、构图、姿势、器材及色彩，保留用户当前保存方式与手机标定|RecipeUi.kt、MainActivity.kt、Studio.kt、Panels.kt、LutStore.kt|
|C1 资源恢复|检测缺失模板与 LUT。提供替换项、普通构图或原色。确认后更新配方，取消保持原状态。配方只引用模板参数，不复制照片|Recipe.kt、RecipeUi.kt|
|C2 器材|八种可编辑的传感器尺寸预设，保留手动标定和实际焦距|Optics.kt、Panels.kt|

### 本轮验证

- 云工作区 JDK 17 执行 `bash scripts/cloud-build.sh --offline '-Dorg.gradle.jvmargs=-Xmx3g -XX:TieredStopAtLevel=1 -XX:ReservedCodeCacheSize=384m'`。初轮新增用例发现嵌套命名对话框超时，改用独立面板。随后多配方场景下按键同名，已添加含配方名的无障碍标签并按名称复测。最终 **17 个测试类，117 项通过，零失败、错误或跳过**。覆盖 v1 迁移与小图保留、事务回滚、缺失资源替换、配方保存与重开、器材尺寸和界面。v1 和 v2 导出的模板表结构相同。
- Release 构建、签名、权限、ZIP 对齐、12 个 64 位原生库 16 KB 加载段、模型及压缩完整性检查均通过。`python3 scripts/check-lut-gl.py` 在 Mesa 离屏环境复测三档强度通过。工作区开发包 SHA-256 为 `e487a2687d99fa6673321a1eef9a0a07e5bee00db025ee6c5f5e57627ddae1c5`。仅供自测，GitHub 独立构建的摘要可能不同。
- 此工作区未连接 Android 设备。新数据库没有降级迁移，旧包无法读取升级后的模板库。不要通过卸载来回退需要保留本地数据的安装。

### 下次继续

1. 先查看 `git status -sb`、`git log -3 --oneline` 和本节，保留本地改动后同步 main。构建命令与工具要求见 [CLOUD.md](CLOUD.md)。
2. 有真机时优先跑 T46–T51。升级、旧小图、真实色表、拍摄结果与保存策略必须单独核验。仍需补测 T34–T45 的相机边界、预览、镜像和性能，原有授权样片、TalkBack 及分发许可项仍然有效。
3. 后续 C3 是参考照片色彩匹配和视频调色的独立可行性评估。本轮未实现视频录制、音频或参考图自动匹配。先做离线色卡与授权参考图对照，再评估录像编码、性能、同步及额外权限。继续在本文件顶部维护交接。

## LUT 色彩（2026-12-27，历史记录）

**当前节点**　在 main 的 `5ef976e` 画幅版本上继续开发。开发阶段沿用 versionCode 4，不覆盖 v0.3.1 发布资产。[技术方案](FRAMING_AND_COLOR.md) · [验收矩阵](TEST_MATRIX.md) · [构建环境](CLOUD.md)

|任务|代码与自动检查范围|主要文件|
|---|---|---|
|B1 解析|本机导入 17、33、65 阶 3D .cube，域值、阶数、数据量与文件上限检查，SDR 三线性插值|CubeLut.kt、CubeLutTest.kt|
|B2 预览|CameraX PREVIEW 独立 GL ES 3.0 通道，按住对比原色、调节强度和出错回退。保留原有姿势分析输入|LutPreview.kt、CameraSession.kt、MainActivity.kt|
|B3 输出|按快门时固定表与强度，先裁切再分条处理，保留 EXIF。完整原图不加调色，0% 且无裁切时去重|Photos.kt、Framing.kt、PhotoOutputTest.kt|
|B4 管理|四个内置风格、12 格色卡、本地副本、收藏、分类、改名、删除。启动默认原色|ColorUi.kt、LutStore.kt、LutLibraryTest.kt、FinderUiTest.kt|

### 本轮验证

- 云工作区使用 JDK 17 和 `bash scripts/cloud-build.sh --offline clean '-Dorg.gradle.jvmargs=-Xmx3g -XX:TieredStopAtLevel=1 -XX:ReservedCodeCacheSize=384m'` 清理重建，107 项通过。补充预览强度独立刷新和无相机帧回归测试后，去掉 clean 再执行同一命令，最终 **16 个测试类、108 项通过，零失败、错误及跳过**。APK 构建、签名、对齐、压缩完整性、12 个 64 位原生库加载段、模型与权限检查通过。
- 工作区开发包 SHA-256 为 `79f5b0a4c27769d923f38f0dccb702fb872d0062df67cc82ccaa3c54ef67c307`，沿用公开自测签名，仅供测试。独立 CI 构建的文件摘要可能不同。未连接 Android 设备。
- 本机测试覆盖三种阶数、非法输入、超过 20 MiB 的文件、收藏与删除、删除时拍摄参数保留、强度与对比、完整 JPEG 色块和像素条带边界。模拟区域解码器限制见下方画幅记录。
- `python3 scripts/check-lut-gl.py` 在 Mesa llvmpipe 中编译、链接生产 GLSL，用外部纹理及 17 阶红蓝交换表验证输入 (11,93,197)。0%、50%、100% 分别读到 (11,93,197)、(104,93,104)、(197,93,11)，三次均无 GL 错误。这项离屏测试没有覆盖 CameraX 与手机驱动。

### 下一次从这里继续

1. 先看 `git status -sb` 和 `git log -3 --oneline`，保留未提交的改动，再同步 main。当前组件边界与色彩约定见 [技术方案](FRAMING_AND_COLOR.md)。
2. 设备可用时先跑 T40–T45，检查前后镜头、旋转、预览与成片颜色、65 阶性能、驱动回退、内存和长时温升。同时补 T34–T39，确认启用色彩时不破坏画幅、拍摄提示与相册输出。30 FPS 是目标，尚无实测结论。
3. 下一个代码任务 C1 是版本化摄影配方，先设计画幅、模板、器材、LUT 引用与失效降级，给 Room 升级加保留旧模板的回归。C2 器材预设和 C3 视频、参考图色彩匹配仍在计划内。继续在这个文件顶部更新进度。

## 画幅与拍摄提示（2026-12-27，历史记录）

**当前节点**　技术方案提交 `5d9226d`，已合入远端 `ca024cc` 的背景锁定修复和 v0.3.1 真机报告。本轮新增代码在 main 上，开发包沿用 versionCode 4，不发布新标签。已有 [v0.3.1 下载包](https://github.com/GT-l/FrameGuide/releases/tag/v0.3.1) 不包含本轮改动。

|任务|本轮结果|关键文件|
|---|---|---|
|A1 画幅设置|11 个固定比例、铺满、自定义、方向、旧设置兼容、持久化|Framing.kt、FramingUi.kt|
|A2 实时取景|按目标比例裁切，支持拖动和滑块调位置、三种框外显示。网格、模板、关键点和背景复刻共用成片范围|MainActivity.kt、Studio.kt、StudioView.kt、Vision.kt|
|A3 照片|手动和自拍均冻结快门时设置，按 EXIF 1–8 逆映射，在后台解码 JPEG 区域。仅成片、仅原图、双份保存，无裁切时只存一张|CameraSession.kt、Photos.kt|
|A5 拍摄提示|一次提示一个动作，稳定 600 ms 后出现「可以拍了」并点亮快门。失配和画面过期后撤回。自由拍可隐藏指导，自拍另需主动选择倒数|Readiness.kt、Studio.kt、Coaching.kt、StudioView.kt|
|A4 验收|自动化通过，新版实拍及长期性能待测。上游真机报告仅覆盖当时的版本|FramingTest、PhotoOutputTest、ReadinessTest、DetectFrameTest、FinderUiTest|

### 验证记录

- 在云工作区用 JDK 17 执行 `bash scripts/cloud-build.sh --offline '-Dorg.gradle.jvmargs=-Xmx3g -XX:TieredStopAtLevel=1 -XX:ReservedCodeCacheSize=384m'`。合并后首轮 92 项中两项因模拟区域解码器要求非空 Options 失败，显式指定像素格式后重跑并补测。最终 **14 个测试类，95 项通过，0 失败、错误或跳过**。Release 构建、签名、ZIP 对齐、12 个 64 位原生库的 16 KB 加载段、模型、压缩和权限检查均通过。
- 工作区开发包 SHA-256 为 `abe9d9b61c15248315a9807cde9d3f2cf9cfd2ae3446c43895c70452b921fe41`。仅供自测，使用公开测试签名。独立构建的哈希可能不同。Robolectric 4.14 的区域解码器仅产生等尺寸空白位图，自动测试分别核对输出尺寸、EXIF 和原 JPEG 取样位置。真机必须核对成片像素、遮罩边缘和镜像。

### 当时的交接安排

1. 在仓库根目录执行 `git status -sb`、`git log -3 --oneline`，确认没有遗漏本地改动，再同步 main。先看 [技术方案](FRAMING_AND_COLOR.md)、[总体计划](DEVELOPMENT_PLAN.md) 和 [构建环境](CLOUD.md)。
2. 有设备时优先执行 [T34–T39](TEST_MATRIX.md) 以及 T17、T25、T30。记录前后镜头、横竖屏、标尺边缘、双份保存、拖动、提示撤回、低存储、TalkBack 和持续预览。当前云工作区未接真机，沿用下方未完成的授权样片和长期性能项。
3. 下一个代码任务是 B1，本地 .cube 解析器及恒等、通道交换、非法输入测试。B2 实时预览、B3 高清调色、B4 管理、C 摄影配方尚未实现。继续在本节维护当前任务、测试证据和下一步，保留历史记录。

## 2026-12-27 · v0.3.1 真机测试与背景锁定修复

- 在 realme RMX3350（Android 13）完成 v0.3.1 覆盖安装与真机测试，发现并修复「锁定无人背景必现暂停实时姿势分析」P0 缺陷（`detectFrame` 把已被 MediaPipe 回收的位图交给 `SceneTracker` 拷贝）。详见 [v0.3.1 真机测试报告](TEST_REPORT_2026-12-27_v0.3.1.md) 和 [验收矩阵](TEST_MATRIX.md)。
- 修复后单测 **77/77** 通过（新增 `DetectFrameTest` 3 项），真机复测持续锁定 25 秒特征匹配正常、5 次锁定/解锁往返无暂停。沿用开发阶段不改发版标签约定，`versionCode` 仍为 4，`RELEASE_TAG` 仍为 `v0.3.1`（已有 tag 的资产不会被覆盖）。
- FG-003 真机项已补后置竖屏三档比例成片尺寸与 EXIF、前后镜头切换、Home/锁屏恢复、复刻锁定与解锁记录；真人样片、横拍四边标尺、应用内下载覆盖安装与 20 分钟温升仍未测。

## 2026-12-27 · 照着拍 v0.3.1

Android 10+，包名 `com.frameguide`，versionCode 4。[下载与校验文件](https://github.com/GT-l/FrameGuide/releases/tag/v0.3.1) · [本次变更](releases/v0.3.1.md) · [工作流记录](https://github.com/GT-l/FrameGuide/actions/workflows/android.yml)

### 本版进度

- 包含下方 0.3.0 内部版的全部功能。增加「照着拍」中文名、桌面自适应和主题图标，保留 FrameGuide 的包名、相册路径、签名及更新附件名。
- 针对 [0.2.0 真机报告](TEST_REPORT_2026-12-27.md) 中的标题和照片问题，缩短关于页标题，允许滚动，默认使用 4:3，支持 16:9 和铺满。写入相册前修复无效 EXIF 方向，保留旋转和翻转。实拍对照待 T30。
- 增加模板微调按钮、倒数读屏提示。有效关节不足时暂停打分。可通过 [回放测试](TEST_MATRIX.md#现场指导质量) 统计已标注坐标的误提示和漏提示。
- 持续分析过慢或温升时降低采样频率和姿态分析分辨率，稳定后恢复。已锁定的背景保持固定特征尺寸。性能记录每约 2 秒采一组，最多 600 组，可导出 CSV 并清空。
- 应用内更新在 GitHub 提供摘要时核对 SHA-256，安装前检查包名。工作流从 main 发布 APK、图标及校验文件，跳过已有标签，避免后续提交覆盖旧包。

### 构建验证

- 在云工作区运行 `bash scripts/cloud-build.sh --offline clean '-Dorg.gradle.jvmargs=-Xmx3g -XX:TieredStopAtLevel=1 -XX:ReservedCodeCacheSize=384m'`。首次增量构建出现 JVM 编译缓存不足，扩大缓存后清理重建，最终日志无此异常。
- 10 个测试类，74 项通过，零失败、错误或跳过。包括 Android 15 模拟环境下的界面、图标、EXIF 和本地数据测试。Release 构建、签名、ZIP 对齐、12 个 64 位原生库的 16 KB 加载段、模型及压缩完整性、系统权限白名单均通过。
- 工作区 APK 共 113251821 字节，SHA-256 为 `a9f4f73bc131262890bf903fe7df165d5760fa83058fb980b5a5d7f7a13a3125`。签名证书 SHA-256 为 `be1b4f4dbe4b6f4017d1b10282e121e4e4490ca8615bd2c806e78f36500759df`，与旧版一致。GitHub Actions 独立构建，下载文件请以发布页的 SHA256SUMS 为准。

### 尚未验收的五项

|任务|所需证据|
|---|---|
|FG-003|本版真机拍摄、相册四边与镜像、生命周期、性能基线。v0.3.1 在 RMX3350 上已完成竖屏比例/EXIF、镜头切换与锁定复测（见上节报告），四边标尺、横拍组合与性能基线未测|
|FG-304|不同人物、服装及场景的授权样片。当前仅有合成坐标测试，无法给出真实误提示率|
|FG-601|小屏与大字体有自动测试。TalkBack、单手操作和系统图标显示仍需实机确认|
|FG-602|基准机连续 20 分钟预览，实测预览帧率、端到端延迟、内存和温升|
|FG-701|按 [测试矩阵](TEST_MATRIX.md) 完成阻断用例、覆盖安装及数据保留，复核模型与依赖分发许可。上架需另行准备由所有者保管的签名和迁移方案|

本次环境没有连接 Android 真机，未提供授权样片。GitHub 下载包使用仓库公开的自测签名，仅供测试。不能通过公开证书确认来源，请从本仓库下载并核对同版 SHA256SUMS。

---

## 2026-12-27 · 0.3.0 内部自测（历史记录）

开发分支 `dev/frameguide-studio` 从本地 `8b7cc16` 继续。包名 `com.frameguide`，versionCode 3。当时仅完成工作区构建，未单独发布该版本。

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
  - **真机验证部分完成（2026-12-27，RMX3350，详见下节）**：相机预览、权限拒绝/授予、拍照落盘且无辅助线、关于弹窗、检查更新（检查环节）、前后台与锁屏恢复已完成真机冒烟；导入参考照与骨架叠加、下载安装覆盖链路、长时稳定性仍待真机验收。
- 当时的下一项为 **FG-102**（ImageAnalysis + PoseAnalyzer 替换 PreviewView.bitmap 轮询、帧时间戳丢弃过期结果、生命周期与故障统一）；FG-103 待做。
- 独立 Codex Cloud 环境未再复跑（构建统一由 GitHub Actions 执行，证据见 Actions 运行记录）。

## 0.2.0 真机冒烟测试记录（2026-12-27，RMX3350）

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
