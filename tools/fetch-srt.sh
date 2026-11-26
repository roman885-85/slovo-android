#!/bin/bash
#
# SRT для потоку H.264: бере відкриту бібліотеку libsrt (Haivision, Mozilla Public License 2.0)
# з її сторінки на GitHub, збирає під Android без шифрування й складає з нашим мостом
# native/slovo_srt.c у libslovosrt.so — один файл на архітектуру, нічого більше не треба.
#
# SRT — протокол для відео по ненадійних мережах (Wi-Fi): губить пакет — перепитує його,
# але не довше заданої затримки; приймають OBS, vMix, Wirecast, VLC, ffmpeg, апаратні декодери.
#
#   tools/fetch-srt.sh                       телефони: arm64-v8a, armeabi-v7a
#   ABIS="arm64-v8a armeabi-v7a x86_64" tools/fetch-srt.sh   ще й емулятор
#   tools/fetch-srt.sh --host                ще й srt-live-transmit для цього Mac (перевірки на стенді)
#
# Без цього кроку програма збирається й працює — тоді в потоці H.264 немає SRT (RTSP і HTTP лишаються).

set -euo pipefail
cd "$(dirname "$0")/.."

VERSION=1.5.7
URL="https://github.com/Haivision/srt/archive/refs/tags/v$VERSION.tar.gz"
ABIS="${ABIS:-arm64-v8a armeabi-v7a}"
CACHE="Службові/srt-cache"
SDK="${ANDROID_SDK:-$HOME/Library/Android/sdk}"
LIBS="app/src/main/jniLibs"

say() { printf '\033[36m›\033[0m %s\n' "$1"; }
die() { printf '\033[31m✗ %s\033[0m\n' "$1" >&2; exit 1; }

NDK=$(ls -d "$SDK"/ndk/*/ 2>/dev/null | sort -V | tail -1)
[ -n "$NDK" ] || die "Немає Android NDK у $SDK/ndk"
CMAKE=$(ls -d "$SDK"/cmake/*/bin/cmake 2>/dev/null | sort -V | tail -1)
[ -x "$CMAKE" ] || CMAKE=$(command -v cmake || true)
[ -x "$CMAKE" ] || die "Немає cmake (поставте пакет «CMake» в Android SDK)"
NINJA=$(dirname "$CMAKE")/ninja
TOOL=$(ls -d "$NDK"toolchains/llvm/prebuilt/*/ | head -1)

mkdir -p "$CACHE"
if [ ! -f "$CACHE/srt-$VERSION.tar.gz" ]; then
  say "Завантажую libsrt $VERSION з GitHub"
  curl -fsSL --retry 2 -o "$CACHE/srt-$VERSION.tar.gz.part" "$URL" || die "Не завантажилось: $URL"
  mv "$CACHE/srt-$VERSION.tar.gz.part" "$CACHE/srt-$VERSION.tar.gz"
fi
say "Джерела: $(du -h "$CACHE/srt-$VERSION.tar.gz" | cut -f1 | tr -d ' '), SHA-256 $(shasum -a 256 "$CACHE/srt-$VERSION.tar.gz" | cut -c1-16)…"
SRC="$CACHE/srt-$VERSION"
[ -d "$SRC" ] || tar xzf "$CACHE/srt-$VERSION.tar.gz" -C "$CACHE"

COMMON=(-DCMAKE_BUILD_TYPE=Release -DENABLE_ENCRYPTION=OFF -DENABLE_SHARED=OFF -DENABLE_STATIC=ON
        -DENABLE_CXX11=ON -DENABLE_STDCXX_SYNC=ON -DENABLE_HEAVY_LOGGING=OFF -DENABLE_UNITTESTS=OFF)
GEN=()
[ -x "$NINJA" ] && GEN=(-G Ninja -DCMAKE_MAKE_PROGRAM="$NINJA")

for abi in $ABIS; do
  case "$abi" in
    arm64-v8a) triple=aarch64-linux-android21 ;;
    armeabi-v7a) triple=armv7a-linux-androideabi21 ;;
    x86_64) triple=x86_64-linux-android21 ;;
    x86) triple=i686-linux-android21 ;;
    *) die "Невідома архітектура: $abi" ;;
  esac
  BUILD="$CACHE/build-$abi"
  if [ ! -f "$BUILD/libsrt.a" ]; then
    say "$abi: збираю libsrt"
    "$CMAKE" -S "$SRC" -B "$BUILD" "${GEN[@]}" "${COMMON[@]}" -DENABLE_APPS=OFF \
      -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
      -DANDROID_ABI="$abi" -DANDROID_PLATFORM=android-21 -DANDROID_STL=c++_static > "$BUILD.log" 2>&1 \
      || { tail -20 "$BUILD.log"; die "$abi: cmake не налаштувався"; }
    "$CMAKE" --build "$BUILD" --target srt_static -j 4 >> "$BUILD.log" 2>&1 || { tail -30 "$BUILD.log"; die "$abi: libsrt не зібралась"; }
  fi
  mkdir -p "$LIBS/$abi"
  # Міст і бібліотеку — в один .so; C++ з NDK лінкується всередину, окремий libc++_shared не потрібен.
  "$TOOL/bin/clang++" --target="$triple" -shared -fPIC -O2 -Wall \
    -I "$SRC/srtcore" -I "$BUILD" -x c native/slovo_srt.c -x none "$BUILD/libsrt.a" \
    -static-libstdc++ -llog -Wl,-soname,libslovosrt.so -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384 \
    -o "$LIBS/$abi/libslovosrt.so"
  "$TOOL/bin/llvm-strip" --strip-unneeded "$LIBS/$abi/libslovosrt.so"
  say "$abi: libslovosrt.so $(du -h "$LIBS/$abi/libslovosrt.so" | cut -f1 | tr -d ' ')"
done

if [ "${1:-}" = "--host" ]; then
  BUILD="$CACHE/build-host"
  if [ ! -x "$BUILD/srt-live-transmit" ]; then
    say "Цей Mac: збираю srt-live-transmit для перевірок"
    "$CMAKE" -S "$SRC" -B "$BUILD" "${GEN[@]}" "${COMMON[@]}" -DENABLE_APPS=ON > "$BUILD.log" 2>&1 || { tail -20 "$BUILD.log"; die "host: cmake"; }
    "$CMAKE" --build "$BUILD" --target srt-live-transmit -j 4 >> "$BUILD.log" 2>&1 || { tail -30 "$BUILD.log"; die "host: збірка"; }
  fi
  say "srt-live-transmit: $BUILD/srt-live-transmit"
fi
# Ліцензія libsrt (MPL 2.0) — у пакет поруч із іншими примітками.
cp "$SRC/LICENSE" app/src/main/assets/srt_license.txt
say "Готово. Тепер ./build.sh"
