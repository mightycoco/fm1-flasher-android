# Third-party notices

## M-Flasher

The FM-1 flash protocol, `.fwsc` package format, flash-layout interpretation,
firmware planning, and sector erase/program/verification behavior in this
Android application are adapted and reimplemented in Kotlin from
[M-Flasher](https://github.com/jvitkauskas/m-flasher). The Android UI, USB
transport integration, and application-specific safeguards are implemented for
this project.

Copyright (c) 2026 Julius Vitkauskas

MIT License

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.

## M-Flasher loader binaries

The bundled M-Flasher RAM loader images in
`app/src/main/java/de/mightycoco/fm1flasher/FlashLoaderAssets.kt` were sourced
from the M-Flasher project's bundled files, which its
[data/NOTICE.md](https://github.com/jvitkauskas/m-flasher/blob/main/data/NOTICE.md)
attributes to [m-bootloader](https://github.com/jvitkauskas/m-bootloader),
Copyright (c) 2026 Julius Vitkauskas, MIT License. They are uploaded to the
FM-1's volatile RAM in download mode.

The MIT license above applies to these files as well.
