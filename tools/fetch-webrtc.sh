#!/bin/bash
#
# WebRTC для живого потоку на телевізор: бере готову збірку libwebrtc для Android
# (проєкт webrtc-sdk, ліцензія BSD-3-Clause; збірка Chromium WebRTC від LiveKit) з Maven Central
# і кладе її в libs/webrtc.jar та app/src/main/jniLibs/<abi>/libjingle_peerconnection_so.so.
#
# WebRTC — це UDP (SRTP) з оцінкою пропускної здатності мережі (GCC), повторами втрачених пакетів (NACK) і запитом
# ключового кадру (PLI): на Wi-Fi, який то відпускає, то душить, картинка не застигає на секунди, як на TCP
# (WebSocket). Телевізор (сторінка /tv) приймає її вбудованим браузером.
#
#   tools/fetch-webrtc.sh                     arm64-v8a, armeabi-v7a, x86_64 (з емулятором)
#   ABIS="arm64-v8a" tools/fetch-webrtc.sh    лише сучасні телефони (пакет менший на ≈10 МБ)
#
# Без цього кроку програма збирається й працює — тоді живий потік іде лише через WebSocket (TCP).

set -euo pipefail
cd "$(dirname "$0")/.."

VERSION=150.7871.10
URL="https://repo1.maven.org/maven2/io/github/webrtc-sdk/android/$VERSION/android-$VERSION.aar"
ABIS="${ABIS:-arm64-v8a armeabi-v7a x86_64}"
CACHE="Службові/webrtc-cache"
LIBS="app/src/main/jniLibs"

say() { printf '\033[36m›\033[0m %s\n' "$1"; }
die() { printf '\033[31m✗ %s\033[0m\n' "$1" >&2; exit 1; }

mkdir -p "$CACHE" libs
AAR="$CACHE/android-$VERSION.aar"
if [ -n "${WEBRTC_AAR:-}" ]; then cp "$WEBRTC_AAR" "$AAR"; fi
if [ ! -s "$AAR" ]; then
  say "Завантажую WebRTC $VERSION (≈49 МБ)"
  curl -fL --retry 3 -o "$AAR.part" "$URL" || die "Не вдалося завантажити $URL"
  mv "$AAR.part" "$AAR"
fi

rm -rf "$CACHE/x" && mkdir -p "$CACHE/x"
unzip -q -o "$AAR" classes.jar 'jni/*' -d "$CACHE/x"
cp "$CACHE/x/classes.jar" libs/webrtc.jar
for abi in $ABIS; do
  [ -f "$CACHE/x/jni/$abi/libjingle_peerconnection_so.so" ] || die "У збірці немає $abi"
  mkdir -p "$LIBS/$abi"
  cp "$CACHE/x/jni/$abi/libjingle_peerconnection_so.so" "$LIBS/$abi/"
done
# Ліцензія — у пакет (про програму): BSD-3 і застереження про патенти — як у проєкті WebRTC.
cat > app/src/main/assets/webrtc_license.txt <<'LIC'
WebRTC (https://webrtc.org), збірка для Android — webrtc-sdk/webrtc (https://github.com/webrtc-sdk/webrtc).
Copyright (c) 2011, The WebRTC project authors. All rights reserved.
Redistribution and use in source and binary forms, with or without modification, are permitted provided that the
following conditions are met: redistributions of source code must retain the above copyright notice, this list of
conditions and the following disclaimer; redistributions in binary form must reproduce the above copyright notice,
this list of conditions and the following disclaimer in the documentation and/or other materials provided with the
distribution; neither the name of Google nor the names of its contributors may be used to endorse or promote products
derived from this software without specific prior written permission.
THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES,
INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL,
SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR
SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY,
WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF
THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
Additional IP Rights Grant (Patents): Google hereby grants to you a perpetual, worldwide, non-exclusive, no-charge,
irrevocable (except as stated in https://webrtc.googlesource.com/src/+/refs/heads/main/PATENTS) patent license to make,
have made, use, offer to sell, sell, import, transfer and otherwise run, modify and propagate the contents of this
implementation of WebRTC.
LIC
say "Готово: libs/webrtc.jar та libjingle_peerconnection_so.so для: $ABIS"
