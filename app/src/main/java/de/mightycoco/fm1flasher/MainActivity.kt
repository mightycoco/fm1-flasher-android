package de.mightycoco.fm1flasher

import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : ComponentActivity() {
    private var midiDevices by mutableStateOf<List<MidiDeviceInfo>>(emptyList())
    private var midiStatus by mutableStateOf("Connect the FM-1 with a USB data cable, then scan for MIDI devices.")
    private var downloadStatus by mutableStateOf<String?>(null)
    private var firmwareUrl by mutableStateOf("")
    private var downloading by mutableStateOf(false)
    private var downloadedFile by mutableStateOf<String?>(null)
    private var connectedDeviceId by mutableStateOf<Int?>(null)
    private var midiConnection: AndroidMidiConnection? = null

    private val midiCallback = object : MidiManager.DeviceCallback() {
        override fun onDeviceAdded(device: MidiDeviceInfo) = refreshMidiDevices()
        override fun onDeviceRemoved(device: MidiDeviceInfo) {
            if (connectedDeviceId == device.id) {
                midiConnection?.close()
                midiConnection = null
                connectedDeviceId = null
                midiStatus = "The MIDI device was disconnected."
            }
            refreshMidiDevices()
        }
        override fun onDeviceStatusChanged(status: android.media.midi.MidiDeviceStatus) = refreshMidiDevices()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val midiManager = getSystemService(MIDI_SERVICE) as? MidiManager
        midiManager?.registerDeviceCallback(midiCallback, null)
        refreshMidiDevices()

        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Text("FM-1 Flasher", style = MaterialTheme.typography.headlineMedium)
                        Text("Early development build", style = MaterialTheme.typography.labelLarge)
                        Text(midiStatus, style = MaterialTheme.typography.bodyMedium)

                        Button(onClick = { refreshMidiDevices() }) {
                            Text("Scan MIDI devices")
                        }

                        Text("MIDI devices", style = MaterialTheme.typography.titleLarge)
                        if (midiDevices.isEmpty()) {
                            Text("No Android MIDI devices detected.")
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxWidth().height(220.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(midiDevices, key = { it.id }) { device ->
                                    MidiDeviceCard(
                                        device = device,
                                        connected = connectedDeviceId == device.id,
                                        onConnect = { connectToDevice(device) },
                                        onDisconnect = { disconnectMidi() }
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(4.dp))
                        Text("Firmware package", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "Paste a direct HTTPS link to an .fwsc file. This only downloads the file; it does not install it.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        OutlinedTextField(
                            value = firmwareUrl,
                            onValueChange = { firmwareUrl = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Firmware HTTPS URL") },
                            singleLine = true
                        )
                        Button(
                            enabled = !downloading && firmwareUrl.isNotBlank(),
                            onClick = { downloadFirmware() }
                        ) {
                            Text(if (downloading) "Downloading…" else "Download firmware")
                        }
                        if (downloading) CircularProgressIndicator()
                        downloadedFile?.let {
                            Text("Saved locally: $it", style = MaterialTheme.typography.bodySmall)
                        }
                        downloadStatus?.let {
                            Text(it, style = MaterialTheme.typography.bodyMedium)
                        }
                        Text(
                            "This build can probe the MIDI identity only. Flash reading, backup, package validation and writing are not implemented.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }
        }
    }

    private fun refreshMidiDevices() {
        val manager = getSystemService(MIDI_SERVICE) as? MidiManager ?: return
        midiDevices = manager.devices.sortedBy { it.properties.getString(MidiDeviceInfo.PROPERTY_NAME) ?: "" }
        if (connectedDeviceId == null) {
            midiStatus = if (midiDevices.isEmpty()) {
                "No MIDI devices are currently visible to Android."
            } else {
                "Android reports ${midiDevices.size} MIDI device(s). Connect one to request its identity."
            }
        }
    }

    private fun connectToDevice(info: MidiDeviceInfo) {
        lifecycleScope.launch {
            midiStatus = "Opening MIDI device…"
            disconnectMidi(updateStatus = false)
            val result = runCatching {
                val link = AndroidMidiConnection.open(this@MainActivity, info)
                midiConnection = link
                connectedDeviceId = info.id
                val identity = withContext(Dispatchers.IO) { link.requestIdentity() }
                identity
            }
            result.onSuccess { identity ->
                midiStatus = if (identity == null) {
                    "MIDI ports opened, but the device did not answer the FM-1 identity request. No flash commands were sent."
                } else {
                    "Device answered: $identity. Identity only; no flash data was read or changed."
                }
            }.onFailure {
                midiConnection?.close()
                midiConnection = null
                connectedDeviceId = null
                midiStatus = "MIDI connection failed: ${it.message ?: "unknown error"}"
            }
        }
    }

    private fun disconnectMidi(updateStatus: Boolean = true) {
        midiConnection?.close()
        midiConnection = null
        connectedDeviceId = null
        if (updateStatus) midiStatus = "MIDI device disconnected."
    }

    private fun downloadFirmware() {
        val parsed = runCatching { URL(firmwareUrl.trim()) }.getOrNull()
        if (parsed == null || parsed.protocol != "https") {
            downloadStatus = "Please enter a valid HTTPS URL."
            return
        }

        downloading = true
        downloadedFile = null
        downloadStatus = null
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val connection = (parsed.openConnection() as HttpURLConnection).apply {
                        connectTimeout = 15_000
                        readTimeout = 30_000
                        instanceFollowRedirects = true
                        requestMethod = "GET"
                    }
                    var target: File? = null
                    try {
                        connection.connect()
                        check(connection.url.protocol == "https") { "Redirected away from HTTPS; download refused." }
                        check(connection.responseCode in 200..299) { "HTTP ${connection.responseCode}" }
                        val declaredLength = connection.contentLengthLong
                        check(declaredLength <= MAX_FIRMWARE_BYTES) { "File exceeds the 32 MiB download limit." }

                        val downloaded = File(cacheDir, "firmware-${System.currentTimeMillis()}.fwsc")
                        target = downloaded
                        var total = 0L
                        connection.inputStream.use { input ->
                            downloaded.outputStream().buffered().use { output ->
                                val buffer = ByteArray(16 * 1024)
                                while (true) {
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    total += count
                                    check(total <= MAX_FIRMWARE_BYTES) { "File exceeds the 32 MiB download limit." }
                                    output.write(buffer, 0, count)
                                }
                            }
                        }
                        check(downloaded.length() > 0) { "Downloaded file is empty." }
                        downloaded
                    } catch (failure: Throwable) {
                        target?.delete()
                        throw failure
                    } finally {
                        connection.disconnect()
                    }
                }
            }
            downloading = false
            result.onSuccess {
                downloadedFile = it.name
                downloadStatus = "Download complete. Stored privately; package contents have not yet been validated or installed."
            }.onFailure {
                downloadStatus = "Download failed: ${it.message ?: "unknown error"}"
            }
        }
    }

    override fun onDestroy() {
        disconnectMidi(updateStatus = false)
        (getSystemService(MIDI_SERVICE) as? MidiManager)?.unregisterDeviceCallback(midiCallback)
        super.onDestroy()
    }

    companion object {
        private const val MAX_FIRMWARE_BYTES = 32L * 1024L * 1024L
    }
}

@androidx.compose.runtime.Composable
private fun MidiDeviceCard(
    device: MidiDeviceInfo,
    connected: Boolean,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit
) {
    val properties = device.properties
    val name = properties.getString(MidiDeviceInfo.PROPERTY_NAME) ?: "Unnamed MIDI device"
    val manufacturer = properties.getString(MidiDeviceInfo.PROPERTY_MANUFACTURER).orEmpty()
    val product = properties.getString(MidiDeviceInfo.PROPERTY_PRODUCT).orEmpty()
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(name, style = MaterialTheme.typography.titleMedium)
            if (manufacturer.isNotBlank()) Text("Manufacturer: $manufacturer")
            if (product.isNotBlank()) Text("Product: $product")
            Text("App-to-device ports: ${device.inputPortCount} · Device-to-app ports: ${device.outputPortCount}")
            Text("Device ID: ${device.id}", style = MaterialTheme.typography.labelSmall)
            Button(onClick = if (connected) onDisconnect else onConnect) {
                Text(if (connected) "Disconnect" else "Connect and identify")
            }
        }
    }
}
