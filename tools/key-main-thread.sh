#!/bin/bash
# Стенд: скільки забирає головний потік програми, поки «Slovo Key» дивляться на відео, — по черзі новий шлях
# (шар без фону на відеокарті) і старий (процесор: кадр відео знімком з екрана в головному потоці).
# На телефоні головний потік — це й кнопки, і перемикання слайдів: зайнятий ним NDI гальмує все.
#   tools/key-main-thread.sh [тека]
ADB="${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}"
HERE="$(cd "$(dirname "$0")" && pwd)"
OUT="${1:-$(mktemp -d)}"
mkdir -p "$OUT"
LIB="$HERE/../Службові/ndi-mac/libndi6.dylib"
CLIP=/sdcard/Android/data/ua.church.slovo.android/files/clip.mp4
send() { "$ADB" shell "am start -n ua.church.slovo.android/.MainActivity --es probe '$1'" >/dev/null 2>&1; }
keyport() {
  for p in $(seq 5961 5990); do
    "$ADB" forward tcp:$p tcp:$p >/dev/null 2>&1
    if python3 "$HERE/ndi-receive.py" "$OUT/kp.png" 127.0.0.1:$p "$LIB" 2>/dev/null | grep -q "(0, "; then echo $p; return; fi
  done
}
for mode in gpu cpu gpu cpu; do
  send "ndi:$mode;;prefb:ndiKey=true;;nobg:ndi=0;;ndi:off;;ndi:on;;tab:bible;;go:Ів 3:16;;show"
  sleep 10
  port=$(keyport)
  send "media:$CLIP;;wait:1500;;show"
  sleep 6
  python3 "$HERE/ndi-receive.py" "$OUT/kv.png" 127.0.0.1:$port "$LIB" --seconds 14 > "$OUT/recv-$mode.txt" 2>&1 &
  sleep 4
  pid=$("$ADB" shell pidof ua.church.slovo.android | tr -d '\r')
  # Час процесора головного потоку (tid = pid) і всього процесу за 8 с — з /proc (utime+stime, тики по 10 мс).
  t0=$("$ADB" shell "cat /proc/$pid/task/$pid/stat" | awk '{print $14+$15}')
  a0=$("$ADB" shell "cat /proc/$pid/stat" | awk '{print $14+$15}')
  sleep 8
  t1=$("$ADB" shell "cat /proc/$pid/task/$pid/stat" | awk '{print $14+$15}')
  a1=$("$ADB" shell "cat /proc/$pid/stat" | awk '{print $14+$15}')
  wait
  echo "$mode: головний потік $(( (t1 - t0) * 10 )) мс процесора за 8 с; уся програма $(( (a1 - a0) * 10 )) мс; Key: $(grep прийнято "$OUT/recv-$mode.txt"); навантаження Mac: $(uptime | sed 's/.*averages: //')"
  send "go:Ів 3:16;;show"
  sleep 4
done
send "ndi:gpu;;prefb:ndiKey=false;;ndi:off"
