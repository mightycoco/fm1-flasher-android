package de.mightycoco.fm1flasher

import kotlin.math.min

internal data class FirmwareResource(
    val name: String,
    val address: Int?,
    val data: ByteArray
)

internal data class FirmwarePackage(
    val identity: String,
    val model: String,
    val flashImage: ByteArray,
    val resources: List<FirmwareResource>
) {
    companion object {
        private const val BLOCK_SIZE = 0x30
        private const val BLOCK_DATA_SIZE = 0x2F
        private const val FILE_LIST_OFFSET = 0x40
        private const val FILE_ENTRY_SIZE = 0x50
        private const val RESOURCE_TYPE = 101
        private const val MAX_PACKAGE_SIZE = 64 * 1024 * 1024

        fun parse(raw: ByteArray): FirmwarePackage {
            require(raw.size in 0x1000..MAX_PACKAGE_SIZE) {
                "Firmware package size must be between 4 KiB and 64 MiB."
            }

            val encryptedHeader = ByteArray(0x40)
            raw.copyInto(encryptedHeader, 0, 0, BLOCK_DATA_SIZE)
            raw.copyInto(encryptedHeader, BLOCK_DATA_SIZE, BLOCK_SIZE, 0x41)
            val header = enc(encryptedHeader, 0xFFFF)
            require(crc16(header, 2, header.size) == u16le(header, 0)) {
                "Firmware package header checksum is invalid."
            }

            val imageSize = u32le(header, 4)
            require(imageSize <= raw.size.toLong()) { "Firmware package image length is invalid." }
            val markerCount = raw.size - imageSize.toInt()
            require(markerCount in 20..(raw.size / BLOCK_SIZE)) {
                "Firmware package identity markers are invalid."
            }

            val identity = buildString {
                for (index in 0 until markerCount) {
                    val marker = raw[index * BLOCK_SIZE + BLOCK_DATA_SIZE].toInt() and 0xFF
                    if (marker == 0x7D) break
                    val character = (marker - (index + 1)) and 0xFF
                    require(character in 0x20..0x7E) { "Firmware package identity is invalid." }
                    append(character.toChar())
                }
            }.trim()
            require(identity.isNotEmpty()) { "Firmware package has no device identity." }

            val image = ByteArray(imageSize.toInt())
            var written = 0
            for (index in 0 until markerCount) {
                raw.copyInto(image, written, index * BLOCK_SIZE, index * BLOCK_SIZE + BLOCK_DATA_SIZE)
                written += BLOCK_DATA_SIZE
            }
            raw.copyInto(image, written, markerCount * BLOCK_SIZE, raw.size)
            require(written + raw.size - markerCount * BLOCK_SIZE == image.size) {
                "Firmware package image length does not match its markers."
            }

            val fileCount = u16le(header, 8)
            val fileListEnd = FILE_LIST_OFFSET.toLong() + FILE_ENTRY_SIZE.toLong() * fileCount
            require(fileListEnd <= image.size) { "Firmware package file list is truncated." }
            val fileListEndInt = fileListEnd.toInt()
            require(crc16(image, FILE_LIST_OFFSET, fileListEndInt) == u16le(header, 2)) {
                "Firmware package file-list checksum is invalid."
            }

            var flashImage: ByteArray? = null
            val resources = mutableListOf<FirmwareResource>()
            for (index in 0 until fileCount) {
                val entryStart = FILE_LIST_OFFSET + index * FILE_ENTRY_SIZE
                val entry = enc(image.copyOfRange(entryStart, entryStart + FILE_ENTRY_SIZE), 0xFFFF)
                val type = u16le(entry, 0)
                val dataCrc = u16le(entry, 4)
                val dataOffset = u32le(entry, 8)
                val dataLength = u32le(entry, 12)
                val dataEnd = dataOffset + dataLength
                require(dataEnd >= dataOffset && dataEnd <= image.size.toLong()) {
                    "Firmware package contains a file outside its image."
                }
                val name = readName(entry, 0x40, entry.size)
                val data = image.copyOfRange(dataOffset.toInt(), dataEnd.toInt())

                if (type == 0 && name == "flash.bin") {
                    require(flashImage == null) { "Firmware package contains multiple flash images." }
                    require(crc16(data) == dataCrc) { "Firmware flash-image checksum is invalid." }
                    flashImage = data
                } else if (type == RESOURCE_TYPE) {
                    require(crc16(data) == dataCrc) { "Firmware resource '$name' checksum is invalid." }
                    val rawAddress = u32le(entry, 0x14)
                    resources += FirmwareResource(
                        name = name.ifBlank { "resource" },
                        address = rawAddress.takeIf { it != 0L }?.let {
                            require(it <= Int.MAX_VALUE) { "Firmware resource address is invalid." }
                            it.toInt()
                        },
                        data = data
                    )
                }
            }

            val flash = requireNotNull(flashImage) { "Firmware package has no flash.bin image." }
            require(flash.size > FirmwareFlashPlan.BOOT_AREA_SIZE &&
                flash.size % FirmwareFlashPlan.SECTOR_SIZE == 0 &&
                flash.size <= FirmwareFlashPlan.FACTORY_DATA_START
            ) {
                "Firmware flash image has an unsupported size or reaches protected factory data."
            }
            val model = identity.substringBeforeLast('_', identity)
            return FirmwarePackage(identity, model, flash, resources)
        }

        private fun readName(data: ByteArray, start: Int, end: Int): String {
            val stop = (start until end).firstOrNull { data[it] == 0.toByte() } ?: end
            return data.copyOfRange(start, stop).toString(Charsets.US_ASCII)
        }

        private fun u16le(data: ByteArray, offset: Int): Int =
            (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)

        private fun u32le(data: ByteArray, offset: Int): Long =
            (data[offset].toLong() and 0xFF) or
                ((data[offset + 1].toLong() and 0xFF) shl 8) or
                ((data[offset + 2].toLong() and 0xFF) shl 16) or
                ((data[offset + 3].toLong() and 0xFF) shl 24)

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
                val output = (data[index].toInt() xor key).toByte()
                key = ((key shl 1) xor if (key and 0x8000 != 0) 0x1021 else 0) and 0xFFFF
                output
            }
        }
    }
}

