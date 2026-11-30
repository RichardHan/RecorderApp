#!/usr/bin/env bash
set -euo pipefail

# The Google APIs image is userdebug. Fail before installing the app if either
# firewall cannot be applied. Keep the SDK downloads on the host.
adb root
adb wait-for-device
test "$(adb shell id -u | tr -d '\r')" = 0
for firewall in iptables ip6tables; do
    adb shell "$firewall -I OUTPUT 1 ! -o lo -j REJECT"
    adb shell "$firewall -C OUTPUT ! -o lo -j REJECT"
done
adb shell svc wifi disable
adb shell svc data disable
adb shell cmd uimode night no
adb shell svc power stayon true
adb shell settings put system font_scale 1.0
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 0
adb shell cmd statusbar collapse
adb shell settings put global sysui_demo_allowed 1
adb shell am broadcast -a com.android.systemui.demo -e command enter
adb shell am broadcast -a com.android.systemui.demo -e command clock -e hhmm 0941
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = "$SCREENSHOT_API"
adb install "$SCREENSHOT_APK"
python3 scripts/ci/recorder-settings-gallery.py
