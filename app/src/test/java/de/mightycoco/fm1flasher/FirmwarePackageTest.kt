package de.mightycoco.fm1flasher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FirmwarePackageTest {
    @Test
    fun parsesPackageAndChecksDeviceIdentity() {
        val parsed = FirmwarePackage.parse(makePackage())

        assertEquals("FM-1_1.0", parsed.identity)
        assertEquals("FM-1", parsed.model)
        assertEquals(0x8000, parsed.flashImage.size)
    }

    @Test
    fun firmwarePlanPreservesBootloaderAndFactorySectors() {
        val current = ByteArray(FirmwareFlashPlan.FLASH_SIZE) { 0xA5.toByte() }
        val packageData = FirmwarePackage.parse(makePackage())

        val plan = FirmwareFlashPlan.create(current, packageData, 0x980F, 0x856014L)

        assertEquals(listOf(0x4000, 0x5000, 0x6000, 0x7000), plan.sectorAddresses)
        assertTrue(plan.target.copyOfRange(0, FirmwareFlashPlan.BOOT_AREA_SIZE)
            .contentEquals(current.copyOfRange(0, FirmwareFlashPlan.BOOT_AREA_SIZE)))
        assertTrue(plan.target.copyOfRange(FirmwareFlashPlan.FACTORY_DATA_START, current.size)
            .contentEquals(current.copyOfRange(FirmwareFlashPlan.FACTORY_DATA_START, current.size)))
        assertFalse(plan.sectorAddresses.any { it < FirmwareFlashPlan.BOOT_AREA_SIZE })
        assertFalse(plan.sectorAddresses.any { it >= FirmwareFlashPlan.FACTORY_DATA_START })
    }

    @Test
    fun rejectsDamagedHeaderAndOtherDeviceModel() {
        val damaged = makePackage().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertFalse(runCatching { FirmwarePackage.parse(damaged) }.isSuccess)

        val otherDevice = FirmwarePackage.parse(makePackage(identity = "SMK-37 Pro_1.0"))
        val current = ByteArray(FirmwareFlashPlan.FLASH_SIZE)
        assertFalse(runCatching {
            FirmwareFlashPlan.create(current, otherDevice, 0x980F, 0x856014L)
        }.isSuccess)
    }

    @Test
    fun rejectsImageThatReachesFactoryData() {
        assertFalse(runCatching {
            FirmwarePackage.parse(makePackage(flashSize = FirmwareFlashPlan.FLASH_SIZE))
        }.isSuccess)
    }

    @Test
    fun sharedFlashChipRequiresAnFm1Layout() {
        val firmware = FirmwarePackage.parse(makePackage())
        val ambiguousFlash = ByteArray(FirmwareFlashPlan.FLASH_SIZE) { 0xFF.toByte() }
        assertFalse(runCatching {
            FirmwareFlashPlan.create(ambiguousFlash, firmware, 0x980F, 0xB36014L)
        }.isSuccess)

        val knownFm1Flash = ambiguousFlash.copyOf()
        writeCurrentRegion(knownFm1Flash, 0, "VM", 0x93000)
        writeCurrentRegion(knownFm1Flash, 1, "BTIF", 0xE9000)
        writeCurrentRegion(knownFm1Flash, 2, "USR", 0xEA000)
        assertTrue(runCatching {
            FirmwareFlashPlan.create(knownFm1Flash, firmware, 0x980F, 0xB36014L)
        }.isSuccess)
    }

    @Test
    fun refusesResourcesWithoutSafeDeclaredAddresses() {
        val current = ByteArray(FirmwareFlashPlan.FLASH_SIZE) { 0xA5.toByte() }
        val unknownAddress = FirmwarePackage.parse(makePackage(includeResource = true, resourceAddress = null))
        val protectedAddress = FirmwarePackage.parse(makePackage(includeResource = true, resourceAddress = 0x1000))

        assertFalse(runCatching {
            FirmwareFlashPlan.create(current, unknownAddress, 0x980F, 0x856014L)
        }.isSuccess)
        assertFalse(runCatching {
            FirmwareFlashPlan.create(current, protectedAddress, 0x980F, 0x856014L)
        }.isSuccess)
    }

    @Test
    fun parsesAndPlansResourcesOnlyAtDeclaredDataRegions() {
        val current = ByteArray(FirmwareFlashPlan.FLASH_SIZE) { 0xA5.toByte() }
        val firmware = FirmwarePackage.parse(makePackage(includeResource = true, resourceAddress = 0x8000))

        val plan = FirmwareFlashPlan.create(current, firmware, 0x980F, 0x856014L)

        assertTrue(plan.sectorAddresses.contains(0x8000))
        assertTrue(plan.target.copyOfRange(0x8000, 0x9000).contentEquals(ByteArray(0x1000) { it.toByte() }))
    }

    private fun makePackage(
        identity: String = "FM-1_1.0",
        flashSize: Int = 0x8000,
        includeResource: Boolean = false,
        resourceAddress: Int? = 0x8000
    ): ByteArray {
        val flash = ByteArray(flashSize) { 0xFF.toByte() }
        val appData = ByteArray(32) { (it + 1).toByte() }
        val chipKey = 0x980F
        val encodedApp = enc(appData, chipKey xor (0x400 ushr 2))
        encodedApp.copyInto(flash, FirmwareFlashPlan.BOOT_AREA_SIZE + 0x400)

        val entry = ByteArray(32)
        put16le(entry, 2, crc16(appData))
        put32le(entry, 4, 0x400)
        put32le(entry, 8, appData.size)
        entry[12] = 0x82.toByte()
        "app.bin".encodeToByteArray().copyInto(entry, 16)
        put16le(entry, 0, crc16(entry.copyOfRange(2, entry.size)))
        enc(entry, chipKey).copyInto(flash, FirmwareFlashPlan.BOOT_AREA_SIZE)

        if (includeResource) {
            val region = ByteArray(32)
            put32le(region, 4, 0x8000)
            put32le(region, 8, 0x1000)
            region[12] = 0x12
            "VM".encodeToByteArray().copyInto(region, 16)
            put16le(region, 0, crc16(region.copyOfRange(2, region.size)))
            enc(region, chipKey xor (32 ushr 2))
                .copyInto(flash, FirmwareFlashPlan.BOOT_AREA_SIZE + 32)
        }

        val packageImageOffset = if (includeResource) 0x200 else 0x100
        val resourceData = ByteArray(0x1000) { it.toByte() }
        val fileEntries = mutableListOf<ByteArray>()
        val flashFile = ByteArray(0x50)
        put16le(flashFile, 0, 0)
        put16le(flashFile, 4, crc16(flash))
        put32le(flashFile, 8, packageImageOffset)
        put32le(flashFile, 12, flash.size)
        "flash.bin".encodeToByteArray().copyInto(flashFile, 0x40)
        fileEntries += enc(flashFile, 0xFFFF)

        if (includeResource) {
            val resourceFile = ByteArray(0x50)
            put16le(resourceFile, 0, 101)
            put16le(resourceFile, 4, crc16(resourceData))
            put32le(resourceFile, 8, packageImageOffset + flash.size)
            put32le(resourceFile, 12, resourceData.size)
            put32le(resourceFile, 0x14, resourceAddress ?: 0)
            "resource.bin".encodeToByteArray().copyInto(resourceFile, 0x40)
            fileEntries += enc(resourceFile, 0xFFFF)
        }

        val resourceOffset = packageImageOffset + flash.size
        val image = ByteArray(resourceOffset + if (includeResource) resourceData.size else 0)
        fileEntries.forEachIndexed { index, encoded ->
            encoded.copyInto(image, 0x40 + index * 0x50)
        }
        flash.copyInto(image, packageImageOffset)
        if (includeResource) resourceData.copyInto(image, resourceOffset)

        val header = ByteArray(0x40)
        put16le(header, 2, crc16(image, 0x40, 0x40 + fileEntries.size * 0x50))
        put32le(header, 4, image.size)
        put16le(header, 8, fileEntries.size)
        put16le(header, 0, crc16(header.copyOfRange(2, header.size)))
        val encodedHeader = enc(header, 0xFFFF)
        encodedHeader.copyInto(image)
        val markerCount = 20
        val raw = ByteArray(image.size + markerCount)
        for (index in 0 until markerCount) {
            image.copyInto(raw, index * 0x30, index * 0x2F, (index + 1) * 0x2F)
            raw[index * 0x30 + 0x2F] = if (index < identity.length) {
                (identity[index].code + index + 1).toByte()
            } else {
                0x7D
            }
        }
        image.copyInto(raw, markerCount * 0x30, markerCount * 0x2F)
        return raw
    }

    private fun crc16(data: ByteArray, start: Int = 0, end: Int = data.size): Int {
        var crc = 0
        for (index in start until end) {
            crc = crc xor ((data[index].toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if (crc and 0x8000 != 0) ((crc shl 1) xor 0x1021) and 0xFFFF
                else (crc shl 1) and 0xFFFF
            }
        }
        return crc
    }

    private fun enc(data: ByteArray, initialKey: Int): ByteArray {
        var key = initialKey and 0xFFFF
        return ByteArray(data.size) { index ->
            val value = (data[index].toInt() xor key).toByte()
            key = ((key shl 1) xor if (key and 0x8000 != 0) 0x1021 else 0) and 0xFFFF
            value
        }
    }

    private fun put16le(data: ByteArray, offset: Int, value: Int) {
        data[offset] = value.toByte()
        data[offset + 1] = (value ushr 8).toByte()
    }

    private fun put32le(data: ByteArray, offset: Int, value: Int) {
        repeat(4) { data[offset + it] = (value ushr (8 * it)).toByte() }
    }

    private fun writeCurrentRegion(flash: ByteArray, index: Int, name: String, address: Int) {
        val entry = ByteArray(32)
        put32le(entry, 4, address)
        put32le(entry, 8, 0x1000)
        entry[12] = 0x12
        name.encodeToByteArray().copyInto(entry, 16)
        put16le(entry, 0, crc16(entry, 2, entry.size))
        enc(entry, 0x980F xor ((index * 32) ushr 2))
            .copyInto(flash, FirmwareFlashPlan.BOOT_AREA_SIZE + index * 32)
    }
}
