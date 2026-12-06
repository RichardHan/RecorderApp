#!/usr/bin/env bash
# Runs inside android-emulator-runner. Prepares a locked-down emulator, then captures Studio's settings screens.
set -euxo pipefail

# The Google APIs image is userdebug. Fail before installing the app if either firewall cannot be applied.
adb root || true
# adbd restarts after `adb root`; wait until it answers as uid 0 instead of racing it.
for attempt in $(seq 1 60); do
    adb wait-for-device || true
    if [ "$(adb shell id -u 2>/dev/null | tr -d '\r')" = 0 ]; then break; fi
    sleep 1
done
test "$(adb shell id -u | tr -d '\r')" = 0
for firewall in iptables ip6tables; do
    adb shell "$firewall -I OUTPUT 1 ! -o lo -j REJECT"
    adb shell "$firewall -C OUTPUT ! -o lo -j REJECT"
done
adb shell svc wifi disable
adb shell svc data disable
if adb shell "ping -c 1 -W 2 1.1.1.1" >/dev/null 2>&1; then
    echo "::error::The emulator can still reach the internet; refusing to install the app"
    exit 1
fi
# Light mode, stable clock, fixed rotation and font size so frames are comparable between runs.
adb shell cmd uimode night no
adb shell svc power stayon true
adb shell settings put system font_scale 1.0
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 0
adb shell cmd statusbar collapse
adb shell settings put global sysui_demo_allowed 1
adb shell am broadcast -a com.android.systemui.demo -e command enter
adb shell am broadcast -a com.android.systemui.demo -e command clock -e hhmm 0941
adb shell am broadcast -a com.android.systemui.demo -e command notifications -e visible false
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = "${SCREENSHOT_API:?}"
python3 .github/scripts/studio-settings-screenshots.py
