package de.mightycoco.fm1flasher

import java.security.MessageDigest

enum class BootloaderKind { STOCK, OPEN, DAMAGED, UNKNOWN }
data class BootloaderInfo(
    val kind: BootloaderKind, val displayName: String, val version: String? = null,
    val boardTag: String? = null, val boardSupported: Boolean = false,
    val canInstall: Boolean = false, val actionLabel: String? = null, val reason: String? = null
)
internal data class BootloaderFlashPlan(
    val target: ByteArray, val bootArea: ByteArray, val sectorAddresses: List<Int>, val bootloaderInfo: BootloaderInfo
) {
    companion object {
        const val FLASH_SIZE = 0x100000
        const val BOOT_AREA_SIZE = 0x4000
        private const val BOOT_AT = 0xA0
        private const val CONFIG_KEY_SIZE = 34
        private const val TARGET_VERSION = "3.1"
        private const val TARGET_SHA256 = "9e6dd8b83c0f258e1533bea9a39bf1226a6ff4315bb4b4c730df89f6e3a33393"
        internal data class Entry(val raw: ByteArray, val dataCrc: Int, val address: Int, val length: Int, val name: String)

        fun create(current: ByteArray, bootImage: ByteArray, flashId: Long, chipKey: Int): BootloaderFlashPlan {
            require(current.size == FLASH_SIZE) { "Connected flash is not the supported 1 MiB size." }
            require(chipKey == 0x980F) { "Unsupported chip key; bootloader was not written." }
            require(flashId == 0x856014L || flashId == 0xB36014L) { "Unsupported flash chip; bootloader was not written." }
            require(sha256(bootImage) == TARGET_SHA256) {
                "The bundled m-bootloader image SHA-256 does not match the pinned v3.1 release."
            }
            val identity = bootloaderIdentity(bootImage) ?: error("The bundled m-bootloader image has no valid BANKCB identity.")
            require(identity.first == "fm1") { "The bundled bootloader does not target the FM-1." }
            require(versionCompare(identity.second, TARGET_VERSION) == 0) { "The bundled m-bootloader image is not the pinned $TARGET_VERSION release." }
            val currentInfo = BootloaderInspector.inspect(current, flashId, chipKey)
            require(currentInfo.boardSupported) { currentInfo.reason ?: "The flash contents do not positively identify an FM-1; bootloader installation refused." }
            require(!(currentInfo.kind == BootloaderKind.OPEN &&
                currentInfo.version?.let { versionCompare(it, TARGET_VERSION)?.let { n -> n >= 0 } == true } == true)) {
                "The installed m-bootloader is already version $TARGET_VERSION or newer."
            }
            val area = buildBootArea(current, bootImage)
            val target = current.copyOf()
            area.copyInto(target, 0)
            require(target.copyOfRange(BOOT_AREA_SIZE, FLASH_SIZE).contentEquals(current.copyOfRange(BOOT_AREA_SIZE, FLASH_SIZE))) {
                "Bootloader planning changed flash outside the protected boot area."
            }
            val sectors = (0 until BOOT_AREA_SIZE step FirmwareFlashPlan.SECTOR_SIZE).filter { start ->
                !target.copyOfRange(start, start + FirmwareFlashPlan.SECTOR_SIZE).contentEquals(current.copyOfRange(start, start + FirmwareFlashPlan.SECTOR_SIZE))
            }
            require(sectors.isNotEmpty()) { "The FM-1 already contains this bootloader." }
            val installed = BootloaderInspector.inspect(target, flashId, chipKey)
            require(installed.kind == BootloaderKind.OPEN && installed.boardTag == "fm1" && installed.version == identity.second) {
                "The planned boot area does not decode as the expected FM-1 m-bootloader."
            }
            return BootloaderFlashPlan(target, area, sectors, installed)
        }
        internal fun inspectFlash(flash: ByteArray): Triple<Int, ByteArray?, Pair<String, String>?> {
            val entries = bootTable(flash)
            val boot = storedBootloader(flash, entries)
            return Triple(entries.size, boot, boot?.let(::bootloaderIdentity))
        }
        private fun buildBootArea(flash: ByteArray, boot: ByteArray): ByteArray {
            bankcbCheck(boot)
            require(flash.size >= BOOT_AREA_SIZE) { "The boot area is incomplete." }
            val entries = bootTable(flash)
            require(entries.size >= 3 && entries[0].name == "uboot.boot" && entries[0].address == BOOT_AT) {
                "The boot area has no valid bootloader file table."
            }
            val config = entries[1]
            val configAt = config.address
            val configLength = config.length
            require(config.name == "isd_config.ini" && configAt >= BOOT_AT && configAt <= BOOT_AREA_SIZE &&
                configLength > 0 && configLength <= BOOT_AREA_SIZE - configAt && entries[0].length <= configAt - BOOT_AT) {
                "The FM-1 boot configuration is not safely contained in the boot area."
            }
            require(boot.size <= BOOT_AREA_SIZE - BOOT_AT - configLength) {
                "The FM-1 bootloader and its configuration do not fit in the boot area."
            }
            val bootEnd = BOOT_AT + boot.size
            val newConfigAt = if (bootEnd > configAt) (bootEnd + 3) and -4 else configAt
            require(newConfigAt + configLength <= BOOT_AREA_SIZE) { "There is no room for the bootloader and the unit's configuration." }
            if (newConfigAt != configAt) require(
                flash.copyOfRange(configAt + configLength, newConfigAt + configLength).all { it == 0xFF.toByte() }
            ) { "Moving the unit's configuration would overwrite other boot-area data." }
            val configBlob = flash.copyOfRange(configAt, configAt + configLength)
            require(configBlob.size >= CONFIG_KEY_SIZE && crc16(configBlob, 0, 32) == u16le(configBlob, 32) &&
                crc16(configBlob) == config.dataCrc) {
                "The unit's chip-key record is damaged; bootloader installation refused."
            }
            val area = ByteArray(BOOT_AREA_SIZE) { 0xFF.toByte() }
            flash.copyInto(area, 0, 0, BOOT_AT)
            configBlob.copyInto(area, newConfigAt)
            val bootRecord = entries[0].raw.copyOf()
            put16le(bootRecord, 2, crc16(boot)); put32le(bootRecord, 4, BOOT_AT.toLong())
            put32le(bootRecord, 8, boot.size.toLong()); put16le(bootRecord, 0, crc16(bootRecord, 2, 32))
            enc(bootRecord, 0xFFFF).copyInto(area, 0x20)
            if (newConfigAt != configAt) {
                val configRecord = entries[1].raw.copyOf()
                put32le(configRecord, 4, newConfigAt.toLong())
                put16le(configRecord, 0, crc16(configRecord, 2, 32))
                enc(configRecord, 0xFFFF).copyInto(area, 0x40)
            }
            enc(boot.copyOfRange(0, 16), 0xFFFF).copyInto(area, BOOT_AT)
            enc(boot.copyOfRange(16, boot.size), 0xFFFF).copyInto(area, BOOT_AT + 16)
            return area
        }
        private fun bootTable(flash: ByteArray): List<Entry> {
            if (flash.size < BOOT_AREA_SIZE) return emptyList()
            val header = enc(flash.copyOfRange(0, 32), 0xFFFF)
            if (crc16(header, 2, 32) != u16le(header, 0)) return emptyList()
            val out = mutableListOf<Entry>()
            for (at in 0x20 until BOOT_AT step 0x20) {
                val raw = enc(flash.copyOfRange(at, at + 32), 0xFFFF)
                if (crc16(raw, 2, 32) != u16le(raw, 0)) break
                val addr = u32le(raw, 4); val len = u32le(raw, 8)
                if (addr > Int.MAX_VALUE || len > Int.MAX_VALUE) break
                out += Entry(raw, u16le(raw, 2), addr.toInt(), len.toInt(), cstr(raw, 16, 32))
            }
            return out
        }
        private fun storedBootloader(flash: ByteArray, entries: List<Entry>): ByteArray? {
            val e = entries.firstOrNull() ?: return null
            if (e.name != "uboot.boot" || e.address != BOOT_AT || e.length < 16 || BOOT_AT.toLong() + e.length > flash.size) return null
            val stored = flash.copyOfRange(BOOT_AT, BOOT_AT + e.length)
            val plain = enc(stored.copyOfRange(0, 16), 0xFFFF) + enc(stored.copyOfRange(16, stored.size), 0xFFFF)
            return plain.takeIf { crc16(it) == e.dataCrc }
        }
        private fun bankcbCheck(boot: ByteArray) {
            require(boot.size >= 16) { "Bootloader image is too short." }
            val banks = u16le(boot, 0); val size = u16le(boot, 2)
            val load = u32le(boot, 4); val offset = u32le(boot, 8)
            require(banks == 1 && load == 0x01C02000L && offset == 16L && offset + size <= boot.size &&
                crc16(boot, 0, 14) == u16le(boot, 14) &&
                crc16(boot, offset.toInt(), offset.toInt() + size) == u16le(boot, 12)) {
                "Bootloader BANKCB header or payload checksum is invalid."
            }
        }
        private fun bootloaderIdentity(boot: ByteArray): Pair<String, String>? {
            runCatching { bankcbCheck(boot) }.getOrNull() ?: return null
            val payload = boot.copyOfRange(16, 16 + u16le(boot, 2))
            if (payload.size < 0x70 || !payload.copyOfRange(0x40, 0x48).contentEquals("AC79BLID".toByteArray())) return null
            val board = cstr(payload, 0x48, 0x50); val version = cstr(payload, 0x50, 0x70)
            return if (board in setOf("fm1", "smk37") && version.isNotBlank()) board to version else null
        }
        private fun enc(data: ByteArray, initialKey: Int): ByteArray {
            var key = initialKey and 0xFFFF
            return ByteArray(data.size) { i ->
                val out = (data[i].toInt() xor key).toByte()
                key = ((key shl 1) xor if (key and 0x8000 != 0) 0x1021 else 0) and 0xFFFF
                out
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
        private fun u16le(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
        private fun u32le(b: ByteArray, at: Int): Long =
            (b[at].toLong() and 0xFF) or ((b[at + 1].toLong() and 0xFF) shl 8) or
                ((b[at + 2].toLong() and 0xFF) shl 16) or ((b[at + 3].toLong() and 0xFF) shl 24)
        private fun put16le(b: ByteArray, at: Int, v: Int) { b[at] = v.toByte(); b[at + 1] = (v ushr 8).toByte() }
        private fun put32le(b: ByteArray, at: Int, v: Long) { for (i in 0..3) b[at + i] = (v ushr (8 * i)).toByte() }
        private fun cstr(b: ByteArray, start: Int, end: Int): String {
            val stop = (start until end).firstOrNull { b[it] == 0.toByte() } ?: end
            return b.copyOfRange(start, stop).toString(Charsets.US_ASCII)
        }
        private fun sha256(data: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(data).joinToString("") {
                "%02x".format(it.toInt() and 0xFF)
            }
        private fun versionCompare(a: String, b: String): Int? {
            val x = Regex("^(\\d+)\\.(\\d+)").find(a) ?: return null
            val y = Regex("^(\\d+)\\.(\\d+)").find(b) ?: return null
            val major = x.groupValues[1].toInt().compareTo(y.groupValues[1].toInt())
            return if (major != 0) major else x.groupValues[2].toInt().compareTo(y.groupValues[2].toInt())
        }
    }
}

internal object BootloaderInspector {
    fun inspect(flash: ByteArray, flashId: Long?, chipKey: Int): BootloaderInfo {
        val (count, boot, identity) = BootloaderFlashPlan.inspectFlash(flash)
        val kind = when { count == 0 -> BootloaderKind.DAMAGED; boot == null -> BootloaderKind.UNKNOWN; identity == null -> BootloaderKind.STOCK; else -> BootloaderKind.OPEN }
        val boardTag = identity?.first
        val version = identity?.second
        val supported = identifyFm1(flash, flashId, boardTag, chipKey)
        val current = version?.let { versionAtLeast(it, "3.1") } == true
        val canInstall = supported && kind != BootloaderKind.DAMAGED && !current
        val label = when (kind) {
            BootloaderKind.STOCK -> "Stock M-VAVE bootloader"
            BootloaderKind.OPEN -> "m-bootloader " + version + " (" + boardTag + ")"
            BootloaderKind.DAMAGED -> "Bootloader table damaged or missing"
            BootloaderKind.UNKNOWN -> "Bootloader image unreadable"
        }
        val action = when (kind) {
            BootloaderKind.STOCK -> "Install m-bootloader 3.1"
            BootloaderKind.OPEN -> "Update m-bootloader to 3.1"
            else -> "Repair with m-bootloader 3.1"
        }
        val reason = when {
            boardTag == "smk37" -> "The installed bootloader identifies this as an SMK-37, not an FM-1."
            !supported -> "The flash layout does not positively identify an FM-1."
            kind == BootloaderKind.DAMAGED -> "The boot-area file table is damaged; automatic replacement is unsafe."
            current -> "m-bootloader " + version + " is already installed."
            else -> null
        }
        return BootloaderInfo(kind, label, version, boardTag, supported, canInstall, action, reason)
    }
    private fun identifyFm1(flash: ByteArray, flashId: Long?, tag: String?, key: Int): Boolean {
        if (flash.size != BootloaderFlashPlan.FLASH_SIZE || key != 0x980F || tag == "smk37") return false
        if (flash.copyOfRange(0xC1224, 0xC122C).contentEquals("trimdat\u0000".toByteArray()) ||
            flash.copyOfRange(0xFF000, 0xFF008).contentEquals("TRIMCOPY".toByteArray())) return false
        if (tag == "fm1") return flashId == null || flashId == 0x856014L || flashId == 0xB36014L
        if (flashId != 0x856014L && flashId != 0xB36014L) return false
        val regions = appRegions(flash, key)
        if (regions["USRTRIM"] == 0xC1000L) return false
        return ((regions["VM"] == 0x93000L || regions["BTIF"] == 0xE9000L) && regions["USR"] == 0xEA000L) ||
            (regions["VM"] == 0xBA000L && regions["SEQ64"] == 0xDA000L && regions["BTIF"] == 0xEC000L)
    }
    private fun appRegions(flash: ByteArray, key: Int): Map<String, Long> {
        val out = mutableMapOf<String, Long>()
        for (i in 0 until 16) {
            val raw = appRead(flash, i * 32, 32, key) ?: break
            if (crc16(raw, 2, 32) != u16(raw, 0)) break
            val attr = raw[12].toInt() and 0xFF
            val name = cstr(raw, 16, 32)
            if ((attr == 0x12 || attr == 0x92) && name.isNotEmpty()) out[name] = u32(raw, 4)
        }
        return out
    }
    private fun appRead(flash: ByteArray, off: Int, len: Int, key: Int): ByteArray? {
        if (off < 0 || len < 0 || 0x4000L + off + len > flash.size) return null
        val out = ByteArray(len); var copied = 0
        while (copied < len) {
            val pos = off + copied; val aligned = pos and -32; val inside = pos - aligned; val start = 0x4000 + aligned
            if (start + 32 > flash.size) return null
            val block = enc(flash.copyOfRange(start, start + 32), key xor (aligned ushr 2))
            val n = minOf(32 - inside, len - copied)
            block.copyInto(out, copied, inside, inside + n); copied += n
        }
        return out
    }
    private fun enc(data: ByteArray, initial: Int): ByteArray {
        var key = initial and 0xFFFF
        return ByteArray(data.size) { i ->
            val out = (data[i].toInt() xor key).toByte()
            key = ((key shl 1) xor if (key and 0x8000 != 0) 0x1021 else 0) and 0xFFFF
            out
        }
    }
    private fun crc16(b: ByteArray, start: Int, end: Int): Int {
        var crc = 0
        for (i in start until end) {
            crc = crc xor ((b[i].toInt() and 0xFF) shl 8)
            repeat(8) { crc = if (crc and 0x8000 != 0) ((crc shl 1) xor 0x1021) and 0xFFFF else (crc shl 1) and 0xFFFF }
        }
        return crc
    }
    private fun u16(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
    private fun u32(b: ByteArray, at: Int): Long =
        (b[at].toLong() and 0xFF) or ((b[at + 1].toLong() and 0xFF) shl 8) or
            ((b[at + 2].toLong() and 0xFF) shl 16) or ((b[at + 3].toLong() and 0xFF) shl 24)
    private fun cstr(b: ByteArray, start: Int, end: Int): String {
        val stop = (start until end).firstOrNull { b[it] == 0.toByte() } ?: end
        return b.copyOfRange(start, stop).toString(Charsets.US_ASCII)
    }
    private fun versionAtLeast(a: String, b: String): Boolean {
        val x = Regex("^(\\d+)\\.(\\d+)").find(a) ?: return false
        val y = Regex("^(\\d+)\\.(\\d+)").find(b) ?: return false
        val major = x.groupValues[1].toInt().compareTo(y.groupValues[1].toInt())
        return (if (major != 0) major else x.groupValues[2].toInt().compareTo(y.groupValues[2].toInt())) >= 0
    }
}
