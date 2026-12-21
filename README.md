# FM-1 Flasher for Android

An Android companion for the M-VAVE FM-1, built with Kotlin and Jetpack Compose.

## Current status

The app now has a first pass at its intended structure:

- **Library:** local `.fwsc` files imported from Android's file picker and kept in app-private storage.
- **Browse:** catalogue browser for The Firmware Hub, with search, firmware artwork, maker, version, licence and description. A selected firmware can be downloaded from its maker's GitHub release into the local Library.
- **Device:** USB-MIDI discovery and identity, guarded download-mode entry, USB mass-storage Bulk-Only Transport for the ROM device, and a read-only backup path. The backup engine checks the ROM identity, uploads a checksum-verified M-Flasher loader into volatile RAM, identifies supported flash hardware, reads the 1 MiB flash twice, compares both dumps and checks the chip's CRC32 before saving a `.bin` and JSON metadata. The user can export both files through Android's document picker. The flash map remains a UI foundation until the dump's real file table and region boundaries are parsed.
- **Settings:** app update checks, catalogue refresh and attribution information.

The catalogue is read from `https://thefirmwarehub.com/catalog.json`, with a descriptive User-Agent and an 8 MiB size limit. The raw JSON is stored in app-private SharedPreferences together with the last successful fetch timestamp. On app launch, the cached catalogue is loaded immediately; a background refresh runs only when the cache is missing, invalid, or at least 24 hours old. Settings provides a manual **Force reload online catalogue** action that bypasses the age check. A failed download or invalid response leaves the previous cache untouched.

Firmware artwork thumbnails are cached separately on disk by Coil (up to 150 MiB), so previously viewed artwork can be reused offline. The catalogue's compilation is CC BY 4.0; firmware artwork and maker-authored descriptions remain the property of their respective authors. The app credits The Firmware Hub and displays maker names.

Downloads resolve the selected maker's GitHub release through the GitHub Releases API. The app accepts exactly one matching `.fwsc` asset, checks its size against the catalogue, streams it into a temporary file, verifies the complete SHA-256, and only then moves it into the local Library. The Hub's `pkg` mirror path is not used as a download source.

**Important development status:** the read-only backup engine is implemented but has not yet been tested on physical FM-1 hardware. Its only memory-write operation uploads the bundled, SHA-1-checked M-Flasher loader into volatile RAM at one of two protected loader slots. The flash erase and flash-program commands are not implemented in the Android app. Do not treat a successful build as proof that the USB protocol works on every phone or FM-1 revision.

## Build

- Android SDK 36
- JDK 17
- Gradle 8.11.1

```sh
gradle assembleDebug
```

## Releasing and updating the app

Configure the repository Actions secrets `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD` with the persistent signing key used for the app. Keep the original keystore and passwords safe: Android requires the same signing key for future updates.

After a successful **Android CI** run on `main`, the release workflow runs automatically and creates a **minor** release. It ignores the CI run for its own version commit to avoid creating releases in a loop. To create a major release manually, open **Actions → Release Android APK → Run workflow**, select the `main` branch, and choose **major** (manual **minor** runs are also available). The workflow updates `versionName` and `versionCode` in `app/build.gradle.kts`, builds and signs the APK, pushes the version commit and tag, and publishes the APK with a SHA-256 checksum on GitHub Releases.

In the installed app, open **Settings → Check for updates**. If a newer release is available, choose **Download and install**. Android may first ask you to allow FM-1 Flasher to install apps; enable that permission, return to the app, and tap the install button again. Review and confirm the installation in Android's installer.

The app's application ID is now the same for debug and release builds so signed CI builds can update in place. The older CI debug APK used a separate application ID; install the first release as a new app and remove the old debug app separately if desired. Pull-request APKs without repository signing secrets use a temporary key and cannot update the signed release.

Local `gradle assembleDebug` builds that do not receive the persistent signing credentials use Android's local debug key, so they cannot update an APK signed by GitHub.

## Firmware Hub attribution

Firmware list: The Firmware Hub – https://thefirmwarehub.com

Catalogue compilation: CC BY 4.0. Firmware artwork, descriptions and firmware packages belong to their respective makers and retain their own licences. This app does not claim ownership of those materials.

## Safety

No flash erase or flash-program command is implemented. The read-only path does write the loader into volatile RAM; it does not program the flash chip. Backups are saved in app-private storage first and should be exported to durable storage.
