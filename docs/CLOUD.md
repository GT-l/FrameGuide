# 云端构建与交接

正式流水线在 GitHub Actions 的 `.github/workflows/android.yml`。推送到 main 或手动触发都会尝试发布，当前工作流固定使用 v0.2.0 并覆盖同名附件。仅验证开发进度时，在独立云工作区运行同一构建脚本。发布前需确认授权，并同步版本号、versionCode、工作流标签与发布说明。更新检查依赖固定附件名 `frameguide-release.apk`。

## 环境准备

Linux x86_64、Bash、unzip、sha256sum、JDK 17、Android SDK Platform 35 和 Build Tools 35.0.0。JAVA_HOME 指向 JDK，ANDROID_HOME 指向 SDK。若只有 Android 命令行工具，可指定 SDKMANAGER 绝对路径，准备可用的 SDK 许可和写入权限。脚本不会代替用户同意许可。设备调试还需 platform-tools。

默认使用仓库的 Gradle Wrapper。预装 Gradle 8.9 时可设 GRADLE_BIN 指向可执行文件。首次运行需要访问 Gradle 分发、Google Maven 和 Maven Central。保留 Gradle 缓存，禁止把本机路径、代理凭据或正式发布密钥写入版本库。

## 验证命令

先核对 `git status -sb` 和 `git rev-parse HEAD`，阅读 AGENTS.md、[当前进度](STATUS.md)、[开发计划](DEVELOPMENT_PLAN.md) 和 [验收矩阵](TEST_MATRIX.md)。在工程根目录执行：

```bash
bash scripts/setup-cloud.sh
bash scripts/cloud-build.sh --offline clean
```

第一次检查工具、补齐依赖并构建。第二次禁止 Gradle 联网解析依赖，清除已有构建输出后重建。两次都会校验模型，执行 `:app:testDebugUnitTest` 和 `:app:assembleRelease`，随后检查签名、4 字节对齐、压缩完整性和 Android 权限白名单。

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
