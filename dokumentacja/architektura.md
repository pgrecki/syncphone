# Jak to działa w środku

Całość jest w Kotlinie, a ekrany w Compose Multiplatform. Rdzeń nie wie nic o systemie: to, czego potrzebuje, opisuje interfejs `Env` w `Model.kt`. Telefon i laptop mają własne wersje tego interfejsu (`PhoneEnv` w `Hub.kt`, `Main.kt` na laptopie).

## Rdzeń (`core`)

| Plik | Rola |
|---|---|
| `Node.kt` | Serce programu: połączenia, wiadomości, kolejka synchronizacji, stan dla interfejsu |
| `Identity.kt` | Klucz i certyfikat urządzenia |
| `Discovery.kt` | Szukanie urządzeń w sieci |
| `Wire.kt` | Protokół: wiadomość `Msg` i połączenie `Conn` |
| `Plan.kt` | Decyzja, co zrobić z każdym plikiem |
| `Store.kt` | Pliki folderu na dysku, skróty, wersje i kosz |
| `Rules.kt` | Reguły i ich wykonywanie |
| `Live.kt` | Obraz, dźwięk i sterowanie na żywo |
| `Model.kt` | Ustawienia i stan |
| `Lang.kt` | Język: `tr("po polsku", "in English")` przy każdym tekście, a wybór w pliku `jezyk` obok ustawień |

## Łączenie i zaufanie

- Każde urządzenie tworzy własny klucz i certyfikat. Jego identyfikator to skrót SHA-256 certyfikatu.
- Połączenia używają TLS 1.3. Certyfikaty są samopodpisane, więc o zaufaniu decyduje identyfikator zapamiętany przy parowaniu.
- Program przyjmuje i otwiera połączenia tylko z adresami prywatnymi. Port to 47321: TCP dla danych, UDP do szukania. Pakiety szukania podają tylko adres i niczego nie potwierdzają.
- `mine` odróżnia moje urządzenia od urządzeń innych osób. Sterowanie, schowek, powiadomienia, reguły, dzwonienie i wyciszanie działają tylko między moimi.

## Protokół

Wiadomość to długość i JSON, po których mogą iść surowe bajty pliku. Pole `t` mówi, o co chodzi. Obie strony co pewien czas wysyłają `ping` i dostają `pong` z baterią, stanem wyciszenia i wersją programu. Starsza wersja odrzuca nieznaną wiadomość kodem `bad`, a interfejs prosi wtedy o aktualizację.

## Synchronizacja

`plan()` porównuje trzy stany: mój, drugiej strony i ostatni wspólny. Dzięki temu odróżnia plik nowy od usuniętego.

- Brak wspólnego stanu nigdy nie prowadzi do usunięcia pliku.
- Gdy obie strony zmieniły ten sam plik, nowsza wersja zostaje pod swoją nazwą, a druga obok jako kopia.
- Usunięte i zastąpione pliki leżą w koszu 30 dni.
- Znacznik w podfolderze `.syncphone` pozwala odróżnić pusty folder od odłączonego dysku.

Postęp liczy strona, która prowadzi synchronizację, i razem z prośbą o plik wysyła drugiej stronie stan całego przebiegu (`Run` w `Wire.kt`). Dzięki temu oba ekrany pokazują to samo. Po zerwaniu sieci licznik rusza od miejsca, w którym stanął.

## Laptop (`desktop`)

| Plik | Rola |
|---|---|
| `Main.kt` | Start, okno, menu ikony |
| `Bus.kt` | D-Bus: ikona i menu przy zegarze, powiadomienia, portale |
| `Telephone.kt` | Rozmowy przez Bluetooth i PipeWire |
| `Control.kt`, `Video.kt`, `LiveDesk.kt`, `LivePicture.kt` | Sterowanie, obraz i dźwięk |
| `ScreenOut.kt`, `PipeStream.kt` | Ekran laptopa dla telefonu: przechwytywanie i kodowanie |
| `Film.kt` | Odtwarzacz filmów i ich miniatury, na bibliotekach FFmpeg |
| `VirtualCamera.kt`, `CameraDesk.kt` | Telefon jako kamera |
| `Cards.kt`, `Focus.kt`, `Radio.kt` | Karty na pulpicie, skupienie, blokada po odejściu |
| `Mirror.kt`, `PhoneNotes.kt` | Powiadomienia w obie strony |
| `NoteButtons.kt`, `resources/rozszerzenie` | Rozszerzenie GNOME, które naciska przyciski cudzych powiadomień. Program dostaje sygnał od samego GNOME, bo podrobiony od innego programu jest odrzucany. Usługa `pl.syncphone.Przyciski` jest widoczna tylko w sesji użytkownika, a telefon może nacisnąć wyłącznie to, co wcześniej dostał |
| `Updater.kt` | Rozpoznanie i instalacja nowej wersji |

