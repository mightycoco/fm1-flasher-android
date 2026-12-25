package de.mightycoco.fm1flasher

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceIdentityMatcherTest {
    @Test fun allowsOneNewDownloadDeviceForOneMidiCandidate() {
        assertTrue(DeviceIdentityMatcher.canMatchWithoutSerial(1, 0, 1))
    }

    @Test fun rejectsMultipleMidiCandidates() {
        assertFalse(DeviceIdentityMatcher.canMatchWithoutSerial(2, 0, 1))
    }

    @Test fun rejectsPreExistingDownloadDevice() {
        assertFalse(DeviceIdentityMatcher.canMatchWithoutSerial(1, 1, 1))
    }

    @Test fun rejectsMultipleDownloadDevices() {
        assertFalse(DeviceIdentityMatcher.canMatchWithoutSerial(1, 0, 2))
    }

    @Test fun rejectsMissingDownloadDevice() {
        assertFalse(DeviceIdentityMatcher.canMatchWithoutSerial(1, 0, 0))
    }

    @Test fun rejectsMissingMidiCandidate() {
        assertFalse(DeviceIdentityMatcher.canMatchWithoutSerial(0, 0, 1))
    }
}
