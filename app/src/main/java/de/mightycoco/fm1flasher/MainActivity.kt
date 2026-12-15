package de.mightycoco.fm1flasher

import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.remember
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
    private var status by mutableStateOf("Connect the FM-1 with a USB data cable, then scan for MIDI devices.")
    private var firmwareUrl by mutableStateOf("")
    private var downloading by mutableStateOf(false)
    private var downloadedFile by mutableStateOf<String?>(null)

    private val midiCallback = object : MidiManager.DeviceCallback() {
        override fun onDeviceAdded(device: MidiDeviceInfo) {
            refreshMidiDevices()
        }

        override fun onDeviceRemoved(device: MidiDeviceInfo) {
            refreshMidiDevices()
        }

        override fun onDeviceStatusChanged(status: android.media.midi.MidiDeviceStatus) {
            refreshMidiDevices()
        }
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
                        Text(status, style = MaterialTheme.typography.bodyMedium)

                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(onClick = { refreshMidiDevices() }) {
                                Text("Scan MIDI devices")
                            }
                        }

                        Text("MIDI devices", style = MaterialTheme.typography.titleLarge)
                        if (midiDevices.isEmpty()) {
                            Text("No Android MIDI devices detected.")
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxWidth().height(180.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(midiDevices, key = { it.id }) { device ->
                                    MidiDeviceCard(device)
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
                        Text(
                            "No flash read/write operations are implemented yet.",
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
        status = if (midiDevices.isEmpty()) {
            "No MIDI devices are currently visible to Android."
        } else {
            "Android reports ${midiDevices.size} MIDI device(s). Device detection only; no commands sent."
        }
    }

    private fun downloadFirmware() {
        val parsed = runCatching { URL(firmwareUrl.trim()) }.getOrNull()
        if (parsed == null || parsed.protocol != "https") {
            status = "Please enter a valid HTTPS URL."
            return
        }

        downloading = true
        downloadedFile = null
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val connection = (parsed.openConnection() as HttpURLConnection).apply {
                        connectTimeout = 15_000
                        readTimeout = 30_000
                        instanceFollowRedirects = true
                        requestMethod = "GET"
                    }
                    try {
                        connection.connect()
                        check(connection.responseCode in 200..299) {
                            "HTTP ${connection.responseCode}"
                        }
                        val name = "firmware-${System.currentTimeMillis()}.fwsc"
                        val target = File(cacheDir, name)
                        connection.inputStream.use { input ->
                            target.outputStream().use { output -> input.copyTo(output) }
                        }
                        check(target.length() > 0) { "Downloaded file is empty." }
                        target
                    } finally {
                        connection.disconnect()
                    }
                }
            }
            downloading = false
            result.onSuccess {
                downloadedFile = it.name
                status = "Download complete. The file is in app-private storage; it has not been validated or installed."
            }.onFailure {
                status = "Download failed: ${it.message ?: "unknown error"}"
            }
        }
    }

    override fun onDestroy() {
        (getSystemService(MIDI_SERVICE) as? MidiManager)?.unregisterDeviceCallback(midiCallback)
        super.onDestroy()
    }
}

@androidx.compose.runtime.Composable
private fun MidiDeviceCard(device: MidiDeviceInfo) {
    val properties = device.properties
    val name = properties.getString(MidiDeviceInfo.PROPERTY_NAME) ?: "Unnamed MIDI device"
    val manufacturer = properties.getString(MidiDeviceInfo.PROPERTY_MANUFACTURER).orEmpty()
    val product = properties.getString(MidiDeviceInfo.PROPERTY_PRODUCT).orEmpty()
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(name, style = MaterialTheme.typography.titleMedium)
            if (manufacturer.isNotBlank()) Text("Manufacturer: $manufacturer")
            if (product.isNotBlank()) Text("Product: $product")
            Text("Input ports: ${device.inputPortCount} · Output ports: ${device.outputPortCount}")
            Text("Device ID: ${device.id}", style = MaterialTheme.typography.labelSmall)
        }
    }
}
