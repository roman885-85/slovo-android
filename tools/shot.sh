#!/bin/bash
# Стенд: знімок екрана емулятора. tools/shot.sh <файл.png> [номер екрана] [найбільша сторона]
# Другий екран (зовнішній, «Overlay») має свій номер — див. `adb shell dumpsys display | grep mDisplayId`.
ADB="${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}"
if [ -n "${2:-}" ] && [ "$2" != "0" ]; then
  ID=$("$ADB" shell dumpsys SurfaceFlinger --display-id 2>/dev/null | grep -i 'overlay\|virtual' | head -1 | sed -n 's/^Display \([0-9]*\).*/\1/p')
  "$ADB" exec-out screencap -p -d "${ID:-$2}" > "$1"
else
  "$ADB" exec-out screencap -p > "$1"
fi
sips -Z "${3:-1000}" "$1" >/dev/null 2>&1
ls -la "$1" | awk '{print $5, $9}'
