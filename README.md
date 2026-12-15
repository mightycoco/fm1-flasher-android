# FM-1 Flasher for Android

An Android companion for the M-VAVE FM-1, built with Kotlin and Jetpack Compose.

## Current status

The app now has a first pass at its intended structure:

- **Library:** local `.fwsc` files imported from Android's file picker and kept in app-private storage.
- **Browse:** catalogue browser for The Firmware Hub, with search, firmware artwork, maker, version, licence and description. A selected firmware can be downloaded from its maker's GitHub release into the local Library.
- **Device:** USB-MIDI device discovery, read-only firmware identity request, guarded download-mode test, and a high-resolution flash-map UI foundation. The map renderer supports individual sectors, region types, erase/write/verify states and per-sector progress; it remains empty until real flash geometry and contents can be read from the device. The test sends only the documented soft-download SysEx (`F0 22 24 35 7D F7`) and checks for the ROM download-mode USB device (`4C4A:8057`, `WL82 UBOOT1.00`). It does not read or write flash.
- **Settings:** catalogue refresh and attribution information.

The catalogue is read from `https://thefirmwarehub.com/catalog.json`, with a descriptive User-Agent and an 8 MiB size limit. The raw JSON is stored in app-private SharedPreferences together with the last successful fetch timestamp. On app launch, the cached catalogue is loaded immediately; a background refresh runs only when the cache is missing, invalid, or at least 24 hours old. Settings provides a manual **Force reload online catalogue** action that bypasses the age check. A failed download or invalid response leaves the previous cache untouched.

Firmware artwork thumbnails are cached separately on disk by Coil (up to 150 MiB), so previously viewed artwork can be reused offline. The catalogue's compilation is CC BY 4.0; firmware artwork and maker-authored descriptions remain the property of their respective authors. The app credits The Firmware Hub and displays maker names.

Downloads resolve the selected maker's GitHub release through the GitHub Releases API. The app accepts exactly one matching `.fwsc` asset, checks its size against the catalogue, streams it into a temporary file, verifies the complete SHA-256, and only then moves it into the local Library. The Hub's `pkg` mirror path is not used as a download source.

**Not implemented yet:** backup/read-flash and firmware writing. The download-mode test is not a flash operation; it only asks supported running firmware to reboot into the chip's ROM USB download mode. The Flash action is intentionally absent until the USB/SCSI transport, read-back, backup and write verification have been implemented and tested.

## Build

- Android SDK 36
- JDK 17
- Gradle 8.11.1

```sh
gradle assembleDebug
```

## Firmware Hub attribution

Firmware list: The Firmware Hub – https://thefirmwarehub.com

Catalogue compilation: CC BY 4.0. Firmware artwork, descriptions and firmware packages belong to their respective makers and retain their own licences. This app does not claim ownership of those materials.

## Safety

No flash-writing command is implemented. Do not treat this development build as a flasher.
