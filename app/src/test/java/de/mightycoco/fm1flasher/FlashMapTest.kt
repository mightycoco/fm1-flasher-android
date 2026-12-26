package de.mightycoco.fm1flasher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FlashMapTest {
    @Test
    fun progressPercentIsBoundedAndUsesCompletedSectors() {
        assertEquals(0, FlashProgress("Memory", "Reading", 0, 0, 256).percent)
        assertEquals(25, FlashProgress("Memory", "Reading", 64, 64, 256).percent)
        assertEquals(100, FlashProgress("Memory", "Verified", null, 256, 256).percent)
        assertEquals(0, FlashProgress("Memory", "Reading", null, 0, 0).percent)
        assertEquals(100, FlashProgress("Memory", "Reading", null, 300, 256).percent)
        assertEquals(0, FlashProgress("Memory", "Reading", null, -1, 256).percent)
    }

    @Test
    fun savedMapMetadataDoesNotChangeSectorLayout() {
        val sectors = listOf(
            FlashSector(0, FlashRegion.BOOTLOADER, FlashSectorStatus.READ),
            FlashSector(1, FlashRegion.FIRMWARE, FlashSectorStatus.VERIFIED),
            FlashSector(2, FlashRegion.RESERVED, FlashSectorStatus.UNTOUCHED)
        )
        val live = FlashMapSnapshot("FM-1", 1024L, 4096, sectors)
        val restored = live.copy(savedAtMillis = 1_800_000_000_000L)

        assertEquals(live.sectors, restored.sectors)
        assertEquals(3, restored.sectors.size)
        assertEquals(1_800_000_000_000L, restored.savedAtMillis)
        assertNull(live.savedAtMillis)
    }
}
