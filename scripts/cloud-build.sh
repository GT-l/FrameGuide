#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
# 仅允许离线、诊断、并发参数和 clean；不得通过 -x、初始化脚本或额外任务绕过门禁。
args=()
workers=--max-workers=4
for arg in "$@"; do
    case "$arg" in
        --offline|--rerun-tasks|--stacktrace|clean) args+=("$arg") ;;
        *) [[ "$arg" =~ ^--max-workers=[1-9][0-9]*$ ]] || { echo "不支持的构建参数: $arg" >&2; exit 2; }; workers="$arg" ;;
    esac
done
export ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/.cache/frameguide/android-sdk}}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
if [[ -n "${JAVA_HOME:-}" ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
javac -version 2>&1 | grep -Eq '^javac 17([.]|$)' || { echo '需要 JDK 17，请配置 JAVA_HOME' >&2; exit 2; }
bt="$ANDROID_HOME/build-tools/35.0.0"
[[ -f "$ANDROID_HOME/platforms/android-35/android.jar" && -x "$bt/apksigner" ]] || {
    echo "缺少 SDK 35 或 Build Tools 35.0.0，请先运行 scripts/setup-cloud.sh" >&2; exit 2;
}
internal_cert=be1b4f4dbe4b6f4017d1b10282e121e4e4490ca8615bd2c806e78f36500759df
expected=$internal_cert
case "${FRAMEGUIDE_SIGNING:-internal}" in
    internal) ;;
    production)
        expected=${FRAMEGUIDE_CERT_SHA256:?请指定正式证书 SHA-256}
        expected=${expected,,}
        [[ "$expected" =~ ^[0-9a-f]{64}$ && "$expected" != "$internal_cert" ]] || {
            echo '正式证书必须是独立证书，摘要为 64 位十六进制' >&2; exit 2;
        } ;;
    *) echo '未知签名模式' >&2; exit 2 ;;
esac

sha256sum -c scripts/models.sha256
"${GRADLE_BIN:-./gradlew}" --no-daemon "$workers" --console=plain "${args[@]}" :app:lintDebug :app:testDebugUnitTest :app:assembleRelease
apk=app/build/outputs/apk/release/app-release.apk
certs=$("$bt/apksigner" verify --print-certs "$apk")
actual=$(sed -n 's/^Signer #[0-9]* certificate SHA-256 digest: //p' <<< "$certs")
[[ "$actual" == "$expected" ]] || { echo '安装包签名与目标证书不匹配' >&2; exit 1; }
echo "签名校验通过 (${FRAMEGUIDE_SIGNING:-internal})"
"$bt/zipalign" -c -P 16 4 "$apk"
python3 scripts/check-apk.py "$apk" --aapt "$bt/aapt"
unzip -tq "$apk"
sha256sum "$apk"
