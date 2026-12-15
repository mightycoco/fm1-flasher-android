# FM-1 Flasher for Android

An Android companion for the M-VAVE FM-1, built with Kotlin and Jetpack Compose.

## Current status

The app now has a first pass at its intended structure:

- **Library:** local `.fwsc` files imported from Android's file picker and kept in app-private storage.
- **Browse:** catalogue browser for The Firmware Hub, with search, firmware artwork, maker, version, licence and description.
- **Device:** USB-MIDI device discovery and the read-only firmware identity request.
- **Settings:** catalogue refresh and attribution information.

The catalogue is read from `https://thefirmwarehub.com/catalog.json`, with a descriptive User-Agent and a maximum refresh frequency of once per 24 hours. Cached catalogue data remains available offline. The catalogue's compilation is CC BY 4.0; firmware artwork and maker-authored descriptions remain the property of their respective authors. The app credits The Firmware Hub and displays maker names.

**Not implemented yet:** downloading a selected catalogue package into the library, package SHA-256 verification, backup/read-flash, and firmware writing. The Flash action is intentionally absent until those steps are implemented and tested.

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
