package de.mightycoco.fm1flasher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BootloaderSupportTest {
    @Test fun detectsStockBootloaderFromVerifiedFlashDirectory() {
        val info = BootloaderInspector.inspect(fixtureFlash(makeBootloader("stock", "stock")), 0x856014L, 0x980F)
        assertEquals(BootloaderKind.STOCK, info.kind); assertTrue(info.boardSupported); assertTrue(info.canInstall)
        assertEquals("Install m-bootloader 3.1", info.actionLabel)
    }
    @Test fun detectsOpenBootloaderBoardAndVersion() {
        val info = BootloaderInspector.inspect(fixtureFlash(makeBootloader("fm1", "2.4-abc1234")), 0x856014L, 0x980F)
        assertEquals(BootloaderKind.OPEN, info.kind); assertEquals("fm1", info.boardTag)
        assertEquals("2.4-abc1234", info.version); assertTrue(info.canInstall)
    }
    @Test fun doesNotOfferFm1BootloaderForSmk37Image() {
        val info = BootloaderInspector.inspect(fixtureFlash(makeBootloader("smk37", "2.4-abc1234")), 0x856014L, 0x980F)
        assertFalse(info.boardSupported); assertFalse(info.canInstall)
    }
    @Test fun bootloaderPlanChangesOnlyTheFirstSixteenKiB() {
        val current = fixtureFlash(makeBootloader("stock", "stock"))
        val plan = BootloaderFlashPlan.create(current, bundledImage(), 0x856014L, 0x980F)
        assertTrue(plan.sectorAddresses.all { it in 0 until 0x4000 && it % 0x1000 == 0 })
        assertTrue(plan.target.copyOfRange(0x4000, current.size).contentEquals(current.copyOfRange(0x4000, current.size)))
        assertEquals(BootloaderKind.OPEN, plan.bootloaderInfo.kind)
        assertTrue(plan.bootloaderInfo.version.orEmpty().startsWith("3.1"))
        assertEquals("fm1", plan.bootloaderInfo.boardTag)
    }
    @Test fun refusesToReplaceWhenUnitChipKeyRecordIsDamaged() {
        val current = fixtureFlash(makeBootloader("stock", "stock"))
        current[0x38D0 + 32] = (current[0x38D0 + 32].toInt() xor 1).toByte()
        val error = runCatching { BootloaderFlashPlan.create(current, bundledImage(), 0x856014L, 0x980F) }.exceptionOrNull()
        assertTrue(error?.message.orEmpty().contains("chip-key record"))
    }
    @Test fun rejectsModifiedPinnedBootloaderImage() {
        val damaged = bundledImage().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        val error = runCatching {
            BootloaderFlashPlan.create(fixtureFlash(makeBootloader("stock", "stock")), damaged, 0x856014L, 0x980F)
        }.exceptionOrNull()
        assertTrue(error?.message.orEmpty().contains("SHA-256"))
    }
    @Test fun bundledReleaseImageHasFm1IdentityAndBuildsSafePlan() {
        val image = bundledImage()
        val plan = BootloaderFlashPlan.create(
            fixtureFlash(makeBootloader("stock", "stock")), image, 0x856014L, 0x980F
        )
        assertTrue(plan.bootloaderInfo.version.orEmpty().startsWith("3.1"))
        assertEquals("fm1", plan.bootloaderInfo.boardTag)
        assertTrue(plan.sectorAddresses.all { it in 0 until 0x4000 })
    }

    private fun bundledImage(): ByteArray {
        val candidates = listOf(
            java.io.File("src/main/assets/m-bootloader/fm1-uboot.boot"),
            java.io.File("app/src/main/assets/m-bootloader/fm1-uboot.boot")
        )
        return candidates.firstOrNull { it.isFile }?.readBytes()
            ?: error("Bundled FM-1 m-bootloader image is missing from app assets.")
    }
    private fun fixtureFlash(oldBoot: ByteArray): ByteArray {
        val flash = ByteArray(0x100000) { 0xFF.toByte() }
        val header = ByteArray(32); put16(header, 0, crc16(header, 2, 32)); enc(header, 0xFFFF).copyInto(flash, 0)
        val configAt = 0x38D0; val config = ByteArray(96)
        for (i in 0 until 32) config[i] = (i + 1).toByte()
        put16(config, 32, crc16(config, 0, 32)); config.copyInto(flash, configAt)
        val entries = listOf(
            entry("uboot.boot", 0xA0, oldBoot.size, crc16(oldBoot)),
            entry("isd_config.ini", configAt, config.size, crc16(config)),
            entry("app_dir_head", 0x4000, 0x100, 0),
            entry("key_mac", 0xFF000, 0x1000, 0)
        )
        entries.forEachIndexed { i, e -> enc(e, 0xFFFF).copyInto(flash, 0x20 + i * 0x20) }
        listOf(appRegion("VM", 0x93000), appRegion("USR", 0xEA000)).forEachIndexed { i, e ->
            enc(e, 0x980F xor ((i * 32) ushr 2)).copyInto(flash, 0x4000 + i * 32)
        }
        enc(oldBoot.copyOfRange(0, 16), 0xFFFF).copyInto(flash, 0xA0)
        enc(oldBoot.copyOfRange(16, oldBoot.size), 0xFFFF).copyInto(flash, 0xB0)
        return flash
    }
    private fun entry(name: String, address: Int, length: Int, dataCrc: Int): ByteArray {
        val b = ByteArray(32); put16(b, 2, dataCrc); put32(b, 4, address); put32(b, 8, length)
        name.toByteArray().copyInto(b, 16); put16(b, 0, crc16(b, 2, 32)); return b
    }
    private fun appRegion(name: String, address: Int): ByteArray {
        val b = ByteArray(32)
        put32(b, 4, address)
        b[12] = 0x12
        name.toByteArray().copyInto(b, 16)
        put16(b, 0, crc16(b, 2, 32))
        return b
    }
    private fun makeBootloader(board: String, version: String): ByteArray {
        val payload = ByteArray(0x80); "AC79BLID".toByteArray().copyInto(payload, 0x40)
        board.toByteArray().copyInto(payload, 0x48); version.toByteArray().copyInto(payload, 0x50)
        val image = ByteArray(16 + payload.size); put16(image, 0, 1); put16(image, 2, payload.size)
        put32(image, 4, 0x01C02000); put32(image, 8, 16); put16(image, 12, crc16(payload))
        put16(image, 14, crc16(image, 0, 14)); payload.copyInto(image, 16); return image
    }
    private fun enc(data: ByteArray, initialKey: Int): ByteArray {
        var key = initialKey and 0xFFFF
        return ByteArray(data.size) { i ->
            val v = (data[i].toInt() xor key).toByte()
            key = ((key shl 1) xor if (key and 0x8000 != 0) 0x1021 else 0) and 0xFFFF; v
        }
    }
    private fun crc16(data: ByteArray): Int = crc16(data, 0, data.size)
    private fun crc16(data: ByteArray, start: Int, end: Int): Int {
        var crc = 0
        for (i in start until end) {
            crc = crc xor ((data[i].toInt() and 0xFF) shl 8)
            repeat(8) { crc = if (crc and 0x8000 != 0) ((crc shl 1) xor 0x1021) and 0xFFFF else (crc shl 1) and 0xFFFF }
        }
        return crc
    }
    private fun put16(b: ByteArray, at: Int, v: Int) { b[at] = v.toByte(); b[at + 1] = (v ushr 8).toByte() }
    private fun put32(b: ByteArray, at: Int, v: Int) { for (i in 0..3) b[at + i] = (v ushr (8 * i)).toByte() }
}
