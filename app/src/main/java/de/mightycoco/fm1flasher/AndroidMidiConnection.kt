package de.mightycoco.fm1flasher

import android.content.Context
import android.media.midi.MidiDevice
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiInputPort
import android.media.midi.MidiManager
import android.media.midi.MidiOutputPort
import android.media.midi.MidiReceiver
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.Closeable
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class AndroidMidiConnection private constructor(
    private val device: MidiDevice,
    private val inputPort: MidiInputPort,
    private val outputPort: MidiOutputPort,
    private val receiver: MidiReceiver,
    private val incoming: Channel<ByteArray>
) : Closeable {

    fun send(message: ByteArray) {
        inputPort.send(message, 0, message.size, System.nanoTime() / 1_000L)
    }

    /** Switches a supported FM-1 firmware into ROM USB download mode. This is not a flash command. */
    fun requestDownloadMode() {
        send(byteArrayOf(0xF0.toByte(), 0x22, 0x24, 0x35, 0x7D, 0xF7.toByte()))
    }

    suspend fun requestIdentity(): String? {
        repeat(3) {
            send(MidiProtocol.frame(MidiProtocol.IDENTITY))
            val deadline = SystemClock.elapsedRealtime() + 1_500L
            while (true) {
                val remaining = deadline - SystemClock.elapsedRealtime()
                if (remaining <= 0) break
                val raw = withTimeoutOrNull(remaining) { incoming.receive() } ?: break
                val parsed = MidiProtocol.parse(raw) ?: continue
                if (parsed.command == MidiProtocol.IDENTITY && parsed.body.isNotEmpty()) {
                    return MidiProtocol.identity(parsed.body)
                }
            }
        }
        return null
    }

    override fun close() {
        runCatching { outputPort.disconnect(receiver) }
        runCatching { inputPort.close() }
        runCatching { outputPort.close() }
        runCatching { device.close() }
        incoming.close()
    }

    companion object {
        suspend fun open(context: Context, info: MidiDeviceInfo): AndroidMidiConnection {
            require(info.inputPortCount > 0) { "The MIDI device has no app-to-device input port." }
            require(info.outputPortCount > 0) { "The MIDI device has no device-to-app output port." }

            val manager = context.getSystemService(Context.MIDI_SERVICE) as? MidiManager
                ?: error("Android MIDI service is unavailable.")

            val device = suspendCancellableCoroutine { continuation ->
                manager.openDevice(info, { opened ->
                    if (opened == null) {
                        if (continuation.isActive) continuation.resumeWithException(
                            IllegalStateException("Android could not open this MIDI device.")
                        )
                    } else if (continuation.isActive) {
                        continuation.resume(opened)
                    } else {
                        opened.close()
                    }
                }, Handler(Looper.getMainLooper()))
            }

            val input = device.openInputPort(0)
            val output = device.openOutputPort(0)
            if (input == null || output == null) {
                input?.close()
                output?.close()
                device.close()
                error("Could not open the first MIDI input/output port pair.")
            }

            val incoming = Channel<ByteArray>(Channel.UNLIMITED)
            val assembler = ByteArrayOutputStream()
            val receiver = object : MidiReceiver(64 * 1024) {
                override fun onSend(msg: ByteArray, offset: Int, count: Int, timestamp: Long) {
                    for (index in offset until offset + count) {
                        val value = msg[index]
                        if (value == 0xF0.toByte()) assembler.reset()
                        if (assembler.size() < 64 * 1024) assembler.write(value.toInt())
                        if (value == 0xF7.toByte()) {
                            incoming.trySend(assembler.toByteArray())
                            assembler.reset()
                        }
                    }
                }
            }

            try {
                output.connect(receiver)
            } catch (failure: Throwable) {
                input.close()
                output.close()
                device.close()
                incoming.close()
                throw failure
            }
            return AndroidMidiConnection(device, input, output, receiver, incoming)
        }
    }
}
