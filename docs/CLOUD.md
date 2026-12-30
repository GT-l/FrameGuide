# 云端构建与交接

正式流水线在 GitHub Actions 的 `.github/workflows/android.yml`。推送到 main 或在 main 上手动运行会按 `RELEASE_TAG`（当前 v0.3.5，须与 `v` + versionName 一致）检查标签。只有标签尚不存在时才创建 Release，已有版本保留原附件。若创建标签后上传中断，核对标签提交与工件来源后仅补传缺少的附件。其他分支手动运行只生成工件。发布前会检查 APK 输出元数据与 RELEASE_TAG 是否一致。仅验证开发进度时，在独立云工作区运行同一构建脚本。发布前需确认授权，并同步版本号、versionCode、工作流标签与发布说明。发布说明从 docs/releases/ 下与标签同名的 Markdown 文件读取。图标和 SHA256SUMS 随 APK 一同发布。更新检查依赖固定附件名 `frameguide-release.apk`。

## 环境准备

Linux x86_64、Bash、Python 3、unzip、sha256sum、JDK 17、Android SDK Platform 35 和 Build Tools 35.0.0。JAVA_HOME 指向 JDK，ANDROID_HOME 指向 SDK。若只有 Android 命令行工具，可指定 SDKMANAGER 绝对路径，准备可用的 SDK 许可和写入权限。脚本不会代替用户同意许可。设备调试还需 platform-tools。

默认使用仓库的 Gradle Wrapper。预装 Gradle 8.9 时可设 GRADLE_BIN 指向可执行文件。首次运行需要访问 Gradle 分发、Google Maven 和 Maven Central。Room 2.6.1 通过 Java 注解处理器生成实现，提交 app/schemas 中的版本化结构。Robolectric 4.14.1 使用 Gradle 缓存的 Android 15 测试运行时。升级 Robolectric 时需同步核对 android-all-instrumented 版本。保留 Gradle 缓存，禁止把本机路径、代理凭据或正式发布密钥写入版本库。

## 验证命令

先核对 `git status -sb` 和 `git rev-parse HEAD`，阅读 AGENTS.md、[当前进度](STATUS.md)、[开发计划](DEVELOPMENT_PLAN.md) 和 [验收矩阵](TEST_MATRIX.md)。在工程根目录执行：

```bash
bash scripts/setup-cloud.sh
bash scripts/cloud-build.sh --offline clean
```

第一次检查工具、补齐依赖并构建。第二次禁止 Gradle 联网解析依赖，清除已有构建输出后重建。两次都会校验 3 个模型的 SHA-256，执行 `:app:testDebugUnitTest` 和 `:app:assembleRelease`，随后检查签名、ZIP 4 字节与 16 KiB 页对齐（`zipalign -c -P 16 4`）、12 个 64 位原生库 ELF 加载段的 16 KB 对齐（`check-apk.py`）、包内模型一致性、压缩完整性和四项 Android 权限白名单（`CAMERA`、`RECORD_AUDIO`、`INTERNET`、`REQUEST_INSTALL_PACKAGES`）。

|证据|位置|
|---|---|
|测试 XML|app/build/test-results/testDebugUnitTest/TEST-*.xml|
|HTML 报告|app/build/reports/tests/testDebugUnitTest/index.html|
|自用签名安装包|app/build/outputs/apk/release/app-release.apk|
|APK SHA256 和权限|脚本末尾的输出|
|Actions 归档|build-log-and-reports、frameguide-release-apk|

## 交接与恢复

在 STATUS.md 记录任务号、基线、运行环境、命令、测试统计、APK 校验值、失败原因和下一项。云工作区的结果和 Actions 记录分别标注。仓库内的固定自用签名口令公开，仅适合自测。保留构建产物和测试报告在版本库之外。

初始化失败时从第一条错误排查 javac、SDK 和缓存。离线缺依赖时先联网跑通初始化。构建成功后继续按验收矩阵记录真机结果，尤其是 T17–T20 的取景、提示、生命周期和模型异常恢复。


## 故障定位与验收范围

- 数据库测试覆盖表结构、重开、收藏、删除、清空、缺失迁移和中止写入。修改数据库前保留旧版结构和显式迁移，禁止用破坏性重建代替迁移。
- 界面测试使用 Robolectric 的 Android 15 环境和原生文字绘制。测试仅模拟拒绝相机权限的操作路径。Android 相机、真实传感器、系统 TTS、MediaPipe 与 OpenCV 的设备运行情况须分开验收。
- 运行中避免同步编辑正在编译的源文件。若增量编译出现旧签名错误，停止更改后执行离线 clean 复验。
- 原生库使用 APK 压缩打包，安装时由系统解压。请预留安装及解压空间，记录安装失败系统提示。检查 16 KB 页设备的原生库兼容性后再考虑扩大分发。
