package de.mightycoco.fm1flasher

/** Conservative fallback for Android devices that do not expose MIDI/USB serial numbers. */
internal object DeviceIdentityMatcher {
    fun canMatchWithoutSerial(
        midiCandidateCount: Int,
        initialDownloadDeviceCount: Int,
        detectedDownloadDeviceCount: Int
    ): Boolean = midiCandidateCount == 1 &&
        initialDownloadDeviceCount == 0 &&
        detectedDownloadDeviceCount == 1
}
