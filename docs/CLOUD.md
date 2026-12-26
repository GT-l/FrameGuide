# 云开发环境

目标是对 GT-l/FrameGuide 的 main 创建可重复构建的 Android 开发环境。云端执行编译和 JVM 测试，取景、温升及拍照效果在 Android 设备验证。

## 环境准备

Linux x86_64，Bash、unzip、sha256sum、JDK 17、Android SDK 35 和 Build Tools 35.0.0。JAVA_HOME 指向 JDK，ANDROID_HOME 指向 SDK。若只有 Android command-line tools，可指定 SDKMANAGER 绝对路径，并确保有可用的 SDK 许可及写入权限。脚本不会代替用户同意许可。未设置 ANDROID_HOME 时使用 ANDROID_SDK_ROOT 或用户缓存目录。

联网初始化运行 bash scripts/setup-cloud.sh。会检查工具、安装缺失的 SDK 包（有 sdkmanager 时），校验本地模型并构建。首次运行允许访问 Gradle 分发、Google Maven 和 Maven Central，保留 Gradle 缓存。默认用仓库的 Gradle Wrapper。预装 Gradle 8.9 的机器可设 GRADLE_BIN 指向可执行文件。禁止写入本机路径或代理凭据到版本库。

## 每次任务

1. 检查 git status -sb 和 git rev-parse HEAD，阅读 AGENTS.md、开发计划及 STATUS.md。
2. 已缓存依赖时运行 bash scripts/cloud-build.sh --offline clean。缓存缺失时在允许联网的初始化阶段补齐，不能跳过测试。
3. 首个代码任务为 FG-101。仅修改几何变换与其测试，验证后再迁移相机采集。下一项依赖真机时标明未测，先做可验证的独立任务。
4. 回报修改文件、测试数、失败原因与下一项。调试包在 app/build/outputs/apk/debug/app-debug.apk，测试报告在 app/build/test-results/testDebugUnitTest/。不要把调试密钥和包提交到 Git。

## 交接与恢复

初始化脚本退出时先读第一条错误，检查 javac、SDK 和缓存。构建绿灯无法证明真实相机可用。更换机器后调试密钥可能不同，覆盖安装前先备份需保留的模板。目标环境执行成功后在 STATUS.md 单独记录任务链接和验证结果。
