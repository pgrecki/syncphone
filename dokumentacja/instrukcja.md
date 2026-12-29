# Instrukcja używania

## Czego potrzebujesz

- Telefon z Androidem 11 lub nowszym.
- Laptop 64-bitowy z Ubuntu 20.04, Debianem 11 lub nowszym. Na innych dystrybucjach użyj paczki `.tar.gz`.
- Wspólna sieć domowa. Poza domem urządzenia się nie łączą.

## Instalacja

**Laptop:** w folderze z pobranym plikiem uruchom `sudo apt install ./syncphone_3.1.1_amd64.deb`. Bez uprawnień administratora rozpakuj `syncphone-3.1.1-linux.tar.gz` i uruchom `./zainstaluj.sh`. Usuwa się go poleceniem `./zainstaluj.sh --usun`.

**Telefon:** są dwa wydania. Można przechodzić między nimi bez utraty połączenia i folderów.

| Wydanie | Jak zainstalować | Różnica |
|---|---|---|
| `SyncPhone-3.1.1.apk` | Otwórz plik na telefonie | Bez powiadomień z telefonu na laptopie i bez sterowania telefonem z laptopa |
| `SyncPhone-3.1.1-pelna.apk` | Kablem: `adb install -r SyncPhone-3.1.1-pelna.apk` | Wszystkie funkcje |

Skąd podział: Google Play Protect blokuje instalację spoza sklepu, gdy aplikacja ma dostęp do powiadomień albo ułatwień dostępu.

**Łączenie:** otwórz łączenie na laptopie i zeskanuj kod QR telefonem. Urządzenia pamiętają się, dopóki ich nie odłączysz.

## Codzienne używanie

- **Foldery:** folder z automatyczną synchronizacją jest taki sam po obu stronach. Plik usunięty po jednej stronie trafia po drugiej do kosza na 30 dni. Gdy ten sam plik zmieni się w dwóch miejscach, zostają obie wersje.
- **Postęp:** procent przy folderze dotyczy wszystkich kopiowanych plików, a nie jednego zdjęcia. Równy procent wymaga wersji 2.7 na obu urządzeniach.
- **Oglądanie zdjęć:** kliknij zdjęcie, żeby otworzyć je w programie. Następne i poprzednie są pod strzałkami na ekranie, a na telefonie także po przesunięciu palcem. Na laptopie działają też klawisze ← i →, a Esc zamyka podgląd. Kółko myszy, dwuklik albo rozsunięcie palców powiększa. Przyciski u góry wysyłają zdjęcie albo otwierają je w innym programie. Zdjęcia HEIC z niektórych telefonów laptop może otworzyć tylko w innym programie.
- **Oglądanie filmów:** kliknij film, a zacznie grać w programie. Strzałki na ekranie działają tak jak przy zdjęciach. Laptop: kliknięcie albo spacja zatrzymuje, dwuklik albo F włącza pełny ekran, Shift z ← lub → przewija o 10 sekund, ↑ i ↓ zmieniają głośność, a M wycisza. Telefon: stuknięcie pokazuje przyciski, a dwa szybkie stuknięcia po lewej lub prawej stronie przewijają o 10 sekund. Gdy filmu nie da się odtworzyć, pojawi się przycisk „Otwórz inaczej”.
- **Wysyłanie:** na laptopie kliknij plik prawym przyciskiem i wybierz „Wyślij na telefon”. Na telefonie użyj „Udostępnij”.
- **Osoby:** folder możesz udostępnić komuś w tej samej sieci, do oglądania albo dodawania.
- **Na żywo:** ekran telefonu w oknie laptopa, dźwięk w jedną lub drugą stronę, telefon jako kamera i mikrofon, sterowanie laptopem z telefonu.
- **Ekran laptopa na telefonie:** w telefonie wybierz „Na żywo” → „Zobacz ekran laptopa”. Za pierwszym razem na laptopie kliknij „Zezwól”, a w oknie systemu włącz „Zdalne sterowanie” i kliknij „Udostępnij”. Potem telefon łączy się już sam. Laptop musi być włączony i odblokowany.
- **Przyciski powiadomień laptopa:** na laptopie otwórz „Ustawienia”, włącz „Pokazuj powiadomienia komputera na telefonie”, a potem „Przyciski powiadomień na telefonie”. Wyloguj się z Ubuntu i zaloguj ponownie. Potrzebny jest GNOME 46 lub nowszy (Ubuntu 24.04). Telefon pokazuje najwyżej trzy przyciski, a zablokowany najpierw prosi o odblokowanie. „Otwórz i pokaż ekran” pozwala odpisać przez ekran laptopa.
- **Rozmowy:** laptop działa jak zestaw głośnomówiący. Wymaga PipeWire 1.4 (Ubuntu 25.10 lub nowsze) i telefonu sparowanego przez Bluetooth.
- **Reguły:** na przykład muzyka cichnie, gdy ktoś dzwoni, albo laptop blokuje się, gdy odejdziesz z telefonem. Na początku wszystkie są wyłączone.

