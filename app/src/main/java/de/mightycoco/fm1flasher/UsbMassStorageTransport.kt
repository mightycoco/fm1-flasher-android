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
        private const val DRAIN_TIMEOUT = 100
        private const val CBW = 0x43425355
        private const val CSW = 0x53425355
        private const val USB_DIR_OUT = 0x00
        private const val USB_TYPE_CLASS = 0x20
        private const val USB_RECIP_INTERFACE = 0x01
        private const val USB_TYPE_STANDARD = 0x00
        private const val USB_RECIP_ENDPOINT = 0x02
        private const val CLEAR_FEATURE = 0x01
        private const val ENDPOINT_HALT = 0x00
        private const val BULK_ONLY_RESET = 0xFF

        fun findDevice(manager: UsbManager): UsbDevice? =
            manager.deviceList.values.filter {
                it.vendorId == VENDOR_ID && it.productId == PRODUCT_ID
            }.singleOrNull()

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
            return UsbMassStorageTransport(conn, intf, epIn, epOut).also { it.drainPendingInput() }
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
            val packetSize = input.maxPacketSize.coerceAtLeast(1)
            val readSize = ((dataInLength + packetSize - 1) / packetSize) * packetSize
            val transferBuffer = ByteArray(readSize)
            var staleStatuses = 0
            var received = connection.bulkTransfer(input, transferBuffer, transferBuffer.size, TIMEOUT)
            while (received > 0) {
                if (received == 13 && getLe32(transferBuffer, 0) == CSW) {
                    val returnedTag = getLe32(transferBuffer, 4)
                    if (returnedTag == tag) {
                        earlyStatus = transferBuffer.copyOfRange(0, 13)
                        break
                    }
                    if (staleStatuses++ < 2) {
                        received = connection.bulkTransfer(input, transferBuffer, transferBuffer.size, TIMEOUT)
                        continue
                    }
                    resetRecovery()
                    error("Stale USB status wrappers remained while reading data for $commandLabel.")
                }
                if (received > dataInLength) {
                    resetRecovery()
                    error(
                        "USB data-in overflow for $commandLabel: received $received bytes, " +
                            "expected at most $dataInLength."
                    )
                }
                result = transferBuffer.copyOf(received)
                break
            }
            if (received <= 0 && earlyStatus == null) {
                clearEndpointHalt(input)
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
        return result
    }

    private fun drainPendingInput() {
        val bytes = ByteArray(input.maxPacketSize.coerceAtLeast(64) * 8)
        repeat(4) {
            if (connection.bulkTransfer(input, bytes, bytes.size, DRAIN_TIMEOUT) <= 0) return
        }
    }

    private fun writeBulk(bytes: ByteArray, label: String) {
        val sent = connection.bulkTransfer(output, bytes, bytes.size, TIMEOUT)
        check(sent == bytes.size) {
            "Short USB " + label + " transfer: " + sent + " of " + bytes.size + " bytes."
        }
    }

    private fun readStatus(commandLabel: String): ByteArray {
        val bytes = ByteArray(maxOf(512, input.maxPacketSize))
        var lastResult = -1
        repeat(3) {
            val received = connection.bulkTransfer(input, bytes, bytes.size, TIMEOUT)
            lastResult = received
            if (received == 13 && getLe32(bytes, 0) == CSW) {
                val returnedTag = getLe32(bytes, 4)
                if (returnedTag == tag) return bytes.copyOf(13)
            }
            if (received <= 0) clearEndpointHalt(input)
        }
        resetRecovery()
        error(
            "Could not read USB mass-storage status wrapper for $commandLabel " +
                "(USB returned $lastResult; command tag $tag). USB transport was reset."
        )
    }

    private fun clearEndpointHalt(endpoint: UsbEndpoint) {
        connection.controlTransfer(
            USB_DIR_OUT or USB_TYPE_STANDARD or USB_RECIP_ENDPOINT,
            CLEAR_FEATURE,
            ENDPOINT_HALT,
            endpoint.address,
            null,
            0,
            TIMEOUT
        )
    }

    private fun resetRecovery() {
        connection.controlTransfer(
            USB_DIR_OUT or USB_TYPE_CLASS or USB_RECIP_INTERFACE,
            BULK_ONLY_RESET,
            0,
            usbInterface.id,
            null,
            0,
            TIMEOUT
        )
        clearEndpointHalt(input)
        clearEndpointHalt(output)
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
