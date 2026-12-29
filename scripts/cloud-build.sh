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
sha256sum -c - <<'MODELS'
59929e1d1ee95287735ddd833b19cf4ac46d29bc7afddbbf6753c459690d574a  app/src/main/assets/pose.task
fbc2a30080c3c557093b5ddfc334698132eb341044ccee322ccf8bcf3607cde1  app/src/main/assets/hand.task
64184e229b263107bc2b804c6625db1341ff2bb731874b0bcc2fe6544e0bc9ff  app/src/main/assets/face.task
MODELS
"${GRADLE_BIN:-./gradlew}" --no-daemon --max-workers=4 --console=plain "$@" :app:testDebugUnitTest :app:assembleRelease

# 发布包（固定自用签名，可覆盖安装升级）
apk=app/build/outputs/apk/release/app-release.apk
"$bt/apksigner" verify "$apk"
"$bt/zipalign" -c -P 16 4 "$apk"
python3 scripts/check-apk.py "$apk" app/src/main/assets/pose.task app/src/main/assets/hand.task app/src/main/assets/face.task
unzip -tq "$apk"
sha256sum "$apk"

# 权限门禁：只允许四项——相机、麦克风、检查更新联网、拉起系统安装器。
# INTERNET 仅用于「关于 → 检查更新」访问 GitHub Releases，其余功能保持离线；
# RECORD_AUDIO 仅在视频页用户主动打开「声音」时申请，录音只在本地处理、不上传；
# 不得引入其他权限（含依赖库带入的网络状态等）。
perms=$("$bt/aapt" dump permissions "$apk")
for need in android.permission.CAMERA android.permission.RECORD_AUDIO android.permission.INTERNET android.permission.REQUEST_INSTALL_PACKAGES; do
    grep -q "name='$need'" <<<"$perms" || { echo "缺少预期权限 $need"; exit 1; }
done
extra=$(grep -oE "name='android\.permission\.[A-Z_]+'" <<<"$perms" \
    | sed -E "s/name='//; s/'//" \
    | grep -vE '^android\.permission\.(CAMERA|RECORD_AUDIO|INTERNET|REQUEST_INSTALL_PACKAGES)$' || true)
if [[ -n "$extra" ]]; then
    echo "出现未预期权限：$extra" >&2
    exit 1
fi
echo "permissions OK: CAMERA, RECORD_AUDIO, INTERNET, REQUEST_INSTALL_PACKAGES"
