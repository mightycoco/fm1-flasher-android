package de.mightycoco.fm1flasher

import android.content.Intent
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.os.Build
import android.database.Cursor
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiManager
import android.net.Uri
import android.hardware.usb.UsbManager
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.LibraryBooks
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import coil.ImageLoader
import coil.disk.DiskCache
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URL
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

private enum class AppTab { LIBRARY, BROWSE, DEVICE, SETTINGS }

private const val DOWNLOAD_MODE_VENDOR_ID = 0x4C4A
private const val DOWNLOAD_MODE_PRODUCT_ID = 0x8057

class MainActivity : ComponentActivity() {
    private val catalogRepository by lazy { FirmwareCatalogRepository(this) }
    private val flashMapStore by lazy { FlashMapStore(this) }
    private val firmwareImageLoader by lazy {
        ImageLoader.Builder(this)
            .diskCache {
                DiskCache.Builder()
                    .directory(File(cacheDir, "firmware-thumbnails"))
                    .maxSizeBytes(150L * 1024L * 1024L)
                    .build()
            }
            .build()
    }
    private var catalog by mutableStateOf<List<FirmwareEntry>>(emptyList())
    private var catalogLoading by mutableStateOf(false)
    private var catalogMessage by mutableStateOf<String?>(null)
    private var appUpdate by mutableStateOf<AppUpdate?>(null)
    private var appUpdateBusy by mutableStateOf(false)
    private var appUpdateMessage by mutableStateOf<String?>(null)
    private var selectedTab by mutableStateOf(AppTab.LIBRARY)
    private var manualFlashWorkflow by mutableStateOf(false)
    private var autoDetectUsb by mutableStateOf(true)
    private var query by mutableStateOf("")
    private var selectedFirmware by mutableStateOf<FirmwareEntry?>(null)
    private var selectedFirmwareFromLibrary by mutableStateOf(false)
    private var recentlyUpdatedFirmware by mutableStateOf<FirmwareEntry?>(null)
    private var recentlyUpdatedMessage by mutableStateOf<String?>(null)
    private var verifiedLatestPackageIds by mutableStateOf<Set<String>>(emptySet())
    private var verificationGeneration = 0
    private val firmwareFileMutationLock = Any()
    private var recentlyUpdatedEventId by mutableStateOf(0)
    private var downloadingFirmwareId by mutableStateOf<String?>(null)
    private var updatingFirmwareId by mutableStateOf<String?>(null)
    private var downloadMessage by mutableStateOf<String?>(null)
    private var localFiles by mutableStateOf<List<File>>(emptyList())
    private var localFilesRevision by mutableStateOf(0)
    private var midiDevices by mutableStateOf<List<MidiDeviceInfo>>(emptyList())
    private var midiStatus by mutableStateOf("Connect the FM-1 by USB to identify it.")
    private var connectedDeviceId by mutableStateOf<Int?>(null)
    private var connectedIdentity by mutableStateOf<String?>(null)
    private var connectedUsbSerial: String? = null
    private var downloadModeChecking by mutableStateOf(false)
    private var midiConnection: AndroidMidiConnection? = null
    private var usbFlashDevice by mutableStateOf<UsbDevice?>(null)
    private var backupRunning by mutableStateOf(false)
    private var backupMessage by mutableStateOf<String?>(null)
    private var backupResult by mutableStateOf<FlashBackupResult?>(null)
    private var flashRunning by mutableStateOf(false)
    private var flashPreparing by mutableStateOf(false)
    private var flashMessage by mutableStateOf<String?>(null)
    private var flashMapSnapshot by mutableStateOf<FlashMapSnapshot?>(null)
    private var pendingFirmwareFlash: File? = null
    private var pendingFlashInspection by mutableStateOf(false)
    private var pendingFlashBackup by mutableStateOf(false)
    private var pendingUsbDeviceName: String? = null
    private var pendingUsbDeviceId: Int? = null
    private var pendingExpectedUsbSerial: String? = null
    private var appDisconnectedDeviceName: String? = null
    private var restartAvailable by mutableStateOf(false)
    private var usbPermissionPending by mutableStateOf(false)
    private var pendingUsbPermissionToken: String? = null
    private var reconcileRestoredUsbPermission = false
    private var pendingExportFile: File? = null
    private val usbPermissionAction = "de.mightycoco.fm1flasher.USB_PERMISSION"

