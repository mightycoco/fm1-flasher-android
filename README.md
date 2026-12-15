# FM-1 Flasher for Android

An Android companion for the M-VAVE FM-1, built with Kotlin and Jetpack Compose.

## Current status

The app now has a first pass at its intended structure:

- **Library:** local `.fwsc` files imported from Android's file picker and kept in app-private storage.
- **Browse:** catalogue browser for The Firmware Hub, with search, firmware artwork, maker, version, licence and description. A selected firmware can be downloaded from its maker's GitHub release into the local Library.
- **Device:** USB-MIDI device discovery and the read-only firmware identity request.
- **Settings:** catalogue refresh and attribution information.

The catalogue is read from `https://thefirmwarehub.com/catalog.json`, with a descriptive User-Agent and an 8 MiB size limit. The raw JSON is stored in app-private SharedPreferences together with the last successful fetch timestamp. On app launch, the cached catalogue is loaded immediately; a background refresh runs only when the cache is missing, invalid, or at least 24 hours old. Settings provides a manual **Force reload online catalogue** action that bypasses the age check. A failed download or invalid response leaves the previous cache untouched.

Firmware artwork thumbnails are cached separately on disk by Coil (up to 150 MiB), so previously viewed artwork can be reused offline. The catalogue's compilation is CC BY 4.0; firmware artwork and maker-authored descriptions remain the property of their respective authors. The app credits The Firmware Hub and displays maker names.

Downloads resolve the selected maker's GitHub release through the GitHub Releases API. The app accepts exactly one matching `.fwsc` asset, checks its size against the catalogue, streams it into a temporary file, verifies the complete SHA-256, and only then moves it into the local Library. The Hub's `pkg` mirror path is not used as a download source.

**Not implemented yet:** backup/read-flash and firmware writing. The Flash action is intentionally absent until those steps are implemented and tested.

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
