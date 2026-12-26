# FrameGuide 发布说明

## 未发布 · FG-102

- 实时姿势分析改用 CameraX 最新帧，预览、识别与拍照共享取景范围。过期提示点自动消失。
- 切到后台释放相机，回到前台重新检查权限。相机连接或姿势分析异常时可重试。
- 保留后置竖屏。实际取景、姿势识别与持续预览性能待真机验收。

## v0.2.0（2026-12-26）首个安装包

**新增**

- 检查更新（仿 bookkeeper-app）：关于弹窗 → 检查更新 → 自动下载（断点续传、实时速率、剩余时间）→ 拉起系统安装器；失败可「浏览器下载」或「安装本地 APK」。
- FG-101 `PreviewTransform` 纯几何映射：归一化图像坐标 → 旋转 → FILL / FIT 居中缩裁 → 镜像 → 预览坐标，含严格逆变换与 10 项单测；`Guide.project` 改用它实现参考图 fit 策略。
- 云端发布流水线：`.github/workflows/android.yml`（push main 触发）跑单测 + `assembleRelease` + `apksigner` / `zipalign` / 模型 SHA256 / 权限白名单校验，发布 `frameguide-release.apk` 到 GitHub Release。
- 固定自用签名 `keystore/frameguide-debug.p12`（口令公开、仅供自用、不能上架），保证后续版本可覆盖安装。

**权限变化（相对 0.1）**

- 新增 `INTERNET`：仅在用户点「检查更新」时访问 GitHub Releases；其余功能保持离线。
- 新增 `REQUEST_INSTALL_PACKAGES`：下载更新后拉起系统安装器（需用户在系统里为 FrameGuide 打开「安装未知应用」）。

**验证**

- GitHub Actions：`scripts/cloud-build.sh` 通过（单测全部通过；`assembleRelease`、签名、对齐、压缩完整性、权限门禁通过）。具体数量与日志见 Actions 运行记录。
- 真机项（相机、姿势识别、拍照、检查更新全流程、覆盖安装）全部**待测**。

**已知限制 / 从 0.1 升级**

- 0.1 调试包签名与本版不同，首次安装需先卸载旧包；之后的版本可直接覆盖。
- 相机分析仍是 220ms 轮询 PreviewView 位图（FG-102 待做）。
- 仓库需保持公开，未认证的 GitHub Releases API 才能被 App 读取（私有仓库会返回 404）。
