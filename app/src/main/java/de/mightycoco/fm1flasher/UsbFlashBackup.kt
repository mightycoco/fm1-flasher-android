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

/**
 * Read-only flash backup engine. WRITE_MEMORY is used only for the bundled
 * loader upload to volatile RAM. No flash erase or flash-program command exists
 * in this class.
 */
internal class UsbFlashBackup(
    private val manager: UsbManager,
    private val device: UsbDevice,
    private val backupDirectory: File,
    private val onProgress: (String) -> Unit
) {
    companion object {
        private const val IDENTIFY = 0xFC40
        private const val CRC32_COMMAND = 0xFC41
        private const val LAST_ERROR = 0xFC46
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
        private const val EXPECTED_CHIP_KEY = 0x980F
        private val SUPPORTED_FLASH_IDS = setOf(0x856014L, 0xB36014L)
    }

    fun run(): FlashBackupResult {
        UsbMassStorageTransport.open(manager, device).use { usb ->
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
            check(flashId in SUPPORTED_FLASH_IDS) {
                "Unsupported flash ID 0x" + flashId.toString(16).uppercase() + "; no flash data was read."
            }

            onProgress("Reading flash, pass 1 of 2…")
            val first = readFlash(usb, 1)
            onProgress("Reading flash, pass 2 of 2…")
            val second = readFlash(usb, 2)
            check(first.contentEquals(second)) {
                "The two flash reads differ. Backup rejected; no file was saved."
            }

            onProgress("Comparing the chip CRC32…")
            val chipCrc = chipCrc32(usb, FLASH_SIZE)
            val localCrc = CRC32().apply { update(first) }.value
            check(chipCrc == localCrc) {
                "CRC32 mismatch. Backup rejected; no file was saved."
            }

            onProgress("Saving verified backup…")
            backupDirectory.mkdirs()
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val dump = File(backupDirectory, "FM-1-flash-" + stamp + ".bin")
            val metadata = File(backupDirectory, "FM-1-flash-" + stamp + ".json")
            val sha = MessageDigest.getInstance("SHA-256").digest(first)
                .joinToString("") { "%02x".format(it) }
            dump.writeBytes(first)
            val json = JSONObject()
                .put("device", "M-VAVE FM-1")
                .put("usb_vendor_id", "4C4A")
                .put("usb_product_id", "8057")
                .put("usb_vendor", vendor)
                .put("usb_product", product)
                .put("flash_size_bytes", FLASH_SIZE)
                .put("flash_id", "0x" + flashId.toString(16).uppercase())
                .put("chip_key", "0x" + chipKey.toString(16).uppercase())
                .put("loader", "M-Flasher " + activeVersion)
                .put("chip_crc32", "%08x".format(chipCrc))
                .put("sha256", sha)
                .put("read_passes", 2)
                .put("verified", true)
            metadata.writeText(json.toString(2))
            return FlashBackupResult(dump, metadata, first.size, sha, flashId, chipKey, activeVersion)
        }
    }

    private fun readFlash(usb: UsbMassStorageTransport, pass: Int): ByteArray {
        val bytes = ByteArray(FLASH_SIZE)
        var offset = 0
        while (offset < bytes.size) {
            val count = minOf(READ_CHUNK, bytes.size - offset)
            val chunk = usb.execute(cdb(READ_FLASH, be32(offset.toLong()) + be16(count)), dataInLength = count)
            check(chunk.size == count) { "Short flash read at 0x" + offset.toString(16) + "." }
            chunk.copyInto(bytes, offset)
            offset += count
            onProgress("Reading flash, pass " + pass + " of 2: " + offset / 1024 + " / 1024 KiB")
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
