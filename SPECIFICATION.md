# FM-1 Flasher functional specification

This document records agreed product behavior and is the source of truth for implementation-facing requirements. Update it in the same pull request whenever a feature or behavior changes.

## Library

- The Library lists locally stored firmware packages and local files.
- Downloaded packages are identified separately from arbitrary imported local files.
- Catalogue-download provenance is recorded alongside the package and bound to its SHA-256; replacing a package through import invalidates that provenance.
- Imported packages receive an explicit local marker so a catalogue-style filename alone cannot make an import eligible for update status or actions.
- Only packages with valid catalogue provenance bound to their current SHA-256 are eligible for catalogue update status or actions; legacy filename patterns without provenance are not sufficient evidence of a catalogue download.
- Stage imported packages before replacing a destination, and serialize import commits with catalogue downloads/updates so a concurrent import cannot overwrite freshly written catalogue provenance.
- Treat missing, unreadable, or changing files as unverified during catalogue size and SHA-256 checks; clear previous verified state before each asynchronous verification refresh.
- Treat a catalogue version as already downloaded only when the exact expected package passes the catalogue-declared size and SHA-256 checks; filename and non-zero size alone are insufficient.
- Show the local package size without redundant labels such as "Downloaded package" or "Local file".
- If the catalogue contains a version newer than a catalogue-managed local package, show the short status **Update available** beside its size in a distinct accent color.
- Show **Update available** only when the local package version and catalogue version can be compared and the catalogue version is newer. Do not show it for imported files, unknown/unparseable versions, equal versions, or newer local versions.
- Tapping a catalogue-linked Library package opens the same firmware details dialog used by Browse. The dialog offers **Update** when a verified newer catalogue package is available and never offers **Download** from the Library.
- The Library action menu contains Delete, Update, Flash, and Rollback as applicable. Update is enabled only when a verified catalogue package is available and the latest catalogue package is not already present locally. Rollback is enabled only when an older package is available and flashable.
- Keep the Library visually compact. Avoid explanatory status paragraphs that duplicate the controls or package metadata.

## Firmware catalogue

- Load cached catalogue data immediately on app launch.
- Refresh the catalogue in the background when the cache is missing, invalid, or at least 24 hours old.
- Provide a manual force-reload action in Settings.
- Preserve the last known good cache if a refresh fails.
- Use catalogue-provided user-facing metadata (description, display name, author, categories, and available demo/resource links) in firmware details. Read the firmware description from the Hub's `what` field, with `text` and `description` as compatibility fallbacks. Keep technical identifiers and hardware details secondary.
- Keep the Video, Play, Editor, and Cheat sheet links together on one horizontally scrollable row.
- Show the firmware version and **View details** on the same line in catalogue and Library cards.
- Open catalogue video links externally; do not embed playback in the app.
- In the Browse details dialog, show **Update** instead of **Download** when a newer catalogue version is available than a catalogue-managed local package. Otherwise show **Download** only when the exact version is not already in the Library and a verified package is available. Do not show a generic **Download available** label on catalogue cards.
- In Library-originated firmware details, do not offer a Download action; offer **Update** only when a verified newer catalogue package is available.
- The update-complete snackbar is available from Browse and Library. Tapping its Details action or the snackbar body opens the same firmware details dialog.
- Each successful update completion is a distinct snackbar event, including repeated updates that produce identical message text.
- Only update-completion events create snackbars. Routine catalogue progress, refresh, and error messages remain in their relevant screen instead of being duplicated as snackbars; the update snackbar is independent of later catalogue-message changes.
- Button labels use "Download" and "Update", never expose the .fwsc file extension.
- Download firmware packages only from the maker's GitHub release and verify the catalogue-declared size and SHA-256 before adding a package to the Library.

## Device and flashing

- The Device screen supports USB-MIDI discovery and the FM-1 download-mode workflow.
- Default flashing is a one-tap flow: identify the FM-1 over MIDI, request download mode, obtain USB permission when needed, flash and verify the selected package, then restart automatically.
- Before automatic flashing, require a non-empty USB serial number from the identified USB-MIDI device and verify it matches the ROM download-mode USB device after USB permission is granted. Refuse automatic flashing when this physical-device match cannot be verified; an already-present download-mode device can only be flashed through the Manual flash workflow.
- Settings provides an opt-in Manual flash workflow that restores separate Connect, Download mode, Flash, and Restart actions; manual mode does not enter download mode automatically or restart after flashing.
- Show the memory/sector overview after a successful connection.
- Firmware installation operates on a selected local package and protects the bootloader and factory-data regions.
- After a verified full-flash inspection, identify the installed bootloader from the boot-area directory and BANKCB image. Recognize m-bootloader through the 48-byte `AC79BLID` identity at payload offset `0x40`, including board tag and version; distinguish a valid stock image, an unreadable image and a damaged boot-area table. Do not infer the bootloader from USB VID/PID or MIDI product name.
- Show the detected bootloader type, version and board tag on the Device screen. Offer the pinned FM-1 m-bootloader 3.1 image only when the flash contents positively identify an FM-1 and the installed version is older or stock.
- Bootloader installation is a separate operation from firmware installation. Save and verify a full-flash backup before writing; validate the BANKCB header, payload CRC, FM-1 board identity and release version; preserve the flash header, boot directory, unit configuration and 34-byte chip-key record; update only the bootloader and configuration directory records required by the image.
- Compare the planned boot area with the current one and write only changed 4 KiB sectors wholly inside `0x00000–0x03FFF`. Verify every sector by read-back, then verify the complete flash CRC32 and the boot-area read-back. Never relax the firmware installer's existing protected bootloader/factory-data ranges.
- Refuse bootloader installation when the board is ambiguous, the flash chip/key is unsupported, the boot-area directory is damaged, the configuration record is malformed, the chip-key record checksum fails, or the bundled image's identity/checksum/version does not match the pinned FM-1 release.
- Official M-VAVE firmware updates may restore the stock bootloader. The next verified flash inspection must detect that and offer m-bootloader again when safe.
- Do not add a redundant confirmation dialog before flashing; the intended users are technically experienced.
- Keep the UI focused on the connection/flash workflow and avoid duplicate information or permanently visible actions that are not currently applicable.

## Project workflow

- Check this specification before implementing a feature. Bootloader installation also requires physical FM-1 validation before a non-draft release.
- Add or update the relevant requirement in the same change as the implementation.
- Keep the specification aligned with shipped behavior; include specification changes in the feature pull request.
