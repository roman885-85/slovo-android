#!/bin/bash
# Перевірка розбору ефектів презентації на комп'ютері, без Android й емулятора (PptxFx не торкається нічого з Android).
#   tools/pptx-fx-check.sh [шлях до .pptx зі справжніми ефектами]
set -euo pipefail
cd "$(dirname "$0")/.."
SDK="${ANDROID_SDK:-$HOME/Library/Android/sdk}"
JAR=$(ls -d "$SDK"/platforms/android-*/ | sort -V | tail -1)android.jar
OUT=$(mktemp -d)
trap 'rm -rf "$OUT"' EXIT
SRC=app/src/main/java/ua/church/slovo/android
# Words.java — бо там і клас W, якого просить Deck.
javac --release 17 -nowarn -encoding UTF-8 -Xlint:-options -classpath "${JAR}:libs/jna.jar:libs/vosk.jar" \
  -sourcepath app/src/main/java -d "$OUT" "$SRC/Words.java" tools/PptxFxCheck.java 2>&1 | grep -v '^Note' || true
java -cp "${OUT}:${JAR}" ua.church.slovo.android.PptxFxCheck "$@"