    private val usbStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            @Suppress("DEPRECATION")
            val device = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            } else {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE) as? UsbDevice
            }
            if (device == null || device.vendorId != DOWNLOAD_MODE_VENDOR_ID ||
                device.productId != DOWNLOAD_MODE_PRODUCT_ID
            ) return
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    if (usbFlashDevice?.deviceName == device.deviceName &&
                        usbFlashDevice?.deviceId == device.deviceId
                    ) {
                        usbFlashDevice = null
                        flashMapSnapshot = flashMapStore.load()
                        restartAvailable = false
                        flashMessage = "FM-1 disconnected."
                    }
                    if (appDisconnectedDeviceName == device.deviceName) {
                        appDisconnectedDeviceName = null
                    }
                    lifecycleScope.launch {
                        delay(150)
                        refreshUsbFlashDevice()
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> lifecycleScope.launch {
                    delay(350)
                    if (appDisconnectedDeviceName == device.deviceName) return@launch
                    refreshUsbFlashDevice()
                    if (autoDetectUsb && usbFlashDevice != null) {
                        selectedTab = AppTab.DEVICE
                        requestFlashMapInspection()
                    }
                }
            }
        }
    }

    private val usbPermissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != usbPermissionAction || intent.getStringExtra(USB_PERMISSION_TOKEN_EXTRA) != pendingUsbPermissionToken) return
            @Suppress("DEPRECATION")
            val device = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            } else {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE) as? UsbDevice
            }
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            val firmwareFile = pendingFirmwareFlash
            val wasInspection = pendingFlashInspection
            val wasBackup = pendingFlashBackup
            val expectedName = pendingUsbDeviceName
            val expectedId = pendingUsbDeviceId
            val expectedSerial = pendingExpectedUsbSerial
            pendingFirmwareFlash = null
            pendingFlashInspection = false
            pendingFlashBackup = false
            pendingUsbDeviceName = null
            pendingUsbDeviceId = null
            pendingExpectedUsbSerial = null
            pendingUsbPermissionToken = null
            usbPermissionPending = false
            val current = (getSystemService(USB_SERVICE) as? UsbManager)
                ?.let { UsbMassStorageTransport.findDevice(it) }
            val stillCurrent = device != null && current != null &&
                current.deviceName == device.deviceName && current.deviceId == device.deviceId &&
                expectedName == device.deviceName && expectedId == device.deviceId
            val serialMatches = device != null && (expectedSerial == null || usbSerialMatches(device, expectedSerial))
            if (granted && stillCurrent && serialMatches) {
                if (firmwareFile != null) runFirmwareFlash(device!!, firmwareFile, operationAlreadyClaimed = FLASH_OPERATION_ACTIVE.get())
                else if (wasInspection) runFlashMapInspection(device!!)
                else if (wasBackup) runFlashBackup(device!!)
            } else {
                FLASH_OPERATION_ACTIVE.set(false)
                firmwareFile?.delete()
                if (wasInspection) flashMessage =
                    "USB permission was not granted or the device changed; the memory map was not read."
                else if (firmwareFile != null) flashMessage =
                    if (granted && stillCurrent && !serialMatches) "Could not verify that the download-mode device is the same FM-1 identified over MIDI; no firmware was written."
                    else "USB permission was not granted or the device changed; no firmware was written."
                else if (wasBackup) backupMessage = "USB permission was not granted or the device changed."
            }
        }
    }

    private val exportDump = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) copyBackupTo(uri)
    }
    private val exportMetadata = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) copyBackupTo(uri)
    }

    private val importFirmware = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importLocalFirmware(uri)
    }

    private val midiCallback = object : MidiManager.DeviceCallback() {
        override fun onDeviceAdded(device: MidiDeviceInfo) = refreshMidiDevices()
        override fun onDeviceRemoved(device: MidiDeviceInfo) {
            if (connectedDeviceId == device.id) {
                flashMapSnapshot = flashMapStore.load()
                disconnectMidi()
                midiStatus = "FM-1 disconnected."
            }
            refreshMidiDevices()
        }
        override fun onDeviceStatusChanged(status: android.media.midi.MidiDeviceStatus) = refreshMidiDevices()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        flashMapSnapshot = flashMapStore.load()
        val settings = getSharedPreferences("fm1_settings", MODE_PRIVATE)
        manualFlashWorkflow = settings.getBoolean("manual_flash_workflow", false)
        autoDetectUsb = settings.getBoolean("auto_detect_usb", true)
        pendingFlashInspection = savedInstanceState?.getBoolean("pending_flash_inspection") ?: false
        pendingFlashBackup = savedInstanceState?.getBoolean("pending_flash_backup") ?: false
        pendingFirmwareFlash = savedInstanceState?.getString("pending_firmware_flash")
            ?.let(::File)?.takeIf { it.isFile }
        pendingUsbDeviceName = savedInstanceState?.getString("pending_usb_device_name")
        pendingUsbDeviceId = if (savedInstanceState?.containsKey("pending_usb_device_id") == true)
            savedInstanceState.getInt("pending_usb_device_id") else null
        pendingExpectedUsbSerial = savedInstanceState?.getString("pending_expected_usb_serial")
        usbPermissionPending = savedInstanceState?.getBoolean("usb_permission_pending") ?: false
        pendingUsbPermissionToken = savedInstanceState?.getString("usb_permission_token")
        reconcileRestoredUsbPermission = savedInstanceState?.getBoolean("usb_permission_pending") == true
        appDisconnectedDeviceName = savedInstanceState?.getString("app_disconnected_device")
        catalog = catalogRepository.loadCached()
        refreshLocalFiles()
        restoreLatestVerifiedBackup()
        (getSystemService(MIDI_SERVICE) as? MidiManager)?.registerDeviceCallback(midiCallback, null)
        refreshMidiDevices()
        refreshUsbFlashDevice()
        if (autoDetectUsb && usbFlashDevice != null) selectedTab = AppTab.DEVICE
        val usbFilter = IntentFilter(usbPermissionAction)
        ContextCompat.registerReceiver(this, usbPermissionReceiver, usbFilter, ContextCompat.RECEIVER_NOT_EXPORTED)
        val usbStateFilter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(this, usbStateReceiver, usbStateFilter, ContextCompat.RECEIVER_NOT_EXPORTED)
        setContent {
            Fm1Theme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                    contentColor = MaterialTheme.colorScheme.onBackground
                ) {
                    BackHandler(enabled = flashRunning || flashPreparing || usbPermissionPending) { }
                    val snackbarHostState = remember { SnackbarHostState() }
                    val openUpdatedFirmwareDetails: () -> Unit = {
                        recentlyUpdatedFirmware?.let { firmware ->
                            selectedFirmware = firmware
                            selectedFirmwareFromLibrary = true
                            downloadMessage = null
                            snackbarHostState.currentSnackbarData?.dismiss()
                        }
                    }
                    LaunchedEffect(recentlyUpdatedEventId, recentlyUpdatedMessage) {
                        val message = recentlyUpdatedMessage ?: return@LaunchedEffect
                        val result = snackbarHostState.showSnackbar(
                            message = message,
                            actionLabel = "Details",
                            withDismissAction = true,
                            duration = androidx.compose.material3.SnackbarDuration.Long
                        )
                        if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                            openUpdatedFirmwareDetails()
                        }
                    }
                    Scaffold(
                        snackbarHost = {
                            SnackbarHost(snackbarHostState) { data ->
                                Snackbar(
                                    snackbarData = data,
                                    modifier = Modifier.clickable(
                                        enabled = recentlyUpdatedFirmware != null &&
                                            data.visuals.message == recentlyUpdatedMessage
                                    ) { openUpdatedFirmwareDetails() }
                                )
                            }
                        },
                        containerColor = MaterialTheme.colorScheme.background,
                        bottomBar = {
                            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceVariant) {
                                AppTab.entries.forEach { tab ->
                                    val iconSize by animateDpAsState(
                                        targetValue = if (selectedTab == tab) 26.dp else 23.dp,
                                        animationSpec = tween(180),
                                        label = "navigation icon size"
                                    )
                                    NavigationBarItem(
                                        selected = selectedTab == tab,
                                        enabled = (!flashRunning && !flashPreparing && !usbPermissionPending) || tab == AppTab.DEVICE,
                                        onClick = {
                                            selectedTab = tab
                                        },
                                        icon = {
                                            Icon(
                                                imageVector = when (tab) {
                                                    AppTab.LIBRARY -> Icons.Filled.LibraryBooks
                                                    AppTab.BROWSE -> Icons.Filled.Explore
                                                    AppTab.DEVICE -> Icons.Filled.Usb
                                                    AppTab.SETTINGS -> Icons.Filled.Settings
                                                },
                                                contentDescription = null,
                                                modifier = Modifier.size(iconSize)
                                            )
                                        },
                                        label = { Text(tab.label) }
                                    )
                                }
                            }
                        }
                    ) { padding ->
                        AnimatedContent(
                            targetState = selectedTab,
                            modifier = Modifier.fillMaxSize().padding(padding),
                            transitionSpec = {
                                val direction = if (targetState.ordinal >= initialState.ordinal) 1 else -1
                                (slideInHorizontally(tween(280)) { it * direction / 10 } +
                                    fadeIn(tween(220))).togetherWith(
                                    slideOutHorizontally(tween(220)) { -it * direction / 12 } +
                                        fadeOut(tween(160))
                                )
                            },
                            label = "main screen navigation"
                        ) { tab ->
                            when (tab) {
                                AppTab.LIBRARY -> LibraryScreen(
                                    files = localFiles,
                                    filesRevision = localFilesRevision,
                                    entries = catalog,
                                    imageLoader = firmwareImageLoader,
                                    onBrowse = { selectedTab = AppTab.BROWSE },
                                    onImport = { importFirmware.launch(arrayOf("application/octet-stream", "*/*")) },
                                    onDelete = { deleteLocalFirmware(it) },
                                    onUpdate = { updateLocalFirmware(it) },
                                    updatingFirmwareId = updatingFirmwareId,
                                    downloadingFirmwareId = downloadingFirmwareId,
                                    catalogMessage = catalogMessage,
                                    onSelect = { firmware ->
                                        selectedFirmware = firmware
                                        selectedFirmwareFromLibrary = true
                                        downloadMessage = null
                                    },
                                    onRollback = { file ->
                                        selectedTab = AppTab.DEVICE
                                        requestFirmwareFlash(file)
                                    }
                                )
                                AppTab.BROWSE -> BrowseScreen(
                                    entries = catalog.filter {
                                        query.isBlank() || listOf(it.name, it.displayName, it.maker, it.description, it.version, it.tags.joinToString(" "))
                                            .any { value -> value.contains(query, ignoreCase = true) }
                                    },
                                    localFiles = localFiles,
                                    verifiedLatestPackageIds = verifiedLatestPackageIds,
                                    query = query,
                                    onQueryChange = { query = it },
                                    loading = catalogLoading,
                                    message = catalogMessage?.takeUnless { it == recentlyUpdatedMessage },
                                    canRefresh = catalogRepository.shouldRefresh(),
                                    imageLoader = firmwareImageLoader,
                                    onRefresh = { refreshCatalog(force = false) },
                                    onSelect = { selectedFirmware = it; selectedFirmwareFromLibrary = false; downloadMessage = null }
                                )
                                AppTab.DEVICE -> DeviceScreen(
                                    devices = midiDevices,
                                    usbDevice = usbFlashDevice,
                                    status = midiStatus,
                                    connectedId = connectedDeviceId,
                                    identity = connectedIdentity,
                                    checkingDownloadMode = downloadModeChecking,
                                    manualFlashWorkflow = manualFlashWorkflow,
                                    flashDeviceAvailable = usbFlashDevice != null,
                                    firmwareFiles = localFiles,
                                    flashRunning = flashRunning || flashPreparing || backupRunning,
                                    flashMessage = flashMessage,
                                    flashMapSnapshot = flashMapSnapshot,
                                    usbPermissionPending = usbPermissionPending,
                                    onScan = {
                                        flashMapSnapshot = flashMapStore.load()
                                        refreshMidiDevices()
                                        refreshUsbFlashDevice()
                                        requestFlashMapInspection()
                                    },
                                    onConnect = { flashMapSnapshot = flashMapStore.load(); connectToDevice(it) },
                                    onDisconnect = { flashMapSnapshot = flashMapStore.load(); disconnectMidi() },
                                    onDisconnectFlash = { disconnectFlashDevice() },
                                    onRequestDownloadMode = { requestDownloadMode() },
                                    restartAvailable = restartAvailable,
                                    onRestartDevice = { restartFlashDevice() },
                                    onFlashFirmware = {
                                        flashMessage = null
                                        flashMapSnapshot = flashMapStore.load()
                                        requestFirmwareFlash(it)
                                    },
                                    onInstallBootloader = { installMbootloader() }
                                )
                                AppTab.SETTINGS -> SettingsScreen(
                                    autoDetectUsb = autoDetectUsb,
                                    onAutoDetectUsbChange = { enabled ->
                                        autoDetectUsb = enabled
                                        getSharedPreferences("fm1_settings", MODE_PRIVATE).edit()
                                            .putBoolean("auto_detect_usb", enabled)
                                            .apply()
                                    },
                                    manualFlashWorkflow = manualFlashWorkflow,
                                    onManualFlashWorkflowChange = { enabled ->
                                        manualFlashWorkflow = enabled
                                        getSharedPreferences("fm1_settings", MODE_PRIVATE).edit()
                                            .putBoolean("manual_flash_workflow", enabled)
                                            .apply()
                                    },
                                    lastUpdated = catalogRepository.lastFetchedAt(),
                                    loading = catalogLoading,
                                    message = catalogMessage,
                                    appVersionName = installedAppVersionName(),
                                    appUpdate = appUpdate,
                                    appUpdateBusy = appUpdateBusy,
                                    appUpdateMessage = appUpdateMessage,
                                    onForceRefresh = { refreshCatalog(force = true) },
                                    onCheckForAppUpdates = { checkForAppUpdates() },
                                    onInstallAppUpdate = { downloadAndInstallAppUpdate() },
                                    onOpenHub = { openUrl(FirmwareCatalogRepository.HUB_URL) },
                                    onOpenUrl = { openUrl(it) }
                                )
                            }
                        }
                    }
                    selectedFirmware?.let { firmware ->
                        FirmwareDetailsDialog(
                            firmware = firmware,
                            imageLoader = firmwareImageLoader,
                            downloading = downloadingFirmwareId == firmware.id,
                            updating = updatingFirmwareId == firmware.id,
                            alreadyDownloaded = firmware.id in verifiedLatestPackageIds,
                            updateAvailable = localFirmwareNeedsUpdate(firmware, localFiles),
                            showDownloadAction = !selectedFirmwareFromLibrary,
                            downloadMessage = downloadMessage,
                            onDownload = { downloadFirmware(firmware) },
                            onUpdate = {
                                updateLocalFirmware(firmware)
                                selectedFirmware = null
                                selectedFirmwareFromLibrary = false
                            },
                            onDismiss = {
                                selectedFirmware = null
                                selectedFirmwareFromLibrary = false
                            },
                            openUrl = { openUrl(it) }
                        )
                    }

                }
            }
        }
        // Show cached content immediately, then refresh in the background only when stale.
        refreshCatalog(force = false)
    }

    private fun refreshCatalog(force: Boolean) {
        if (catalogLoading) return
        if (!force && !catalogRepository.shouldRefresh()) {
            if (catalog.isEmpty()) catalog = catalogRepository.loadCached()
            return
        }
        catalogLoading = true
        catalogMessage = "Checking The Firmware Hub catalogue…"
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { catalogRepository.refresh(force = force) } }
            catalogLoading = false
            result.onSuccess {
                catalog = it
                refreshVerifiedLatestPackages()
                catalogMessage = "Updated catalogue · ${it.size} firmwares"
            }.onFailure {
                catalogMessage = "Could not update catalogue: ${it.message ?: "network error"}"
                if (catalog.isEmpty()) catalog = catalogRepository.loadCached()
            }
        }
    }

    private fun refreshLocalFiles() {
        val folder = File(filesDir, "firmware").apply { mkdirs() }
        localFiles = folder.listFiles()?.filter { it.isFile && it.extension.equals("fwsc", true) }
            ?.sortedByDescending { it.lastModified() }.orEmpty()
        localFilesRevision++
        refreshVerifiedLatestPackages()
    }

    private fun refreshVerifiedLatestPackages() {
        val generation = ++verificationGeneration
        verifiedLatestPackageIds = emptySet()
        val entries = catalog
        val files = localFiles
        lifecycleScope.launch {
            val verified = withContext(Dispatchers.IO) {
                entries.filter { entry ->
                    val expected = files.firstOrNull {
                        it.name.equals(expectedFirmwareFileName(entry), ignoreCase = true) &&
                            !importedFirmwareMarkerFile(it).exists()
                    }
                    expected?.let { verifyCataloguePackage(it, entry) } == true
                }.mapTo(mutableSetOf()) { it.id }
            }
            if (generation == verificationGeneration) verifiedLatestPackageIds = verified
        }
    }

    private fun restoreLatestVerifiedBackup() {
        val directory = File(filesDir, "backups")
        val latestMetadata = directory.listFiles()
            ?.filter { it.isFile && it.name.startsWith("FM-1-flash-") && it.extension == "json" }
            ?.maxByOrNull { it.lastModified() } ?: return
        val dump = File(directory, latestMetadata.nameWithoutExtension + ".bin")
        val result = runCatching {
            check(dump.isFile && dump.length() == FirmwareFlashPlan.FLASH_SIZE.toLong()) {
                "The latest recovery backup is incomplete."
            }
            val metadata = org.json.JSONObject(latestMetadata.readText())
            check(metadata.optBoolean("verified")) { "The latest recovery backup is not marked verified." }
            val bytes = dump.readBytes()
            val sha = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it) }
            check(metadata.optString("sha256") == sha) { "The latest recovery backup checksum does not match." }
            val flashId = metadata.optString("flash_id").removePrefix("0x").toLong(16)
            val chipKey = metadata.optString("chip_key").removePrefix("0x").toInt(16)
            FlashBackupResult(
                dumpFile = dump,
                metadataFile = latestMetadata,
                bytes = bytes.size,
                sha256 = sha,
                flashId = flashId,
                chipKey = chipKey,
                loaderVersion = metadata.optString("loader")
            )
        }
        result.onSuccess {
            backupResult = it
            backupMessage = "Loaded and verified saved recovery backup: ${it.dumpFile.name}"
        }.onFailure {
            backupMessage = "Could not verify the latest saved recovery backup: ${it.message ?: "invalid metadata"}"
        }
    }

    private fun deleteLocalFirmware(file: File) {
        lifecycleScope.launch {
            val deleted = withContext(Dispatchers.IO) {
                val removed = file.isFile && file.delete()
                if (removed) {
                    catalogueProvenanceFile(file).delete()
                    importedFirmwareMarkerFile(file).delete()
                }
                removed
            }
            if (deleted) refreshLocalFiles()
            else catalogMessage = "Could not delete ${file.name}."
        }
    }

    private fun expectedFirmwareFile(entry: FirmwareEntry): File =
        File(File(filesDir, "firmware"), expectedFirmwareFileName(entry))

    private fun downloadFirmware(entry: FirmwareEntry) {
        if (downloadingFirmwareId != null || updatingFirmwareId != null) return
        if (!entry.canDownload) {
            downloadMessage = "A verified maker release package is not available for this entry."
            return
        }
        downloadingFirmwareId = entry.id
        downloadMessage = "Resolving the maker's GitHub release…"
        lifecycleScope.launch {
            val existingIsVerified = withContext(Dispatchers.IO) {
                synchronized(firmwareFileMutationLock) {
                    verifyCataloguePackage(expectedFirmwareFile(entry), entry)
                }
            }
            if (existingIsVerified) {
                val entryIsCurrent = catalog.firstOrNull { it.id == entry.id } == entry
                if (entryIsCurrent) refreshVerifiedLatestPackages()
                downloadingFirmwareId = null
                downloadMessage = if (entryIsCurrent) {
                    "This firmware version is already in your Library."
                } else {
                    "The catalogue changed during verification. Refresh Browse before downloading."
                }
                if (entryIsCurrent) selectedFirmware = null
                return@launch
            }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    synchronized(firmwareFileMutationLock) {
                        check(catalog.firstOrNull { it.id == entry.id } == entry) {
                            "The catalogue entry changed. Refresh and try again."
                        }
                        catalogRepository.downloadPackage(entry, File(filesDir, "firmware")).also {
                            writeCatalogueProvenance(it, entry)
                        }
                    }
                }
            }
            downloadingFirmwareId = null
            result.onSuccess { file ->
                refreshLocalFiles()
                downloadMessage = "Downloaded and SHA-256 verified: ${file.name}"
                selectedFirmware = null
            }.onFailure { error ->
                downloadMessage = "Download failed: ${error.message ?: "unknown error"}"
            }
        }
    }

    private fun updateLocalFirmware(entry: FirmwareEntry) {
        if (downloadingFirmwareId != null || updatingFirmwareId != null) return
        if (!entry.canDownload) {
            catalogMessage = "A verified maker release package is not available for this firmware."
            return
        }
        val folder = File(filesDir, "firmware")
        updatingFirmwareId = entry.id
        catalogMessage = "Downloading and verifying ${entry.name} ${entry.version}…"
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    synchronized(firmwareFileMutationLock) {
                        check(catalog.firstOrNull { it.id == entry.id } == entry) {
                            "The catalogue entry changed. Refresh and try again."
                        }
                        val existing = File(folder, expectedFirmwareFileName(entry))
                        if (verifyCataloguePackage(existing, entry)) {
                            existing.also { writeCatalogueProvenance(it, entry) }
                        } else {
                            catalogRepository.downloadPackage(entry, folder).also {
                                writeCatalogueProvenance(it, entry)
                            }
                        }
                    }
                }
            }
            updatingFirmwareId = null
            result.onSuccess { file ->
                refreshLocalFiles()
                recentlyUpdatedFirmware = entry
                recentlyUpdatedMessage = "Updated ${entry.displayName.ifBlank { entry.name }} · ${catalogueVersion(entry)}"
                recentlyUpdatedEventId++
                catalogMessage = recentlyUpdatedMessage
            }.onFailure { error ->
                refreshLocalFiles()
                recentlyUpdatedFirmware = null
                recentlyUpdatedMessage = null
                catalogMessage = "Firmware update failed: ${error.message ?: "unknown error"}."
            }
        }
    }
    private fun importLocalFirmware(uri: Uri) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val name = displayName(uri).replace(Regex("[^A-Za-z0-9._-]"), "_")
                    require(name.endsWith(".fwsc", true)) { "Please select an .fwsc firmware package." }
                    val folder = File(filesDir, "firmware").apply { mkdirs() }
                    val destination = File(folder, name)
                    val temporaryPackage = File.createTempFile("import-", ".fwsc", folder)
                    val temporaryMarker = File.createTempFile("import-", ".marker", folder)
                    try {
                        contentResolver.openInputStream(uri)?.use { input ->
                            temporaryPackage.outputStream().buffered().use { output -> input.copyTo(output) }
                        } ?: error("Could not read the selected file.")
                        temporaryMarker.writeText("imported")
                        synchronized(firmwareFileMutationLock) {
                            catalogueProvenanceFile(destination).delete()
                            importedFirmwareMarkerFile(destination).delete()
                            check(temporaryPackage.renameTo(destination)) {
                                "Could not replace the existing firmware package."
                            }
                            if (!temporaryMarker.renameTo(importedFirmwareMarkerFile(destination))) {
                                destination.delete()
                                error("Could not mark the imported firmware package.")
                            }
                        }
                        destination
                    } finally {
                        temporaryPackage.delete()
                        temporaryMarker.delete()
                    }
                }
            }
            result.onSuccess {
                refreshLocalFiles()
            }.onFailure {
                catalogMessage = "Import failed: ${it.message}"
            }
        }
    }

    private fun displayName(uri: Uri): String {
        var name = "firmware.fwsc"
        val cursor: Cursor? = contentResolver.query(uri, null, null, null, null)
        cursor?.use {
            if (it.moveToFirst()) {
                val index = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) name = it.getString(index) ?: name
            }
        }
        return name
    }

    private fun refreshMidiDevices() {
        val manager = getSystemService(MIDI_SERVICE) as? MidiManager ?: return
        midiDevices = manager.devices.sortedBy {
            it.properties.getString(MidiDeviceInfo.PROPERTY_NAME).orEmpty()
        }
        if (connectedDeviceId == null) {
            midiStatus = if (midiDevices.isEmpty()) "No MIDI devices detected. Connect the FM-1 with a USB data cable."
            else "${midiDevices.size} MIDI device(s) detected."
        }
    }

    private fun connectToDevice(info: MidiDeviceInfo) {
        lifecycleScope.launch {
            midiStatus = "Opening MIDI connection…"
            disconnectMidi()
            runCatching {
                val link = AndroidMidiConnection.open(this@MainActivity, info)
                midiConnection = link
                connectedDeviceId = info.id
                connectedUsbSerial = info.properties.getString(MidiDeviceInfo.PROPERTY_SERIAL_NUMBER)
                    ?.trim()?.takeIf { it.isNotEmpty() }
                withContext(Dispatchers.IO) { link.requestIdentity() }
            }.onSuccess { identity ->
                connectedIdentity = identity
                midiStatus = if (identity == null) "Connected, but no identity reply received."
                else "Device answered: $identity"
            }.onFailure {
                disconnectMidi()
                midiStatus = "Connection failed: ${it.message}"
            }
        }
    }

    private fun requestDownloadMode() {
        val identity = connectedIdentity ?: return
        if (!identity.startsWith("FM-1", ignoreCase = true) &&
            !identity.startsWith("MiniFM", ignoreCase = true)) {
            midiStatus = "Download-mode test is limited to identified FM-1 devices. No command sent."
            return
        }
        val link = midiConnection ?: run {
            midiStatus = "MIDI connection is not open. No command sent."
            return
        }
        if (downloadModeChecking) return
        downloadModeChecking = true
        midiStatus = "Sending the non-writing download-mode request…"
        lifecycleScope.launch {
            val sent = runCatching { link.requestDownloadMode() }
            if (sent.isFailure) {
                downloadModeChecking = false
                midiStatus = "Could not send download-mode request: ${sent.exceptionOrNull()?.message}"
                return@launch
            }
            midiStatus = "Request sent. Waiting for USB download-mode device (4C4A:8057)…"
            val usbManager = getSystemService(USB_SERVICE) as? UsbManager
            var detected = false
            for (attempt in 0 until 20) {
                delay(500)
                if (usbManager?.deviceList?.values?.any {
                    it.vendorId == DOWNLOAD_MODE_VENDOR_ID && it.productId == DOWNLOAD_MODE_PRODUCT_ID
                } == true) {
                    detected = true
                    break
                }
            }
            downloadModeChecking = false
            if (detected) {
                disconnectMidi()
                refreshUsbFlashDevice()
                requestFlashMapInspection()
                midiStatus = "Download Mode confirmed: WL82 UBOOT1.00 (USB 4C4A:8057). No flash operation was performed."
            } else {
                midiStatus = "No download-mode USB device detected. The request was sent, but mode was not confirmed. No flash data was sent."
            }
        }
    }

    private fun disconnectMidi() {
        midiConnection?.close()
        midiConnection = null
        connectedDeviceId = null
        connectedIdentity = null
        connectedUsbSerial = null
    }

    private fun usbSerialMatches(device: UsbDevice, expectedSerial: String): Boolean {
        if (expectedSerial.isBlank()) return false
        val actualSerial = runCatching { device.serialNumber }.getOrNull()?.trim()
        return !actualSerial.isNullOrEmpty() && actualSerial == expectedSerial
    }

    private fun refreshUsbFlashDevice() {
        val manager = getSystemService(USB_SERVICE) as? UsbManager ?: return
        val detected = UsbMassStorageTransport.findDevice(manager)
            ?.takeUnless { it.deviceName == appDisconnectedDeviceName }
        val changed = usbFlashDevice?.deviceName != detected?.deviceName ||
            usbFlashDevice?.deviceId != detected?.deviceId
        if (changed) {
            flashMapSnapshot = flashMapStore.load()
            restartAvailable = false
        }
        usbFlashDevice = detected
        if (detected == null) {
            flashMapSnapshot = flashMapStore.load()
            restartAvailable = false
        }
    }

    private fun isCurrentUsbDevice(device: UsbDevice): Boolean {
        val manager = getSystemService(USB_SERVICE) as? UsbManager ?: return false
        val current = UsbMassStorageTransport.findDevice(manager)
        return current != null && current.deviceName == device.deviceName &&
            current.deviceId == device.deviceId
    }

    private fun disconnectFlashDevice() {
        if (flashRunning || flashPreparing || backupRunning || usbPermissionPending) return
        disconnectMidi()
        appDisconnectedDeviceName = usbFlashDevice?.deviceName
        usbFlashDevice = null
        flashMapSnapshot = flashMapStore.load()
        restartAvailable = false
        flashMessage = null
        midiStatus = "Disconnected in the app. Re-scan to reconnect."
    }

    private fun requestFlashMapInspection() {
        if (flashRunning || flashPreparing || backupRunning || usbPermissionPending) return
        appDisconnectedDeviceName = null
        val manager = getSystemService(USB_SERVICE) as? UsbManager ?: return
        val device = UsbMassStorageTransport.findDevice(manager)
        if (device == null) {
            usbFlashDevice = null
            flashMapSnapshot = flashMapStore.load()
            flashMessage = "No FM-1 in download mode detected."
            return
        }
        usbFlashDevice = device
        if (manager.hasPermission(device)) {
            runFlashMapInspection(device)
        } else {
            pendingFlashInspection = true
            pendingFlashBackup = false
            pendingUsbDeviceName = device.deviceName
            pendingUsbDeviceId = device.deviceId
            usbPermissionPending = true
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val permissionIntent = PendingIntent.getBroadcast(
                this, 2, Intent(usbPermissionAction).setPackage(packageName), flags
            )
            runCatching { manager.requestPermission(device, permissionIntent) }
                .onFailure {
                    pendingFlashInspection = false
                    usbPermissionPending = false
                    flashMessage = "Could not request USB permission: ${it.message ?: "unknown error"}."
                }
        }
    }

    private fun runFlashMapInspection(device: UsbDevice) {
        if (flashRunning || flashPreparing || backupRunning || !isCurrentUsbDevice(device)) return
        val manager = getSystemService(USB_SERVICE) as? UsbManager ?: return
        flashPreparing = true
        flashMessage = "Reading and verifying the FM-1 memory map…"
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    synchronized(USB_OPERATION_LOCK) {
                        UsbFlashBackup(
                            manager, device, File(filesDir, "backups"),
                            onProgress = { progress -> runOnUiThread { flashMessage = progress } },
                            onFlashMap = { snapshot ->
                                runCatching { flashMapStore.save(snapshot) }
                                runOnUiThread {
                                    if (isCurrentUsbDevice(device)) flashMapSnapshot = snapshot
                                }
                            }
                        ).inspectFlashMap()
                    }
                }
            }
            flashPreparing = false
            if (!isCurrentUsbDevice(device)) return@launch
            result.onSuccess {
                runCatching { flashMapStore.save(it) }
                flashMapSnapshot = it
                restartAvailable = true
                flashMessage = "Memory map read and verified. You can reset the FM-1 to leave download mode without flashing."
            }.onFailure {
                flashMapSnapshot = flashMapStore.load()
                flashMessage = "Could not read memory map: ${it.message ?: "unknown error"}"
            }
        }
    }

    private fun restartFlashDevice() {
        if (!restartAvailable || flashRunning || flashPreparing || backupRunning || usbPermissionPending) return
        val manager = getSystemService(USB_SERVICE) as? UsbManager ?: return
        val device = UsbMassStorageTransport.findDevice(manager) ?: run {
            usbFlashDevice = null
            flashMapSnapshot = flashMapStore.load()
            restartAvailable = false
            flashMessage = "The FM-1 is no longer in download mode. Re-scan to detect it."
            return
        }
        if (!manager.hasPermission(device)) {
            flashMessage = "USB permission is required again. Re-scan the device first."
            return
        }
        flashRunning = true
        flashMessage = "Restarting the FM-1…"
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    synchronized(USB_OPERATION_LOCK) {
                        UsbFlashBackup(
                            manager, device, File(filesDir, "backups"),
                            onProgress = { progress -> runOnUiThread { flashMessage = progress } }
                        ).restartDevice()
                    }
                }
            }
            flashRunning = false
            result.onSuccess {
                restartAvailable = false
                usbFlashDevice = null
                flashMapSnapshot = flashMapStore.load()
                midiStatus = "Restart command sent. Waiting for the FM-1 to return in normal mode."
                flashMessage = "Restart command sent. The FM-1 should now boot the installed firmware."
                lifecycleScope.launch {
                    repeat(10) {
                        delay(1000)
                        refreshMidiDevices()
                        refreshUsbFlashDevice()
                        if (connectedDeviceId != null) return@launch
                    }
                }
            }.onFailure {
                flashMessage = "Device restart failed: ${it.message ?: "unknown error"}. You can still restart it manually."
            }
        }
    }

    private fun requestFlashBackup() {
        if (backupRunning || flashRunning || flashPreparing || usbPermissionPending) return
        val manager = getSystemService(USB_SERVICE) as? UsbManager ?: return
        val device = UsbMassStorageTransport.findDevice(manager)
        if (device == null) {
            usbFlashDevice = null
            backupMessage = "No FM-1 download-mode USB device (4C4A:8057) is connected."
            return
        }
        usbFlashDevice = device
        if (manager.hasPermission(device)) {
            runFlashBackup(device)
        } else {
            backupMessage = "Waiting for Android USB permission…"
            pendingFlashBackup = true
            pendingFlashInspection = false
            pendingUsbDeviceName = device.deviceName
            pendingUsbDeviceId = device.deviceId
            usbPermissionPending = true
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val permissionIntent = PendingIntent.getBroadcast(
                this, 0, Intent(usbPermissionAction).setPackage(packageName), flags
            )
            manager.requestPermission(device, permissionIntent)
        }
    }

    private fun runFlashBackup(device: UsbDevice) {
        if (backupRunning || flashRunning || flashPreparing || !isCurrentUsbDevice(device)) return
        val manager = getSystemService(USB_SERVICE) as? UsbManager ?: return
        backupRunning = true
        backupMessage = "Starting read-only flash backup…"
        backupResult = null
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    synchronized(USB_OPERATION_LOCK) {
                        UsbFlashBackup(
                            manager,
                            device,
                            File(filesDir, "backups"),
                            onProgress = { progress -> runOnUiThread { backupMessage = progress } }
                        ).run()
                    }
                }
            }
            backupRunning = false
            result.onSuccess {
                backupResult = it
                backupMessage = "Verified backup saved: " + it.dumpFile.name
            }.onFailure {
                backupMessage = "Backup failed: " + (it.message ?: "unknown error")
            }
        }
    }

    private fun installMbootloader() {
        if (backupRunning || flashRunning || flashPreparing || usbPermissionPending || FLASH_OPERATION_ACTIVE.get()) {
            flashMessage = "Another USB backup or firmware operation is already in progress."
            return
        }
        val info = flashMapSnapshot?.bootloaderInfo
        if (info?.canInstall != true) {
            flashMessage = info?.reason ?: "Read the FM-1 flash map before installing the bootloader."
            return
        }
        val manager = getSystemService(USB_SERVICE) as? UsbManager ?: run {
            flashMessage = "Android USB service is unavailable."
            return
        }
        val device = UsbMassStorageTransport.findDevice(manager) ?: run {
            usbFlashDevice = null
            flashMessage = "The FM-1 is no longer in download mode. Re-scan the device."
            return
        }
        if (!manager.hasPermission(device)) {
            flashMessage = "USB permission is required. Re-scan the FM-1 before installing m-bootloader."
            requestFlashMapInspection()
            return
        }
        if (!FLASH_OPERATION_ACTIVE.compareAndSet(false, true)) {
            flashMessage = "Another flash operation is already in progress."
            return
        }
        val autoRestart = !manualFlashWorkflow
        flashRunning = true
        flashMessage = "Preparing m-bootloader 3.1 installation…"
        FLASH_SCOPE.launch {
            withContext(NonCancellable) {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        synchronized(USB_OPERATION_LOCK) {
                            val image = assets.open("m-bootloader/fm1-uboot.boot").use { it.readBytes() }
                            val flasher = UsbFlashBackup(
                                manager, device, File(filesDir, "backups"),
                                onProgress = { progress -> runOnUiThread { flashMessage = progress } },
                                onBackupSaved = { saved -> runOnUiThread { backupResult = saved } },
                                onFlashMap = { snapshot ->
                                    runCatching { flashMapStore.save(snapshot) }
                                    runOnUiThread { if (isCurrentUsbDevice(device)) flashMapSnapshot = snapshot }
                                }
                            )
                            val installed = flasher.flashBootloader(image)
                            val restartError = if (autoRestart) runCatching { flasher.restartDevice() }.exceptionOrNull() else null
                            installed to restartError
                        }
                    }
                }
                flashRunning = false
                FLASH_OPERATION_ACTIVE.set(false)
                result.onSuccess { (installed, restartError) ->
                    backupResult = installed.backup
                    flashMapSnapshot = flashMapSnapshot?.copy(bootloaderInfo = installed.bootloaderInfo)
                    if (autoRestart && restartError == null) {
                        restartAvailable = false
                        usbFlashDevice = null
                        midiStatus = "m-bootloader 3.1 installed and verified. Waiting for the FM-1 to restart."
                        flashMessage = "m-bootloader 3.1 installed and verified. The FM-1 was restarted."
                    } else {
                        restartAvailable = true
                        flashMessage = if (restartError == null) {
                            "m-bootloader 3.1 installed and verified. Use Reset device to leave download mode."
                        } else {
                            "m-bootloader 3.1 installed and verified, but automatic restart failed: " +
                                (restartError.message ?: "unknown error") + ". Use Reset device."
                        }
                    }
                }.onFailure { error ->
                    flashMessage = "Bootloader installation failed: " + (error.message ?: "unknown error") +
                        ". Keep the verified recovery backup."
                    restartAvailable = false
                }
            }
        }
    }

    private fun requestFirmwareFlash(file: File) {
        if (backupRunning || flashRunning || flashPreparing || usbPermissionPending || FLASH_OPERATION_ACTIVE.get()) {
            flashMessage = "Another USB backup or firmware operation is already in progress."
            return
        }
        val firmwareDirectory = File(filesDir, "firmware").canonicalFile
        val selectedFile = runCatching { file.canonicalFile }.getOrNull()
        if (selectedFile == null || selectedFile.parentFile != firmwareDirectory ||
            !selectedFile.isFile || selectedFile.length() !in 1..64L * 1024L * 1024L ||
            !selectedFile.extension.equals("fwsc", ignoreCase = true)
        ) {
            flashMessage = "Select a firmware package stored in this app's Library."
            return
        }
        flashPreparing = true
        flashMessage = "Preparing selected firmware…"
        lifecycleScope.launch {
            val stagedResult = withContext(Dispatchers.IO) {
                runCatching {
                    val directory = File(cacheDir, "pending-flash").apply { mkdirs() }
                    val staged = File.createTempFile("fm1-", ".fwsc", directory)
                    try {
                        selectedFile.inputStream().buffered().use { input ->
                            staged.outputStream().buffered().use { output -> input.copyTo(output) }
                        }
                        staged
                    } catch (error: Exception) {
                        staged.delete()
                        throw error
                    }
                }
            }
            val stagedFile = stagedResult.getOrNull()
            if (stagedFile == null) {
                flashPreparing = false
                flashMessage = "Could not stage the selected firmware: " +
                    (stagedResult.exceptionOrNull()?.message ?: "unknown error")
                return@launch
            }
            val manager = getSystemService(USB_SERVICE) as? UsbManager
            if (manager == null) {
                flashPreparing = false
                stagedFile.delete()
                flashMessage = "Android USB service is unavailable."
                return@launch
            }
            val downloadDevice = UsbMassStorageTransport.findDevice(manager)
            if (downloadDevice != null && !manualFlashWorkflow) {
                flashPreparing = false
                stagedFile.delete()
                flashMessage = "A download-mode device is already connected. Automatic flashing requires a verified MIDI-to-USB device match; enable Manual flash workflow to flash an already-entered download-mode device."
                return@launch
            }
            if (downloadDevice != null) {
                usbFlashDevice = downloadDevice
                restartAvailable = false
                flashMapSnapshot = flashMapStore.load()
                if (manager.hasPermission(downloadDevice)) {
                    flashPreparing = false
                    runFirmwareFlash(downloadDevice, stagedFile)
                } else {
                    pendingFirmwareFlash = stagedFile
                    pendingFlashInspection = false
                    pendingFlashBackup = false
                    pendingUsbDeviceName = downloadDevice.deviceName
                    pendingUsbDeviceId = downloadDevice.deviceId
                    pendingExpectedUsbSerial = null
                    flashMessage = "Waiting for Android USB permission…"
                    usbPermissionPending = true
                    flashPreparing = false
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                        (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                    val token = UUID.randomUUID().toString()
                    pendingUsbPermissionToken = token
                    val permissionIntent = PendingIntent.getBroadcast(
                        this@MainActivity, 1, Intent(usbPermissionAction).setPackage(packageName)
                            .putExtra(USB_PERMISSION_TOKEN_EXTRA, token), flags
                    )
                    runCatching { manager.requestPermission(downloadDevice, permissionIntent) }
                        .onFailure {
                            pendingFirmwareFlash = null
                            stagedFile.delete()
                            usbPermissionPending = false
                            flashMessage = "Could not request USB permission: ${it.message ?: "unknown error"}."
                        }
                }
            } else if (manualFlashWorkflow) {
                flashPreparing = false
                stagedFile.delete()
                flashMessage = "Manual workflow is enabled. Connect the FM-1, enter Download Mode, then flash."
            } else {
                startAutomaticFlash(stagedFile)
            }
        }
    }

    /** Identify over MIDI, request ROM download mode, wait for USB, then flash. */
    private fun startAutomaticFlash(file: File) {
        if (backupRunning || flashRunning || usbPermissionPending) {
            file.delete()
            flashPreparing = false
            flashMessage = "Another USB backup or firmware operation is already in progress."
            return
        }
        flashPreparing = true
        if (!FLASH_OPERATION_ACTIVE.compareAndSet(false, true)) {
            file.delete()
            flashPreparing = false
            flashMessage = "A firmware operation is already in progress."
            return
        }
        lifecycleScope.launch {
            withContext(NonCancellable) {
            try {
                val manager = getSystemService(USB_SERVICE) as? UsbManager
                    ?: error("Android USB service is unavailable.")
                var link = midiConnection
                var identity = connectedIdentity
                var expectedUsbSerial = connectedUsbSerial
                val initialDownloadDeviceCount = manager.deviceList.values.count {
                    it.vendorId == DOWNLOAD_MODE_VENDOR_ID && it.productId == DOWNLOAD_MODE_PRODUCT_ID
                }
                var midiCandidateCount = midiDevices.size
                var seriallessMatchAllowed = false
                if (link == null || identity.isNullOrBlank()) {
                    refreshMidiDevices()
                    val candidates = midiDevices.ifEmpty {
                        (getSystemService(MIDI_SERVICE) as? MidiManager)?.devices?.toList().orEmpty()
                    }
                    midiCandidateCount = candidates.size
                    var matched: Triple<MidiDeviceInfo, AndroidMidiConnection, String?>? = null
                    for (candidate in candidates) {
                        val candidateLink = runCatching {
                            AndroidMidiConnection.open(this@MainActivity, candidate)
                        }.getOrNull() ?: continue
                        val candidateIdentity = runCatching {
                            withContext(Dispatchers.IO) { candidateLink.requestIdentity() }
                        }.getOrNull()
                        if (candidateIdentity?.startsWith("FM-1", true) == true ||
                            candidateIdentity?.startsWith("MiniFM", true) == true
                        ) {
                            val candidateSerial = candidate.properties.getString(MidiDeviceInfo.PROPERTY_SERIAL_NUMBER)
                                ?.trim()?.takeIf { it.isNotEmpty() }
                            if (matched != null) {
                                candidateLink.close()
                                matched.second.close()
                                error("More than one FM-1 MIDI device is connected. Disconnect the others before flashing.")
                            }
                            matched = Triple(candidate, candidateLink, candidateSerial)
                            identity = candidateIdentity
                        } else {
                            candidateLink.close()
                        }
                    }
                    val selected = matched ?: error("No identifiable FM-1 MIDI device was found.")
                    link = selected.second
                    expectedUsbSerial = selected.third
                    seriallessMatchAllowed = selected.third == null &&
                        midiCandidateCount == 1 && initialDownloadDeviceCount == 0
                    midiConnection?.close()
                    midiConnection = link
                    connectedDeviceId = selected.first.id
                    connectedIdentity = identity
                    connectedUsbSerial = selected.third
                }
                check(identity?.startsWith("FM-1", true) == true ||
                    identity?.startsWith("MiniFM", true) == true
                ) { "The connected MIDI device is not an identified FM-1." }
                val verifiedSerial = expectedUsbSerial?.trim()?.takeIf { it.isNotEmpty() }
                if (verifiedSerial == null) {
                    seriallessMatchAllowed = seriallessMatchAllowed ||
                        (midiCandidateCount == 1 && initialDownloadDeviceCount == 0)
                    check(seriallessMatchAllowed) {
                        "Android did not expose a USB serial number. Serial-free matching is allowed only when exactly one FM-1 MIDI device is present and no download-mode device was already connected."
                    }
                }
                midiStatus = "Entering download mode…"
                flashMessage = "Requesting FM-1 download mode…"
                withContext(Dispatchers.IO) { requireNotNull(link).requestDownloadMode() }
                var detected: UsbDevice? = null
                for (attempt in 0 until 30) {
                    delay(500)
                    detected = UsbMassStorageTransport.findDevice(manager)
                    if (detected != null) break
                }
                val downloadDevice = detected ?: error(
                    "The FM-1 did not appear in download mode. No flash data was written."
                )
                val matchingDownloadDevices = manager.deviceList.values.count {
                    it.vendorId == DOWNLOAD_MODE_VENDOR_ID && it.productId == DOWNLOAD_MODE_PRODUCT_ID
                }
                if (verifiedSerial != null) {
                    if (manager.hasPermission(downloadDevice)) {
                        check(usbSerialMatches(downloadDevice, verifiedSerial)) {
                            "The download-mode USB serial number does not match the FM-1 identified over MIDI. No firmware was written."
                        }
                    }
                } else {
                    check(initialDownloadDeviceCount == 0 && matchingDownloadDevices == 1 &&
                        DeviceIdentityMatcher.canMatchWithoutSerial(
                            midiCandidateCount = midiCandidateCount,
                            initialDownloadDeviceCount = initialDownloadDeviceCount,
                            detectedDownloadDeviceCount = matchingDownloadDevices
                        )
                    ) {
                        "Could not safely associate the MIDI and download-mode devices. Connect only one FM-1 and retry. No firmware was written."
                    }
                }
                disconnectMidi()
                usbFlashDevice = downloadDevice
                flashMapSnapshot = flashMapStore.load()
                restartAvailable = false
                midiStatus = "Download mode detected. Starting firmware flash…"
                flashPreparing = false
                if (manager.hasPermission(downloadDevice)) {
                    runFirmwareFlash(downloadDevice, file, operationAlreadyClaimed = true)
                } else {
                    pendingFirmwareFlash = file
                    pendingFlashInspection = false
                    pendingFlashBackup = false
                    pendingUsbDeviceName = downloadDevice.deviceName
                    pendingUsbDeviceId = downloadDevice.deviceId
                    pendingExpectedUsbSerial = verifiedSerial
                    usbPermissionPending = true
                    flashMessage = "Waiting for Android USB permission…"
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                        (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                    val token = UUID.randomUUID().toString()
                    pendingUsbPermissionToken = token
                    val permissionIntent = PendingIntent.getBroadcast(
                        this@MainActivity, 1, Intent(usbPermissionAction).setPackage(packageName)
                            .putExtra(USB_PERMISSION_TOKEN_EXTRA, token), flags
                    )
                    runCatching { manager.requestPermission(downloadDevice, permissionIntent) }
                        .onFailure {
                            pendingFirmwareFlash = null
                            pendingUsbDeviceName = null
                            pendingUsbDeviceId = null
                            pendingExpectedUsbSerial = null
                            pendingUsbPermissionToken = null
                            usbPermissionPending = false
                            FLASH_OPERATION_ACTIVE.set(false)
                            file.delete()
                            flashMessage = "Could not request USB permission: ${it.message ?: "unknown error"}."
                        }
                }
            } catch (error: Exception) {
                pendingFirmwareFlash = null
                pendingFlashInspection = false
                pendingFlashBackup = false
                pendingUsbDeviceName = null
                pendingUsbDeviceId = null
                pendingExpectedUsbSerial = null
                usbPermissionPending = false
                disconnectMidi()
                file.delete()
                flashPreparing = false
                flashMessage = "Automatic flash stopped: ${error.message ?: "unknown error"}. No further flash commands were sent."
                FLASH_OPERATION_ACTIVE.set(false)
            }
            }
        }
    }

    private fun runFirmwareFlash(device: UsbDevice, file: File, operationAlreadyClaimed: Boolean = false) {
        if (!operationAlreadyClaimed && !FLASH_OPERATION_ACTIVE.compareAndSet(false, true)) {
            file.delete()
            flashMessage = "A firmware operation is already in progress."
            return
        }
        if (backupRunning || flashRunning || flashPreparing || !isCurrentUsbDevice(device)) {
            file.delete()
            FLASH_OPERATION_ACTIVE.set(false)
            flashMessage = "Another USB backup or firmware operation is already in progress."
            return
        }
        val manager = getSystemService(USB_SERVICE) as? UsbManager ?: run {
            file.delete()
            FLASH_OPERATION_ACTIVE.set(false)
            flashMessage = "Android USB service is unavailable."
            return
        }
        flashRunning = true
        flashMessage = "Preparing a verified recovery backup…"
        val autoRestart = !manualFlashWorkflow
        FLASH_SCOPE.launch {
            withContext(NonCancellable) {
                val result = try {
                    withContext(Dispatchers.IO) {
                        runCatching {
                            synchronized(USB_OPERATION_LOCK) {
                                val flasher = UsbFlashBackup(
                                    manager,
                                    device,
                                    File(filesDir, "backups"),
                                    onProgress = { progress -> runOnUiThread { flashMessage = progress } },
                                    onBackupSaved = { saved -> runOnUiThread { backupResult = saved } },
                                    onFlashMap = { snapshot ->
                                        runCatching { flashMapStore.save(snapshot) }
                                        runOnUiThread {
                                            if (isCurrentUsbDevice(device)) flashMapSnapshot = snapshot
                                        }
                                    }
                                )
                                val flashed = flasher.flashFirmware(file)
                                val restarted = if (autoRestart) {
                                    runCatching {
                                        check(UsbMassStorageTransport.findDevice(manager)?.let {
                                            it.deviceName == device.deviceName && it.deviceId == device.deviceId
                                        } == true) { "FM-1 disconnected after verification; automatic restart was not sent." }
                                        flasher.restartDevice()
                                    }
                                } else null
                                flashed to restarted
                            }
                        }
                    }
                } catch (error: Exception) {
                    Result.failure(error)
                } finally {
                    file.delete()
                }
                flashRunning = false
                FLASH_OPERATION_ACTIVE.set(false)
                result.onSuccess { (flashed, restarted) ->
                    backupResult = flashed.backup
                    refreshLocalFiles()
                    if (autoRestart && restarted?.isSuccess == true) {
                        restartAvailable = false
                        usbFlashDevice = null
                        flashMapSnapshot = flashMapStore.load()
                        midiStatus = "Restart command sent. Waiting for the FM-1 to return in normal mode."
                        flashMessage = "Installed ${flashed.packageIdentity}; ${flashed.sectorsWritten} sectors verified. " +
                            "Recovery backup: ${flashed.backup.dumpFile.name}. Restart command sent."
                    } else {
                        restartAvailable = true
                        flashMessage = "Installed ${flashed.packageIdentity}; ${flashed.sectorsWritten} sectors verified. " +
                            "Recovery backup: ${flashed.backup.dumpFile.name}." +
                            if (autoRestart) " Automatic restart failed: ${restarted?.exceptionOrNull()?.message ?: "unknown error"}. You can restart manually."
                            else " Restart the device when ready."
                    }
                }.onFailure {
                    restartAvailable = false
                    flashMessage = "Firmware flash stopped: ${it.message ?: "unknown error"}. " +
                        "If writing had begun, keep the bootloader recovery path available."
                }
            }
        }
    }

    private fun exportFlashDump() {
        val file = backupResult?.dumpFile ?: return
        pendingExportFile = file
        exportDump.launch(file.name)
    }

    private fun exportFlashMetadata() {
        val file = backupResult?.metadataFile ?: return
        pendingExportFile = file
        exportMetadata.launch(file.name)
    }

    private fun copyBackupTo(uri: Uri) {
        val source = pendingExportFile ?: return
        pendingExportFile = null
        lifecycleScope.launch {
            val copied = withContext(Dispatchers.IO) {
                runCatching {
                    contentResolver.openOutputStream(uri)?.use { output ->
                        source.inputStream().buffered().use { input -> input.copyTo(output) }
                    } ?: error("Could not open the selected destination.")
                }
            }
            backupMessage = if (copied.isSuccess) "Exported " + source.name else
                "Export failed: " + (copied.exceptionOrNull()?.message ?: "unknown error")
        }
    }

    @Suppress("DEPRECATION")
    private fun installedAppVersionName(): String =
        packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()

    private fun checkForAppUpdates() {
        if (appUpdateBusy) return
        appUpdateBusy = true
        appUpdate = null
        appUpdateMessage = "Checking GitHub for a release…"
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    AppUpdateManager.checkForUpdate(this@MainActivity)
                }
                appUpdate = result.update
                appUpdateMessage = when {
                    result.update != null -> "Version ${result.update.versionName} is available."
                    !result.hasPublishedRelease -> "No published app release is available yet."
                    else -> "You're up to date (version ${installedAppVersionName().removeSuffix("-debug")})."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                appUpdateMessage = "Could not check for app updates: ${error.message ?: "network error"}"
            } finally {
                appUpdateBusy = false
            }
        }
    }

    private fun downloadAndInstallAppUpdate() {
        val release = appUpdate ?: return
        if (appUpdateBusy) return
        if (!packageManager.canRequestPackageInstalls()) {
            appUpdateMessage = "Allow FM-1 Flasher to install apps in Android settings, then return and tap Download and install update."
            try {
                startActivity(
                    Intent(
                        android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (error: ActivityNotFoundException) {
                appUpdateMessage = "Android could not open the permission screen: ${error.message ?: "not available"}"
            }
            return
        }

        appUpdateBusy = true
        appUpdateMessage = "Downloading and verifying version ${release.versionName}…"
        lifecycleScope.launch {
            try {
                val apk = withContext(Dispatchers.IO) {
                    AppUpdateManager.downloadAndVerify(this@MainActivity, release)
                }
                startActivity(AppUpdateManager.installIntent(this@MainActivity, apk))
                appUpdateMessage = "Confirm the update in Android's installer."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                appUpdateMessage = "Could not install the update: ${error.message ?: "unknown error"}"
            } finally {
                appUpdateBusy = false
            }
        }
    }

    private fun openUrl(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    private fun reconcilePendingUsbPermission() {
        val token = pendingUsbPermissionToken ?: return
        val expectedName = pendingUsbDeviceName ?: return
        val expectedId = pendingUsbDeviceId ?: return
        val expectedSerial = pendingExpectedUsbSerial
        val manager = getSystemService(USB_SERVICE) as? UsbManager ?: return
        val device = UsbMassStorageTransport.findDevice(manager) ?: return
        if (device.deviceName != expectedName || device.deviceId != expectedId) return
        if (!manager.hasPermission(device)) {
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            runCatching {
                manager.requestPermission(device, PendingIntent.getBroadcast(this, 1,
                    Intent(usbPermissionAction).setPackage(packageName).putExtra(USB_PERMISSION_TOKEN_EXTRA, token), flags))
            }.onFailure {
                pendingFirmwareFlash?.delete()
                pendingFirmwareFlash = null
                pendingFlashInspection = false
                pendingFlashBackup = false
                pendingUsbDeviceName = null
                pendingUsbDeviceId = null
                pendingExpectedUsbSerial = null
                pendingUsbPermissionToken = null
                usbPermissionPending = false
                FLASH_OPERATION_ACTIVE.set(false)
                flashMessage = "Could not restore USB permission request: ${it.message ?: "unknown error"}."
            }
            return
        }
        if (expectedSerial != null && !usbSerialMatches(device, expectedSerial)) {
            pendingFirmwareFlash?.delete()
            pendingFirmwareFlash = null
            pendingFlashInspection = false
            pendingFlashBackup = false
            pendingUsbDeviceName = null
            pendingUsbDeviceId = null
            pendingExpectedUsbSerial = null
            pendingUsbPermissionToken = null
            usbPermissionPending = false
            FLASH_OPERATION_ACTIVE.set(false)
            flashMessage = "The download-mode USB serial number does not match the FM-1 identified over MIDI. No firmware was written."
            return
        }
        val file = pendingFirmwareFlash
        val inspect = pendingFlashInspection
        val backup = pendingFlashBackup
        pendingFirmwareFlash = null
        pendingFlashInspection = false
        pendingFlashBackup = false
        pendingUsbDeviceName = null
        pendingUsbDeviceId = null
        pendingExpectedUsbSerial = null
        pendingUsbPermissionToken = null
        usbPermissionPending = false
        if (file != null) runFirmwareFlash(device, file, operationAlreadyClaimed = FLASH_OPERATION_ACTIVE.get())
        else if (inspect) runFlashMapInspection(device)
        else if (backup) runFlashBackup(device)
    }

    override fun onResume() {
        super.onResume()
        refreshMidiDevices()
        refreshUsbFlashDevice()
        val device = usbFlashDevice
        if (reconcileRestoredUsbPermission && usbPermissionPending) {
            reconcileRestoredUsbPermission = false
            reconcilePendingUsbPermission()
        }
        if (autoDetectUsb && device != null && appDisconnectedDeviceName != device.deviceName &&
            flashMapSnapshot == null && !flashRunning && !flashPreparing && !backupRunning &&
            !usbPermissionPending
        ) requestFlashMapInspection()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("pending_flash_inspection", pendingFlashInspection)
        outState.putBoolean("pending_flash_backup", pendingFlashBackup)
        pendingFirmwareFlash?.absolutePath?.let { outState.putString("pending_firmware_flash", it) }
        pendingUsbDeviceName?.let { outState.putString("pending_usb_device_name", it) }
        pendingUsbDeviceId?.let { outState.putInt("pending_usb_device_id", it) }
        pendingExpectedUsbSerial?.let { outState.putString("pending_expected_usb_serial", it) }
        outState.putBoolean("usb_permission_pending", usbPermissionPending)
        pendingUsbPermissionToken?.let { outState.putString("usb_permission_token", it) }
        appDisconnectedDeviceName?.let { outState.putString("app_disconnected_device", it) }
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        if (!FLASH_OPERATION_ACTIVE.get()) disconnectMidi()
        runCatching { unregisterReceiver(usbPermissionReceiver) }
        runCatching { unregisterReceiver(usbStateReceiver) }
        (getSystemService(MIDI_SERVICE) as? MidiManager)?.unregisterDeviceCallback(midiCallback)
        super.onDestroy()
    }

    private companion object {
        // USB bulk operations are blocking and can outlive a cancelled Activity coroutine.
        // A process-wide lock prevents a recreated Activity from interleaving commands.
        val USB_OPERATION_LOCK = Any()
        val FLASH_OPERATION_ACTIVE = AtomicBoolean(false)
        val FLASH_SCOPE = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        const val USB_PERMISSION_TOKEN_EXTRA = "de.mightycoco.fm1flasher.extra.USB_PERMISSION_TOKEN"
    }
}

private val AppTab.label: String
    get() = when (this) {
        AppTab.LIBRARY -> "Library"
        AppTab.BROWSE -> "Browse"
        AppTab.DEVICE -> "Device"
        AppTab.SETTINGS -> "Settings"
    }

@Composable
private fun ScreenHeader(title: String, subtitle: String? = null) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 18.dp)) {
        Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        if (subtitle != null) Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun LibraryScreen(
    files: List<File>,
    filesRevision: Int,
    entries: List<FirmwareEntry>,
    imageLoader: ImageLoader,
    onBrowse: () -> Unit,
    onImport: () -> Unit,
    onDelete: (File) -> Unit,
    onUpdate: (FirmwareEntry) -> Unit,
    updatingFirmwareId: String?,
    downloadingFirmwareId: String?,
    catalogMessage: String?,
    onSelect: (FirmwareEntry) -> Unit,
    onRollback: (File) -> Unit
) {
    var deleteTarget by remember { mutableStateOf<File?>(null) }
    var verifiedCataloguePackages by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    var outdatedCataloguePackages by remember { mutableStateOf<Set<String>>(emptySet()) }
    val libraryListState = rememberLazyListState()
    val compactStats by remember {
        derivedStateOf {
            libraryListState.firstVisibleItemIndex > 0 || libraryListState.firstVisibleItemScrollOffset > 32
        }
    }
    LaunchedEffect(filesRevision, files.map { Triple(it.absolutePath, it.length(), it.lastModified()) }, entries) {
        val results = withContext(Dispatchers.IO) {
            val verified = entries.associate { entry ->
                val expected = files.firstOrNull {
                    it.name.equals(expectedFirmwareFileName(entry), ignoreCase = true) &&
                        !importedFirmwareMarkerFile(it).exists()
                }
                entry.id to (expected?.let { verifyCataloguePackage(it, entry) } ?: false)
            }
            val outdated = files.mapNotNull { file ->
                if (importedFirmwareMarkerFile(file).exists()) return@mapNotNull null
                val entry = entries.firstOrNull { candidate ->
                    file.name.startsWith(firmwareIdPrefix(candidate.id), ignoreCase = true) ||
                        file.name.startsWith(candidate.id.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80) + "-", ignoreCase = true)
                } ?: return@mapNotNull null
                val version = firmwareVersionFromFile(file, entry) ?: return@mapNotNull null
                val latest = catalogueVersion(entry)
                val isRecognizedCataloguePackage = isCatalogueDownload(file, entry)
                if (isRecognizedCataloguePackage &&
                    compareFirmwareVersions(version, latest)?.let { it < 0 } == true) file.name else null
            }.toSet()
            verified to outdated
        }
        verifiedCataloguePackages = results.first
        outdatedCataloguePackages = results.second
    }
    val totalBytes = files.sumOf { it.length() }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("FM-1 Library", "Your firmware collection")
        Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile(files.size.toString(), "Local packages", Modifier.weight(1f), compactStats)
            StatTile(formatBytes(totalBytes), "Storage used", Modifier.weight(1f), compactStats)
        }
        Row(Modifier.fillMaxWidth().padding(20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = onBrowse, modifier = Modifier.weight(1f)) { Text("Browse firmware") }
            OutlinedButton(onClick = onImport) { Text("Import .fwsc") }
        }
        if (files.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("♫", style = MaterialTheme.typography.displayLarge, color = MaterialTheme.colorScheme.primary)
                    Text("Your library is empty", style = MaterialTheme.typography.titleLarge)
                    Text("Browse the catalogue or import a firmware package to keep it on this device.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(onClick = onBrowse) { Text("Explore firmwares") }
                }
            }
        } else {
            LazyColumn(
                state = libraryListState,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(files, key = { it.name }) { file ->
                    val matched = entries
                        .filter { entry ->
                            file.name.startsWith(firmwareIdPrefix(entry.id), ignoreCase = true) ||
                                file.name.startsWith(
                                    entry.id.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80) + "-",
                                    ignoreCase = true
                                )
                        }
                        .maxByOrNull { firmwareIdPrefix(it.id).length }
                    val latestPackageVerified = matched?.let { verifiedCataloguePackages[it.id] == true } == true
                    val catalogueUpdateAvailable =
                        file.name in outdatedCataloguePackages && matched?.canDownload == true &&
                            !latestPackageVerified
                    val canUpdate = matched?.canDownload == true &&
                        catalogueUpdateAvailable && !latestPackageVerified
                    val isFlashable = file.isFile && file.extension.equals("fwsc", ignoreCase = true) &&
                        file.length() in 1..64L * 1024L * 1024L
                    val packageVersion = matched?.let { firmwareVersionFromFile(file, it) }
                    val catalogueVersion = matched?.let(::catalogueVersion)
                    val isOlderPackage = latestPackageVerified && packageVersion != null &&
                        catalogueVersion != null &&
                        compareFirmwareVersions(packageVersion, catalogueVersion)?.let { it < 0 } == true
                    var actionsExpanded by remember(file.name) { mutableStateOf(false) }
                    Card(
                        onClick = { matched?.let(onSelect) },
                        enabled = matched != null,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (matched?.imageUrl != null) {
                                AsyncImage(
                                    model = ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current)
                                        .data(matched.imageUrl)
                                        .diskCachePolicy(CachePolicy.ENABLED)
                                        .memoryCachePolicy(CachePolicy.ENABLED)
                                        .build(),
                                    imageLoader = imageLoader,
                                    contentDescription = "Artwork for ${matched.name}",
                                    modifier = Modifier.size(68.dp).clip(RoundedCornerShape(12.dp)),
                                    contentScale = androidx.compose.ui.layout.ContentScale.Crop
                                )
                            } else {
                                Box(Modifier.size(68.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                                    Text("♫", style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                                }
                            }
                            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                Text(matched?.let { it.displayName.ifBlank { it.name } } ?: file.nameWithoutExtension, fontWeight = FontWeight.SemiBold)
                                if (matched != null) {
                                    Text(
                                        matched.maker,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1
                                    )
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(
                                            matched.version.takeIf(String::isNotBlank)?.let { "v$it" } ?: "Version unknown",
                                            color = MaterialTheme.colorScheme.primary,
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1
                                        )
                                        Text(
                                            "View details",
                                            color = MaterialTheme.colorScheme.secondary,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        "${formatBytes(file.length())}",
                                        modifier = Modifier.weight(1f, fill = false),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                    if (catalogueUpdateAvailable) {
                                        Text("Update available", color = MaterialTheme.colorScheme.tertiary,
                                            style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold,
                                            maxLines = 1, softWrap = false)
                                    }
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (updatingFirmwareId == matched?.id) {
                                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                }
                                Box {
                                    IconButton(onClick = { actionsExpanded = true }) {
                                        Icon(Icons.Filled.MoreVert, contentDescription = "Firmware actions")
                                    }
                                DropdownMenu(
                                    expanded = actionsExpanded,
                                    onDismissRequest = { actionsExpanded = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("Delete") },
                                        onClick = {
                                            actionsExpanded = false
                                            deleteTarget = file
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Update") },
                                        enabled = canUpdate && updatingFirmwareId == null && downloadingFirmwareId == null,
                                        onClick = {
                                            actionsExpanded = false
                                            matched?.let(onUpdate)
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Flash") },
                                        enabled = isFlashable && updatingFirmwareId == null && downloadingFirmwareId == null,
                                        onClick = {
                                            actionsExpanded = false
                                            onRollback(file)
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Rollback") },
                                        enabled = isOlderPackage && isFlashable &&
                                            updatingFirmwareId == null && downloadingFirmwareId == null,
                                        onClick = {
                                            actionsExpanded = false
                                            onRollback(file)
                                        }
                                    )
                                }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    deleteTarget?.let { file ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete firmware package?") },
            text = { Text("Delete ${file.name} from this device? This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    onDelete(file)
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Cancel") } }
        )
    }
}

private fun catalogueProvenanceFile(file: File): File = File(file.parentFile, file.name + ".catalogue.json")

private fun importedFirmwareMarkerFile(file: File): File = File(file.parentFile, file.name + ".imported")

private fun writeCatalogueProvenance(file: File, entry: FirmwareEntry) {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    file.inputStream().buffered().use { input ->
        val buffer = ByteArray(32 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    val sha = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    val metadata = org.json.JSONObject().put("entryId", entry.id).put("sha256", sha)
    catalogueProvenanceFile(file).writeText(metadata.toString())
    importedFirmwareMarkerFile(file).delete()
}

private fun isCatalogueDownload(file: File, entry: FirmwareEntry): Boolean = runCatching {
    if (importedFirmwareMarkerFile(file).exists()) return false
    val metadata = org.json.JSONObject(catalogueProvenanceFile(file).readText())
    if (metadata.optString("entryId") != entry.id) return false
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    file.inputStream().buffered().use { input ->
        val buffer = ByteArray(32 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    actual.equals(metadata.optString("sha256"), ignoreCase = true)
}.getOrDefault(false)

private fun verifyCataloguePackage(file: File, entry: FirmwareEntry): Boolean {
    return try {
        if (importedFirmwareMarkerFile(file).exists() || !file.isFile || file.length() != entry.packageSize) {
            false
        } else {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val buffer = ByteArray(32 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
                .equals(entry.sha256, ignoreCase = true)
        }
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        false
    }
}

private fun localFirmwareNeedsUpdate(entry: FirmwareEntry, files: List<File>): Boolean {
    val latest = catalogueVersion(entry)
    return files.any { file ->
        if (importedFirmwareMarkerFile(file).exists()) return@any false
        if (!file.isFile || !file.extension.equals("fwsc", ignoreCase = true)) return@any false
        if (!isCatalogueDownload(file, entry)) return@any false
        val localVersion = firmwareVersionFromFile(file, entry) ?: return@any false
        compareFirmwareVersions(localVersion, latest)?.let { it < 0 } == true
    }
}

private fun catalogueVersion(entry: FirmwareEntry): String =
    entry.version.ifBlank {
        entry.tag?.takeIf(String::isNotBlank) ?: runCatching {
            val path = java.net.URL(requireNotNull(entry.releaseUrl)).path
            java.net.URLDecoder.decode(path.substringAfterLast('/'), "UTF-8")
        }.getOrDefault("")
    }

private fun firmwareVersionFromFile(file: File, entry: FirmwareEntry): String? {
    val withoutExtension = file.name.removeSuffix(".fwsc")
    val currentPrefix = firmwareIdPrefix(entry.id)
    if (withoutExtension.startsWith(currentPrefix, ignoreCase = true)) {
        val suffix = withoutExtension.takeLast(16)
        if (suffix.matches(Regex("[0-9a-fA-F]{16}"))) {
            val versionEnd = withoutExtension.length - 17
            if (versionEnd > currentPrefix.length) {
                return withoutExtension.substring(currentPrefix.length, versionEnd).takeIf(String::isNotBlank)
            }
        }
    }
    val legacyPrefix = entry.id.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80) + "-"
    if (!withoutExtension.startsWith(legacyPrefix, ignoreCase = true)) return null
    return withoutExtension.removePrefix(legacyPrefix).substringBeforeLast('-')
        .takeIf { it.isNotBlank() && it.length <= 40 }
}

private fun compareFirmwareVersions(first: String, second: String): Int? {
    fun parse(value: String): Pair<List<java.math.BigInteger>, List<String>?>? {
        if (value.length > 128) return null
        val match = Regex("^[vV]?(\\d+(?:\\.\\d+)*)(?:-([0-9A-Za-z.-]+))?(?:\\+[^+]{0,32})?$").matchEntire(value)
            ?: return null
        val numberParts = match.groupValues[1].split('.')
        if (numberParts.isEmpty() || numberParts.size > 8 || numberParts.any { it.length > 18 }) return null
        val numbers = numberParts.map { it.toBigIntegerOrNull() ?: return null }
        val prerelease = match.groupValues[2].takeIf(String::isNotBlank)?.split('.')
        if (prerelease != null && (prerelease.size > 8 || prerelease.any { it.length > 32 })) return null
        return numbers to prerelease
    }
    val a = parse(first) ?: return null
    val b = parse(second) ?: return null
    for (index in 0 until maxOf(a.first.size, b.first.size)) {
        val comparison = (a.first.getOrNull(index) ?: java.math.BigInteger.ZERO)
            .compareTo(b.first.getOrNull(index) ?: java.math.BigInteger.ZERO)
        if (comparison != 0) return comparison
    }
    val preA = a.second
    val preB = b.second
    if (preA == null && preB == null) return 0
    if (preA == null) return 1
    if (preB == null) return -1
    for (index in 0 until maxOf(preA.size, preB.size)) {
        val left = preA.getOrNull(index) ?: return -1
        val right = preB.getOrNull(index) ?: return 1
        val leftNumber = left.toBigIntegerOrNull()
        val rightNumber = right.toBigIntegerOrNull()
        val comparison = when {
            leftNumber != null && rightNumber != null -> leftNumber.compareTo(rightNumber)
            leftNumber != null -> -1
            rightNumber != null -> 1
            else -> left.compareTo(right, ignoreCase = true)
        }
        if (comparison != 0) return comparison
    }
    return 0
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(java.util.Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> "${bytes / 1024} KB"
    else -> "${bytes} B"
}

@Composable
private fun StatTile(value: String, label: String, modifier: Modifier = Modifier, compact: Boolean = false) {
    Card(modifier.animateContentSize(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.padding(if (compact) 8.dp else 14.dp)) {
            Text(value, style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, maxLines = 1)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BrowseScreen(
    entries: List<FirmwareEntry>,
    localFiles: List<File>,
    verifiedLatestPackageIds: Set<String>,
    query: String,
    onQueryChange: (String) -> Unit,
    loading: Boolean,
    message: String?,
    canRefresh: Boolean,
    imageLoader: ImageLoader,
    onRefresh: () -> Unit,
    onSelect: (FirmwareEntry) -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Browse firmware", "The Firmware Hub · 490+ projects")
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            textStyle = androidx.compose.material3.LocalTextStyle.current.copy(color = MaterialTheme.colorScheme.onSurface),
            placeholder = { Text("Search firmwares…", color = MaterialTheme.colorScheme.onSurfaceVariant) },
            singleLine = true,
            shape = RoundedCornerShape(18.dp)
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(selected = query.isBlank(), onClick = { onQueryChange("") }, label = { Text("All") })
            Text("${entries.size} results", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onRefresh, enabled = !loading && canRefresh) { Text(if (loading) "Updating…" else "Refresh") }
        }
        if (loading) LinearLoading()
        if (message != null) Text(message, Modifier.padding(horizontal = 20.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        LazyColumn(
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(entries, key = { it.id }) { firmware ->
                val downloaded = firmware.id in verifiedLatestPackageIds
                val updateAvailable = !downloaded && localFirmwareNeedsUpdate(firmware, localFiles)
                FirmwareCard(
                    firmware, imageLoader,
                    downloadState = when {
                        updateAvailable && firmware.canDownload -> "↑ Update available"
                        downloaded -> "Downloaded"
                        else -> null
                    },
                    onClick = { onSelect(firmware) }
                )
            }
        }
        Text(
            "Catalogue: The Firmware Hub · thefirmwarehub.com · Catalogue data CC BY 4.0. Firmware artwork and descriptions belong to their makers.",
            Modifier.fillMaxWidth().padding(14.dp),
            color = MaterialTheme.colorScheme.outline,
            style = MaterialTheme.typography.labelSmall
        )
    }
}

@Composable
private fun LinearLoading() {
    CircularProgressIndicator(Modifier.padding(16.dp).size(24.dp), color = MaterialTheme.colorScheme.primary, strokeWidth = 2.dp)
}

private fun firmwareIdPrefix(id: String): String {
    val safeId = id.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
    val idHash = java.security.MessageDigest.getInstance("SHA-256")
        .digest(id.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    return "$safeId-$idHash-"
}

private fun expectedFirmwareFileName(firmware: FirmwareEntry): String {
    val safeId = firmwareIdPrefix(firmware.id).removeSuffix("-")
    val rawVersion = firmware.version.ifBlank {
        firmware.tag?.takeIf(String::isNotBlank) ?: runCatching {
            val path = java.net.URL(requireNotNull(firmware.releaseUrl)).path
            java.net.URLDecoder.decode(path.substringAfterLast('/'), "UTF-8")
        }.getOrDefault("")
    }
    val safeVersion = rawVersion.replace(Regex("[^A-Za-z0-9._-]"), "_").take(40)
    val versionHash = java.security.MessageDigest.getInstance("SHA-256")
        .digest(rawVersion.toByteArray(Charsets.UTF_8))
        .take(8).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    return "$safeId-$safeVersion-$versionHash.fwsc"
}

@Composable
private fun FirmwareCard(
    firmware: FirmwareEntry,
    imageLoader: ImageLoader,
    downloadState: String?,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(18.dp)
    ) {
        Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (firmware.imageUrl != null) {
                AsyncImage(
                    model = ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current)
                        .data(firmware.imageUrl)
                        .diskCachePolicy(CachePolicy.ENABLED)
                        .memoryCachePolicy(CachePolicy.ENABLED)
                        .build(),
                    imageLoader = imageLoader,
                    contentDescription = "Artwork for ${firmware.name}",
                    modifier = Modifier.size(104.dp).clip(RoundedCornerShape(13.dp)),
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop
                )
            } else {
                Box(Modifier.size(104.dp).clip(RoundedCornerShape(13.dp)).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                    Text("♫", style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
            }
            Column(Modifier.weight(1f).padding(start = 13.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(firmware.displayName.ifBlank { firmware.name }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(firmware.maker, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                if (firmware.description.isNotBlank()) {
                    Text(firmware.description, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        listOfNotNull(firmware.version.takeIf(String::isNotBlank)?.let { "v$it" }, firmware.device).joinToString(" · "),
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1
                    )
                    Text("View details", color = MaterialTheme.colorScheme.secondary,
                        style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                }
                if (downloadState != null) {
                    Text(downloadState,
                        color = when {
                            downloadState.startsWith("↑") -> MaterialTheme.colorScheme.tertiary
                            downloadState == "Downloaded" -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.primary
                        },
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun FirmwareDetailsDialog(
    firmware: FirmwareEntry,
    imageLoader: ImageLoader,
    downloading: Boolean,
    updating: Boolean,
    alreadyDownloaded: Boolean,
    updateAvailable: Boolean,
    showDownloadAction: Boolean,
    downloadMessage: String?,
    onDownload: () -> Unit,
    onUpdate: () -> Unit,
    onDismiss: () -> Unit,
    openUrl: (String) -> Unit
) {
    val displayName = firmware.displayName.ifBlank { firmware.name }
    val showUpdate = firmware.canDownload && updateAvailable && !alreadyDownloaded
    val showDownload = showDownloadAction && firmware.canDownload && !alreadyDownloaded && !updateAvailable
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(displayName, style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                firmware.imageUrl?.let {
                    AsyncImage(
                        model = ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current)
                            .data(it)
                            .diskCachePolicy(CachePolicy.ENABLED)
                            .memoryCachePolicy(CachePolicy.ENABLED)
                            .build(),
                        imageLoader = imageLoader,
                        contentDescription = "$displayName artwork",
                        modifier = Modifier.fillMaxWidth().height(176.dp).clip(RoundedCornerShape(16.dp)),
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(firmware.maker, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (firmware.version.isNotBlank()) {
                        Spacer(Modifier.weight(1f))
                        Text("v${firmware.version}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                }
                if (firmware.description.isNotBlank()) {
                    Text(firmware.description, style = MaterialTheme.typography.bodyLarge)
                }
                if (firmware.tags.isNotEmpty()) {
                    Text(firmware.tags.joinToString(" · "), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                }
                firmware.device?.let { Text("Device: $it", style = MaterialTheme.typography.bodyMedium) }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    firmware.videoUrl?.let { TextButton(onClick = { openUrl(it) }) { Text("Video ↗") } }
                    firmware.playUrl?.let { TextButton(onClick = { openUrl(it) }) { Text("Play ↗") } }
                    firmware.editorUrl?.let { TextButton(onClick = { openUrl(it) }) { Text("Editor ↗") } }
                    firmware.cheatUrl?.let { TextButton(onClick = { openUrl(it) }) { Text("Cheat sheet ↗") } }
                }
                val technicalDetails = listOfNotNull(
                    firmware.identity?.let { "Device identity: $it" },
                    firmware.chip?.let { "Flash chip: $it" },
                    firmware.updateLoader?.let { "Update loader: $it" },
                    firmware.licence?.let { "Licence: $it" },
                    firmware.sha256?.let { "SHA-256: $it" }
                )
                if (technicalDetails.isNotEmpty()) {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text("Technical details", style = MaterialTheme.typography.titleSmall)
                            technicalDetails.forEach { detail ->
                                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                if (downloadMessage != null) {
                    Text(downloadMessage, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
                when {
                    updateAvailable && !firmware.canDownload ->
                        Text("A newer catalogue version is listed, but no verified package is available.", color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodySmall)
                    alreadyDownloaded ->
                        Text("This version is already in your Library.", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                    !firmware.canDownload ->
                        Text("No verified release package is available for this entry.", color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            when {
                showUpdate -> Button(onClick = onUpdate, enabled = !updating && !downloading) {
                    if (updating) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text("Update")
                }
                showDownload -> Button(onClick = onDownload, enabled = !downloading && !updating) {
                    if (downloading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text("Download")
                }
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { firmware.releaseUrl?.let(openUrl) }, enabled = firmware.releaseUrl?.startsWith("https://") == true) { Text("Open release") }
                TextButton(onClick = onDismiss) { Text("Close") }
            }
        }
    )
}

@Composable
private fun DeviceScreen(
    devices: List<MidiDeviceInfo>,
    usbDevice: UsbDevice?,
    status: String,
    connectedId: Int?,
    identity: String?,
    checkingDownloadMode: Boolean,
    manualFlashWorkflow: Boolean,
    flashDeviceAvailable: Boolean,
    firmwareFiles: List<File>,
    flashRunning: Boolean,
    flashMessage: String?,
    flashMapSnapshot: FlashMapSnapshot?,
    usbPermissionPending: Boolean,
    onScan: () -> Unit,
    onConnect: (MidiDeviceInfo) -> Unit,
    onDisconnect: () -> Unit,
    onDisconnectFlash: () -> Unit,
    onRequestDownloadMode: () -> Unit,
    restartAvailable: Boolean,
    onRestartDevice: () -> Unit,
    onFlashFirmware: (File) -> Unit,
    onInstallBootloader: () -> Unit
) {
    val identifiedFm1 = identity?.startsWith("FM-1", true) == true ||
        identity?.startsWith("MiniFM", true) == true
    val midiCandidateAvailable = devices.isNotEmpty()
    val deviceFound = flashDeviceAvailable || identifiedFm1
    val readyToFlash = (if (manualFlashWorkflow) flashDeviceAvailable else deviceFound || midiCandidateAvailable) &&
        !flashRunning && !usbPermissionPending

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        item { ScreenHeader("Device", "FM-1 USB") }
        item {
            Card(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp).animateContentSize(tween(220)),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(9.dp).clip(CircleShape).background(
                                if (deviceFound) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.outline
                            )
                        )
                        Text(
                            when {
                                flashDeviceAvailable -> "Download mode detected"
                                identifiedFm1 -> "FM-1 detected"
                                midiCandidateAvailable -> "MIDI device available · identify to continue"
                                else -> "No device detected"
                            },
                            Modifier.padding(start = 8.dp),
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = onScan, enabled = !flashRunning && !usbPermissionPending) {
                            Text("Rescan")
                        }
                    }
                    val statusNeedsAttention = status.contains("failed", true) ||
                        status.contains("could not", true) ||
                        status.contains("no identity", true) ||
                        status.contains("no download-mode", true) ||
                        status.contains("not open", true)
                    if (status.isNotBlank() && !flashDeviceAvailable && statusNeedsAttention) {
                        Text(status, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                    if (usbPermissionPending) {
                        Text("Waiting for Android USB permission…", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                    if (usbDevice != null) {
                        Text(
                            "USB " + usbDevice.vendorId.toString(16).uppercase().padStart(4, '0') +
                                ":" + usbDevice.productId.toString(16).uppercase().padStart(4, '0') +
                                " · " + usbDevice.deviceName,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }
        if (manualFlashWorkflow) {
            item {
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(
                        Modifier.fillMaxWidth().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("Manual connection", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        if (devices.isEmpty() && !flashDeviceAvailable) {
                            Text("No MIDI devices detected. Connect the FM-1 with a USB data cable.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall)
                        } else {
                            devices.forEach { device ->
                                val deviceName = device.properties.getString(MidiDeviceInfo.PROPERTY_NAME)
                                    .orEmpty().ifBlank { "MIDI device ${device.id}" }
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(deviceName, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                    TextButton(
                                        onClick = { onConnect(device) },
                                        enabled = connectedId != device.id && !checkingDownloadMode
                                    ) { Text(if (connectedId == device.id) "Connected" else "Connect") }
                                }
                            }
                        }
                        if (connectedId != null) {
                            Text(identity ?: status, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = onDisconnect, enabled = !flashRunning && !checkingDownloadMode) {
                                    Text("Disconnect")
                                }
                                Button(
                                    onClick = onRequestDownloadMode,
                                    enabled = identity?.let {
                                        it.startsWith("FM-1", true) || it.startsWith("MiniFM", true)
                                    } == true && !checkingDownloadMode && !flashRunning
                                ) {
                                    Text(if (checkingDownloadMode) "Entering…" else "Download mode")
                                }
                            }
                        }
                        if (flashDeviceAvailable) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Download-mode USB device connected", Modifier.weight(1f),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = onDisconnectFlash, enabled = !flashRunning && !usbPermissionPending) {
                                    Text("Disconnect")
                                }
                            }
                        }
                    }
                }
            }
        }
        if (restartAvailable && flashDeviceAvailable) {
            item {
                var confirmReset by remember { mutableStateOf(false) }
                OutlinedButton(
                    onClick = { confirmReset = true },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    enabled = !flashRunning && !usbPermissionPending
                ) { Text("Reset device") }
                if (confirmReset) {
                    AlertDialog(
                        onDismissRequest = { confirmReset = false },
                        title = { Text("Reset FM-1?") },
                        text = { Text("The FM-1 will leave download mode and restart the currently installed firmware. No firmware will be flashed.") },
                        confirmButton = {
                            Button(onClick = { confirmReset = false; onRestartDevice() }) { Text("Reset device") }
                        },
                        dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } }
                    )
                }
            }
        }
        if (flashMapSnapshot != null) {
            item { FlashMapPanel(flashMapSnapshot) }
        }
        val bootloaderInfo = flashMapSnapshot?.bootloaderInfo
        if (flashDeviceAvailable && bootloaderInfo?.canInstall == true) {
            item {
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Bootloader", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(bootloaderInfo.displayName, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall)
                        Text("Install the FM-1-specific m-bootloader 3.1. A verified full-flash backup is saved first; only changed 4 KiB sectors in the first 16 KiB are written.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        Button(onClick = onInstallBootloader, enabled = !flashRunning && !usbPermissionPending,
                            modifier = Modifier.fillMaxWidth()) {
                            Text(bootloaderInfo.actionLabel ?: "Install m-bootloader 3.1")
                        }
                    }
                }
            }
        }
        if (flashMessage != null && !usbPermissionPending && (!flashRunning || flashMapSnapshot == null)) {
            item {
                Text(
                    flashMessage,
                    Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp),
                    color = if (flashRunning) MaterialTheme.colorScheme.onSurfaceVariant
                    else if (flashMessage.startsWith("Firmware flash stopped")) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
        item {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Firmware", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                Text("${firmwareFiles.size}", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
            }
        }
        if (firmwareFiles.isEmpty()) {
            item {
                Text(
                    "No firmware packages. Download or import one in Library.",
                    Modifier.fillMaxWidth().padding(24.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        } else {
            items(firmwareFiles, key = { "firmware-${it.name}" }) { file ->
                Card(
                    Modifier.padding(horizontal = 12.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(file.nameWithoutExtension, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            Text(formatBytes(file.length()), color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.labelSmall)
                        }
                        Button(
                            onClick = { onFlashFirmware(file) },
                            enabled = readyToFlash,
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp)
                        ) {
                            Text(
                                if (flashRunning) "Flashing…"
                                else if (usbPermissionPending) "Waiting…"
                                else if (!manualFlashWorkflow && !identifiedFm1 && !flashDeviceAvailable && midiCandidateAvailable) "Identify & flash"
                                else "Flash"
                            )
                        }
                    }
                }
            }
        }
    }
}

private enum class SettingsPage(val title: String, val summary: String, val icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Flashing("Flashing", "USB detection and flashing workflow", Icons.Filled.Usb),
    Catalogue("Firmware catalogue", "Catalogue refresh and offline data", Icons.Filled.Explore),
    Application("Application", "App updates and version information", Icons.Filled.Settings),
    About("About", "Project information and licences", Icons.Filled.Settings)
}

@Composable
private fun SettingsScreen(
    autoDetectUsb: Boolean,
    onAutoDetectUsbChange: (Boolean) -> Unit,
    manualFlashWorkflow: Boolean,
    onManualFlashWorkflowChange: (Boolean) -> Unit,
    lastUpdated: Long,
    loading: Boolean,
    message: String?,
    appVersionName: String,
    appUpdate: AppUpdate?,
    appUpdateBusy: Boolean,
    appUpdateMessage: String?,
    onForceRefresh: () -> Unit,
    onCheckForAppUpdates: () -> Unit,
    onInstallAppUpdate: () -> Unit,
    onOpenHub: () -> Unit,
    onOpenUrl: (String) -> Unit
) {
    var selectedPage by remember { mutableStateOf<SettingsPage?>(null) }
    androidx.compose.foundation.layout.BoxWithConstraints(
        Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        val availableWidth = maxWidth
        val expanded = availableWidth >= 720.dp
        val detail = if (expanded) selectedPage ?: SettingsPage.Flashing else selectedPage
        val showBack = !expanded && detail != null
        val goBack = { selectedPage = null }
        BackHandler(enabled = showBack, onBack = goBack)
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (showBack) {
                    TextButton(onClick = goBack) { Text("‹ Settings") }
                }
                Text(
                    if (showBack) detail!!.title else "Settings",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (expanded) {
                    SettingsCategories(
                        selected = detail ?: SettingsPage.Flashing,
                        onSelect = { selectedPage = it },
                        modifier = Modifier.width((availableWidth * .34f).coerceAtMost(320.dp))
                    )
                }
                androidx.compose.foundation.layout.Box(
                    Modifier.weight(1f).fillMaxWidth()
                ) {
                    Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        if (detail == null) {
                            SettingsGroup {
                                SettingsPage.entries.forEach { page ->
                                    SettingsActionRow(
                                        title = page.title,
                                        summary = page.summary,
                                        icon = page.icon,
                                        onClick = { selectedPage = page }
                                    )
                                }
                            }
                        } else {
                            when (detail) {
                                SettingsPage.Flashing -> SettingsGroup(detail.title) {
                                    SettingsSwitchRow(
                                        title = "Auto-detect FM-1 via USB",
                                        checked = autoDetectUsb,
                                        onCheckedChange = onAutoDetectUsbChange,
                                        summary = "Switch to Device and read the flash sector map when an FM-1 is connected. No firmware is written."
                                    )
                                    SettingsSwitchRow(
                                        title = "One-tap flashing",
                                        checked = !manualFlashWorkflow,
                                        onCheckedChange = { enabled -> onManualFlashWorkflowChange(!enabled) },
                                        summary = "Identify the FM-1, enter download mode, flash the selected firmware and restart automatically. Turn this off to use the manual Connect and Download mode steps."
                                    )
                                }
                                SettingsPage.Catalogue -> SettingsGroup(detail.title) {
                                    val updatedText = if (lastUpdated == 0L) {
                                        "Catalogue has not been downloaded yet."
                                    } else {
                                        "Last successful update: ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(lastUpdated))}"
                                    }
                                    SettingsRow(
                                        title = "Catalogue status",
                                        summary = updatedText + " The cached catalogue remains available offline and is refreshed automatically on app launch when it is at least 24 hours old."
                                    )
                                    SettingsRow(
                                        title = "Update firmware catalogue",
                                        summary = "Download the latest firmware catalogue now. This does not update firmware packages already stored in your library.",
                                        trailing = {
                                            TextButton(onClick = onForceRefresh, enabled = !loading) {
                                                Text(if (loading) "Updating…" else "Update now")
                                            }
                                        }
                                    )
                                    if (loading) LinearLoading()
                                    message?.let {
                                        Text(
                                            it,
                                            Modifier.padding(horizontal = 16.dp),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                }
                                SettingsPage.Application -> SettingsGroup(detail.title) {
                                    SettingsRow(
                                        title = "Installed version",
                                        summary = appVersionName
                                    )
                                    SettingsRow(
                                        title = "Check for app updates",
                                        summary = "Check GitHub for a newer FM-1 Flasher release.",
                                        trailing = {
                                            TextButton(onClick = onCheckForAppUpdates, enabled = !appUpdateBusy) {
                                                Text(
                                                    if (!appUpdateBusy) "Check"
                                                    else if (appUpdateMessage?.startsWith("Downloading") == true) "Downloading…"
                                                    else "Checking…"
                                                )
                                            }
                                        }
                                    )
                                    if (appUpdate != null) {
                                        SettingsRow(
                                            title = "Update available · ${appUpdate.versionName}",
                                            summary = "Download and install this version over the currently installed app.",
                                            trailing = {
                                                Button(onClick = onInstallAppUpdate, enabled = !appUpdateBusy) {
                                                    Text("Update")
                                                }
                                            }
                                        )
                                    }
                                    if (appUpdateBusy) LinearLoading()
                                    appUpdateMessage?.let {
                                        Text(
                                            it,
                                            Modifier.padding(horizontal = 16.dp),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                }
                                SettingsPage.About -> {
                                    SettingsGroup("FM-1 Flasher") {
                                        Text(
                                            "An Android firmware utility for the M-VAVE FM-1. Browse firmware packages, manage a local firmware library, create verified recovery backups and install firmware with sector-level verification.",
                                            Modifier.padding(horizontal = 16.dp),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    SettingsGroup("Project") {
                                        SettingsRow(
                                            title = "Open-source Android companion for the M-VAVE FM-1.",
                                            summary = "Source code, issue tracking and releases."
                                        )
                                        SettingsActionRow(
                                            title = "Source code · GitHub",
                                            summary = "Open the FM-1 Flasher repository.",
                                            onClick = { onOpenUrl("https://github.com/mightycoco/fm1-flasher-android") }
                                        )
                                    }
                                    SettingsGroup("Firmware catalogue") {
                                        Text(
                                            "Catalogue data is provided by The Firmware Hub under CC BY 4.0. Firmware artwork, descriptions and packages remain the property of their respective makers.",
                                            Modifier.padding(horizontal = 16.dp),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        SettingsActionRow(
                                            title = "The Firmware Hub",
                                            summary = "Open the firmware catalogue website.",
                                            onClick = onOpenHub
                                        )
                                    }
                                    SettingsGroup("Third-party software") {
                                        Text(
                                            "The package parser and flash protocol are adapted from M-Flasher. Bundled RAM-loader images are attributed to M-Bootloader. Both upstream projects are MIT-licensed.",
                                            Modifier.padding(horizontal = 16.dp),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        SettingsActionRow(
                                            title = "Third-party notices and licences",
                                            summary = "View attributions and licence texts.",
                                            onClick = {
                                                onOpenUrl("https://github.com/mightycoco/fm1-flasher-android/blob/main/THIRD_PARTY_NOTICES.md")
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsCategories(
    selected: SettingsPage,
    onSelect: (SettingsPage) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier.verticalScroll(rememberScrollState())) {
        SettingsGroup {
            SettingsPage.entries.forEach { page ->
                val active = selected == page
                androidx.compose.material3.ListItem(
                    modifier = Modifier
                        .clip(MaterialTheme.shapes.extraSmall)
                        .background(
                            if (active) MaterialTheme.colorScheme.secondaryContainer
                            else MaterialTheme.colorScheme.surfaceVariant
                        )
                        .clickable { onSelect(page) },
                    headlineContent = { Text(page.title) },
                    supportingContent = { Text(page.summary) },
                    leadingContent = { Icon(page.icon, contentDescription = null) },
                    trailingContent = if (active) {
                        { Icon(Icons.Filled.Settings, contentDescription = null) }
                    } else null,
                    colors = androidx.compose.material3.ListItemDefaults.colors(
                        containerColor = androidx.compose.ui.graphics.Color.Transparent,
                        headlineColor = if (active) MaterialTheme.colorScheme.onSecondaryContainer
                            else MaterialTheme.colorScheme.onSurface,
                        supportingColor = if (active) MaterialTheme.colorScheme.onSecondaryContainer
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        leadingIconColor = if (active) MaterialTheme.colorScheme.onSecondaryContainer
                            else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                )
            }
        }
    }
}

@Composable
private fun SettingsGroup(
    title: String? = null,
    content: @Composable () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (title != null) {
            Text(
                title,
                Modifier.padding(start = 16.dp),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            content()
        }
    }
}

@Composable
private fun SettingsRow(
    title: String,
    summary: String? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    androidx.compose.material3.ListItem(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        headlineContent = { Text(title) },
        supportingContent = summary?.let { { Text(it) } },
        trailingContent = trailing,
        colors = androidx.compose.material3.ListItemDefaults.colors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            supportingColor = MaterialTheme.colorScheme.onSurfaceVariant
        )
    )
}

@Composable
private fun SettingsActionRow(
    title: String,
    summary: String? = null,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    onClick: () -> Unit
) {
    androidx.compose.material3.ListItem(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick),
        headlineContent = { Text(title) },
        supportingContent = summary?.let { { Text(it) } },
        leadingContent = icon?.let { { Icon(it, contentDescription = null) } },
        trailingContent = { Text("›", style = MaterialTheme.typography.titleLarge) },
        colors = androidx.compose.material3.ListItemDefaults.colors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            supportingColor = MaterialTheme.colorScheme.onSurfaceVariant
        )
    )
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    summary: String
) {
    androidx.compose.material3.ListItem(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable { onCheckedChange(!checked) },
        headlineContent = { Text(title) },
        supportingContent = { Text(summary) },
        trailingContent = { Switch(checked = checked, onCheckedChange = onCheckedChange) },
        colors = androidx.compose.material3.ListItemDefaults.colors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            supportingColor = MaterialTheme.colorScheme.onSurfaceVariant
        )
    )
}

@Composable
private fun SettingsInfoCard(
    title: String,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit
) {
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).animateContentSize(tween(220)),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(20.dp)
    ) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                content()
            }
        )
    }
}
