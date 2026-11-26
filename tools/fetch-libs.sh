#!/bin/bash
#
# Сторонні бібліотеки, яких немає в сховищі: кладе їх у libs/ і app/src/main/jniLibs/.
#
#   Vosk (розпізнавання мовлення без інтернету) — com.alphacephei:vosk-android, Apache 2.0
#   JNA  (через неї Vosk кличе свою рідну бібліотеку) — net.java.dev.jna:jna, Apache 2.0 / LGPL 2.1
#
# Джерело — Maven Central (repo1.maven.org); кожен файл звіряється з контрольною
# сумою SHA-1, яку публікує сам Maven Central. Без цих бібліотек програма теж
# збирається й працює — тоді рушій «Vosk без інтернету» чесно каже, що його немає.
#
#   tools/fetch-libs.sh            усі архітектури (arm64-v8a, armeabi-v7a, x86_64)
#   ABIS="arm64-v8a" tools/fetch-libs.sh   лише вибрані

set -euo pipefail
cd "$(dirname "$0")/.."

VOSK=0.3.47
JNA=5.13.0
ABIS="${ABIS:-arm64-v8a armeabi-v7a x86_64}"
CACHE="Службові/libs-cache"
BASE="https://repo1.maven.org/maven2"

say() { printf '\033[36m›\033[0m %s\n' "$1"; }
die() { printf '\033[31m✗ %s\033[0m\n' "$1" >&2; exit 1; }

fetch() {   # fetch <шлях у Maven> <файл>
  local url="$BASE/$1" out="$CACHE/$2"
  if [ ! -f "$out" ]; then
    say "Завантажую $2"
    curl -fsSL --retry 2 -o "$out.part" "$url" || die "Не завантажилось: $url"
    mv "$out.part" "$out"
  fi
  local want have
  want=$(curl -fsSL "$url.sha1" | cut -c1-40) || die "Немає контрольної суми: $url.sha1"
  have=$(shasum -a 1 "$out" | cut -c1-40)
  [ "$want" = "$have" ] || { rm -f "$out"; die "Контрольна сума $2 не збіглась — файл вилучено, запустіть ще раз"; }
  say "$2: $(du -h "$out" | cut -f1 | tr -d ' '), SHA-1 збігається"
}

mkdir -p "$CACHE" libs app/src/main/jniLibs
fetch "com/alphacephei/vosk-android/$VOSK/vosk-android-$VOSK.aar" "vosk-android-$VOSK.aar"
fetch "net/java/dev/jna/jna/$JNA/jna-$JNA.aar" "jna-$JNA.aar"

for pair in "vosk-android-$VOSK.aar:vosk" "jna-$JNA.aar:jna"; do
  aar="${pair%%:*}"; name="${pair##*:}"
  tmp="$CACHE/unpack-$name"
  rm -rf "$tmp" && mkdir -p "$tmp"
  unzip -q -o "$CACHE/$aar" -d "$tmp"
  cp "$tmp/classes.jar" "libs/$name.jar"
  for abi in $ABIS; do
    [ -d "$tmp/jni/$abi" ] || continue
    mkdir -p "app/src/main/jniLibs/$abi"
    cp "$tmp/jni/$abi/"*.so "app/src/main/jniLibs/$abi/"
  done
  rm -rf "$tmp"
done
say "Готово: $(ls libs/*.jar | tr '\n' ' ')"
find app/src/main/jniLibs -name '*.so' -exec ls -lh {} \; | awk '{print "  " $5 "  " $9}'
