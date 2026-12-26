#!/bin/sh
# Instaluje SyncPhone tylko dla bieżącego użytkownika, bez uprawnień administratora.
set -e
cd "$(dirname "$0")"
CEL="$HOME/.local/opt/syncphone"
D="$HOME/.local/share"
MENU="nautilus-python/extensions/syncphone.py caja-python/extensions/syncphone.py nemo/actions/syncphone.nemo_action Thunar/sendto/syncphone.desktop kio/servicemenus/syncphone.desktop"
if [ "$1" = "--usun" ]; then
    for k in $MENU; do rm -f "$D/$k"; done
    rm -f "$D/nautilus/scripts/Wyślij na telefon"
    rm -rf "$CEL" "$HOME/.local/share/applications/syncphone.desktop" "$HOME/.local/share/icons/hicolor/512x512/apps/syncphone.png" "$HOME/.config/autostart/syncphone.desktop"
    echo "Usunięto program. Twoje pliki i ustawienia zostały."
    [ -f /etc/modprobe.d/syncphone.conf ] && echo "Wirtualną kamerę usuniesz tak: sudo rm /etc/modprobe.d/syncphone.conf /etc/modules-load.d/syncphone.conf"
    exit 0
fi
mkdir -p "$HOME/.local/opt" "$HOME/.local/share/applications" "$HOME/.local/share/icons/hicolor/512x512/apps"
rm -rf "$CEL"; cp -r syncphone "$CEL"
cp syncphone.png "$HOME/.local/share/icons/hicolor/512x512/apps/"
sed "s|/opt/syncphone/bin/syncphone|\"$CEL/bin/syncphone\"|" syncphone.desktop > "$HOME/.local/share/applications/syncphone.desktop"
# Pozycja „Wyślij na telefon” w menedżerach plików.
for k in $MENU; do
    f="$D/$k"
    case "$f" in
        *.py) z=menu/syncphone-nautilus.py ;;
        *.nemo_action) z=menu/syncphone.nemo_action ;;
        */Thunar/*) z=menu/syncphone-thunar.desktop ;;
        *) z=menu/syncphone-dolphin.desktop ;;
    esac
    mkdir -p "$(dirname "$f")"
    sed "s|/opt/syncphone/bin/syncphone --wyslij|$CEL/bin/syncphone --wyslij|" "$z" > "$f"
    chmod +x "$f"
done
mkdir -p "$D/nautilus/scripts"
sed "s|/opt/syncphone/bin/syncphone|\"$CEL/bin/syncphone\"|" menu/skrypt.sh > "$D/nautilus/scripts/Wyślij na telefon"
chmod +x "$D/nautilus/scripts/Wyślij na telefon"
echo "Gotowe. SyncPhone jest w menu aplikacji."
echo "Żeby zobaczyć „Wyślij na telefon” w menu plików, zamknij menedżer plików i otwórz go ponownie."
