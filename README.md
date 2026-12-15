# FM-1 Flasher for Android

An Android companion for the M-VAVE FM-1, built around the USB-MIDI route documented by [M-Flasher](https://github.com/jvitkauskas/m-flasher).

**Status: early development.** The current app discovers Android MIDI devices, opens a MIDI input/output port pair, sends the read-only identity request, and can download a firmware package from a user-supplied HTTPS URL. It does not yet read flash, create backups, validate firmware packages, or write firmware. Do not treat this build as a flasher.

## Why USB MIDI?

The FM-1's ROM download mode is a USB mass-storage device using vendor-specific SCSI commands. Android does not expose that path as conveniently as a desktop operating system. M-Flasher's experimental web version instead uses USB MIDI and a small RAM helper. This project will investigate and implement that route natively with Android's MIDI API.

The upstream project documents the protocol and its safety rules:
- [How it works](https://github.com/jvitkauskas/m-flasher/blob/main/docs/development.md)
- [Safety rules](https://github.com/jvitkauskas/m-flasher/blob/main/docs/safety.md)
- [Web MIDI protocol implementation](https://github.com/jvitkauskas/m-flasher/tree/main/web/lib)

## Build

- Android Studio with Android SDK 36
- JDK 17
- Gradle 8.11.1 or compatible

From the project root:

```sh
gradle assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

## Current scope

1. Discover USB-MIDI devices exposed by Android's `MidiManager`.
2. Open MIDI ports and send the upstream protocol's read-only identity request.
3. Download a firmware package over HTTPS to app-private storage (32 MiB cap).
4. Next: implement info, flash reads, CRC verification and backup export.
5. Only after protocol parity and backup verification: implement guarded write operations.

## Safety

No flash-writing command is implemented in this initial version. Firmware downloads are stored locally; the app does not upload them anywhere. Never experiment with firmware writes without a verified full backup and a recovery route.

## License

The Android application code in this repository is MIT-licensed. M-Flasher is a separate project by Julius Vitkauskas; its source and documentation remain under their own license and copyright.
