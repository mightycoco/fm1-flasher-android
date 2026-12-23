# FM-1 Flasher functional specification

This document records agreed product behavior and is the source of truth for implementation-facing requirements. Update it in the same pull request whenever a feature or behavior changes.

## Library

- The Library lists locally stored firmware packages and local files.
- Downloaded packages are identified separately from arbitrary imported local files.
- Catalogue-download provenance is recorded alongside the package and bound to its SHA-256; replacing a package through import invalidates that provenance.
- When a downloaded package belongs to a catalogue entry, show its package size and the label **Downloaded package**.
- If the catalogue contains a downloadable version newer than the downloaded package, show the short status **Update available** immediately after **Downloaded package**, on the same metadata line and in a distinct accent color.
- Show **Update available** only when the local package version and catalogue version can be compared and the catalogue version is newer. Do not show it for imported files, unknown/unparseable versions, equal versions, or newer local versions.
- The Library action menu contains Delete, Update, Flash, and Rollback as applicable. Update is enabled only when a verified catalogue package is available and the latest catalogue package is not already present locally. Rollback is enabled only when an older package is available and flashable.
- Keep the Library visually compact. Avoid explanatory status paragraphs that duplicate the controls or package metadata.

## Firmware catalogue

- Load cached catalogue data immediately on app launch.
- Refresh the catalogue in the background when the cache is missing, invalid, or at least 24 hours old.
- Provide a manual force-reload action in Settings.
- Preserve the last known good cache if a refresh fails.
- Download firmware packages only from the maker's GitHub release and verify the catalogue-declared size and SHA-256 before adding a package to the Library.

## Device and flashing

- The Device screen supports USB-MIDI discovery and the FM-1 download-mode workflow.
- Show the memory/sector overview after a successful connection.
- Firmware installation operates on a selected local package and protects the bootloader and factory-data regions.
- Do not add a redundant confirmation dialog before flashing; the intended users are technically experienced.
- Keep the UI focused on the connection/flash workflow and avoid duplicate information or permanently visible actions that are not currently applicable.

## Project workflow

- Check this specification before implementing a feature.
- Add or update the relevant requirement in the same change as the implementation.
- Keep the specification aligned with shipped behavior; include specification changes in the feature pull request.
