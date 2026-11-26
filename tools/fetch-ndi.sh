#!/bin/bash
#
# NDI для «Слова»: бере бібліотеку з офіційного NDI SDK для Android і збирає до неї міст.
#
# Бібліотека NDI — НЕ відкрита й у сховищі її немає. Завантажуючи її, ви приймаєте
# ліцензію NDI SDK (Vizrt NDI AB): https://ndi.link/ndisdk_license — прочитайте її.
# Коротко про головне в ній:
#   • сам SDK і його файли далі роздавати не можна — лише бібліотеку всередині своєї програми;
#   • програма з NDI мусить поширюватись зі своєю ліцензійною угодою, де заборонено змінювати й
#     розбирати бібліотеку NDI та знято з NDI гарантії й відповідальність (у «Слові» — це угода
#     першого запуску, assets/license_*.txt);
#   • треба брати останню версію SDK і правильно позначати торгову марку NDI®;
#   • п. 1(b)(iii): для «вбудованих пристроїв» (ліцензія згадує й Android) NDI вимагає окремої
#     комерційної угоди — перш ніж роздавати програму з NDI людям, вирішіть це з NDI.
#
#   tools/fetch-ndi.sh --accept-license                 бібліотеки для телефонів (arm64-v8a, armeabi-v7a)
#   ABIS="arm64-v8a armeabi-v7a x86_64" tools/fetch-ndi.sh --accept-license   ще й для емулятора
#   tools/fetch-ndi.sh --remove                         прибрати NDI зі збірки
#
# Без цього кроку програма збирається й працює як звичайно — тоді розділ NDI каже, що бібліотеки немає.

set -euo pipefail
cd "$(dirname "$0")/.."

URL="https://downloads.ndi.tv/SDK/NDI_SDK_Android/Install_NDI_SDK_v6_Android.tar.gz"
ABIS="${ABIS:-arm64-v8a armeabi-v7a}"
CACHE="Службові/ndi-cache"
SDK="${ANDROID_SDK:-$HOME/Library/Android/sdk}"
LIBS="app/src/main/jniLibs"

say() { printf '\033[36m›\033[0m %s\n' "$1"; }
die() { printf '\033[31m✗ %s\033[0m\n' "$1" >&2; exit 1; }

if [ "${1:-}" = "--remove" ]; then
  find "$LIBS" \( -name 'libndi.so' -o -name 'libslovondi.so' \) -delete 2>/dev/null || true
  rm -f app/src/main/assets/ndi_licenses.txt
  say "NDI прибрано зі збірки"
  exit 0
fi
[ "${1:-}" = "--accept-license" ] || die "Прочитайте ліцензію NDI SDK (https://ndi.link/ndisdk_license) і запустіть: tools/fetch-ndi.sh --accept-license"

NDK=$(ls -d "$SDK"/ndk/*/ 2>/dev/null | sort -V | tail -1)
[ -n "$NDK" ] || die "Немає Android NDK у $SDK/ndk — він потрібен, щоб зібрати міст до NDI"
TOOL=$(ls -d "$NDK"toolchains/llvm/prebuilt/*/ | head -1)
[ -x "$TOOL/bin/clang" ] || die "У NDK немає clang: $TOOL"

mkdir -p "$CACHE/sdk"
if [ ! -f "$CACHE/ndi-android.tar.gz" ]; then
  say "Завантажую NDI SDK для Android з downloads.ndi.tv"
  curl -fsSL --retry 2 -o "$CACHE/ndi-android.tar.gz.part" "$URL" || die "Не завантажилось: $URL"
  mv "$CACHE/ndi-android.tar.gz.part" "$CACHE/ndi-android.tar.gz"
fi
say "Архів: $(du -h "$CACHE/ndi-android.tar.gz" | cut -f1 | tr -d ' '), SHA-256 $(shasum -a 256 "$CACHE/ndi-android.tar.gz" | cut -c1-16)…"

# Установник NDI — сценарій, що показує ліцензію й розпаковує архів, пришитий до нього самого.
# Запускати чужий сценарій не будемо: архів дістаємо так само, як це робить він.
rm -rf "$CACHE/unpacked" && mkdir -p "$CACHE/unpacked"
tar xzf "$CACHE/ndi-android.tar.gz" -C "$CACHE/sdk"
INSTALLER=$(ls "$CACHE"/sdk/*.sh | head -1)
START=$(awk '/^__NDI_ARCHIVE_BEGIN__/ { print NR+1; exit 0; }' "$INSTALLER")
[ -n "$START" ] || die "У встановнику NDI немає архіву — формат змінився"
tail -n+"$START" "$INSTALLER" | tar xz -C "$CACHE/unpacked"
ROOT=$(ls -d "$CACHE"/unpacked/*/ | head -1)
say "NDI SDK: $(cat "$ROOT/Version.txt" 2>/dev/null | head -1)"

for abi in $ABIS; do
  [ -f "$ROOT/lib/$abi/libndi.so" ] || die "У SDK немає бібліотеки для $abi"
  case "$abi" in
    arm64-v8a) triple=aarch64-linux-android21 ;;
    armeabi-v7a) triple=armv7a-linux-androideabi21 ;;
    x86_64) triple=x86_64-linux-android21 ;;
    x86) triple=i686-linux-android21 ;;
    *) die "Невідома архітектура: $abi" ;;
  esac
  mkdir -p "$LIBS/$abi"
  cp "$ROOT/lib/$abi/libndi.so" "$LIBS/$abi/libndi.so"
  "$TOOL/bin/clang" --target="$triple" -shared -fPIC -O2 -Wall -Wextra \
    -I "$ROOT/include" native/slovo_ndi.c \
    -L "$ROOT/lib/$abi" -lndi -Wl,-soname,libslovondi.so -Wl,-z,max-page-size=16384 \
    -o "$LIBS/$abi/libslovondi.so"
  say "$abi: libndi.so $(du -h "$LIBS/$abi/libndi.so" | cut -f1 | tr -d ' '), міст $(du -h "$LIBS/$abi/libslovondi.so" | cut -f1 | tr -d ' ')"
done
# Цей файл NDI велить класти поруч із бібліотекою в кожній поставці.
cp "$ROOT/licenses/libndi_licenses.txt" app/src/main/assets/ndi_licenses.txt
say "Готово. Тепер ./build.sh"
