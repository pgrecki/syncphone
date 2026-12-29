# SyncPhone

**Polski** · [English](README.en.md)

Aplikacja na Androida i Linuxa, która łączy telefon z laptopem w domowej sieci: synchronizuje foldery, wysyła pliki, przenosi obraz, dźwięk, powiadomienia i rozmowy oraz wykonuje reguły na obu urządzeniach.

Urządzenia łączą się bezpośrednio. Nie ma serwera ani konta.

- [Instrukcja używania](dokumentacja/instrukcja.md)
- [Budowanie ze źródeł](dokumentacja/budowanie.md)
- [Jak to działa w środku](dokumentacja/architektura.md)
- [Historia zmian](dokumentacja/historia-zmian.md)
- [Makiety](makiety/index.html): otwórz ten plik w przeglądarce

| Folder | Co zawiera |
|---|---|
| `core` | Wspólny rdzeń bez interfejsu: łączenie, synchronizacja, reguły, protokół |
| `shared` | Wspólne ekrany (Compose), używane na telefonie i laptopie |
| `desktop` | Program na Linuxa i skrypty pakietów w `desktop/pakiet` |
| `android` | Aplikacja na telefon, w wydaniach zwykłym i pełnym |
| `dokumentacja` | Opis dla użytkownika i programisty |
| `makiety` | Projekty ekranów, od pierwszych szkiców do wersji 3.0 |

## Licencja

Copyright (C) 2026 pgrecki

SyncPhone jest wolnym oprogramowaniem na licencji [GNU General Public License w wersji 3](LICENSE) (GPL-3.0). Program jest udostępniany bez żadnej gwarancji.

Czcionka Figtree ma własną licencję, [SIL Open Font License](desktop/src/main/resources/font/OFL.txt). Biblioteki używane przez program zachowują swoje licencje; FFmpeg opisuje [osobny plik](desktop/pakiet/FFmpeg-LICENCJA.txt).