## Ekran laptopa na telefonie

| Co robisz | Co się dzieje na laptopie |
|---|---|
| Stuknięcie, dwa szybkie stuknięcia | Kliknięcie, dwuklik |
| Przytrzymanie i puszczenie albo stuknięcie dwoma palcami | Prawy przycisk myszy |
| Przytrzymanie i przesunięcie | Przeciąganie, zaznaczanie |
| Przesunięcie jednym palcem | Przewijanie, a po powiększeniu przesuwanie obrazu |
| Rozsunięcie dwóch palców | Powiększenie |
| Przesunięcie dwoma palcami | Przewijanie |
| „Pisz” | Tekst z telefonu trafia od razu do programu. „Ctrl”, „Alt” i „Super” działają z następnym klawiszem, na przykład Ctrl i litera C |
| Głośniczek | Dźwięk laptopa na telefonie: włącz albo wycisz |

Przycisk z rogami obraca obraz na cały ekran telefonu. Przy kilku monitorach obok jest przycisk do przełączania między nimi. Podgląd zakończysz też na laptopie, w „Na żywo”. Zgodę cofniesz w „Ustawieniach” laptopa.

## Menu ikony przy zegarze

- Nazwa telefonu i bateria.
- „Wyślij pliki na telefon…”.
- „Znajdź telefon” dzwoni przez pół minuty, także przy wyciszonym telefonie. W tym czasie w menu jest „Zatrzymaj dzwonienie”.
- „Wycisz telefon” przełącza dzwonek na wibracje. Ptaszek oznacza, że telefon jest wyciszony.
- „Więcej”: otwarcie strony na telefonie, rozmowy, skupienie, reguły, wstrzymanie synchronizacji i zakończenie programu.

Gdy telefon jest poza siecią, jego pozycje są szare.

## Język
Program mówi po polsku i po angielsku. Bierze język urządzenia, a gdy go nie zna, wybiera angielski. Możesz to zmienić w „Ustawienia” → „Język / Language”, osobno na telefonie i na laptopie. Nazwa w menu programów idzie za językiem systemu.

## Aktualizacja

Pobierz nowy plik `.deb` do folderu pobranych plików. SyncPhone sam zaproponuje instalację, a potem zaktualizuje telefon przez Wi-Fi.

## Gdy coś nie działa

- **Urządzenia się nie widzą:** odblokuj w zaporze laptopa port 47321, TCP i UDP.
- **Nie ma ikony przy zegarze:** czyste GNOME wymaga rozszerzenia AppIndicator. Ubuntu ma je od razu.
- **Nie ma „Wyślij na telefon” w Plikach:** zainstaluj `python3-nautilus` i uruchom `nautilus -q`.
- **Przełącznik zgody w telefonie jest szary:** w informacjach o aplikacji wybierz „Zezwól na ustawienia z ograniczeniami”.
- **Telefon pokazuje ekran laptopa, ale nie klika:** w oknie zgody na laptopie „Zdalne sterowanie” było wyłączone. Stuknij „Połącz” w telefonie i włącz je.
- **Ekran laptopa się nie pokazuje:** na laptopie potrzebne są PipeWire i portal pulpitu. Ubuntu 22.04 i nowsze ma je od razu.
- **Laptop zablokowany:** z telefonu nie da się go odblokować. Obraz wraca po odblokowaniu na miejscu.
- **Telefon nie daje się wyciszyć:** sprawdź, czy nie ma włączonego trybu „Nie przeszkadzać”.
