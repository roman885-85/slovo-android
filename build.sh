#!/bin/bash
#
# Збірка «Слова для Android» без Gradle — як пульт і планшет «Слова».
#
# У програмі немає сторонніх бібліотек на Java: лише те, що є в самому
# Android. Тому пакет збирається одним сценарієм (aapt2 → javac → d8 →
# zipalign → apksigner) і не залежить від версій чужого коду.
#
#   ./build.sh            зібрати «Слово для Android.apk»
#   ./build.sh --check    лише перевірити переклади й версії API, без збірки
#
# Працює з Android 5.0 (API 21): нижче немає PdfRenderer (презентації PDF).
# Рідні бібліотеки (офлайн-розпізнавання, NDI), якщо вони лежать у
# app/src/main/jniLibs/<abi>/, додаються в пакет самі.

set -euo pipefail
cd "$(dirname "$0")"

SDK="${ANDROID_SDK:-$HOME/Library/Android/sdk}"
OUT="Слово для Android.apk"
WORK="Службові"
SRC="app/src/main"
MIN=21
TARGET=35

say() { printf '\033[36m›\033[0m %s\n' "$1"; }
die() { printf '\033[31m✗ %s\033[0m\n' "$1" >&2; exit 1; }

[ -d "$SDK" ] || die "Не знайдено Android SDK у $SDK. Задайте ANDROID_SDK=шлях"
BT=$(ls -d "$SDK"/build-tools/*/ 2>/dev/null | sort -V | tail -1)
[ -n "$BT" ] || die "У SDK немає build-tools"
PLATFORM=$(ls -d "$SDK"/platforms/android-*/ 2>/dev/null | sort -V | tail -1)
[ -n "$PLATFORM" ] || die "У SDK немає жодної платформи (platforms/android-NN)"
JAR="$PLATFORM/android.jar"
[ -f "$JAR" ] || die "Немає $JAR"

if [ -z "${JAVA_HOME:-}" ]; then
  for candidate in /usr/local/opt/openjdk /opt/homebrew/opt/openjdk \
                   "$(/usr/libexec/java_home 2>/dev/null || true)"; do
    [ -x "${candidate:-}/bin/javac" ] && { JAVA_HOME="$candidate"; break; }
  done
fi
[ -x "${JAVA_HOME:-}/bin/javac" ] || die "Не знайдено Java. Поставте: brew install openjdk"
export JAVA_HOME
PATH="$JAVA_HOME/bin:$PATH"

# Переклади: кожен рядок W.t("…")/W.f("…") мусить бути в таблиці Words.
say "Перевіряю переклади інтерфейсу"
/usr/bin/python3 tools/check-words.py || [ -n "${SLOVO_DEV:-}" ] || die "У таблиці перекладів бракує рядків (див. вище). Для пробної збірки: SLOVO_DEV=1 ./build.sh"
[ "${1:-}" = "--check" ] && CHECK_ONLY=1 || CHECK_ONLY=0

rm -rf "$WORK/build"
mkdir -p "$WORK/build/classes" "$WORK/build/gen" "$WORK/build/dex"

# Ключ підпису — свій. Губити «Службові/ключ.jks» не можна: з іншим ключем
# оновлення не стане поверх установленої програми.
KEYSTORE="$WORK/ключ.jks"
if [ ! -f "$KEYSTORE" ]; then
  say "Створюю ключ підпису (один раз)"
  keytool -genkeypair -v -keystore "$KEYSTORE" -alias slovo \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass slovoslovo -keypass slovoslovo \
    -dname "CN=Slovo Android, OU=Church, O=Slovo, L=Kyiv, C=UA" >/dev/null 2>&1
fi

say "Збираю ресурси"
"$BT/aapt2" compile --dir "$SRC/res" -o "$WORK/build/res.zip"
"$BT/aapt2" link \
  -o "$WORK/build/base.apk" \
  -I "$JAR" \
  --manifest "$SRC/AndroidManifest.xml" \
  --java "$WORK/build/gen" \
  -A "$SRC/assets" \
  --min-sdk-version $MIN \
  --target-sdk-version $TARGET \
  "$WORK/build/res.zip"

