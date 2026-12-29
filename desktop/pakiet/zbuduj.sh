#!/bin/bash
# Składa pakiety na Linuxa: ./desktop/pakiet/zbuduj.sh /ścieżka/do/temurin-21 katalog-wyjściowy
set -e
cd "$(dirname "$0")/../.."
OUT=$(realpath -m "$2"); W=$(mktemp -d); mkdir -p "$OUT"
WER=$(sed -n 's/.*packageVersion = "\([^"]*\)".*/\1/p' desktop/build.gradle.kts)
# Gradle nie zauważa zmiany Javy, więc obraz środowiska budujemy zawsze od nowa.
rm -rf desktop/build/compose
gradle -q --no-build-cache :desktop:createRuntimeImage --rerun :desktop:createDistributable --rerun -PjdkPakietu="$1"
APP=desktop/build/compose/binaries/main/app/syncphone
# Aplikacja na telefon jedzie razem z programem, żeby laptop mógł ją zaktualizować.
A=android/build/outputs/apk; KOD=$(sed -n 's/.*versionCode = \([0-9]*\).*/\1/p' android/build.gradle.kts); NAZWA=$(sed -n 's/.*versionName = "\([^"]*\)".*/\1/p' android/build.gradle.kts)
for w in zwykla pelna; do
  grep -q "\"versionCode\": $KOD," $A/$w/release/output-metadata.json || { echo "Najpierw zbuduj aplikację na telefon: gradle :android:assembleRelease"; exit 1; }
  install -Dm644 $A/$w/release/android-$w-release.apk $APP/telefon/$w.apk
done
echo "$KOD $NAZWA" > $APP/telefon/wersja
D=$W/deb; mkdir -p $D/DEBIAN $D/opt $D/usr/bin $D/usr/share/applications $D/usr/share/icons/hicolor/512x512/apps $D/usr/share/doc/syncphone
cp -r $APP $D/opt/; ln -s /opt/syncphone/bin/syncphone $D/usr/bin/syncphone
cp desktop/pakiet/syncphone.desktop $D/usr/share/applications/; cp desktop/icon.png $D/usr/share/icons/hicolor/512x512/apps/syncphone.png
M=desktop/pakiet/menu
for k in nautilus caja; do install -Dm644 $M/syncphone-nautilus.py $D/usr/share/$k-python/extensions/syncphone.py; done
install -Dm644 $M/syncphone.nemo_action $D/usr/share/nemo/actions/syncphone.nemo_action
install -Dm644 $M/syncphone-thunar.desktop $D/usr/share/Thunar/sendto/syncphone.desktop
install -Dm644 $M/syncphone-dolphin.desktop $D/usr/share/kio/servicemenus/syncphone.desktop
for r in 48 64 128 256; do mkdir -p $D/usr/share/icons/hicolor/${r}x$r/apps; convert desktop/icon.png -resize ${r}x$r $D/usr/share/icons/hicolor/${r}x$r/apps/syncphone.png; done
cp desktop/src/main/resources/font/OFL.txt $D/usr/share/doc/syncphone/czcionka-Figtree-OFL.txt
cp desktop/pakiet/FFmpeg-LICENCJA.txt $D/usr/share/doc/syncphone/
cat > $D/DEBIAN/control <<K
Package: syncphone
Version: $WER
Section: utils
Priority: optional
Architecture: amd64
Maintainer: SyncPhone <syncphone@localhost>
Installed-Size: $(du -sk $D/opt | cut -f1)
Depends: libc6 (>= 2.31), libgl1, libx11-6, libxext6, libxi6, libxrender1, libxtst6, libfontconfig1, libfreetype6, zlib1g
Recommends: libpulse0, libpipewire-0.3-0 | libpipewire-0.3-0t64, libxfixes3, libxcb-shm0, libx11-xcb1, pulseaudio-utils, libspa-0.2-bluetooth | pulseaudio-module-bluetooth, pkexec | policykit-1, xdg-utils, xdg-desktop-portal, python3-nautilus | dolphin | nemo | thunar | caja
Description: Sync folders between your phone and computer
 Copies folders directly between devices on your home network, shows
 the phone's screen in a window, carries sound both ways and offers
 the phone to other programs as a camera and microphone.
 .
 Synchronizacja folderów między telefonem a komputerem: kopiuje je
 bezpośrednio w domowej sieci, pokazuje ekran telefonu w oknie, przenosi
 dźwięk i podaje telefon innym programom jako kamerę i mikrofon.
K
# Ustawienia wirtualnej kamery znikają razem z programem; sam moduł należy do Ubuntu.
cat > $D/DEBIAN/postrm <<'K'
#!/bin/sh
set -e
case "$1" in remove|purge) rm -f /etc/modprobe.d/syncphone.conf /etc/modules-load.d/syncphone.conf ;; esac
K
chmod -R u+rwX,go+rX,go-w $D; chmod 755 $D/DEBIAN/postrm
dpkg-deb --root-owner-group --build $D "$OUT/syncphone_${WER}_amd64.deb" >/dev/null
# Podpis całego pakietu w dodatkowej części, którą dpkg pomija. Po nim program poznaje swoje nowe wersje.
if [ -f keystore.properties ]; then
  wart() { sed -n "s/^$1=//p" keystore.properties; }
  F=$OUT/syncphone_${WER}_amd64.deb; K=$(wart storeFile); case "$K" in /*) ;; *) K=android/$K ;; esac
  (umask 077; HASLO=$(wart storePassword) keytool -importkeystore -noprompt -srckeystore "$K" -srcstorepass:env HASLO -srcalias "$(wart keyAlias)" -destkeystore $W/k.p12 -deststoretype PKCS12 -deststorepass:env HASLO 2>/dev/null
   HASLO=$(wart storePassword) openssl pkcs12 -in $W/k.p12 -nocerts -nodes -passin env:HASLO -out $W/k.pem 2>/dev/null)
  openssl dgst -sha256 -sign $W/k.pem -out $W/_syncphone "$F"; rm -f $W/k.p12 $W/k.pem
  # Program „ar” przepisałby nagłówki pozostałych części i unieważnił podpis, więc dopisujemy ją sami.
  { printf '%-16s%-12s%-6s%-6s%-8s%-10s`\n' _syncphone 0 0 0 100644 "$(stat -c%s $W/_syncphone)"; cat $W/_syncphone; } >> "$F"
fi
P=$W/syncphone-$WER-linux; mkdir $P; cp -r $APP $P/; cp desktop/pakiet/syncphone.desktop desktop/pakiet/zainstaluj.sh desktop/pakiet/FFmpeg-LICENCJA.txt $P/; cp desktop/icon.png $P/syncphone.png; cp -r $M $P/menu; chmod +x $P/zainstaluj.sh
tar czf "$OUT/syncphone-$WER-linux.tar.gz" -C $W "$(basename $P)"
rm -rf "$W"; ls -la "$OUT"
