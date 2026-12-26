# Budowanie ze źródeł

## Potrzebne programy

- JDK 21.
- Android SDK z platformą 36. Wpisz jego położenie do `local.properties`: `sdk.dir=/ścieżka/do/android-sdk`.
- Do pakietów na Linuxa: Eclipse Temurin 21, `dpkg-deb`, `openssl` i ImageMagick (`convert`).

Gradle 8.14.3 pobierze się sam przy pierwszym `./gradlew`. Biblioteki pobierają się z internetu.

## Uruchomienie i testy

```
./gradlew :desktop:run
./gradlew :core:test :desktop:test
./gradlew :android:lintZwyklaRelease
```

`FakePhone.kt` w testach programu na Linuxa udaje telefon, więc wiele rzeczy sprawdzisz bez prawdziwego urządzenia.

## Aplikacja na telefon

```
./gradlew :android:assembleRelease
```

Gotowe pliki są w `android/build/outputs/apk/zwykla/release` i `android/build/outputs/apk/pelna/release`.

### Klucz podpisujący

Klucza celowo nie ma w tej paczce. Bez niego Gradle zbuduje pliki z dopiskiem `unsigned`, których telefon nie zainstaluje.

Obok `README.md` utwórz `keystore.properties`:

```
storeFile=/ścieżka/do/klucza.jks
storePassword=hasło
keyAlias=nazwa
```

Android przyjmie aktualizację tylko z tym samym kluczem co poprzednia wersja. Z nowym kluczem trzeba odinstalować aplikację i połączyć urządzenia od nowa. Nowy klucz utworzysz poleceniem `keytool -genkeypair -keystore klucz.jks -alias nazwa -keyalg EC -validity 10000`.

Tym samym kluczem podpisywany jest pakiet `.deb`, a program rozpoznaje po podpisie swoje nowe wersje.

## Pakiety na Linuxa

Najpierw zbuduj podpisaną aplikację na telefon, bo jedzie w środku pakietu:

```
./gradlew :android:assembleRelease
bash desktop/pakiet/zbuduj.sh /ścieżka/do/temurin-21 katalog-wyjściowy
```

Skrypt używa polecenia `gradle`. Jeśli go nie masz, dodaj do ścieżki dowiązanie o tej nazwie do `gradlew`.

## Nowa wersja

1. Zwiększ `versionCode` i `versionName` w `android/build.gradle.kts` oraz `packageVersion` w `desktop/build.gradle.kts`.
2. Dopisz zmiany w `dokumentacja/historia-zmian.md`.
3. Uruchom testy, zbuduj APK i pakiety.
4. `bash paczka.sh katalog-wyjściowy` składa ZIP ze źródłami, dokumentacją i makietami. Przerywa pracę, jeśli znajdzie w nim klucz lub jego hasło.