# Сторонні бібліотеки (Vosk для розпізнавання без інтернету), якщо їх поставив tools/fetch-libs.sh.
LIBCP=""
LIBJARS=""
for jar in libs/*.jar; do
  [ -f "$jar" ] || continue
  LIBCP="$LIBCP:$jar"
  LIBJARS="$LIBJARS $jar"
done

say "Компілюю код"
find "$SRC/java" "$WORK/build/gen" -name '*.java' > "$WORK/build/sources.txt"
# Помилка компіляції зупиняє збірку: інакше javac лишає частину класів, і пакет
# складається без решти — програма падає на старті (так уже було).
if ! javac --release 17 -nowarn -encoding UTF-8 -Xlint:-options \
  -classpath "$JAR$LIBCP" \
  -d "$WORK/build/classes" \
  @"$WORK/build/sources.txt" > "$WORK/build/javac.log" 2>&1; then
  grep -v '^Note:' "$WORK/build/javac.log" >&2 || true
  die "Компіляція не пройшла"
fi
[ -f "$WORK/build/classes/ua/church/slovo/android/MainActivity.class" ] || die "Компіляція не пройшла"

# Чи не взято чогось, чого немає на Android 5: звірка зі списком версій SDK.
say "Перевіряю, що код працює з Android 5.0 (API $MIN)"
# Спершу перевірка перевіряє сама себе на зразку з відомими викликами: колись вона не знаходила
# жодного методу й мовчки казала «0».
/usr/bin/python3 tools/check-api-test.py "$JAR" "$PLATFORM/data/api-versions.xml" "$JAVA_HOME/bin" "$WORK/build" \
  || die "Перевірка версій API не пройшла самоперевірку (див. вище) — її результатам вірити не можна"
/usr/bin/python3 tools/check-api.py "$WORK/build/classes" "$PLATFORM/data/api-versions.xml" $MIN "$JAVA_HOME/bin/javap" \
  || die "У коді є виклики, яких немає на API $MIN без перевірки версії"
[ "$CHECK_ONLY" = 1 ] && { say "Перевірки пройдено"; exit 0; }

say "Перекладаю в dex"
"$BT/d8" --release --min-api $MIN --lib "$JAR" \
  --output "$WORK/build/dex" \
  $(find "$WORK/build/classes" -name '*.class') $LIBJARS

say "Складаю пакет"
cp "$WORK/build/base.apk" "$WORK/build/unsigned.apk"
(cd "$WORK/build/dex" && zip -q -X ../unsigned.apk classes*.dex)
if [ -d "$SRC/jniLibs" ] && [ -n "$(find "$SRC/jniLibs" -name '*.so' | head -1)" ]; then
  say "Додаю рідні бібліотеки"
  rm -rf "$WORK/build/native" && mkdir -p "$WORK/build/native/lib"
  cp -R "$SRC/jniLibs/." "$WORK/build/native/lib/"
  # Стиснені: Android розпаковує їх під час встановлення (extractNativeLibs у маніфесті).
  (cd "$WORK/build/native" && zip -q -X -r ../unsigned.apk lib -i '*.so')
fi
"$BT/zipalign" -f -p 4 "$WORK/build/unsigned.apk" "$WORK/build/aligned.apk"

say "Підписую"
"$BT/apksigner" sign \
  --ks "$KEYSTORE" --ks-pass pass:slovoslovo --key-pass pass:slovoslovo \
  --ks-key-alias slovo \
  --min-sdk-version $MIN \
  --v4-signing-enabled false \
  --out "$OUT" \
  "$WORK/build/aligned.apk"
"$BT/apksigner" verify --min-sdk-version $MIN "$OUT" >/dev/null

VERSION=$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$SRC/AndroidManifest.xml" | head -1)
SIZE=$(ls -lh "$OUT" | awk '{print $5}')
printf '\033[32m✓ Готово:\033[0m %s (%s, версія %s)\n' "$OUT" "$SIZE" "$VERSION"
