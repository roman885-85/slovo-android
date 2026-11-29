#!/bin/bash
#
# Рідні частини для роликів YouTube через yt-dlp («як у «Слові» для Mac»): у пакет кладемо лише
#   libslovopy.so — запускач Python (native/slovo_python.c): відкриває libpython з теки даних програми;
#   libqjs.so     — QuickJS-ng (native/slovo_qjs.c + quickjs-amalgam.c, MIT): yt-dlp розв'язує ним
#                   завдання YouTube на JavaScript (без рушія JS yt-dlp з листопада 2025 ролики не дістає).
# Обидва — програми (не бібліотеки), названі lib*.so: Android дозволяє виконувати лише файли з теки
# бібліотек пакета. Сам Python (python.org, офіційна збірка для Android) і yt-dlp (github.com/yt-dlp/yt-dlp)
# програма завантажує сама й оновлює yt-dlp зі сховища yt-dlp — див. YtDlp.java.
#
#   tools/fetch-ytdlp.sh             зібрати для arm64-v8a і x86_64 (емулятор)
#   ABIS="arm64-v8a" tools/fetch-ytdlp.sh
#
# 32-бітних (armeabi-v7a) збірок Python на python.org немає — там ролики грає вбудований програвач YouTube.

set -euo pipefail
cd "$(dirname "$0")/.."

QJS_VERSION=0.18.0
QJS_SHA=6c05066a6b62b483e2ba0f83d7a16688c6958182b214bfd693529434cef84a9e
QJS_URL="https://github.com/quickjs-ng/quickjs/releases/download/v$QJS_VERSION/quickjs-amalgam.zip"
QJS_LICENSE="https://raw.githubusercontent.com/quickjs-ng/quickjs/v$QJS_VERSION/LICENSE"
ABIS="${ABIS:-arm64-v8a x86_64}"
CACHE="Службові/ytdlp-cache"
SDK="${ANDROID_SDK:-$HOME/Library/Android/sdk}"
LIBS="app/src/main/jniLibs"

say() { printf '\033[36m›\033[0m %s\n' "$1"; }
die() { printf '\033[31m✗ %s\033[0m\n' "$1" >&2; exit 1; }

NDK=$(ls -d "$SDK"/ndk/*/ 2>/dev/null | sort -V | tail -1)
[ -n "$NDK" ] || die "Немає Android NDK у $SDK/ndk"
TOOL=$(ls -d "$NDK"toolchains/llvm/prebuilt/*/ | head -1)

mkdir -p "$CACHE"
ZIP="$CACHE/quickjs-amalgam-$QJS_VERSION.zip"
if [ ! -f "$ZIP" ]; then
  say "Завантажую QuickJS-ng $QJS_VERSION з GitHub"
  curl -fsSL --retry 2 -o "$ZIP.part" "$QJS_URL" || die "Не завантажилось: $QJS_URL"
  mv "$ZIP.part" "$ZIP"
fi
[ "$(shasum -a 256 "$ZIP" | cut -d' ' -f1)" = "$QJS_SHA" ] || die "Сума SHA-256 QuickJS-ng не збігається — файл підмінено чи пошкоджено"
SRC="$CACHE/quickjs-$QJS_VERSION"
[ -f "$SRC/quickjs-amalgam.c" ] || { mkdir -p "$SRC"; unzip -o -q "$ZIP" -d "$SRC"; }

for abi in $ABIS; do
  case "$abi" in
    arm64-v8a) triple=aarch64-linux-android24 ;;
    x86_64) triple=x86_64-linux-android24 ;;
    *) die "Python для $abi на python.org немає — лише arm64-v8a і x86_64" ;;
  esac
  mkdir -p "$LIBS/$abi"
  say "$abi: QuickJS-ng і запускач Python"
  "$TOOL/bin/clang" --target="$triple" -O2 -D_GNU_SOURCE -DQJS_BUILD_LIBC -I "$SRC" -fPIE -pie \
    -Wl,-z,max-page-size=16384 -o "$LIBS/$abi/libqjs.so" "$SRC/quickjs-amalgam.c" native/slovo_qjs.c -lm -ldl
  "$TOOL/bin/clang" --target="$triple" -O2 -Wall -fPIE -pie -Wl,-z,max-page-size=16384 \
    -o "$LIBS/$abi/libslovopy.so" native/slovo_python.c -ldl
  "$TOOL/bin/llvm-strip" "$LIBS/$abi/libqjs.so" "$LIBS/$abi/libslovopy.so"
  say "$abi: libqjs.so $(du -h "$LIBS/$abi/libqjs.so" | cut -f1 | tr -d ' '), libslovopy.so $(du -h "$LIBS/$abi/libslovopy.so" | cut -f1 | tr -d ' ')"
done

# Ліцензія MIT велить класти її текст поруч із програмою — у «Ліцензійну угоду» (LicenseScreen).
if [ ! -f "$CACHE/LICENSE-quickjs-$QJS_VERSION" ]; then
  curl -fsSL --retry 2 -o "$CACHE/LICENSE-quickjs-$QJS_VERSION" "$QJS_LICENSE" || die "Не завантажилась ліцензія QuickJS-ng"
fi
{
  echo "QuickJS-ng $QJS_VERSION (JavaScript engine used by yt-dlp for YouTube) — MIT License"
  echo
  cat "$CACHE/LICENSE-quickjs-$QJS_VERSION"
} > app/src/main/assets/quickjs_license.txt
say "Готово. Python і yt-dlp програма завантажує сама (python.org, github.com/yt-dlp/yt-dlp)."
