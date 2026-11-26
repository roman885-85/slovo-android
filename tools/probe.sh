#!/bin/bash
# Стенд: надіслати програмі на емуляторі команди перевірки й показати стан.
#   tools/probe.sh "go:Ів 3:16;;show;;state"
# Опис команд — у Probe.java. Стан друкується рядком JSON (мітка SlovoProbe).
ADB="${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}"
"$ADB" logcat -c
"$ADB" shell "am start -n ua.church.slovo.android/.MainActivity --es probe '$1'" >/dev/null
sleep "${2:-4}"
"$ADB" logcat -d -s SlovoProbe:I | grep SlovoProbe | sed 's/^.*SlovoProbe: //'
"$ADB" logcat -d -s AndroidRuntime:E | grep -A12 'ua.church.slovo.android' | head -30
