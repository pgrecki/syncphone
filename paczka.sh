#!/bin/bash
# Składa ZIP ze źródłami, dokumentacją i makietami: bash paczka.sh katalog-wyjściowy
set -euo pipefail
cd "$(dirname "$0")"
WER=$(sed -n 's/.*packageVersion = "\([^"]*\)".*/\1/p' desktop/build.gradle.kts)
grep -q "^## $WER " dokumentacja/historia-zmian.md || { echo "Dopisz wersję $WER w dokumentacja/historia-zmian.md"; exit 1; }
mkdir -p "$1"; ZIP=$(realpath "$1")/syncphone-$WER-zrodla-dokumentacja-makiety.zip
W=$(mktemp -d); trap 'rm -rf "$W"' EXIT; K=$W/syncphone-$WER; mkdir "$K"
# Tylko to, co wymienione: nowe pliki obok projektu nie trafią do paczki przypadkiem.
tar c --exclude=build --exclude=.gradle --exclude=.kotlin --exclude='*.jks' --exclude='*.p12' --exclude=keystore.properties \
  .gitignore README.md README.en.md LICENSE build.gradle.kts settings.gradle.kts gradle.properties gradlew gradlew.bat gradle paczka.sh core shared desktop android dokumentacja makiety | tar x -C "$K"
if find "$K" \( -name '*.jks' -o -name '*.p12' -o -name '*.keystore' -o -name 'keystore.properties' -o -name 'local.properties' \) | grep .; then echo "W paczce jest klucz, przerywam."; exit 1; fi
if [ -f keystore.properties ] && sed -n 's/^storePassword=//p' keystore.properties | grep -rqFf - "$K"; then echo "W paczce jest hasło klucza, przerywam."; exit 1; fi
rm -f "$ZIP"; (cd "$W" && zip -qr -9 "$ZIP" "$(basename "$K")"); ls -la "$ZIP"
