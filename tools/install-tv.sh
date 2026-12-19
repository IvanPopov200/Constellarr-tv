#!/usr/bin/env bash
# Install only on the project's TV AVD, even when other devices are connected.
set -euo pipefail
cd "$(dirname "$0")/.."

avd=constellarr_tv
adb=${ANDROID_HOME:-"$HOME/Android/Sdk"}/platform-tools/adb
if [[ ! -x "$adb" ]]; then
    adb=adb
fi

./gradlew :app:assembleDebug
devices=$("$adb" devices)
while read -r serial state _; do
    [[ "$serial" == emulator-* && "$state" == device ]] || continue
    # The emulator console returns the AVD name followed by a separate OK line.
    name=$("$adb" -s "$serial" emu avd name | tr -d '\r' | sed -n '1p') || continue
    [[ "$name" == "$avd" ]] || continue
    echo "Installing on $avd ($serial)"
    exec "$adb" -s "$serial" install -r app/build/outputs/apk/debug/app-debug.apk
done <<< "$devices"

echo "Start $avd in the Device panel or Android Studio, wait for boot, and retry." >&2
exit 1
