# 照着拍 · FrameGuide

<img src="docs/brand/icon.png" width="112" alt="照着拍图标">

[进度与续接](docs/STATUS.md) · [画幅和 LUT 方案](docs/FRAMING_AND_COLOR.md) · [使用与验证](docs/TEST_MATRIX.md) · [开发计划](docs/DEVELOPMENT_PLAN.md) · [构建](docs/CLOUD.md) · [版本说明](docs/RELEASE_NOTES.md)

照着拍用本机相机和单人参考照辅助拍摄。参考人物的骨架或轮廓显示在取景画面里。照片保存至相册 `Pictures/FrameGuide`，辅助线不写入照片。

**[下载 v0.3.1 测试版 APK](https://github.com/GT-l/FrameGuide/releases/download/v0.3.1/frameguide-release.apk)** · [版本说明、图标与 SHA256SUMS](https://github.com/GT-l/FrameGuide/releases/tag/v0.3.1)

支持 Android 10 及以上，版本代码 4。仅供自测，使用公开签名。真机验收进度见 [STATUS.md](docs/STATUS.md)。

## 第一次拍摄

1. 点「开启相机」授权，可切换前后镜头。拒绝权限后仍可导入、编辑和管理模板。永久拒绝时点「前往设置授权」。
2. 点「导入 → 选择照片」，选一张单人人像。也可点「模板」直接套用站姿或坐姿示例。
3. 在「跟拍」中切换原图、轮廓或骨架。拖动和双指缩放可调整位置。横向滑动工具栏可找到镜像、撤销、复位、透明度及保存模板。
4. 先按「摄影师」提示调整取景和人物大小，再按「模特」提示调整关节。方向按画面解释，左右关节按人体命名。青色空心圆标出当前关节，虚线箭头指向建议位置。点「拍照」保存。

默认按 4:3 取景。点「更多 → 照片比例」可选 16:9 或铺满，切换后会记住设置。套用模板后在「更多 → 微调模板」中也可用按钮调整。

## 四种取景模式

|模式|用法与边界|
|---|---|
|构图|三分、中心或留白。头顶和脚踝提示只依据可见点。留白根据鼻尖与双耳相对位置粗估朝向，无法判断时手动看网格。|
|跟拍|比较肩髋中心、躯干比例、关节相对位置和角度。可见点不足时隐藏分数。水平参考需要重力传感器。分数仅用于辅助调整。|
|复刻|先让人物离开画面，点「锁定无人背景」，再交换摄影师。查看虚线边框和移动提示。纹理不足时按透明图手动对齐。切后台、换镜头或改变取景尺寸会解除锁定。|
|镜头|进入「器材与标定」，输入平面宽度和拍摄距离，或直接填写手机当前水平视场。以手机前后镜头和预览宽高比分别记录标定。目标视场超出手机范围时提示换镜头。|

- **自拍** 在构图或跟拍的「更多」中选 3 秒或 5 秒。面部、肩、髋可见并稳定对齐后才倒数。移动和出框会中断倒数，点取消或退出前台会关闭自动拍摄。每次开启只拍一张。语音默认关闭，需要系统已有离线中文语音。
- **模板** 默认只保存标题、分类、姿态、轮廓和变换等参数。勾选后才保存最长边 384 px 的参考小图。移除画面中的参考不会删除库里的条目。在模板库可搜索、收藏、单项删除或清空自定义项。原照片由系统相册管理。
- **器材** 预置可编辑的哈苏 X2D 示例。修改名称可另存。弥散圈和焦距用毫米，拍摄距离用米。EV100 需手动填写。光圈、景深和曝光均为估算，不控制外部相机。
- **诊断** 「更多 → 显示性能采样」显示窗口绘制、有效分析帧率、分析延迟 P95、进程 PSS 和系统热状态。可导出或清除最近 600 组记录。窗口绘制次数包含界面更新，不能直接当作传感器帧率。

## 隐私与安装

照片、姿势推理、模板数据库及器材参数留在本机。应用不备份模板。仅主动点「更多 → 关于与更新 → 检查更新」时访问 GitHub Releases，下载固定名称的 `frameguide-release.apk` 并交给系统安装器。若 GitHub 返回附件摘要，会验证 SHA-256。安装前检查包名。支持断点续传、浏览器下载或安装本地 APK。

构建使用口令公开的固定自用签名，仅适合受信来源的内部测试。请核对 APK 的 SHA256。公开签名无法证明包的来源，禁止用作正式发布密钥。不要为降级直接卸载保留着模板的应用，卸载会清除私有数据。

## 开发

Kotlin、Jetpack Compose、CameraX、Room、MediaPipe Pose Landmarker Lite 和 OpenCV。使用 JDK 17、Gradle 8.9、SDK 35 与 Build Tools 35.0.0，运行 `bash scripts/setup-cloud.sh` 后执行 `bash scripts/cloud-build.sh --offline clean`。流程和报告位置见 [CLOUD.md](docs/CLOUD.md)。

[模型来源](https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_lite/float16/1/pose_landmarker_lite.task) · [依赖说明](app/src/main/assets/licenses/NOTICE.txt)

模型 SHA256 为 `59929e1d1ee95287735ddd833b19cf4ac46d29bc7afddbbf6753c459690d574a`。
