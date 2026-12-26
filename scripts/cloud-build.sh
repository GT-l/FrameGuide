#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
export ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/.cache/frameguide/android-sdk}}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
if [[ -n "${JAVA_HOME:-}" ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
javac -version 2>&1 | grep -Eq '^javac 17([.]|$)' || { echo '需要 JDK 17，请配置 JAVA_HOME' >&2; exit 2; }
bt="$ANDROID_HOME/build-tools/35.0.0"
[[ -f "$ANDROID_HOME/platforms/android-35/android.jar" && -x "$bt/apksigner" ]] || {
    echo "缺少 SDK 35 或 Build Tools 35.0.0，请先运行 scripts/setup-cloud.sh" >&2; exit 2;
}
echo '59929e1d1ee95287735ddd833b19cf4ac46d29bc7afddbbf6753c459690d574a  app/src/main/assets/pose.task' | sha256sum -c -
"${GRADLE_BIN:-./gradlew}" --no-daemon --max-workers=4 --console=plain "$@" :app:testDebugUnitTest :app:assembleDebug
apk=app/build/outputs/apk/debug/app-debug.apk
"$bt/apksigner" verify "$apk"
"$bt/zipalign" -c 4 "$apk"
perms=$("$bt/aapt" dump permissions "$apk")
if grep -q 'android.permission.INTERNET' <<<"$perms"; then echo '检测到联网权限，请检查依赖' >&2; exit 1; fi
unzip -tq "$apk"
sha256sum "$apk"
