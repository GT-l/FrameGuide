# 云端构建与交接

当前内部自测版为 v0.3.6，版本代码 9。推送到 main 或在 main 上手动运行 `.github/workflows/android.yml` 会构建自测 APK 并尝试创建同名 GitHub Release。其他分支手动运行只生成工件。拉取请求由 `review.yml` 只读验证，不接触签名凭据，也不发布。

发布前同步修改 `app/build.gradle` 的 versionName、versionCode、工作流的 RELEASE_TAG 和 `docs/releases/<标签>.md`。说明正文需包含完整标签及「版本代码 9」这样的实际版本代码。发布检查会读取 APK 元数据和已有版本标签，要求名称与代码都递增。已存在的标签指向其他提交时构建失败。同提交重跑仅在该 Release 为正式可见且三项附件均非空时保留原件。上传中断时核对标签提交与归档来源后仅补传缺失附件，禁止覆盖旧版。安装包固定名为 `frameguide-release.apk`，另附 `icon.png` 和 `SHA256SUMS`。

## 环境准备

Linux x86_64、Bash、Python 3、unzip、sha256sum、JDK 17、Android SDK Platform 35 和 Build Tools 35.0.0。JAVA_HOME 指向 JDK，ANDROID_HOME 指向 SDK。若只有 Android 命令行工具，可指定 SDKMANAGER 绝对路径，准备可用的 SDK 许可和写入权限。脚本不会代替用户同意许可。设备调试还需 platform-tools。

默认使用仓库的 Gradle Wrapper。预装 Gradle 8.9 时可设 GRADLE_BIN 指向可执行文件。首次运行需要访问 Gradle 分发、Google Maven 和 Maven Central。Room 2.6.1 通过 Java 注解处理器生成实现，提交 app/schemas 中的版本化结构。Robolectric 4.14.1 使用 Gradle 缓存的 Android 15 测试运行时。升级 Robolectric 时需同步核对 android-all-instrumented 版本。保留 Gradle 缓存，禁止把本机路径、代理凭据或正式发布密钥写入版本库。

## 验证命令

先核对 `git status -sb` 和 `git rev-parse HEAD`，阅读 AGENTS.md、[当前进度](STATUS.md)、[开发计划](DEVELOPMENT_PLAN.md) 和 [验收矩阵](TEST_MATRIX.md)。在工程根目录执行：

```bash
bash scripts/setup-cloud.sh
bash scripts/cloud-build.sh --offline clean
```

首次准备依赖并构建，第二次清除输出后离线重建。脚本仅接受 `clean`、`--offline`、`--rerun-tasks`、`--stacktrace` 和 `--max-workers=N`。例如资源较少时可执行 `bash scripts/cloud-build.sh --offline --max-workers=2 clean`。不接受排除任务、试运行或注入额外任务的参数。

每次核对模型清单并执行 `:app:lintDebug`、`:app:testDebugUnitTest` 和 `:app:assembleRelease`。构建后验证 APK 签名与预期证书、ZIP 完整性和以下项目。

- `zipalign -c -P 16 4` 检查未压缩条目。当前使用压缩原生库，脚本会逐项报告实际压缩数量、各 ABI 体积和 APK 总体积。解压后另查所有 ELF 的位数、架构和 PT_LOAD 对齐。arm64-v8a、x86_64 至少 16 KiB，armeabi-v7a、x86 至少 4 KiB。四种 ABI 都保留并检查核心视觉库。
- `scripts/models.sha256`、源码 assets 和 APK 内全部 .task 文件必须一一对应，摘要相同，包内未压缩且数据起点按 4 字节对齐。新增模型须更新清单和 NOTICE。
- 系统权限限定 CAMERA、RECORD_AUDIO、INTERNET、REQUEST_INSTALL_PACKAGES。另允许 AndroidX 生成的 `com.frameguide.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`，同时检查其 signature 声明。其他命名空间和混合大小写权限同样检查。
- 在 PR 与发布任务中，`python3 scripts/test-build.py` 和 `python3 scripts/test-performance.py` 验证门禁本身。