internal data class FirmwareFlashPlan(
    val target: ByteArray,
    val sectorAddresses: List<Int>,
    val dataRegions: List<IntRange> = emptyList()
) {
    companion object {
        const val FLASH_SIZE = 0x100000
        const val BOOT_AREA_SIZE = 0x4000
        const val FACTORY_DATA_START = 0xFF000
        const val SECTOR_SIZE = 0x1000
        private const val SUPPORTED_CHIP_KEY = 0x980F

        fun create(
            current: ByteArray,
            firmware: FirmwarePackage,
            chipKey: Int,
            flashId: Long
        ): FirmwareFlashPlan {
            require(current.size == FLASH_SIZE) { "Connected flash is not the supported 1 MiB size." }
            require(chipKey == SUPPORTED_CHIP_KEY) { "Unsupported flash key; firmware was not written." }
            require(flashId == 0x856014L || flashId == 0xB36014L) {
                "Unsupported flash chip; firmware was not written."
            }
            if (flashId == 0xB36014L) {
                val currentEntries = readAppEntries(current, chipKey)
                val regionsByName = currentEntries
                    .filter { it.attribute == 0x12 || it.attribute == 0x92 }
                    .associate { it.name to it.address }
                val standardLayout = (
                    (regionsByName["VM"] == 0x93000 || regionsByName["BTIF"] == 0xE9000) &&
                        regionsByName["USR"] == 0xEA000
                    ) || (
                    regionsByName["VM"] == 0xBA000 &&
                        regionsByName["SEQ64"] == 0xDA000 &&
                        regionsByName["BTIF"] == 0xEC000
                    )
                val hasSmkCalibration = current.copyOfRange(0xC1224, 0xC122C)
                    .contentEquals("trimdat\u0000".toByteArray()) ||
                    current.copyOfRange(0xFF000, 0xFF008).contentEquals("TRIMCOPY".toByteArray())
                require(standardLayout && !hasSmkCalibration) {
                    "The shared flash chip is not positively identified as an FM-1; firmware was not written."
                }
            }
            require(firmware.model in setOf("FM-1", "MiniFM")) {
                "This firmware package targets ${firmware.model}, not a supported FM-1 model."
            }
            require(firmware.flashImage.size <= FACTORY_DATA_START) {
                "Firmware image overlaps protected factory data."
            }

            val fileEntries = readAppEntries(firmware.flashImage, chipKey)
            val firmwareEntries = fileEntries.filter { it.attribute == 0x82 }
            require(firmwareEntries.isNotEmpty()) { "Firmware image has no valid application files." }
            for (entry in firmwareEntries) {
                val start = BOOT_AREA_SIZE.toLong() + entry.address
                val end = start + entry.length
                require(entry.length > 0 && end >= start && end <= firmware.flashImage.size.toLong()) {
                    "Firmware application file '${entry.name}' is outside its image."
                }
                val plain = appRead(
                    firmware.flashImage,
                    entry.address,
                    entry.length,
                    chipKey
                )
                require(crc16(plain) == entry.dataCrc) {
                    "Firmware application file '${entry.name}' checksum is invalid."
                }
            }

            val regions = fileEntries.filter { it.attribute == 0x12 || it.attribute == 0x92 }
                .mapNotNull { entry ->
                    val end = entry.address.toLong() + entry.length
                    if (entry.length <= 0 || end > FLASH_SIZE) null else entry.address to end.toInt()
                }
            val target = current.copyOf()
            firmware.flashImage.copyInto(target, BOOT_AREA_SIZE, BOOT_AREA_SIZE, firmware.flashImage.size)
            val occupiedResources = mutableListOf<IntRange>()
            for (resource in firmware.resources) {
                val address = resource.address
                    ?: error("Resource '${resource.name}' has no verified flash address; package not installed.")
                val end = address.toLong() + resource.data.size
                require(resource.data.isNotEmpty() && resource.data.size % SECTOR_SIZE == 0 &&
                    address % SECTOR_SIZE == 0 && address >= firmware.flashImage.size &&
                    address >= BOOT_AREA_SIZE && end <= FACTORY_DATA_START
                ) {
                    "Resource '${resource.name}' has an unsafe or unsupported flash range."
                }
                require(regions.any { (start, stop) -> address >= start && end <= stop }) {
                    "Resource '${resource.name}' is outside a data region declared by this firmware."
                }
                val range = address until end.toInt()
                require(occupiedResources.none { it.first < range.last + 1 && range.first <= it.last }) {
                    "Firmware resources overlap."
                }
                occupiedResources += range
                resource.data.copyInto(target, address)
            }

            require(target.copyOfRange(0, BOOT_AREA_SIZE).contentEquals(current.copyOfRange(0, BOOT_AREA_SIZE))) {
                "Protected bootloader region changed during planning."
            }
            require(target.copyOfRange(FACTORY_DATA_START, FLASH_SIZE)
                .contentEquals(current.copyOfRange(FACTORY_DATA_START, FLASH_SIZE))) {
                "Protected factory data changed during planning."
            }
            val sectors = (BOOT_AREA_SIZE until FACTORY_DATA_START step SECTOR_SIZE)
                .filter { start ->
                    !target.copyOfRange(start, start + SECTOR_SIZE)
                        .contentEquals(current.copyOfRange(start, start + SECTOR_SIZE))
                }
            require(sectors.isNotEmpty()) { "The connected device already has this firmware." }
            return FirmwareFlashPlan(target, sectors, regions.map { (start, end) -> start until end })
        }

        fun sectorMap(flash: ByteArray, chipKey: Int): List<FlashSector> {
            require(flash.size == FLASH_SIZE) { "Connected flash is not the supported 1 MiB size." }
            val regions = MutableList(FLASH_SIZE / SECTOR_SIZE) { FlashRegion.UNKNOWN }
            fun mark(start: Int, end: Int, region: FlashRegion) {
                val first = (start / SECTOR_SIZE).coerceIn(0, regions.size)
                val last = ((end + SECTOR_SIZE - 1) / SECTOR_SIZE).coerceIn(0, regions.size)
                for (sector in first until last) regions[sector] = region
            }

            mark(0, BOOT_AREA_SIZE, FlashRegion.BOOTLOADER)
            mark(FACTORY_DATA_START, FLASH_SIZE, FlashRegion.RESERVED)
            val entries = readAppEntries(flash, chipKey)
            val firmwareFiles = entries.filter { it.attribute == 0x82 }.filter { entry ->
                val start = BOOT_AREA_SIZE.toLong() + entry.address
                val end = start + entry.length
                entry.address >= 0 && entry.length > 0 && end >= start &&
                    start >= BOOT_AREA_SIZE && end <= FACTORY_DATA_START.toLong()
            }
            if (firmwareFiles.isNotEmpty()) {
                var firmwareEnd = BOOT_AREA_SIZE + firmwareFiles.maxOf { it.address + it.length }
                entries.firstOrNull { it.name == "PRCT" && it.address == 0 &&
                    it.length in 1..FACTORY_DATA_START }?.let {
                    firmwareEnd = maxOf(firmwareEnd, it.length)
                }
                mark(BOOT_AREA_SIZE, firmwareEnd, FlashRegion.FIRMWARE)
            }
            entries.filter { it.attribute == 0x12 || it.attribute == 0x92 }.forEach { entry ->
                val end = entry.address.toLong() + entry.length
                if (entry.length > 0 && entry.address >= BOOT_AREA_SIZE &&
                    end <= FACTORY_DATA_START.toLong() && end >= entry.address
                ) {
                    mark(entry.address, end.toInt(), FlashRegion.DATA)
                }
            }
            // App-table metadata is untrusted: protected bootloader/factory labels always win.
            mark(0, BOOT_AREA_SIZE, FlashRegion.BOOTLOADER)
            mark(FACTORY_DATA_START, FLASH_SIZE, FlashRegion.RESERVED)
            return regions.mapIndexed { index, region -> FlashSector(index, region) }
        }

        private data class AppEntry(
            val dataCrc: Int,
            val address: Int,
            val length: Int,
            val attribute: Int,
            val name: String
        )

        private fun readAppEntries(flash: ByteArray, chipKey: Int): List<AppEntry> {
            val entries = mutableListOf<AppEntry>()
            for (index in 0 until 16) {
                val raw = appRead(flash, index * 32, 32, chipKey)
                if (crc16(raw, 2, raw.size) != u16le(raw, 0)) break
                val address = u32le(raw, 4)
                val length = u32le(raw, 8)
                require(address <= Int.MAX_VALUE && length <= Int.MAX_VALUE) {
                    "Firmware application table contains an invalid range."
                }
                entries += AppEntry(
                    dataCrc = u16le(raw, 2),
                    address = address.toInt(),
                    length = length.toInt(),
                    attribute = raw[12].toInt() and 0xFF,
                    name = readName(raw, 16, raw.size)
                )
            }
            return entries
        }

        private fun appRead(flash: ByteArray, offset: Int, length: Int, chipKey: Int): ByteArray {
            require(offset >= 0 && length >= 0 &&
                BOOT_AREA_SIZE.toLong() + offset + length <= flash.size.toLong()
            ) { "Firmware application data is truncated." }
            val result = ByteArray(length)
            var copied = 0
            while (copied < length) {
                val appOffset = offset + copied
                val blockOffset = appOffset and 0xFFFFFFE0.toInt()
                val insideBlock = appOffset - blockOffset
                val source = BOOT_AREA_SIZE + blockOffset
                require(source + 32 <= flash.size) { "Firmware application data is truncated." }
                val key = chipKey xor (blockOffset ushr 2)
                val block = enc(flash.copyOfRange(source, source + 32), key)
                val count = min(32 - insideBlock, length - copied)
                block.copyInto(result, copied, insideBlock, insideBlock + count)
                copied += count
            }
            return result
        }

        private fun readName(data: ByteArray, start: Int, end: Int): String {
            val stop = (start until end).firstOrNull { data[it] == 0.toByte() } ?: end
            return data.copyOfRange(start, stop).toString(Charsets.US_ASCII)
        }

        private fun u16le(data: ByteArray, offset: Int): Int =
            (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)

        private fun u32le(data: ByteArray, offset: Int): Long =
            (data[offset].toLong() and 0xFF) or
                ((data[offset + 1].toLong() and 0xFF) shl 8) or
                ((data[offset + 2].toLong() and 0xFF) shl 16) or
                ((data[offset + 3].toLong() and 0xFF) shl 24)

        private fun crc16(data: ByteArray): Int = crc16(data, 0, data.size)

        private fun crc16(data: ByteArray, start: Int, end: Int): Int {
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
                val output = (data[index].toInt() xor key).toByte()
                key = ((key shl 1) xor if (key and 0x8000 != 0) 0x1021 else 0) and 0xFFFF
                output
            }
        }
    }
}