Menu ikony używa standardów StatusNotifierItem i dbusmenu, a rysuje je sam pulpit. Dlatego w Ubuntu ikonki pozycji są po prawej stronie. Panel potrafi przegapić sygnał o zmianie, więc przy otwieraniu menu program sprawdza, którą jego wersję panel ostatnio pobrał.

Dane programu są w `~/.local/share/syncphone`. Zmienna `SYNCPHONE_DATA` wskazuje inne miejsce, a `SYNCPHONE_LOG=1` włącza dziennik w terminalu.

### Ekran laptopa na telefonie

Strumień `DESKTOP` w `Live.kt` niesie obraz do telefonu, a wiadomości z telefonu wracają tym samym połączeniem do `Control`. Pełna klatka H.264 zaczyna się od czterech bajtów z szerokością i wysokością, dzięki czemu telefon ustawia dekoder bez dodatkowych pytań.

- **Wayland:** jedna sesja portalu RemoteDesktop daje i mysz, i ekran. Obraz przychodzi z PipeWire (`PipeStream`, przez JNA) tylko wtedy, gdy coś się zmieniło. Portal oddaje token, więc następnym razem nie pyta. Tokenu nie zapamiętujemy, gdy użytkownik pozwolił tylko patrzeć, bo wtedy nie dałoby się już włączyć sterowania.
- **X11:** obraz pobiera `x11grab` z FFmpeg, kolejne zdjęcia są porównywane, a kursor dorysowujemy sami, bo użyta odmiana FFmpeg go nie obsługuje.
- **Koder:** libopenh264, najwyżej 1920 punktów na dłuższym boku i 30 klatek na sekundę. Po ostatniej zmianie obraz jest kodowany jeszcze kilka razy, żeby tekst był ostry. Potem nieruchomy ekran nic nie wysyła.
- **Zgody:** `viewers` w konfiguracji to telefony, które mogą widzieć ekran. Zgoda na sam touchpad (`controllers`) do tego nie wystarcza.
- **Stary laptop:** wersja sprzed 3.0 nie zna tej prośby i milczy, więc po ośmiu sekundach telefon proponuje aktualizację.

Dotyk zamienia na wiadomości funkcja `touches` w `DesktopScreen.kt`, a położenie i powiększenie obrazu liczy `Lens`. Miejsca są ułamkami ekranu od 0 do 1, więc rozdzielczość laptopa nie ma znaczenia.

### Filmy

Wspólne ekrany znają tylko interfejs `Movie` z `Host.kt`. Na laptopie `Film` ma trzy wątki: jeden czyta plik, drugi dekoduje obraz, trzeci dźwięk. Czas odmierza głośnik, bo tylko on wie, co już słychać, a obraz się do niego dopasowuje i w razie potrzeby gubi klatki. Każde przewinięcie zwiększa `epoch`, więc wszystko, co zostało ze starego miejsca, przepada. Dźwięk idzie przez `libpulse-simple`, a bez niej przez ALSA. Pliki przychodzą też od innych osób, dlatego odtwarzacz otwiera tylko zwykłe formaty filmów, bez list odtwarzania i adresów sieciowych.

## Telefon (`android`)

| Plik | Rola |
|---|---|
| `Hub.kt` | Rdzeń w telefonie, usługa w tle, dzwonek do szukania |
| `MainActivity.kt`, `ShareActivity.kt`, `AskActivity.kt` | Ekrany, „Udostępnij” i pytania |
| `Automation.kt`, `Calls.kt` | Reguły, wyciszanie, połączenia i SMS-y |
| `LivePhone.kt`, `VideoCoder.kt` | Ekran, kamera i dźwięk |
| `DeskView.kt` | Ekran laptopa: sprzętowy dekoder i obraz |
| `PhoneMovie.kt` | Odtwarzacz filmów (wbudowany w Androida `MediaPlayer`) i ich miniatury |
| `LaptopNotes.kt` | Powiadomienia z laptopa i ich przyciski |
| `ControlService.kt`, `NoteService.kt` | Sterowanie telefonem i powiadomienia, tylko w wydaniu pełnym |
| `Updater.kt` | Instalacja wersji otrzymanej z laptopa |