|证据|位置|
|---|---|
|Android Lint|app/build/reports/lint-results-debug.html|
|测试 XML|app/build/test-results/testDebugUnitTest/TEST-*.xml|
|HTML 报告|app/build/reports/tests/testDebugUnitTest/index.html|
|自用签名安装包|app/build/outputs/apk/release/app-release.apk|
|APK SHA256 和权限|脚本末尾的输出|
|Actions 归档|build-log-and-reports、frameguide-release-apk|

## 签名边界和包体

默认 `FRAMEGUIDE_SIGNING=internal`。仓库内公开自测签名只保证覆盖安装兼容性，任何持有该密钥的人都能生成同签名 APK。不要用于正式分发。私有签名与公开签名不能互相覆盖安装，切换前应确认模板和数据迁移方案。

正式签名为独立的手动工作流 `private-signing.yml`，仅在 main 的 production 环境运行。由仓库所有者配置受保护环境及审批规则，并通过环境 Secrets 提供 `FRAMEGUIDE_PKCS12_BASE64`、`FRAMEGUIDE_STORE_PASSWORD`、`FRAMEGUIDE_KEY_ALIAS`、`FRAMEGUIDE_KEY_PASSWORD`，通过环境变量配置 `FRAMEGUIDE_CERT_SHA256`（不带冒号的 64 位十六进制证书摘要）。工作流显式选择 `FRAMEGUIDE_SIGNING=production`，在 runner 临时目录创建仅当前用户可读的密钥文件，传入 `FRAMEGUIDE_KEYSTORE`，退出时清理。配置缺失、证书不符或与自测证书相同时失败。该流程仅归档 APK 三天，不创建 Release，也不向公开更新渠道上传。仅在仓库访问权限满足成品分发要求时运行，公开仓库的工件可被他人下载。

兼容版继续保留四种 ABI。可在独立工作区设 `FRAMEGUIDE_SHRINK=true` 试验 R8 与资源精简，保留规则在 `scripts/proguard-rules.pro`。此选项默认关闭，需实机回归 JNI、模型加载、Room 和序列化后再决定是否启用。未经验证不得宣称包体已经缩小。

## T45 场景记录

分别采集单人和无人场景，导出前分开记录。CSV 不包含人物标签，脚本依据操作者指定的场景判定。单人固定机位使用 `python3 scripts/check-performance.py person.csv --scene person --check-20min`，要求至少 1200 秒，加权分析帧率不低于 10 FPS，每个区间都有滚动 P95 且不超过 300 ms。另查 PSS 是否持续增长，窗口 FPS 不能代替实际预览帧率。无人桌面使用 `python3 scripts/check-performance.py empty.csv --scene empty`，只记录指标，不判定通过或失败。未注明场景时仅能汇总数据。

## 交接与恢复

在 STATUS.md 记录任务号、基线、运行环境、命令、测试统计、APK 校验值、失败原因和下一项。云工作区的结果和 Actions 记录分别标注。仓库内的固定自用签名口令公开，仅适合自测。保留构建产物和测试报告在版本库之外。

初始化失败时从第一条错误排查 javac、SDK 和缓存。离线缺依赖时先联网跑通初始化。构建成功后继续按验收矩阵记录真机结果，尤其是 T17–T20 的取景、提示、生命周期和模型异常恢复。


## 故障定位与验收范围

- 数据库测试覆盖表结构、重开、收藏、删除、清空、缺失迁移和中止写入。修改数据库前保留旧版结构和显式迁移，禁止用破坏性重建代替迁移。
- 界面测试使用 Robolectric 的 Android 15 环境和原生文字绘制。测试仅模拟拒绝相机权限的操作路径。Android 相机、真实传感器、系统 TTS、MediaPipe 与 OpenCV 的设备运行情况须分开验收。
- 运行中避免同步编辑正在编译的源文件。若增量编译出现旧签名错误，停止更改后执行离线 clean 复验。
- 原生库使用 APK 压缩打包，安装时由系统解压。请预留安装及解压空间，记录安装失败系统提示。检查 16 KB 页设备的原生库兼容性后再考虑扩大分发。
