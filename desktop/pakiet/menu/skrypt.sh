#!/bin/sh
# Zapas dla Plików bez dodatku python3-nautilus: menu Skrypty > Wyślij na telefon.
exec /opt/syncphone/bin/syncphone --wyslij "$@"
