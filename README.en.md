# SyncPhone

[Polski](README.md) · **English**

**Your Android phone and your Linux laptop, finally on speaking terms.** Photos land on your laptop by themselves, your phone's screen opens in a window, and your laptop can pick up phone calls. It all happens directly over your home Wi‑Fi, with no cloud, no server and no account.

![The SyncPhone folders screen on a laptop](makiety/obrazy/V1-KompStart-Jasny.png)

## Why it's fun

- **Folders that keep themselves in sync.** Changes travel both ways. Deleted files wait in the trash for 30 days, and if you edit the same file in two places, both versions are kept.
- **Watch it right there.** Photos and videos open inside the app, on both devices.
- **Send anything in two clicks.** Right-click a file on the laptop, or tap Share on the phone.
- **See and control your phone on the laptop.** Its screen opens in a window, with sound.
- **Use your phone as a webcam and microphone** in the apps on your laptop.
- **See and use your laptop from your phone.** Its screen appears on the phone: tap to click, pinch to zoom, type, and turn its sound on or off.
- **Use your phone as a remote.** It becomes a touchpad, a keyboard, a music remote and a slide clicker.
- **Take phone calls on the laptop**, through its own microphone and speakers.
- **Read and answer phone notifications** without reaching for the phone.
- **Set up rules.** Music gets quieter when someone calls, or the laptop locks when you walk away with your phone. They are all off until you turn them on.
- **Find a lost phone.** It rings for half a minute, even when muted.

![Live screen: the phone's screen, camera and sound on the laptop](makiety/obrazy/V2-KompNaZywo-Ciemny.png)

<p>
  <img src="makiety/obrazy/V1-TelStart-Jasny.png" width="260" alt="Folders on the phone">
  <img src="makiety/obrazy/V3-TelTouchpad-Ciemny.png" width="260" alt="The phone as a touchpad for the laptop">
</p>

The pictures are design mockups, so details in the app may differ.

The app speaks **English and Polish**. It follows your device's language, and you can switch it in Settings.

## Private by design

Devices pair with a QR code and talk directly to each other over TLS 1.3. SyncPhone only connects to private network addresses, so it works at home and not over the internet.

## What you need

- A phone with Android 11 or newer.
- A 64-bit (x86-64) laptop with Ubuntu 20.04, Debian 11 or newer. For other distributions, use the `.tar.gz` package.
- Both devices on the same home network.
- For phone calls only: PipeWire 1.4 (Ubuntu 25.10 or newer) and the phone paired over Bluetooth.

## Install

Download the files from [Releases](https://github.com/pgrecki/syncphone/releases).

### 1. Laptop

On Ubuntu or Debian, run this in the folder with the downloaded file:

```
sudo apt install ./syncphone_3.1.1_amd64.deb
```

On other distributions, or without administrator rights:

```
tar xzf syncphone-3.1.1-linux.tar.gz
cd syncphone-3.1.1-linux
./zainstaluj.sh
```

To remove that version, run `./zainstaluj.sh --usun`.

### 2. Phone

There are two editions. You can switch between them without losing your pairing or folders.

| File | How to install | What you get |
|---|---|---|
| `SyncPhone-3.1.1.apk` | Open it on the phone | Everything except phone notifications on the laptop and controlling the phone from the laptop |
| `SyncPhone-3.1.1-pelna.apk` (full) | Over USB with [adb](https://developer.android.com/tools/adb): `adb install -r SyncPhone-3.1.1-pelna.apk` | Everything |

Why two? Google Play Protect blocks apps from outside the store that can read notifications or use accessibility features. The full edition needs both.

### 3. Pair them

Open pairing on the laptop and scan the QR code with the phone. They remember each other from then on.

### Updates

Download the new `.deb` to your downloads folder. SyncPhone offers to install it, then updates the phone over Wi‑Fi.

## If something doesn't work

- **The devices can't see each other:** allow port 47321, both TCP and UDP, in the laptop's firewall.
- **No icon next to the clock:** plain GNOME needs the AppIndicator extension. Ubuntu already has it.
- **No "Send to phone" in the Files app:** install `python3-nautilus` and run `nautilus -q`.
- **A permission switch on the phone is greyed out:** open the app's info page in Android settings and choose "Allow restricted settings".

## Build it yourself

SyncPhone is written in Kotlin with Compose Multiplatform. With JDK 21 and the Android SDK (platform 36) installed, and the SDK path set in `local.properties`:

```
./gradlew :desktop:run
./gradlew :core:test :desktop:test
```

The detailed docs are in Polish: [user guide](dokumentacja/instrukcja.md), [building](dokumentacja/budowanie.md), [architecture](dokumentacja/architektura.md) and [changelog](dokumentacja/historia-zmian.md).

## License

Copyright (C) 2026 pgrecki

SyncPhone is free software under the [GNU General Public License, version 3](LICENSE) (GPL-3.0). It comes with no warranty.

The Figtree font is under the [SIL Open Font License](desktop/src/main/resources/font/OFL.txt). Libraries keep their own licenses.
