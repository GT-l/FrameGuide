# FrameGuide

Android 原生 Kotlin + Jetpack Compose，JDK 17。保持相机和参考照片在本地处理；唯一联网点是用户主动点「关于 → 检查更新」（GitHub Releases）。构建与测试统一在 GitHub Actions 云端执行（`.github/workflows/android.yml` 调 `bash scripts/cloud-build.sh`，跑单测 + `assembleRelease` + 签名/对齐/权限门禁）。不要提交 local.properties、正式发布密钥或用户照片；仓库内的 `keystore/frameguide-debug.p12` 是口令公开的固定自用签名，仅供自用覆盖安装，不能上架。

优先验证后置相机取景、图像旋转、骨架坐标对齐、保存结果、生命周期与持续预览性能。尚未真机测试的功能请明确标注。后续按优先级实现模板持久化和轮廓提取、实时图像分析性能优化、用户标定的相机取景框和背景对齐。姿势偏差与构图建议分开呈现。

开始前先读 docs/STATUS.md、docs/DEVELOPMENT_PLAN.md 和 docs/TEST_MATRIX.md，按依赖顺序执行未完成项。目标环境初始化见 docs/CLOUD.md。每次提交前在云端跑通 scripts/cloud-build.sh 并记录真实结果。未做真机验证不得写为已通过。检查更新机制（`core/update/`，仿 bookkeeper-app）的 Release 附件名固定为 `frameguide-release.apk`，改名会导致已安装用户收不到更新。
