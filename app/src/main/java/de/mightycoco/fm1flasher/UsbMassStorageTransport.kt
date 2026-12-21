package de.mightycoco.fm1flasher

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import java.io.Closeable
import java.security.SecureRandom

/**
 * USB Mass Storage Bulk-Only Transport for the FM-1 ROM download-mode device.
 * This is restricted to the device's 4C4A:8057 VID/PID and bulk endpoints.
 */
internal class UsbMassStorageTransport private constructor(
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface,
    private val input: UsbEndpoint,
    private val output: UsbEndpoint
) : Closeable {
    private var tag = SecureRandom().nextInt()
    private var closed = false

    companion object {
        const val VENDOR_ID = 0x4C4A
        const val PRODUCT_ID = 0x8057
        private const val TIMEOUT = 10_000
        private const val CBW = 0x43425355
        private const val CSW = 0x53425355

        fun findDevice(manager: UsbManager): UsbDevice? =
            manager.deviceList.values.firstOrNull {
                it.vendorId == VENDOR_ID && it.productId == PRODUCT_ID
            }

        fun open(manager: UsbManager, device: UsbDevice): UsbMassStorageTransport {
            require(device.vendorId == VENDOR_ID && device.productId == PRODUCT_ID) {
                "Refusing USB device other than FM-1 download mode (4C4A:8057)."
            }
            check(manager.hasPermission(device)) { "Android USB permission has not been granted." }

            var found: Triple<UsbInterface, UsbEndpoint, UsbEndpoint>? = null
            for (i in 0 until device.interfaceCount) {
                val intf = device.getInterface(i)
                if (intf.interfaceClass != UsbConstants.USB_CLASS_MASS_STORAGE) continue
                var epIn: UsbEndpoint? = null
                var epOut: UsbEndpoint? = null
                for (j in 0 until intf.endpointCount) {
                    val ep = intf.getEndpoint(j)
                    if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                    if (ep.direction == UsbConstants.USB_DIR_IN) epIn = ep
                    if (ep.direction == UsbConstants.USB_DIR_OUT) epOut = ep
                }
                if (epIn != null && epOut != null) {
                    found = Triple(intf, epIn, epOut)
                    break
                }
            }
            val (intf, epIn, epOut) = found
                ?: error("USB 4C4A:8057 has no bulk mass-storage interface.")
            val conn = manager.openDevice(device) ?: error("Android could not open USB 4C4A:8057.")
            if (!conn.claimInterface(intf, true)) {
                conn.close()
                error("Could not claim the FM-1 USB mass-storage interface.")
            }
            return UsbMassStorageTransport(conn, intf, epIn, epOut)
        }
    }

    @Synchronized
    fun execute(cdb: ByteArray, dataInLength: Int = 0, dataOut: ByteArray? = null): ByteArray {
        check(!closed) { "USB session is closed." }
        require(cdb.isNotEmpty() && cdb.size <= 16)
        require(dataInLength >= 0 && (dataInLength == 0 || dataOut == null))
        require(dataOut == null || dataInLength == 0)

        val length = if (dataOut != null) dataOut.size else dataInLength
        tag += 1
        val wrapper = ByteArray(31)
        putLe32(wrapper, 0, CBW)
        putLe32(wrapper, 4, tag)
        putLe32(wrapper, 8, length)
        wrapper[12] = if (dataInLength > 0) 0x80.toByte() else 0
        wrapper[13] = 0
        wrapper[14] = cdb.size.toByte()
        cdb.copyInto(wrapper, 15)
        val commandCode = if (cdb.size >= 2) {
            ((cdb[0].toInt() and 0xFF) shl 8) or (cdb[1].toInt() and 0xFF)
        } else {
            cdb[0].toInt() and 0xFF
        }
        val commandLabel = "0x${commandCode.toString(16).uppercase().padStart(4, '0')}"
        writeBulk(wrapper, "command wrapper for $commandLabel")

        var result = ByteArray(0)
        var earlyStatus: ByteArray? = null
        if (dataInLength > 0) {
            result = ByteArray(dataInLength)
            var offset = 0
            var staleStatuses = 0
            while (offset < result.size) {
                val count = connection.bulkTransfer(input, result, offset, result.size - offset, TIMEOUT)
                if (count <= 0) break
                if (count == 13 && getLe32(result, offset) == CSW) {
                    val returnedTag = getLe32(result, offset + 4)
                    if (returnedTag == tag) {
                        earlyStatus = result.copyOfRange(offset, offset + 13)
                        break
                    }
                    if (staleStatuses++ < 2) continue
                }
                offset += count
            }
            if (offset != dataInLength && earlyStatus == null) {
                readStatus(commandLabel)
                error(
                    "Short USB data-in transfer for $commandLabel: received $offset of " +
                        "$dataInLength bytes."
                )
            }
        } else if (dataOut != null && dataOut.isNotEmpty()) {
            writeBulk(dataOut, "command data for $commandLabel")
        }

        val status = earlyStatus ?: readStatus(commandLabel)
        check(getLe32(status, 0) == CSW && getLe32(status, 4) == tag) {
            "Invalid USB mass-storage status wrapper for $commandLabel."
        }
        when (status[12].toInt() and 0xFF) {
            0 -> check(getLe32(status, 8) == 0) {
                "USB mass-storage command $commandLabel left untransferred data."
            }
            1 -> throw ScsiCommandRefused("FM-1 refused SCSI command $commandLabel.")
            else -> error("USB mass-storage phase error for $commandLabel.")
        }
        return result.copyOf(if (earlyStatus == null) result.size else 0)
    }

    private fun writeBulk(bytes: ByteArray, label: String) {
        val sent = connection.bulkTransfer(output, bytes, bytes.size, TIMEOUT)
        check(sent == bytes.size) {
            "Short USB " + label + " transfer: " + sent + " of " + bytes.size + " bytes."
        }
    }

    private fun readStatus(commandLabel: String): ByteArray {
        val bytes = ByteArray(13)
        var offset = 0
        while (offset < bytes.size) {
            val received = connection.bulkTransfer(input, bytes, offset, bytes.size - offset, TIMEOUT)
            if (received <= 0) {
                error(
                    "Could not read USB mass-storage status wrapper for $commandLabel " +
                        "($offset of ${bytes.size} bytes received; USB returned $received)."
                )
            }
            offset += received
        }
        return bytes
    }

    private fun putLe32(target: ByteArray, offset: Int, value: Int) {
        for (i in 0..3) target[offset + i] = (value ushr (8 * i)).toByte()
    }

    private fun getLe32(source: ByteArray, offset: Int): Int =
        (source[offset].toInt() and 0xFF) or
            ((source[offset + 1].toInt() and 0xFF) shl 8) or
            ((source[offset + 2].toInt() and 0xFF) shl 16) or
            ((source[offset + 3].toInt() and 0xFF) shl 24)

    override fun close() {
        if (!closed) {
            closed = true
            runCatching { connection.releaseInterface(usbInterface) }
            connection.close()
        }
    }
}

internal class ScsiCommandRefused(message: String) : Exception(message)
