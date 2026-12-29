package de.mightycoco.fm1flasher

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.CRC32

internal data class FlashBackupResult(
    val dumpFile: File,
    val metadataFile: File,
    val bytes: Int,
    val sha256: String,
    val flashId: Long,
    val chipKey: Int,
    val loaderVersion: String
)

internal data class FlashFirmwareResult(
    val packageIdentity: String,
    val sectorsWritten: Int,
    val backup: FlashBackupResult
)

internal data class FlashBootloaderResult(
    val bootloaderInfo: BootloaderInfo,
    val sectorsWritten: Int,
    val backup: FlashBackupResult
)

private data class FlashHardwareIdentity(
    val vendor: String,
    val product: String,
    val flashId: Long,
    val chipKey: Int,
    val loaderVersion: String
)

/**
 * FM-1 flash operations. Firmware writes are limited to validated FM-1
 * packages; the bootloader and factory-data sectors are never programmed.
 */
internal class UsbFlashBackup(
    private val manager: UsbManager,
    private val device: UsbDevice,
    private val backupDirectory: File,
    private val onProgress: (String) -> Unit,
    private val onBackupSaved: (FlashBackupResult) -> Unit = {},
    private val onFlashMap: (FlashMapSnapshot) -> Unit = {}
) {
    companion object {
        private const val IDENTIFY = 0xFC40
        private const val CRC32_COMMAND = 0xFC41
        private const val LAST_ERROR = 0xFC46
        private const val ERASE_SECTOR = 0xFB01
        private const val WRITE_FLASH = 0xFB04
        private const val WRITE_MEMORY = 0xFB06
        private const val JUMP = 0xFB08
        private const val READ_FLASH = 0xFD05
        private const val READ_KEY = 0xFC09
        private const val ONLINE_DEVICE = 0xFC0A
        private const val LOADER_ARG = 1
        private const val OUT_OF_RANGE = 3
        private const val SLOT_A = 0x01C20000L
        private const val SLOT_B = 0x01C28000L
        private const val FLASH_SIZE = 1024 * 1024
        private const val READ_CHUNK = 16 * 1024
        private const val WRITE_CHUNK = 512
        private const val EXPECTED_CHIP_KEY = 0x980F
        private val SUPPORTED_FLASH_IDS = setOf(0x856014L, 0xB36014L)
    }

    fun run(): FlashBackupResult {
        UsbMassStorageTransport.open(manager, device).use { usb ->
            val hardware = prepareLoader(usb)
            val flash = readVerifiedFlash(usb)
            return saveVerifiedBackup(flash, hardware)
        }
    }

    fun inspectFlashMap(): FlashMapSnapshot {
        UsbMassStorageTransport.open(manager, device).use { usb ->
            val hardware = prepareLoader(usb)
            val flash = readVerifiedFlash(usb, hardware, publishReadProgress = true)
            return FlashMapSnapshot(
                chipName = flashChipDescription(hardware.flashId),
                capacityBytes = FLASH_SIZE.toLong(),
                sectorSizeBytes = FirmwareFlashPlan.SECTOR_SIZE,
                sectors = FirmwareFlashPlan.sectorMap(flash, hardware.chipKey).map {
                    it.copy(status = FlashSectorStatus.VERIFIED)
                },
                progress = FlashProgress("Memory", "Verified", null,
                    FLASH_SIZE / FirmwareFlashPlan.SECTOR_SIZE,
                    FLASH_SIZE / FirmwareFlashPlan.SECTOR_SIZE),
                bootloaderInfo = BootloaderInspector.inspect(flash, hardware.flashId, hardware.chipKey)
            )
        }
    }

    /**
     * Leaves ROM download mode using the upstream M-Flasher restart program.
     * The program clears the download marker and requests a software reset.
     */
    fun restartDevice() {
        UsbMassStorageTransport.open(manager, device).use { usb ->
            prepareLoader(usb)
            val identity = probe(usb, IDENTIFY)
                ?: error("The active M-Flasher loader could not be identified; device was not restarted.")
            check(identity.copyOfRange(0, 4).contentEquals("MFLR".toByteArray())) {
                "Unexpected loader identity; device was not restarted."
            }
            val activeAddress = readBe32(identity, 8)
            val target = if (activeAddress == SLOT_B) SLOT_A else SLOT_B
            val program = byteArrayOf(
                0xC4.toByte(), 0xFF.toByte(), 0x80.toByte(), 0xFD.toByte(),
                0xC7.toByte(), 0x01, 0x41, 0x20, 0xC1.toByte(), 0x60,
                0xC1.toByte(), 0x61, 0xC1.toByte(), 0x62, 0xC1.toByte(), 0x63,
                0x20, 0x00, 0x60, 0xE0.toByte(), 0x80.toByte(), 0x4B, 0x41,
                0x60, 0x42, 0x30, 0x21, 0x19, 0xC1.toByte(), 0x60, 0x20,
                0x00, 0xF7.toByte(), 0x9F.toByte()
            )
            val encrypted = crcCipher(program, -1)
            val writeArgs = be32(target) + be16(encrypted.size) +
                byteArrayOf(0) + le16(crc16(encrypted))
            usb.execute(cdb(WRITE_MEMORY, writeArgs), dataOut = encrypted)

            // A successful response is fine. Only suppress a transport failure if
            // the USB device actually disappeared during the reset; command refusals
            // and failures while it remains attached must reach the caller.
            val jumpArgs = be32(target) + be16(LOADER_ARG)
            try {
                usb.execute(cdb(JUMP, jumpArgs), dataInLength = 16)
            } catch (error: Exception) {
                val stillAttached = manager.deviceList.values.any {
                    it.deviceName == device.deviceName && it.deviceId == device.deviceId
                }
                if (error is ScsiCommandRefused || stillAttached) throw error
            }
        }
    }

    fun flashFirmware(packageFile: File): FlashFirmwareResult {
        require(packageFile.isFile && packageFile.length() in 1..64L * 1024L * 1024L) {
            "Select a valid firmware package no larger than 64 MiB."
        }
        val firmware = FirmwarePackage.parse(packageFile.readBytes())
        UsbMassStorageTransport.open(manager, device).use { usb ->
            val hardware = prepareLoader(usb)
            val current = readVerifiedFlash(usb)
            val backup = saveVerifiedBackup(current, hardware)
            val plan = FirmwareFlashPlan.create(current, firmware, hardware.chipKey, hardware.flashId)
            onProgress(
                "Verified recovery backup saved as ${backup.dumpFile.name}. " +
                    "Writing ${plan.sectorAddresses.size} firmware sectors…"
            )
            val sectorStates = MutableList(FLASH_SIZE / FirmwareFlashPlan.SECTOR_SIZE) { index ->
                val address = index * FirmwareFlashPlan.SECTOR_SIZE
                val region = when {
                    index < FirmwareFlashPlan.BOOT_AREA_SIZE / FirmwareFlashPlan.SECTOR_SIZE -> FlashRegion.BOOTLOADER
                    address >= FirmwareFlashPlan.FACTORY_DATA_START -> FlashRegion.RESERVED
                    plan.dataRegions.any { address >= it.first && address < it.last + 1 } -> FlashRegion.DATA
                    address >= FirmwareFlashPlan.BOOT_AREA_SIZE && address < firmware.flashImage.size -> FlashRegion.FIRMWARE
                    else -> FlashRegion.UNKNOWN
                }
                FlashSector(index, region)
            }
            var completedSectors = 0
            fun publishMap(phase: String, currentAddress: Int?) {
                onFlashMap(
                    FlashMapSnapshot(
                        chipName = flashChipDescription(hardware.flashId),
                        capacityBytes = FLASH_SIZE.toLong(),
                        sectorSizeBytes = FirmwareFlashPlan.SECTOR_SIZE,
                        sectors = sectorStates.toList(),
                        progress = FlashProgress(
                            operation = "Firmware",
                            phase = phase,
                            currentSector = currentAddress?.div(FirmwareFlashPlan.SECTOR_SIZE),
                            completedSectors = completedSectors,
                            totalSectors = plan.sectorAddresses.size
                        )
                    )
                )
            }
            publishMap("Ready", null)
            plan.sectorAddresses.forEachIndexed { index, address ->
                require(address >= FirmwareFlashPlan.BOOT_AREA_SIZE &&
                    address < FirmwareFlashPlan.FACTORY_DATA_START &&
                    address % FirmwareFlashPlan.SECTOR_SIZE == 0
                ) { "Refusing to erase a protected or unaligned flash sector." }
                onProgress(
                    "Writing sector ${index + 1} of ${plan.sectorAddresses.size} " +
                        "at 0x${address.toString(16).uppercase()}…"
                )
                val sectorIndex = address / FirmwareFlashPlan.SECTOR_SIZE
                try {
                    writeAndVerifySector(
                        usb,
                        address,
                        plan.target.copyOfRange(address, address + FirmwareFlashPlan.SECTOR_SIZE)
                    ) { status ->
                        sectorStates[sectorIndex] = sectorStates[sectorIndex].copy(status = status)
                        publishMap(
                            when (status) {
                                FlashSectorStatus.ERASING -> "Erasing"
                                FlashSectorStatus.WRITING -> "Writing"
                                FlashSectorStatus.VERIFYING -> "Verifying"
                                FlashSectorStatus.VERIFIED -> "Verified"
                                FlashSectorStatus.FAILED -> "Failed"
                                else -> status.name.lowercase()
                            },
                            address
                        )
                    }
                } catch (error: Exception) {
                    sectorStates[sectorIndex] = sectorStates[sectorIndex].copy(status = FlashSectorStatus.FAILED)
                    publishMap("Failed", address)
                    throw error
                }
                completedSectors++
                publishMap("Writing", address)
            }

            publishMap("Final CRC32", null)
            onProgress("Checking final flash CRC32…")
            val expectedCrc = CRC32().apply { update(plan.target) }.value
            try {
                check(chipCrc32(usb, FirmwareFlashPlan.FLASH_SIZE) == expectedCrc) {
                    "Final flash CRC32 does not match the planned firmware. Keep the saved recovery backup."
                }
            } catch (error: Exception) {
                plan.sectorAddresses.forEach { address ->
                    val sectorIndex = address / FirmwareFlashPlan.SECTOR_SIZE
                    sectorStates[sectorIndex] = sectorStates[sectorIndex].copy(status = FlashSectorStatus.FAILED)
                }
                publishMap("CRC failed", null)
                throw error
            }
            publishMap("Complete", null)
            return FlashFirmwareResult(firmware.identity, plan.sectorAddresses.size, backup)
        }
    }

    fun flashBootloader(bootImage: ByteArray): FlashBootloaderResult {
        UsbMassStorageTransport.open(manager, device).use { usb ->
            val hardware = prepareLoader(usb)
            val current = readVerifiedFlash(usb, hardware, publishReadProgress = true)
            val backup = saveVerifiedBackup(current, hardware)
            val plan = BootloaderFlashPlan.create(current, bootImage, hardware.flashId, hardware.chipKey)
            onProgress("Verified recovery backup saved as " + backup.dumpFile.name + ". Installing m-bootloader…")
            val sectorStates = FirmwareFlashPlan.sectorMap(current, hardware.chipKey).toMutableList()
            var completed = 0
            fun publish(phase: String, address: Int?) {
                onFlashMap(FlashMapSnapshot(
                    chipName = flashChipDescription(hardware.flashId),
                    capacityBytes = FLASH_SIZE.toLong(),
                    sectorSizeBytes = FirmwareFlashPlan.SECTOR_SIZE,
                    sectors = sectorStates.toList(),
                    progress = FlashProgress("Bootloader", phase,
                        address?.div(FirmwareFlashPlan.SECTOR_SIZE), completed, plan.sectorAddresses.size),
                    bootloaderInfo = plan.bootloaderInfo
                ))
            }
            publish("Ready", null)
            plan.sectorAddresses.forEachIndexed { index, address ->
                require(address in 0 until BootloaderFlashPlan.BOOT_AREA_SIZE &&
                    address % FirmwareFlashPlan.SECTOR_SIZE == 0) {
                    "Refusing to erase a sector outside the bootloader area."
                }
                val sectorIndex = address / FirmwareFlashPlan.SECTOR_SIZE
                onProgress("Writing bootloader sector " + (index + 1) + " of " +
                    plan.sectorAddresses.size + " at 0x" + address.toString(16).uppercase() + "…")
                try {
                    writeAndVerifySector(usb, address,
                        plan.target.copyOfRange(address, address + FirmwareFlashPlan.SECTOR_SIZE)) { status ->
                        sectorStates[sectorIndex] = sectorStates[sectorIndex].copy(
                            region = FlashRegion.BOOTLOADER, status = status)
                        publish(status.name.lowercase(), address)
                    }
                } catch (error: Exception) {
                    sectorStates[sectorIndex] = sectorStates[sectorIndex].copy(status = FlashSectorStatus.FAILED)
                    publish("Failed", address)
                    throw error
                }
                completed++
                publish("Verified", address)
            }
            onProgress("Checking the complete flash CRC32…")
            check(chipCrc32(usb, FLASH_SIZE) == CRC32().apply { update(plan.target) }.value) {
                "Final flash CRC32 does not match the bootloader plan. Keep the saved recovery backup."
            }
            val bootReadback = usb.execute(
                cdb(READ_FLASH, be32(0) + be16(BootloaderFlashPlan.BOOT_AREA_SIZE)),
                dataInLength = BootloaderFlashPlan.BOOT_AREA_SIZE)
            check(bootReadback.contentEquals(plan.bootArea)) {
                "Bootloader area read-back differs from the verified plan. Keep the saved recovery backup."
            }
            publish("Complete", null)
            onProgress("m-bootloader " + plan.bootloaderInfo.version + " installed and verified.")
            return FlashBootloaderResult(plan.bootloaderInfo, plan.sectorAddresses.size, backup)
        }
    }

    private fun flashChipDescription(id: Long): String {
        val hex = "0x" + id.toString(16).uppercase().padStart(6, '0')
        val generation = when (id) {
            0x856014L -> "old"
            0xB36014L -> "new"
            else -> "unknown"
        }
        return "FM-1 flash · JEDEC $hex ($generation)"
    }

    private fun prepareLoader(usb: UsbMassStorageTransport): FlashHardwareIdentity {
            onProgress("Checking USB download-mode identity…")
            val inquiry = usb.execute(byteArrayOf(0x12, 0, 0, 0, 36, 0), dataInLength = 36)
            val vendor = inquiry.copyOfRange(8, 16).toString(Charsets.US_ASCII).trim()
            val product = inquiry.copyOfRange(16, 32).toString(Charsets.US_ASCII).trim()
            check(vendor == "WL82" && product == "UBOOT1.00") {
                "Unexpected USB identity: " + vendor + " " + product + "."
            }

            onProgress("Checking the active flash loader…")
            val running = probe(usb, IDENTIFY)?.let { response ->
                if (response.copyOfRange(0, 4).contentEquals("MFLR".toByteArray())) {
                    val version = response.copyOfRange(4, 7).toString(Charsets.US_ASCII).trim('\u0000')
                    version to readBe32(response, 8)
                } else null
            }
            val bundledA = FlashLoaderAssets.loaderA()
            val bundledVersion = loaderVersion(bundledA)

            val otherLoader = if (running == null) {
                try {
                    probe(usb, ONLINE_DEVICE) != null
                } catch (_: ScsiCommandRefused) {
                    false
                }
            } else false
            check(!otherLoader) {
                "A different flash loader is already running. Power-cycle the FM-1 and re-enter download mode."
            }

            if (running?.first != bundledVersion) {
                val target = if (running?.second == SLOT_B) SLOT_A else SLOT_B
                val image = if (target == SLOT_A) bundledA else FlashLoaderAssets.loaderB()
                onProgress("Uploading M-Flasher loader to volatile RAM…")
                uploadLoader(usb, target, image)
                onProgress("Starting the RAM loader…")
                val jump = usb.execute(cdb(JUMP, be32(target) + be16(LOADER_ARG)), dataInLength = 16)
                check(readBe16(jump, 0) == JUMP) { "The RAM loader did not acknowledge its start command." }
                Thread.sleep(100)
            } else {
                onProgress("Using the already-running compatible RAM loader…")
            }

            val identity = call(usb, IDENTIFY, byteArrayOf())
            check(identity.copyOfRange(0, 4).contentEquals("MFLR".toByteArray())) {
                "The M-Flasher RAM loader did not identify itself."
            }
            val activeVersion = identity.copyOfRange(4, 7).toString(Charsets.US_ASCII).trim('\u0000')

            onProgress("Checking flash presence and chip identity…")
            // Clear the loader's previous error before the out-of-range probe,
            // exactly as the reference implementation does.
            call(usb, LAST_ERROR, byteArrayOf())
            runCatching { usb.execute(cdb(READ_FLASH, be32(0) + be16(32)), dataInLength = 32) }
            val errorState = call(usb, LAST_ERROR, byteArrayOf())
            check((errorState[0].toInt() and 0xFF) != OUT_OF_RANGE) {
                "The loader could not identify a readable flash chip."
            }

            val keyResponse = call(usb, READ_KEY, be32(0x00AC6900L))
            val keyBytes = crcCipher(byteArrayOf(keyResponse[5], keyResponse[4]), -1)
            val chipKey = (keyBytes[0].toInt() and 0xFF) or ((keyBytes[1].toInt() and 0xFF) shl 8)
            check(chipKey == EXPECTED_CHIP_KEY) {
                "Unsupported chip key 0x" + chipKey.toString(16).uppercase() + "; no flash data was read."
            }

            val online = call(usb, ONLINE_DEVICE, byteArrayOf())
            val flashId = (online[2].toLong() and 0xFF) or
                ((online[3].toLong() and 0xFF) shl 8) or
                ((online[4].toLong() and 0xFF) shl 16) or
                ((online[5].toLong() and 0xFF) shl 24)
            val chipDescription = flashChipDescription(flashId)
            if (flashId !in SUPPORTED_FLASH_IDS) {
                onProgress("$chipDescription · unsupported; refusing to read or write flash data.")
                error("Unsupported $chipDescription; no flash data was read or written.")
            }
            onProgress(chipDescription)

        return FlashHardwareIdentity(vendor, product, flashId, chipKey, activeVersion)
    }

    private fun readVerifiedFlash(
        usb: UsbMassStorageTransport,
        hardware: FlashHardwareIdentity? = null,
        publishReadProgress: Boolean = false
    ): ByteArray {
        val deadlineNanos = System.nanoTime() + 90_000_000_000L
        val sectorCount = FLASH_SIZE / FirmwareFlashPlan.SECTOR_SIZE
        val readStates = MutableList(sectorCount) { FlashSectorStatus.UNTOUCHED }
        fun publishReadMap(phase: String, currentOffset: Int?, completed: Int) {
            if (!publishReadProgress || hardware == null) return
            onFlashMap(FlashMapSnapshot(
                chipName = flashChipDescription(hardware.flashId),
                capacityBytes = FLASH_SIZE.toLong(),
                sectorSizeBytes = FirmwareFlashPlan.SECTOR_SIZE,
                sectors = readStates.mapIndexed { index, status ->
                    FlashSector(index, FlashRegion.UNKNOWN, status)
                },
                progress = FlashProgress("Memory", phase,
                    currentOffset?.div(FirmwareFlashPlan.SECTOR_SIZE),
                    completed.coerceIn(0, sectorCount), sectorCount)
            ))
        }
        onProgress("Reading flash, pass 1 of 2…")
        val first = readFlash(usb, 1, deadlineNanos) { offset ->
            val completed = offset / FirmwareFlashPlan.SECTOR_SIZE
            for (index in 0 until completed) readStates[index] = FlashSectorStatus.READ
            if (completed < sectorCount) readStates[completed] = FlashSectorStatus.READING
            publishReadMap("Read pass 1/2", offset.takeIf { completed < sectorCount }, completed)
        }
        readStates.indices.forEach { readStates[it] = FlashSectorStatus.READ }
        publishReadMap("Read pass 1/2 complete", null, sectorCount)
        onProgress("Reading flash, pass 2 of 2…")
        val second = readFlash(usb, 2, deadlineNanos) { offset ->
            val completed = offset / FirmwareFlashPlan.SECTOR_SIZE
            for (index in 0 until completed) readStates[index] = FlashSectorStatus.READ
            if (completed < sectorCount) readStates[completed] = FlashSectorStatus.READING
            publishReadMap("Verifying pass 2/2", offset.takeIf { completed < sectorCount }, completed)
        }
        check(first.contentEquals(second)) {
            "The two flash reads differ. Backup rejected; no file was saved."
        }
        onProgress("Comparing the chip CRC32…")
        publishReadMap("Checking chip CRC32", null, sectorCount)
        val chipCrc = chipCrc32(usb, FLASH_SIZE)
        check(chipCrc == CRC32().apply { update(first) }.value) {
            "CRC32 mismatch. Backup rejected; no file was saved."
        }
        readStates.indices.forEach { readStates[it] = FlashSectorStatus.VERIFIED }
        publishReadMap("Verified", null, sectorCount)
        return first
    }

    private fun saveVerifiedBackup(
        flash: ByteArray,
        hardware: FlashHardwareIdentity
    ): FlashBackupResult {
        onProgress("Saving verified recovery backup…")
        check(backupDirectory.isDirectory || backupDirectory.mkdirs()) {
            "Could not create the private backup directory."
        }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        var suffix = 0
        var dump: File
        var metadata: File
        do {
            val name = "FM-1-flash-$stamp" + if (suffix == 0) "" else "-$suffix"
            dump = File(backupDirectory, "$name.bin")
            metadata = File(backupDirectory, "$name.json")
            suffix++
        } while (dump.exists() || metadata.exists())

        val sha = MessageDigest.getInstance("SHA-256").digest(flash)
            .joinToString("") { "%02x".format(it) }
        val chipCrc = CRC32().apply { update(flash) }.value
        val json = JSONObject()
            .put("device", "M-VAVE FM-1")
            .put("usb_vendor_id", "4C4A")
            .put("usb_product_id", "8057")
            .put("usb_vendor", hardware.vendor)
            .put("usb_product", hardware.product)
            .put("flash_size_bytes", FLASH_SIZE)
            .put("flash_id", "0x" + hardware.flashId.toString(16).uppercase())
            .put("chip_key", "0x" + hardware.chipKey.toString(16).uppercase())
            .put("loader", "M-Flasher " + hardware.loaderVersion)
            .put("chip_crc32", "%08x".format(chipCrc))
            .put("sha256", sha)
            .put("read_passes", 2)
            .put("verified", true)
            .toString(2)
        try {
            java.io.FileOutputStream(dump).use { output ->
                output.write(flash)
                output.fd.sync()
            }
            java.io.FileOutputStream(metadata).use { output ->
                output.write(json.toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
        } catch (error: Exception) {
            dump.delete()
            metadata.delete()
            throw error
        }
        val result = FlashBackupResult(
            dump, metadata, flash.size, sha, hardware.flashId, hardware.chipKey, hardware.loaderVersion
        )
        onBackupSaved(result)
        return result
    }

    private fun writeAndVerifySector(
        usb: UsbMassStorageTransport,
        address: Int,
        expected: ByteArray,
        onSectorStatus: (FlashSectorStatus) -> Unit = {}
    ) {
        require(expected.size == FirmwareFlashPlan.SECTOR_SIZE)
        repeat(2) { attempt ->
            onSectorStatus(FlashSectorStatus.ERASING)
            call(usb, ERASE_SECTOR, be32(address.toLong()))
            onSectorStatus(FlashSectorStatus.WRITING)
            var offset = 0
            while (offset < expected.size) {
                val chunk = expected.copyOfRange(offset, minOf(offset + WRITE_CHUNK, expected.size))
                if (chunk.any { it != 0xFF.toByte() }) {
                    val chunkAddress = address + offset
                    val args = be32(chunkAddress.toLong()) + be16(chunk.size) +
                        byteArrayOf(0) + le16(crc16(chunk))
                    usb.execute(cdb(WRITE_FLASH, args), dataOut = chunk)
                }
                offset += chunk.size
            }
            onSectorStatus(FlashSectorStatus.VERIFYING)
            val actual = usb.execute(
                cdb(READ_FLASH, be32(address.toLong()) + be16(expected.size)),
                dataInLength = expected.size
            )
            if (actual.contentEquals(expected)) {
                onSectorStatus(FlashSectorStatus.VERIFIED)
                return
            }
            if (attempt == 1) {
                onSectorStatus(FlashSectorStatus.FAILED)
                error("Sector verification failed at 0x${address.toString(16).uppercase()} after one retry.")
            }
            onProgress("Sector verification mismatch; retrying 0x${address.toString(16).uppercase()}…")
        }
    }

    private fun readFlash(
        usb: UsbMassStorageTransport,
        pass: Int,
        deadlineNanos: Long,
        onReadProgress: (Int) -> Unit = {}
    ): ByteArray {
        val bytes = ByteArray(FLASH_SIZE)
        var offset = 0
        while (offset < bytes.size) {
            check(System.nanoTime() <= deadlineNanos) {
                "Flash inspection exceeded its 90-second time limit. Check the USB connection and retry."
            }
            val count = minOf(READ_CHUNK, bytes.size - offset)
            val chunk = usb.execute(cdb(READ_FLASH, be32(offset.toLong()) + be16(count)), dataInLength = count)
            check(chunk.size == count) { "Short flash read at 0x" + offset.toString(16) + "." }
            chunk.copyInto(bytes, offset)
            offset += count
            onProgress("Reading flash, pass " + pass + " of 2: " + offset / 1024 + " / 1024 KiB")
            onReadProgress(offset)
        }
        return bytes
    }

    private fun chipCrc32(usb: UsbMassStorageTransport, size: Int): Long {
        val r = call(usb, CRC32_COMMAND, be32(0) + be32(size.toLong()))
        return ((r[0].toLong() and 0xFF) shl 24) or
            ((r[1].toLong() and 0xFF) shl 16) or
            ((r[2].toLong() and 0xFF) shl 8) or (r[3].toLong() and 0xFF)
    }

    private fun uploadLoader(usb: UsbMassStorageTransport, address: Long, image: ByteArray) {
        require(address == SLOT_A || address == SLOT_B)
        require(image.isNotEmpty() && image.size <= 0x8000)
        var offset = 0
        while (offset < image.size) {
            val chunk = image.copyOfRange(offset, minOf(offset + 512, image.size))
            val encrypted = crcCipher(chunk, -1)
            val target = address + offset
            val args = be32(target) + be16(encrypted.size) + byteArrayOf(0) + le16(crc16(encrypted))
            usb.execute(cdb(WRITE_MEMORY, args), dataOut = encrypted)
            offset += chunk.size
        }
    }

    private fun probe(usb: UsbMassStorageTransport, command: Int): ByteArray? =
        try {
            val response = usb.execute(cdb(command, byteArrayOf()), dataInLength = 16)
            if (readBe16(response, 0) == command) response.copyOfRange(2, 16) else null
        } catch (_: ScsiCommandRefused) {
            null
        }

    private fun call(usb: UsbMassStorageTransport, command: Int, args: ByteArray): ByteArray {
        val response = usb.execute(cdb(command, args), dataInLength = 16)
        if (readBe16(response, 0) != command) throw ScsiCommandRefused("Unexpected response to SCSI command.")
        return response.copyOfRange(2, 16)
    }

    private fun loaderVersion(image: ByteArray): String {
        val marker = "MFLR".toByteArray()
        val at = (0..image.size - marker.size).firstOrNull {
            image.copyOfRange(it, it + marker.size).contentEquals(marker)
        } ?: error("Bundled loader has no version marker.")
        return image.copyOfRange(at + 4, at + 7).toString(Charsets.US_ASCII)
    }

    private fun cdb(command: Int, args: ByteArray): ByteArray {
        require(args.size <= 14)
        return ByteArray(16) { 0xFF.toByte() }.also {
            it[0] = (command ushr 8).toByte()
            it[1] = command.toByte()
            args.copyInto(it, 2)
        }
    }

    private fun crcCipher(data: ByteArray, key: Int): ByteArray {
        val magic = byteArrayOf(
            0xC3.toByte(), 0xCF.toByte(), 0xC0.toByte(), 0xE8.toByte(),
            0xCE.toByte(), 0xD2.toByte(), 0xB0.toByte(), 0xAE.toByte(),
            0xC4.toByte(), 0xE3.toByte(), 0xA3.toByte(), 0xAC.toByte(),
            0xD3.toByte(), 0xF1.toByte(), 0xC1.toByte(), 0xD6.toByte()
        )
        var crc = crc16Update(key and 0xFFFF, byteArrayOf((key ushr 16).toByte(), (key ushr 24).toByte()))
        return ByteArray(data.size) { i ->
            crc = crc16Update(crc, byteArrayOf(magic[i % magic.size]))
            (data[i].toInt() xor (crc and 0xFF)).toByte()
        }
    }

    private fun crc16(data: ByteArray): Int = crc16Update(0, data)

    private fun crc16Update(initial: Int, data: ByteArray): Int {
        var crc = initial and 0xFFFF
        for (value in data) {
            crc = crc xor ((value.toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if (crc and 0x8000 != 0) ((crc shl 1) xor 0x1021) and 0xFFFF
                else (crc shl 1) and 0xFFFF
            }
        }
        return crc
    }

    private fun be16(value: Int) = byteArrayOf((value ushr 8).toByte(), value.toByte())
    private fun le16(value: Int) = byteArrayOf(value.toByte(), (value ushr 8).toByte())
    private fun be32(value: Long) = byteArrayOf(
        (value ushr 24).toByte(), (value ushr 16).toByte(),
        (value ushr 8).toByte(), value.toByte()
    )
    private fun readBe16(b: ByteArray, at: Int) =
        ((b[at].toInt() and 0xFF) shl 8) or (b[at + 1].toInt() and 0xFF)
    private fun readBe32(b: ByteArray, at: Int): Long =
        ((b[at].toLong() and 0xFF) shl 24) or ((b[at + 1].toLong() and 0xFF) shl 16) or
            ((b[at + 2].toLong() and 0xFF) shl 8) or (b[at + 3].toLong() and 0xFF)
}
