# FM-1 Flasher for Android

An Android companion for the M-VAVE FM-1, built with Kotlin and Jetpack Compose.

## Current status

The app now has a first pass at its intended structure:

- **Library:** local `.fwsc` files imported from Android's file picker and kept in app-private storage.
- **Browse:** catalogue browser for The Firmware Hub, with search, firmware artwork, maker, version, licence and description. A selected firmware can be downloaded from its maker's GitHub release into the local Library.
- **Device:** USB-MIDI discovery and identity, guarded download-mode entry, verified flash backups, guarded FM-1 firmware installation from a local `.fwsc` package, and bootloader identification from verified flash contents. For a positively identified FM-1, the Device screen can install or update the FM-1-specific m-bootloader 3.1 image. The app checks package checksums, model, flash chip, encrypted application-table entries, and declared resource ranges. Before an install it reads the 1 MiB flash twice, checks the chip CRC32, and durably saves a `.bin` recovery backup and JSON metadata. It only erases changed 4 KiB sectors between `0x04000` and `0xFEFFF`; the first 16 KiB (bootloader) and final 4 KiB (factory data) are protected. Every sector is read back, with one retry on mismatch, and a final whole-chip CRC32 is checked. The user can export backups through Android's document picker.
- **Settings:** app update checks, catalogue refresh and attribution information.

The catalogue is read from `https://thefirmwarehub.com/catalog.json`, with a descriptive User-Agent and an 8 MiB size limit. The raw JSON is stored in app-private SharedPreferences together with the last successful fetch timestamp. On app launch, the cached catalogue is loaded immediately; a background refresh runs only when the cache is missing, invalid, or at least 24 hours old. Settings provides a manual **Force reload online catalogue** action that bypasses the age check. A failed download or invalid response leaves the previous cache untouched.

Firmware artwork thumbnails are cached separately on disk by Coil (up to 150 MiB), so previously viewed artwork can be reused offline. The catalogue's compilation is CC BY 4.0; firmware artwork and maker-authored descriptions remain the property of their respective authors. The app credits The Firmware Hub and displays maker names.

Downloads resolve the selected maker's GitHub release through the GitHub Releases API. The app accepts exactly one matching `.fwsc` asset, checks its size against the catalogue, streams it into a temporary file, verifies the complete SHA-256, and only then moves it into the local Library. The Hub's `pkg` mirror path is not used as a download source.

**Important development status:** firmware and bootloader installation have not yet been tested on physical FM-1 hardware through this Android app. The dedicated bootloader operation first saves the same verified full-flash backup, plans the FM-1 BANKCB image using the unit's own boot records and configuration, preserves the chip-key record, writes only changed 4 KiB sectors within `0x00000–0x03FFF`, and verifies sector read-back plus the complete flash CRC32. It refuses ambiguous board identification, damaged boot-area tables, unsupported chip keys, and damaged chip-key configuration records. Firmware packages with resources that do not have a safe, verifiable destination remain rejected; firmware installation still protects the bootloader and factory-data regions. The shared `0xB36014` chip is accepted only when the current flash layout positively identifies an FM-1. The backup remains in app-private storage unless exported. A power loss during programming may still require the device's bootloader recovery mode; keep the verified backup and a reliable power connection.

The firmware package parser and flash-planning/protocol logic are adapted and reimplemented in Kotlin from [jvitkauskas/m-flasher](https://github.com/jvitkauskas/m-flasher). The project also bundles its M-Flasher RAM loader images; the upstream notice attributes those images to [tidelands/m-bootloader](https://github.com/tidelands/m-bootloader). Both are MIT-licensed; see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) for attribution and license text.

There is no automated upstream watcher. When asked, compare [jvitkauskas/m-flasher](https://github.com/jvitkauskas/m-flasher) with this Android implementation for relevant fixes to package parsing, hardware compatibility, recovery, and write verification. Review and test applicable changes before porting them; upstream code should not be copied automatically because this app has its own Kotlin/Android transport and safety constraints.

## Build

- Android SDK 36
- JDK 17
- Gradle 8.11.1

```sh
gradle assembleDebug
```

## Releasing and updating the app

Configure the repository Actions secrets `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD` with the persistent signing key used for the app. Keep the original keystore and passwords safe: Android requires the same signing key for future updates.

`ANDROID_KEYSTORE_BASE64` must be the Base64 encoding of the keystore file's binary contents, not its path or a Base64-encoded text file. On Windows PowerShell, get the value with:

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes(".\fm1-flasher-signing.jks"))
```

Copy the output into the `ANDROID_KEYSTORE_BASE64` Actions secret. The workflow checks that the decoded keystore can be opened with the supplied store password and key alias before building.

After a successful **Android CI** run on `main`, the release workflow runs automatically and creates a **minor** release. It ignores the CI run for its own version commit to avoid creating releases in a loop. To create a major release manually, open **Actions → Release Android APK → Run workflow**, select the `main` branch, and choose **major** (manual **minor** runs are also available). The workflow updates `versionName` and `versionCode` in `app/build.gradle.kts`, builds and signs the APK, pushes the version commit and tag, and publishes the APK with a SHA-256 checksum on GitHub Releases.

In the installed app, open **Settings → Check for updates**. If a newer release is available, choose **Download and install**. Android may first ask you to allow FM-1 Flasher to install apps; enable that permission, return to the app, and tap the install button again. Review and confirm the installation in Android's installer.

The app's application ID is now the same for debug and release builds so signed CI builds can update in place. The older CI debug APK used a separate application ID; install the first release as a new app and remove the old debug app separately if desired. Pull-request APKs without repository signing secrets use a temporary key and cannot update the signed release.

Local `gradle assembleDebug` builds that do not receive the persistent signing credentials use Android's local debug key, so they cannot update an APK signed by GitHub.

## Firmware Hub attribution

Firmware list: The Firmware Hub – https://thefirmwarehub.com

Catalogue compilation: CC BY 4.0. Firmware artwork, descriptions and firmware packages belong to their respective makers and retain their own licences. This app does not claim ownership of those materials.

## Safety

Firmware installs preserve the first `0x4000` bytes containing the bootloader and the last `0x1000` bytes containing factory data. A verified full-flash backup is saved before the first sector erase. Keep the FM-1 connected and powered until the app reports successful sector read-back and final CRC verification. The separate bootloader installer is the only operation allowed to write the first 16 KiB. It uses the pinned FM-1 m-bootloader 3.1 image and preserves the unit's boot configuration and chip-key record. Official M-VAVE firmware updates may restore the stock bootloader; the app detects that state again on the next verified flash inspection. Backups are saved in app-private storage first and should be exported to durable storage.
