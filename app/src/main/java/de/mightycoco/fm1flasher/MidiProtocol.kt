package de.mightycoco.fm1flasher

data class MidiMessage(val command: Int, val body: ByteArray)

object MidiProtocol {
    const val IDENTITY = 0x11

    fun frame(command: Int, body: ByteArray = byteArrayOf()): ByteArray {
        var sum = 0
        body.forEach { sum += it.toInt() and 0xff }
        val decoded = ByteArray(7 + body.size)
        decoded[0] = 0
        decoded[1] = 0x59
        decoded[2] = command.toByte()
        decoded[3] = body.size.toByte()
        decoded[4] = (body.size ushr 8).toByte()
        decoded[5] = (body.size ushr 16).toByte()
        body.copyInto(decoded, destinationOffset = 6)
        decoded[6 + body.size] = sum.inv().toByte()
        val packed = pack7(decoded)
        return byteArrayOf(0xF0.toByte()) + packed + byteArrayOf(0xF7.toByte())
    }

    fun parse(sysex: ByteArray): MidiMessage? {
        if (sysex.size < 2 || sysex.first() != 0xF0.toByte() || sysex.last() != 0xF7.toByte()) return null
        val decoded = unpack7(sysex.copyOfRange(1, sysex.size - 1))
        if (decoded.size < 7 || decoded[0].toInt() != 0 || (decoded[1].toInt() and 0xff) != 0x59) return null
        val length = (decoded[3].toInt() and 0xff) or
            ((decoded[4].toInt() and 0xff) shl 8) or
            ((decoded[5].toInt() and 0xff) shl 16)
        if (decoded.size != length + 7) return null
        var sum = 0
        for (i in 0 until length) sum += decoded[6 + i].toInt() and 0xff
        if ((sum.inv() and 0xff) != (decoded[6 + length].toInt() and 0xff)) return null
        return MidiMessage(decoded[2].toInt() and 0xff, decoded.copyOfRange(6, 6 + length))
    }

    private fun pack7(data: ByteArray): ByteArray {
        val out = ArrayList<Byte>()
        var accumulator = 0
        var bits = 0
        for (value in data) {
            accumulator = accumulator or ((value.toInt() and 0xff) shl bits)
            bits += 8
            while (bits >= 7) {
                out += (accumulator and 0x7f).toByte()
                accumulator = accumulator ushr 7
                bits -= 7
            }
        }
        if (bits > 0) out += (accumulator and 0x7f).toByte()
        return out.toByteArray()
    }

    private fun unpack7(data: ByteArray): ByteArray {
        val out = ArrayList<Byte>()
        var accumulator = 0
        var bits = 0
        for (value in data) {
            accumulator = accumulator or ((value.toInt() and 0x7f) shl bits)
            bits += 7
            while (bits >= 8) {
                out += (accumulator and 0xff).toByte()
                accumulator = accumulator ushr 8
                bits -= 8
            }
        }
        return out.toByteArray()
    }

    fun identity(body: ByteArray): String {
        val end = body.indexOf(0).let { if (it < 0) body.size else it }
        return body.copyOfRange(0, end).toString(Charsets.US_ASCII)
    }
}
