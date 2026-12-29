package com.openaudiohub.app.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.openaudiohub.app.apple.AirPodsLiveState
import com.openaudiohub.app.apple.AirPodsZeroRootManager
import com.openaudiohub.app.apple.ApexBluetoothProbe
import com.openaudiohub.app.apple.AppleHidController
import com.openaudiohub.app.apple.AppleZeroRootUiState
import com.openaudiohub.app.apple.AuracastBroadcastEntry
import com.openaudiohub.app.apple.ContinuitySighting
import com.openaudiohub.app.apple.LocalAirDropServer
import com.openaudiohub.app.apple.NfcTapDropBus
import com.openaudiohub.app.apple.TrackedBleDevice
import com.openaudiohub.app.apple.TrackerAndAuracastRadar
import com.openaudiohub.app.audio.AudioDspEngine
import com.openaudiohub.app.bluetooth.BluetoothAudioManager
import com.openaudiohub.app.bluetooth.BluetoothTransport
import com.openaudiohub.app.bluetooth.PcapNgExporter
import com.openaudiohub.app.data.AncMode
import com.openaudiohub.app.data.BatteryTelemetry
import com.openaudiohub.app.data.ConnectedAudioDevice
import com.openaudiohub.app.data.DatabaseRepository
import com.openaudiohub.app.data.DevicePreferencesStore
import com.openaudiohub.app.data.GattServiceSnapshot
import com.openaudiohub.app.data.HeadphoneDatabase
import com.openaudiohub.app.data.HeadphoneModel
import com.openaudiohub.app.data.PacketLogEntry
import com.openaudiohub.app.data.SavedEqProfile
import com.openaudiohub.app.drivers.CommandMaturity
import com.openaudiohub.app.drivers.DecodedRxEvent
import com.openaudiohub.app.drivers.DriverRegistry
import com.openaudiohub.app.drivers.NativeProtocolBridge
import com.openaudiohub.app.service.OpenAudioHubService
import com.openaudiohub.app.service.QuickTileStateBus
import com.openaudiohub.app.watch.AppleWatchBleScanner
import com.openaudiohub.app.watch.AppleWatchRootHalBridge
import com.openaudiohub.app.watch.AppleWatchUiState
import com.openaudiohub.app.watch.DiscoveredAppleWatch
import com.openaudiohub.app.watch.OpticalCloudAnalyzer
import com.openaudiohub.app.watch.TcpHciBridgeTransport
import com.openaudiohub.app.watch.UsbOtgHciTransport
import com.openaudiohub.app.watch.WatchLinkStage
import com.openaudiohub.app.watch.WatchPairingMode
import com.openaudiohub.app.watch.WatchTransportMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

data class MainUiState(
    val isLoading: Boolean = true,
    val database: HeadphoneDatabase? = null,
    val rustNativeLoaded: Boolean = NativeProtocolBridge.isNativeLoaded,
    val searchQuery: String = "",
    val selectedBrand: String? = null,
    val selectedFormFactor: String = "ALL",
    val selectedFilter: String = "ALL",
    val connectedDevices: List<ConnectedAudioDevice> = emptyList(),
    val activeDevice: ConnectedAudioDevice? = null,
    val transportState: String = "IDLE",
    val currentAncMode: AncMode = AncMode.ANC_ON,
    val ambientLevel: Int = 16,
    val eqBandsDb: List<Float> = List(10) { 0f },
    val eqPresetLabel: String = "Flat",
    val dspEnabled: Boolean = true,
    val dspGlobalSession0: Boolean = true,
    val dspSessionLabel: String = "Global Mix (Session 0)",
    val allowExperimentalTx: Boolean = false,
    val selectedModelDetail: HeadphoneModel? = null,
    val compareModelA: HeadphoneModel? = null,
    val compareModelB: HeadphoneModel? = null,
    val showCompareScreen: Boolean = false,
    val showRebindPicker: Boolean = false,
    val gattServices: List<GattServiceSnapshot> = emptyList(),
    val packetLogs: List<PacketLogEntry> = emptyList(),
    val lastExportMessage: String? = null,
    val appleWatch: AppleWatchUiState = AppleWatchUiState(),
    val appleZeroRoot: AppleZeroRootUiState = AppleZeroRootUiState()
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = DatabaseRepository(application)
    private val prefs = DevicePreferencesStore(application)
    val btManager = BluetoothAudioManager(application, repository, prefs)
    val transport = BluetoothTransport(application)
    val dspEngine = AudioDspEngine(application)
    private val watchBleScanner = AppleWatchBleScanner(application)
    private val watchHalBridge = AppleWatchRootHalBridge(application)
    val usbOtgHci = UsbOtgHciTransport(application)
    val tcpHciBridge = TcpHciBridgeTransport()
    val opticalAnalyzer = OpticalCloudAnalyzer(application)

    // Zero-Root, Zero-ADB, Zero-Cable, Zero-Apple-App Ecosystem Managers
    private val airPodsManager = AirPodsZeroRootManager(application)
    private val appleHid = AppleHidController(application)
    private val localDropServer = LocalAirDropServer(application)
    private val trackerRadar = TrackerAndAuracastRadar(application)

    private val _uiState = MutableStateFlow(
        MainUiState(
            dspGlobalSession0 = prefs.isGlobalSession0Mode(),
            allowExperimentalTx = prefs.isExperimentalTxEnabled(),
            dspSessionLabel = dspEngine.activeSessionSummary(),
            appleWatch = AppleWatchUiState(
                diagnostics = watchHalBridge.probeEnvironment(),
                hasSavedPairingRecord = watchHalBridge.loadPairingRecord() != null
            ),
            appleZeroRoot = AppleZeroRootUiState(
                apexVerdict = ApexBluetoothProbe.probe(application)
            )
        )
    )
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    init {
        dspEngine.setSessionMode(prefs.isGlobalSession0Mode())

        transport.setListeners(
            onRx = { family, hex, decoded -> handleIncomingRx(family, hex, decoded) },
            onStatus = { level, msg -> appendLog(level, "TRANSPORT", msg, "") }
        )

        QuickTileStateBus.onAncModeRequested = { mode -> setAncMode(mode) }

        appleHid.setListeners(
            onState = { registered, hostName, hostMac, status ->
                _uiState.update { st ->
                    st.copy(
                        appleZeroRoot = st.appleZeroRoot.copy(
                            hidRegistered = registered,
                            hidConnectedHostName = hostName,
                            hidConnectedHostMac = hostMac,
                            hidStatus = status,
                            hidBondedHosts = appleHid.listBondedHosts()
                        )
                    )
                }
            },
            onPacketLog = { d, p, s, h -> appendLog(d, p, s, h) }
        )
        localDropServer.setListeners(
            onFiles = { files ->
                _uiState.update { st -> st.copy(appleZeroRoot = st.appleZeroRoot.copy(dropFiles = files)) }
            },
            onClip = { clip ->
                _uiState.update { st -> st.copy(appleZeroRoot = st.appleZeroRoot.copy(dropSharedClipboard = clip)) }
            },
            onPacketLog = { d, p, s, h -> appendLog(d, p, s, h) }
        )
        NfcTapDropBus.onTapRead = { count ->
            _uiState.update { st -> st.copy(appleZeroRoot = st.appleZeroRoot.copy(dropNfcTapCount = count)) }
            appendLog("INFO", "NFC_HCE", "Served NFC Type 4 NDEF tap #$count to iPhone/reader", "D2 76 00 00 85 01 01")
        }

        btManager.registerHardwareListeners {
            refreshHardwareDevices()
        }

        viewModelScope.launch {
            transport.gattServices.collect { svcs ->
                _uiState.update { it.copy(gattServices = svcs) }
            }
        }
        viewModelScope.launch {
            transport.connectionState.collect { st ->
                _uiState.update { it.copy(transportState = st) }
            }
        }

        viewModelScope.launch {
            val db = repository.loadDatabase()
            runCatching { repository.loadAutoEq() }
            _uiState.update {
                it.copy(
                    isLoading = false,
                    database = db,
                    rustNativeLoaded = NativeProtocolBridge.isNativeLoaded
                )
            }
            appendLog(
                "INFO",
                "CORE",
                "Loaded ${db.brandCount} brands / ${db.modelCount} models (schema v${db.schemaVersion}) • Rust JNI=${NativeProtocolBridge.isNativeLoaded}",
                ""
            )
            refreshHardwareDevices()
        }
    }

    fun refreshHardwareDevices() {
        val db = _uiState.value.database ?: return
        btManager.scanAllAudioDevices(db) { devices ->
            val current = _uiState.value.activeDevice
            val nextActive = devices.firstOrNull { current != null && it.macAddress == current.macAddress }
                ?: devices.firstOrNull()
                ?: current
            _uiState.update {
                it.copy(
                    connectedDevices = devices,
                    activeDevice = nextActive
                )
            }
            appendLog("INFO", "SCAN", "Detected ${devices.size} Bluetooth / USB-C audio device(s)", "")
            if (nextActive != null && !nextActive.isSimulated) {
                onDeviceActivated(nextActive)
            }
        }
    }

    fun selectConnectedDevice(device: ConnectedAudioDevice) {
        _uiState.update { it.copy(activeDevice = device) }
        onDeviceActivated(device)
    }

    private fun onDeviceActivated(device: ConnectedAudioDevice) {
        // Auto-apply saved per-device 10-band EQ profile (or flat if none saved yet)
        val savedEq = prefs.loadEqProfile(device.macAddress)
        if (savedEq != null) {
            _uiState.update { it.copy(eqBandsDb = savedEq.bandsDb, eqPresetLabel = savedEq.presetName) }
            dspEngine.apply10BandEq(savedEq.bandsDb, savedEq.preampDb)
            appendLog("INFO", "DSP", "Auto-applied saved EQ '${savedEq.presetName}' for ${device.btName}", "")
        }

        syncForegroundService(device, _uiState.value.currentAncMode)

        if (device.isSimulated) return

        // If USB-C gaming dongle, query HID battery safely
        if (device.usbVendorId != null && device.usbProductId != null) {
            viewModelScope.launch {
                val batt = btManager.usbManager.queryUsbHidBattery(
                    device.usbVendorId,
                    device.usbProductId
                ) { dir, summary, hex -> appendLog(dir, "USB_HID", summary, hex) }
                if (batt != null) {
                    updateActiveBattery(batt)
                }
            }
            return
        }

        // Send initial vendor handshake + battery query over live RFCOMM/GATT
        val family = device.matchedModel?.protocolFamily ?: "STANDARD_BLE_HFP"
        val driver = DriverRegistry.resolve(family)
        val dualBud = device.matchedModel?.formFactor?.lowercase()?.let {
            it.contains("tws") || it.contains("earbud")
        } ?: true

        viewModelScope.launch {
            driver.buildInitHandshake()?.let { hs ->
                appendLog("TX", hs.protocolName, hs.description, hs.payloadHex)
                transport.sendCommand(btManager.adapter, device.macAddress, family, hs)
            }
            val battCmd = driver.buildBatteryQuery(dualBud)
            if (battCmd.supported) {
                appendLog("TX", battCmd.protocolName, battCmd.description, battCmd.payloadHex)
                transport.sendCommand(btManager.adapter, device.macAddress, family, battCmd)
            }
        }
    }

    fun simulateConnectModel(model: HeadphoneModel) {
        val isTws = model.formFactor.lowercase().let { it.contains("tws") || it.contains("true wireless") }
        val simBattery = when {
            !model.isWireless -> BatteryTelemetry()
            isTws -> BatteryTelemetry(left = 88, right = 84, case = 72, charging = false)
            else -> BatteryTelemetry(single = 86, charging = false)
        }
        val sim = ConnectedAudioDevice(
            macAddress = "SIM:${model.id}",
            btName = "${model.brand} ${model.modelName}",
            batteryPercent = simBattery.primaryPercent(),
            activeCodec = model.codecs.firstOrNull()
                ?: if (model.hasUsbDongle) "2.4 GHz Lossless"
                else if (model.isWireless) "AAC" else "Direct Analog Wired",
            sampleRateLabel = if (model.isWireless) "96 kHz / 24-bit" else "Passive Analog",
            matchedModel = model,
            isSimulated = true,
            battery = simBattery,
            transportType = if (model.hasUsbDongle) "PREVIEW_USB_HID" else "PREVIEW"
        )
        val driver = DriverRegistry.resolve(model.protocolFamily)
        driver.buildInitHandshake()?.let { hs ->
            appendLog("TX", hs.protocolName, "Preview Handshake: ${hs.description}", hs.payloadHex)
        }
        val batt = driver.buildBatteryQuery(isTws)
        _uiState.update { it.copy(activeDevice = sim) }
        appendLog("TX", batt.protocolName, "Preview ${model.brand} ${model.modelName} | ${batt.description}", batt.payloadHex)

        // Load saved EQ or default flat
        val saved = prefs.loadEqProfile(sim.macAddress)
        if (saved != null) {
            _uiState.update { it.copy(eqBandsDb = saved.bandsDb, eqPresetLabel = saved.presetName) }
            dspEngine.apply10BandEq(saved.bandsDb, saved.preampDb)
        }
        syncForegroundService(sim, _uiState.value.currentAncMode)
    }

    fun setAncMode(mode: AncMode, ambientLevel: Int = _uiState.value.ambientLevel) {
        val active = _uiState.value.activeDevice
        val family = active?.matchedModel?.protocolFamily ?: "STANDARD_BLE_HFP"
        val driver = DriverRegistry.resolve(family)
        val cmd = driver.buildAncCommand(mode, ambientLevel)

        _uiState.update { it.copy(currentAncMode = mode, ambientLevel = ambientLevel) }
        active?.let { syncForegroundService(it, mode) }

        if (cmd.maturity == CommandMaturity.EXPERIMENTAL && !_uiState.value.allowExperimentalTx && active?.isSimulated == false) {
            appendLog(
                "WARN",
                cmd.protocolName,
                "Dry-run only (EXPERIMENTAL protocol). Enable 'Live Experimental TX' in Packet Lab to transmit.",
                cmd.payloadHex
            )
            return
        }

        appendLog("TX", cmd.protocolName, cmd.description, cmd.payloadHex)
        if (active != null && !active.isSimulated && cmd.supported) {
            viewModelScope.launch {
                val ok = transport.sendCommand(btManager.adapter, active.macAddress, family, cmd)
                if (!ok) {
                    appendLog("WARN", cmd.protocolName, "Live TX not sent (check connection/permissions)", "")
                }
            }
        }
    }

    fun setAmbientLevel(level: Int) {
        val clamped = level.coerceIn(0, 20)
        _uiState.update { it.copy(ambientLevel = clamped) }
        if (_uiState.value.currentAncMode == AncMode.TRANSPARENCY) {
            setAncMode(AncMode.TRANSPARENCY, clamped)
        }
    }

    fun updateEqBand(index: Int, valueDb: Float) {
        val updated = _uiState.value.eqBandsDb.toMutableList()
        if (index in updated.indices) {
            updated[index] = valueDb.coerceIn(-12f, 12f)
            _uiState.update { it.copy(eqBandsDb = updated, eqPresetLabel = "Custom") }
            dspEngine.apply10BandEq(updated)
            _uiState.value.activeDevice?.let { dev ->
                prefs.saveEqProfile(dev.macAddress, SavedEqProfile(updated, -2.0f, "Custom"))
            }
        }
    }

    fun applyEqPreset(presetIndex: Int, name: String, curve10: List<Float>, preampDb: Float? = null) {
        val active = _uiState.value.activeDevice
        val family = active?.matchedModel?.protocolFamily ?: "STANDARD_BLE_HFP"
        val driver = DriverRegistry.resolve(family)
        val cmd = driver.buildEqPresetCommand(presetIndex)

        _uiState.update { it.copy(eqBandsDb = curve10, eqPresetLabel = name) }
        dspEngine.apply10BandEq(curve10, preampDb)
        active?.let {
            prefs.saveEqProfile(it.macAddress, SavedEqProfile(curve10, preampDb ?: -2.0f, name))
        }
        appendLog("TX", cmd.protocolName, "$name -> ${cmd.description}", cmd.payloadHex)

        if (active != null && !active.isSimulated && cmd.transport != "SYSTEM_AUDIOFX" && cmd.supported) {
            if (cmd.maturity != CommandMaturity.EXPERIMENTAL || _uiState.value.allowExperimentalTx) {
                viewModelScope.launch {
                    transport.sendCommand(btManager.adapter, active.macAddress, family, cmd)
                }
            }
        }
    }

    fun applyAutoEqTarget(target: String) {
        val model = _uiState.value.activeDevice?.matchedModel ?: return
        val (curve, preamp) = repository.resolveAutoEqCurve(model, target)
        val label = if (target == "IEF") "AutoEQ IEF Neutral" else "AutoEQ Harman 2019"
        applyEqPreset(0, label, curve, preamp)
    }

    fun setDspEnabled(enabled: Boolean) {
        dspEngine.setEnabled(enabled)
        _uiState.update { it.copy(dspEnabled = enabled) }
    }

    fun setDspGlobalSession0(global0: Boolean) {
        prefs.setGlobalSession0Mode(global0)
        dspEngine.setSessionMode(global0)
        _uiState.update {
            it.copy(
                dspGlobalSession0 = global0,
                dspSessionLabel = dspEngine.activeSessionSummary()
            )
        }
    }

    fun setExperimentalTxEnabled(enabled: Boolean) {
        prefs.setExperimentalTxEnabled(enabled)
        _uiState.update { it.copy(allowExperimentalTx = enabled) }
        appendLog("INFO", "PACKET_LAB", "Experimental live TX set to $enabled", "")
    }

    // Manual MAC / VID:PID -> Model ID override binding
    fun openRebindPicker(show: Boolean) = _uiState.update { it.copy(showRebindPicker = show) }

    fun bindActiveDeviceToModel(model: HeadphoneModel) {
        val active = _uiState.value.activeDevice ?: return
        prefs.bindDeviceToModel(active.macAddress, model.id)
        val updated = active.copy(matchedModel = model, isManualOverride = true)
        _uiState.update { it.copy(activeDevice = updated, showRebindPicker = false) }
        appendLog("INFO", "BIND", "Pinned ${active.macAddress} -> ${model.brand} ${model.modelName} (${model.id})", "")
    }

    fun clearActiveDeviceBinding() {
        val active = _uiState.value.activeDevice ?: return
        prefs.clearDeviceBinding(active.macAddress)
        _uiState.update { it.copy(showRebindPicker = false) }
        refreshHardwareDevices()
    }

    // Packet Lab actions
    fun validateRawHexWithRust(protocolFamily: String, hexPayload: String) {
        val clean = hexPayload.trim().split(Regex("""\s+""")).filter { it.length == 2 }
        if (clean.isEmpty()) {
            appendLog("WARN", "PACKET_LAB", "Enter space-separated hex bytes (e.g. AA 11 01 01)", "")
            return
        }
        val bytes = ByteArray(clean.size) { clean[it].toIntOrNull(16)?.toByte() ?: 0 }
        val decoded = NativeProtocolBridge.decodeRxFrame(protocolFamily, bytes)
        appendLog("INFO", "RUST_DECODE", "[$protocolFamily] -> $decoded", hexPayload.uppercase())
    }

    fun sendRawPacketLabHex(transportType: String, protocolFamily: String, hexPayload: String) {
        val active = _uiState.value.activeDevice
        val driver = DriverRegistry.resolve(protocolFamily)
        val uuid = driver.serviceUuid ?: UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        appendLog("TX", "LAB/$transportType", "Raw inject ($protocolFamily)", hexPayload.uppercase())

        if (active == null || active.isSimulated) {
            appendLog("INFO", "PACKET_LAB", "Dry-run logged (connect physical headset for live radio TX)", "")
            return
        }
        viewModelScope.launch {
            val ok = transport.sendRawHex(
                btManager.adapter,
                active.macAddress,
                transportType,
                uuid,
                null,
                hexPayload,
                protocolFamily
            )
            appendLog(if (ok) "INFO" else "WARN", "PACKET_LAB", if (ok) "Raw TX queued" else "Raw TX failed", "")
        }
    }

    fun discoverGattServicesForActive() {
        val active = _uiState.value.activeDevice
        if (active == null || active.isSimulated) {
            appendLog("WARN", "GATT_WALKER", "Connect a physical Bluetooth headset to inspect live GATT services", "")
            return
        }
        viewModelScope.launch {
            val ok = transport.inspectGattServices(btManager.adapter, active.macAddress)
            appendLog("INFO", "GATT_WALKER", if (ok) "Discovered GATT table for ${active.btName}" else "GATT discovery failed", "")
        }
    }

    fun readGattCharacteristic(serviceUuid: String, charUuid: String) {
        runCatching {
            transport.requestGattRead(UUID.fromString(serviceUuid), UUID.fromString(charUuid))
            appendLog("TX", "GATT_READ", "Read $charUuid", "")
        }
    }

    fun notifyGattCharacteristic(serviceUuid: String, charUuid: String) {
        runCatching {
            transport.requestGattNotify(UUID.fromString(serviceUuid), UUID.fromString(charUuid))
            appendLog("TX", "GATT_CCCD", "Enable Notify (0x2902) on $charUuid", "01 00")
        }
    }

    fun exportPcapNgIntent(): Intent? {
        val logs = _uiState.value.packetLogs
        val bytes = PcapNgExporter.exportToBytes(logs)
        return try {
            val ctx = getApplication<Application>()
            val dir = File(ctx.cacheDir, "pcapng").apply { mkdirs() }
            val file = File(dir, "openaudiohub_capture_${System.currentTimeMillis()}.pcapng")
            file.writeBytes(bytes)
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
            _uiState.update { it.copy(lastExportMessage = "Exported ${file.name} (${bytes.size} bytes)") }
            appendLog("INFO", "PCAPNG", "Exported ${bytes.size} bytes to ${file.name}", "")
            Intent(Intent.ACTION_SEND).apply {
                type = "application/octet-stream"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } catch (e: Exception) {
            _uiState.update { it.copy(lastExportMessage = "Export failed: ${e.message}") }
            null
        }
    }

    // Explorer filters & side-by-side comparison
    fun setSearchQuery(q: String) = _uiState.update { it.copy(searchQuery = q) }
    fun setSelectedBrand(brand: String?) = _uiState.update { it.copy(selectedBrand = brand) }
    fun setSelectedFormFactor(ff: String) = _uiState.update { it.copy(selectedFormFactor = ff) }
    fun setSelectedFilter(filter: String) = _uiState.update { it.copy(selectedFilter = filter) }
    fun openModelDetail(model: HeadphoneModel?) = _uiState.update { it.copy(selectedModelDetail = model) }

    fun toggleCompareModel(model: HeadphoneModel) {
        _uiState.update { st ->
            when {
                st.compareModelA?.id == model.id -> st.copy(compareModelA = st.compareModelB, compareModelB = null)
                st.compareModelB?.id == model.id -> st.copy(compareModelB = null)
                st.compareModelA == null -> st.copy(compareModelA = model)
                else -> st.copy(compareModelB = model)
            }
        }
    }

    fun openCompareScreen(show: Boolean) = _uiState.update { it.copy(showCompareScreen = show) }
    fun clearCompare() = _uiState.update { it.copy(compareModelA = null, compareModelB = null, showCompareScreen = false) }

    fun filteredModels(): List<HeadphoneModel> {
        val state = _uiState.value
        val all = state.database?.models ?: return emptyList()
        val q = state.searchQuery.trim().lowercase()
        return all.filter { m ->
            val brandOk = state.selectedBrand == null || m.brand == state.selectedBrand
            val ffLow = m.formFactor.lowercase()
            val ffOk = when (state.selectedFormFactor) {
                "TWS" -> ffLow.contains("tws") || ffLow.contains("true wireless")
                "OVER_EAR" -> ffLow.contains("over-ear") || ffLow.contains("over ear")
                "ON_EAR" -> ffLow.contains("on-ear") || ffLow.contains("on ear")
                "WIRED_IEM" -> !m.isWireless && (ffLow.contains("iem") || ffLow.contains("in-ear"))
                "OPEN_EAR" -> ffLow.contains("open-ear") || ffLow.contains("open ear") || ffLow.contains("bone")
                "GAMING" -> m.hasUsbDongle || ffLow.contains("gaming")
                else -> true
            }
            val filterOk = when (state.selectedFilter) {
                "WIRELESS" -> m.isWireless
                "WIRED" -> !m.isWireless
                "USB_DONGLE" -> m.hasUsbDongle
                "ANC" -> m.hasAnc
                "TRANSPARENCY" -> m.hasTransparency
                "SPATIAL" -> m.hasSpatial
                "HEAD_TRACKING" -> m.hasHeadTracking
                "LDAC" -> m.codecs.any { it.equals("LDAC", true) }
                "APTX_LOSSLESS" -> m.codecs.any { it.equals("aptX Lossless", true) }
                "LHDC" -> m.codecs.any { it.equals("LHDC", true) }
                "LC3" -> m.codecs.any { it.startsWith("LC3", true) }
                else -> true
            }
            val queryOk = q.isEmpty() ||
                m.brand.lowercase().contains(q) ||
                m.modelName.lowercase().contains(q) ||
                m.modelNumber.lowercase().contains(q) ||
                m.aliases.any { it.lowercase().contains(q) } ||
                m.connectivityCodecs.lowercase().contains(q) ||
                m.controlHardware.lowercase().contains(q)
            brandOk && ffOk && filterOk && queryOk
        }
    }

    private fun handleIncomingRx(family: String, hex: String, decoded: DecodedRxEvent) {
        appendLog("RX", family, decoded.toString(), hex)
        when (decoded) {
            is DecodedRxEvent.Battery -> updateActiveBattery(decoded.telemetry)
            is DecodedRxEvent.AncState -> {
                _uiState.update {
                    it.copy(
                        currentAncMode = decoded.mode,
                        ambientLevel = decoded.ambientLevel ?: it.ambientLevel
                    )
                }
            }
            else -> {}
        }
    }

    private fun updateActiveBattery(telemetry: BatteryTelemetry) {
        _uiState.update { st ->
            val active = st.activeDevice ?: return@update st
            val updated = active.copy(
                battery = telemetry,
                batteryPercent = telemetry.primaryPercent() ?: active.batteryPercent
            )
            syncForegroundService(updated, st.currentAncMode)
            st.copy(activeDevice = updated)
        }
    }

    private fun syncForegroundService(device: ConnectedAudioDevice, ancMode: AncMode) {
        val battText = if (device.battery.hasSplitBuds()) {
            listOfNotNull(
                device.battery.left?.let { "L:$it%" },
                device.battery.right?.let { "R:$it%" },
                device.battery.case?.let { "Case:$it%" }
            ).joinToString(" ")
        } else {
            device.batteryPercent?.let { "$it%" } ?: "Wired / N/A"
        }
        QuickTileStateBus.update(device.btName, battText, device.activeCodec, ancMode)
        if (!device.isSimulated) {
            OpenAudioHubService.startOrUpdate(
                getApplication(),
                device.btName,
                battText,
                device.activeCodec,
                ancMode
            )
        }
    }

    private fun appendLog(dir: String, proto: String, summary: String, hex: String) {
        val entry = PacketLogEntry(System.currentTimeMillis(), dir, proto, summary, hex)
        _uiState.update { it.copy(packetLogs = (listOf(entry) + it.packetLogs).take(250)) }
    }

    // =========================================================================
    // Apple Watch Native Connection (BLE 0x004C + Root L2CAP BT_CL 0x003A)
    // =========================================================================

    fun refreshAppleWatchDiagnostics() {
        val diag = watchHalBridge.probeEnvironment()
        _uiState.update { st ->
            st.copy(appleWatch = st.appleWatch.copy(diagnostics = diag))
        }
        appendLog("INFO", "WATCH_HAL", diag.summary, "")
    }

    fun startAppleWatchScan() {
        val started = watchBleScanner.startScan(
            onDevicesUpdated = { list ->
                _uiState.update { st ->
                    val currentSel = st.appleWatch.selectedWatch
                    val nextSel = list.firstOrNull { currentSel != null && it.macAddress == currentSel.macAddress }
                        ?: list.firstOrNull()
                    st.copy(
                        appleWatch = st.appleWatch.copy(
                            discoveredWatches = list,
                            selectedWatch = nextSel,
                            linkStage = if (nextSel != null && st.appleWatch.linkStage == WatchLinkStage.IDLE) {
                                WatchLinkStage.BLE_DISCOVERED
                            } else st.appleWatch.linkStage,
                            statusBanner = "Found ${list.size} Apple BLE 0x004C device(s)"
                        )
                    )
                }
            },
            onRawContinuityLogged = { mac, label, hex ->
                appendLog("RX", "APPLE_BLE_004C", "$mac • $label", hex)
            },
            onError = { err ->
                _uiState.update { st ->
                    st.copy(appleWatch = st.appleWatch.copy(isScanning = false, statusBanner = err))
                }
                appendLog("WARN", "APPLE_BLE_004C", err, "")
            }
        )
        if (started) {
            _uiState.update { st ->
                st.copy(
                    appleWatch = st.appleWatch.copy(
                        isScanning = true,
                        statusBanner = "Scanning Apple 0x004C Continuity advertisements..."
                    )
                )
            }
            appendLog("INFO", "APPLE_BLE_004C", "Started BLE 0x004C Apple Watch radar scan", "")
        }
    }

    fun stopAppleWatchScan() {
        watchBleScanner.stopScan()
        _uiState.update { st ->
            st.copy(
                appleWatch = st.appleWatch.copy(
                    isScanning = false,
                    statusBanner = "BLE scan stopped."
                )
            )
        }
    }

    fun selectAppleWatch(watch: DiscoveredAppleWatch) {
        _uiState.update { st ->
            st.copy(
                appleWatch = st.appleWatch.copy(
                    selectedWatch = watch,
                    linkStage = WatchLinkStage.BLE_DISCOVERED,
                    statusBanner = "Selected ${watch.displayName} (${watch.macAddress})"
                )
            )
        }
    }

    fun simulateAppleWatchUltra2() {
        val sampleAdv = byteArrayOf(0x0F, 0x05, 0x05, 0x06, 0x4A, 0x7C, 0x91.toByte())
        val decoded = NativeProtocolBridge.decodeAppleContinuity(sampleAdv)
        val hex = sampleAdv.joinToString(" ") { "%02X".format(it) }
        val sim = DiscoveredAppleWatch(
            macAddress = "SIM:AW-ULTRA2",
            displayName = "Apple Watch Ultra 2 (Watch7,5 Preview)",
            rssiDbm = -42,
            tlvLabel = decoded?.tlvLabel ?: "NearbyAction",
            inPairingSetupMode = decoded?.inPairingSetupMode ?: true,
            isWatchCandidate = true,
            batteryHintPercent = 82,
            rawContinuityHex = hex,
            lastSeenMs = System.currentTimeMillis(),
            isSimulated = true
        )
        appendLog("RX", "APPLE_BLE_004C", "Preview Ultra 2 Continuity Setup Beacon", hex)
        _uiState.update { st ->
            st.copy(
                appleWatch = st.appleWatch.copy(
                    discoveredWatches = listOf(sim) + st.appleWatch.discoveredWatches.filterNot { it.macAddress == sim.macAddress },
                    selectedWatch = sim,
                    manualPinInput = if (st.appleWatch.manualPinInput.isBlank()) "482910" else st.appleWatch.manualPinInput,
                    linkStage = WatchLinkStage.BLE_DISCOVERED,
                    watchBatteryPercent = 82,
                    watchOsHint = "watchOS 26.2 / 23S303 (Preview)",
                    statusBanner = "Preview Watch Ultra 2 loaded. Tap Run Handshake to step through L2CAP 0x003A -> NetworkRelay -> IDS."
                )
            )
        }
    }

    fun setWatchPairingMode(mode: WatchPairingMode) {
        _uiState.update { st -> st.copy(appleWatch = st.appleWatch.copy(pairingMode = mode)) }
    }

    fun setWatchManualPin(pin: String) {
        val digits = pin.filter { it.isDigit() }.take(6)
        _uiState.update { st -> st.copy(appleWatch = st.appleWatch.copy(manualPinInput = digits)) }
    }

    fun startNativeWatchHandshake() {
        val ws = _uiState.value.appleWatch
        val target = ws.selectedWatch ?: return
        val diag = ws.diagnostics ?: watchHalBridge.probeEnvironment()

        viewModelScope.launch {
            val ok = watchHalBridge.stageNativeHandshake(
                watch = target,
                pairingMode = ws.pairingMode,
                manualPin = ws.manualPinInput,
                diagnostics = diag,
                onStageChanged = { stage, msg ->
                    _uiState.update { st ->
                        st.copy(
                            appleWatch = st.appleWatch.copy(
                                linkStage = stage,
                                statusBanner = msg,
                                hasSavedPairingRecord = watchHalBridge.loadPairingRecord() != null,
                                activeWatchFace = if (stage == WatchLinkStage.IDS_CONNECTED) {
                                    "Modular Ultra (Night Mode Auto)"
                                } else st.appleWatch.activeWatchFace,
                                watchBatteryPercent = if (stage == WatchLinkStage.IDS_CONNECTED) {
                                    target.batteryHintPercent ?: 82
                                } else st.appleWatch.watchBatteryPercent
                            )
                        )
                    }
                },
                onPacketLog = { dir, proto, summary, hex -> appendLog(dir, proto, summary, hex) }
            )
            if (ok) {
                appendLog("INFO", "WATCH_IDS", "Native Apple Watch handshake stage complete for ${target.displayName}", "")
            }
        }
    }

    fun exportWatchPairingBackupIntent(): Intent? {
        val file = watchHalBridge.exportPairingRecordJson() ?: return null
        return try {
            val ctx = getApplication<Application>()
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
            _uiState.update { st ->
                st.copy(appleWatch = st.appleWatch.copy(lastBackupMessage = "Exported ${file.name}"))
            }
            Intent(Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } catch (e: Exception) {
            _uiState.update { st ->
                st.copy(appleWatch = st.appleWatch.copy(lastBackupMessage = "Backup failed: ${e.message}"))
            }
            null
        }
    }

    fun setWatchTransportMode(mode: WatchTransportMode) {
        _uiState.update { st -> st.copy(appleWatch = st.appleWatch.copy(transportMode = mode)) }
        if (mode == WatchTransportMode.USB_OTG_HCI) {
            scanUsbOtgBtDongles()
        }
    }

    fun scanUsbOtgBtDongles() {
        val list = usbOtgHci.scanBluetoothHciDongles()
        _uiState.update { st ->
            st.copy(
                appleWatch = st.appleWatch.copy(
                    usbDongles = list,
                    usbHciControllerInfo = if (list.isEmpty()) {
                        "No USB-OTG Bluetooth HCI adapter detected (plug in RTL8761BU / UB500 / CSR8510)"
                    } else {
                        "Found ${list.size} USB-OTG Bluetooth HCI adapter(s)"
                    }
                )
            )
        }
        appendLog("INFO", "USB_HCI", "Scanned ${list.size} USB-OTG Bluetooth HCI adapter(s)", "")
    }

    fun connectUsbOtgDongle(vendorId: Int, productId: Int) {
        viewModelScope.launch {
            val ok = usbOtgHci.openAndProbe(
                vendorId = vendorId,
                productId = productId,
                onLog = { d, p, s, h -> appendLog(d, p, s, h) },
                onControllerReady = { bdInfo ->
                    _uiState.update { st ->
                        st.copy(
                            appleWatch = st.appleWatch.copy(
                                usbHciConnected = true,
                                usbHciControllerInfo = "USB-OTG HCI Ready • $bdInfo"
                            )
                        )
                    }
                }
            )
            _uiState.update { st ->
                st.copy(
                    appleWatch = st.appleWatch.copy(
                        usbHciConnected = ok,
                        usbHciControllerInfo = if (ok) "USB-OTG HCI active (%04X:%04X)".format(vendorId, productId)
                        else st.appleWatch.usbHciControllerInfo
                    )
                )
            }
        }
    }

    fun disconnectUsbOtgHci() {
        usbOtgHci.disconnect()
        _uiState.update { st ->
            st.copy(
                appleWatch = st.appleWatch.copy(
                    usbHciConnected = false,
                    usbHciControllerInfo = "USB-OTG HCI disconnected"
                )
            )
        }
    }

    fun setTcpBridgeHost(host: String) {
        _uiState.update { st -> st.copy(appleWatch = st.appleWatch.copy(tcpBridgeHost = host)) }
    }

    fun setTcpBridgePort(port: String) {
        val clean = port.filter { it.isDigit() }.take(5)
        _uiState.update { st -> st.copy(appleWatch = st.appleWatch.copy(tcpBridgePort = clean)) }
    }

    fun connectTcpHciBridge() {
        val ws = _uiState.value.appleWatch
        val port = ws.tcpBridgePort.toIntOrNull() ?: 6402
        viewModelScope.launch {
            tcpHciBridge.connect(
                host = ws.tcpBridgeHost,
                port = port,
                onLog = { d, p, s, h -> appendLog(d, p, s, h) },
                onStatus = { connected, detail ->
                    _uiState.update { st ->
                        st.copy(
                            appleWatch = st.appleWatch.copy(
                                tcpBridgeConnected = connected,
                                tcpBridgeStatus = detail
                            )
                        )
                    }
                }
            )
        }
    }

    fun disconnectTcpHciBridge() {
        tcpHciBridge.disconnect()
        _uiState.update { st ->
            st.copy(
                appleWatch = st.appleWatch.copy(
                    tcpBridgeConnected = false,
                    tcpBridgeStatus = "H4-TCP bridge disconnected"
                )
            )
        }
    }

    fun sendMagnet003aProbeOverActiveHci() {
        val magnetInit = byteArrayOf(0x10, 0x01, 0x00, 0x00) // Magnet v0x10 capability probe
        viewModelScope.launch {
            when {
                usbOtgHci.isConnected() -> {
                    usbOtgHci.sendRawL2capAcl(0x0040, 0x003A, magnetInit) { d, p, s, h ->
                        appendLog(d, p, s, h)
                    }
                }
                tcpHciBridge.isConnected() -> {
                    tcpHciBridge.sendL2capOverH4Acl(0x0040, 0x003A, magnetInit) { d, p, s, h ->
                        appendLog(d, p, s, h)
                    }
                }
                else -> appendLog("WARN", "WATCH_HCI", "Connect USB-OTG HCI or Pocket H4-TCP first", "")
            }
        }
    }

    // Clean-Room Camera2 Optical Cloud Analyzer
    fun startOpticalCloudCapture() {
        val ok = opticalAnalyzer.startCapture(
            gridSize = 16,
            targetFrames = 24,
            onProgress = { frames, demod ->
                _uiState.update { st ->
                    val prev = st.appleWatch.optical
                    st.copy(
                        appleWatch = st.appleWatch.copy(
                            optical = prev.copy(
                                isCameraActive = true,
                                framesCaptured = frames,
                                snrScore = demod?.snrScore ?: prev.snrScore,
                                locked = demod?.locked ?: false,
                                recoveredHex = demod?.bitPayloadHex ?: prev.recoveredHex,
                                heatmap = demod?.heatmap ?: prev.heatmap,
                                statusText = if (demod?.locked == true) {
                                    "Chrominance matrix locked (SNR ${demod.snrScore}%) over $frames frames!"
                                } else {
                                    "Capturing locked-exposure ΔCb/ΔCr frames ($frames/24)..."
                                }
                            )
                        )
                    )
                }
            },
            onError = { err ->
                _uiState.update { st ->
                    st.copy(
                        appleWatch = st.appleWatch.copy(
                            optical = st.appleWatch.optical.copy(isCameraActive = false, statusText = err)
                        )
                    )
                }
                appendLog("WARN", "OPTICAL_CLOUD", err, "")
            }
        )
        if (ok) {
            appendLog("INFO", "OPTICAL_CLOUD", "Started Camera2 AE/AWB-locked optical chroma demodulator", "")
        }
    }

    fun stopOpticalCloudCapture() {
        opticalAnalyzer.stopCapture()
        _uiState.update { st ->
            st.copy(
                appleWatch = st.appleWatch.copy(
                    optical = st.appleWatch.optical.copy(
                        isCameraActive = false,
                        statusText = "Camera2 optical capture stopped."
                    )
                )
            )
        }
    }

    fun runOpticalSelfTest() {
        val res = NativeProtocolBridge.runOpticalSelfTest(gridSize = 16, frameCount = 24)
        if (res != null) {
            _uiState.update { st ->
                st.copy(
                    appleWatch = st.appleWatch.copy(
                        optical = st.appleWatch.optical.copy(
                            framesCaptured = res.frameCount,
                            snrScore = res.snrScore,
                            locked = res.locked,
                            recoveredHex = res.bitPayloadHex,
                            heatmap = res.heatmap,
                            statusText = "Synthetic 24-frame phase-drifting nebula demodulated in Rust (SNR ${res.snrScore}%)"
                        )
                    )
                )
            }
            appendLog("INFO", "OPTICAL_CLOUD", "Synthetic Self-Test LOCKED=${res.locked} SNR=${res.snrScore}%", res.bitPayloadHex)
        }
    }

    // WatchWitch Wire Dissectors Lab
    fun setWatchDissectorLayer(layer: String) {
        _uiState.update { st -> st.copy(appleWatch = st.appleWatch.copy(dissectorLayer = layer)) }
    }

    fun setWatchDissectorHex(hex: String) {
        _uiState.update { st -> st.copy(appleWatch = st.appleWatch.copy(dissectorHexInput = hex)) }
    }

    fun loadSampleWatchLayerPacket(layer: String) {
        val sample = NativeProtocolBridge.buildSampleWatchPacketHex(layer).orEmpty()
        _uiState.update { st ->
            st.copy(
                appleWatch = st.appleWatch.copy(
                    dissectorLayer = layer,
                    dissectorHexInput = sample
                )
            )
        }
        if (sample.isNotBlank()) {
            dissectCurrentWatchPacket()
        }
    }

    fun dissectCurrentWatchPacket() {
        val ws = _uiState.value.appleWatch
        val tokens = ws.dissectorHexInput.trim().split(Regex("""\s+""")).filter { it.length == 2 }
        if (tokens.isEmpty()) {
            _uiState.update { st ->
                st.copy(appleWatch = st.appleWatch.copy(dissectorOutput = "ERR|Enter space-separated hex bytes"))
            }
            return
        }
        val bytes = ByteArray(tokens.size) { tokens[it].toIntOrNull(16)?.toByte() ?: 0 }
        val result = NativeProtocolBridge.dissectWatchLayer(ws.dissectorLayer, bytes)
        _uiState.update { st -> st.copy(appleWatch = st.appleWatch.copy(dissectorOutput = result)) }
        appendLog("INFO", "WATCH_${ws.dissectorLayer}", result, ws.dissectorHexInput.uppercase())
    }

    // =========================================================================
    // Zero-Root, Zero-ADB, Zero-Cable, Zero-Apple-App Ecosystem Hub
    // =========================================================================

    // --- 1. AirPods / Beats (BLE 0x004C/0x07 + Unrooted AAP PSM 0x1001) ---
    fun startAirPodsBleScan() {
        val ok = airPodsManager.startBleScan(
            onStateUpdated = { ap ->
                _uiState.update { st ->
                    st.copy(
                        appleZeroRoot = st.appleZeroRoot.copy(
                            airPodsScanning = true,
                            airPods = ap,
                            airPodsStatus = "Live BLE 0x004C/0x07 telemetry from ${ap.modelName}"
                        )
                    )
                }
            },
            onLog = { d, p, s, h -> appendLog(d, p, s, h) },
            onError = { err ->
                _uiState.update { st ->
                    st.copy(appleZeroRoot = st.appleZeroRoot.copy(airPodsScanning = false, airPodsStatus = err))
                }
            }
        )
        if (ok) {
            _uiState.update { st ->
                st.copy(appleZeroRoot = st.appleZeroRoot.copy(airPodsScanning = true, airPodsStatus = "Scanning Apple 0x004C/0x07 Proximity Pairing beacons..."))
            }
        }
    }

    fun stopAirPodsBleScan() {
        airPodsManager.stopBleScan()
        _uiState.update { st ->
            st.copy(appleZeroRoot = st.appleZeroRoot.copy(airPodsScanning = false, airPodsStatus = "AirPods BLE scan stopped."))
        }
    }

    fun simulateAirPodsPro2UsbC() {
        val pkt = byteArrayOf(
            0x07, 0x19, 0x01, 0x24, 0x20, 0x0A, 0x89.toByte(), 0x47, 0x01,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00
        )
        val dec = NativeProtocolBridge.decodeAirPodsProximity(pkt)
        val hex = pkt.joinToString(" ") { "%02X".format(it) }
        appendLog("RX", "AIRPODS_BLE", "Preview 0x004C/0x07 decoded via Rust core", hex)
        _uiState.update { st ->
            st.copy(
                appleZeroRoot = st.appleZeroRoot.copy(
                    airPods = AirPodsLiveState(
                        modelIdHex = dec?.modelIdHex ?: "0x2420",
                        modelName = dec?.modelName ?: "AirPods Pro 2 (USB-C)",
                        macAddress = "SIM:AIRPODS-PRO2",
                        rssiDbm = -46,
                        isSingleHeadset = dec?.isSingleHeadset ?: false,
                        leftPercent = dec?.leftPercent ?: 90,
                        rightPercent = dec?.rightPercent ?: 80,
                        casePercent = dec?.casePercent ?: 70,
                        leftCharging = dec?.leftCharging ?: false,
                        rightCharging = dec?.rightCharging ?: false,
                        caseCharging = dec?.caseCharging ?: true,
                        leftInEar = dec?.leftInEar ?: true,
                        rightInEar = dec?.rightInEar ?: true,
                        lidOpen = dec?.lidOpen ?: true,
                        listeningMode = "Adaptive",
                        conversationAwareness = true,
                        aapConnected = false,
                        isSimulated = true,
                        lastSeenMs = System.currentTimeMillis()
                    ),
                    airPodsStatus = "Preview AirPods Pro 2 (USB-C) decoded through Rust airpods_zero_root.rs"
                )
            )
        }
    }

    fun connectAirPodsAap() {
        val mac = _uiState.value.appleZeroRoot.airPods.macAddress
        viewModelScope.launch {
            val (ok, msg) = airPodsManager.connectAapL2cap(mac) { d, p, s, h -> appendLog(d, p, s, h) }
            _uiState.update { st ->
                st.copy(
                    appleZeroRoot = st.appleZeroRoot.copy(
                        airPods = st.appleZeroRoot.airPods.copy(aapConnected = ok),
                        airPodsStatus = msg
                    )
                )
            }
        }
    }

    fun setAirPodsListeningMode(modeCode: Int, label: String) {
        _uiState.update { st ->
            st.copy(appleZeroRoot = st.appleZeroRoot.copy(airPods = st.appleZeroRoot.airPods.copy(listeningMode = label)))
        }
        viewModelScope.launch {
            airPodsManager.sendAapCommand("MODE", modeCode, "AAP Listening Mode -> $label") { d, p, s, h ->
                appendLog(d, p, s, h)
            }
        }
    }

    fun setAirPodsConversationAwareness(enabled: Boolean) {
        _uiState.update { st ->
            st.copy(appleZeroRoot = st.appleZeroRoot.copy(airPods = st.appleZeroRoot.airPods.copy(conversationAwareness = enabled)))
        }
        viewModelScope.launch {
            airPodsManager.sendAapCommand("CONV_AWARE", if (enabled) 1 else 0, "AAP Conversation Awareness -> $enabled") { d, p, s, h ->
                appendLog(d, p, s, h)
            }
        }
    }

    // --- 2. Zero-App Bluetooth HID Remote (iPhone/iPad/Mac/Apple TV/Watch) ---
    fun startAppleHid() {
        refreshHidBondedHosts()
        appleHid.startHidProfile()
    }

    fun stopAppleHid() = appleHid.stopHidProfile()

    fun refreshHidBondedHosts() {
        _uiState.update { st ->
            st.copy(appleZeroRoot = st.appleZeroRoot.copy(hidBondedHosts = appleHid.listBondedHosts()))
        }
    }

    fun connectAppleHidHost(macAddress: String) {
        appleHid.connectToHost(macAddress)
    }

    fun setHidClipboardDraft(text: String) {
        _uiState.update { st -> st.copy(appleZeroRoot = st.appleZeroRoot.copy(hidClipboardDraft = text)) }
    }

    fun pushHidClipboardText() {
        val text = _uiState.value.appleZeroRoot.hidClipboardDraft
        if (text.isBlank()) return
        viewModelScope.launch {
            val (_, msg) = appleHid.pushTextAsKeystrokes(text)
            _uiState.update { st -> st.copy(appleZeroRoot = st.appleZeroRoot.copy(hidStatus = msg)) }
        }
    }

    fun sendHidConsumer(usageName: String) {
        viewModelScope.launch { appleHid.sendConsumerKey(usageName) }
    }

    fun sendHidShortcut(shortcutName: String) {
        viewModelScope.launch { appleHid.sendShortcut(shortcutName) }
    }

    fun sendHidTrackpad(buttons: Int, dx: Int, dy: Int) {
        appleHid.sendTrackpadDelta(buttons, dx, dy)
    }

    // --- 3. Zero-App Tap Drop (NFC HCE Type-4 NDEF + Local Wi-Fi Safari Server) ---
    fun startLocalDropServer() {
        val (ok, urlOrErr) = localDropServer.start(enableNfc = true)
        _uiState.update { st ->
            st.copy(
                appleZeroRoot = st.appleZeroRoot.copy(
                    dropServerRunning = ok,
                    dropSessionUrl = if (ok) urlOrErr else "",
                    dropSessionToken = localDropServer.sessionToken,
                    dropNfcHceActive = ok,
                    dropStatus = if (ok) "Live! Tap iPhone XS+ back to this phone (NFC NDEF) or open URL in Safari." else urlOrErr
                )
            )
        }
    }

    fun stopLocalDropServer() {
        localDropServer.stop()
        _uiState.update { st ->
            st.copy(
                appleZeroRoot = st.appleZeroRoot.copy(
                    dropServerRunning = false,
                    dropSessionUrl = "",
                    dropNfcHceActive = false,
                    dropStatus = "Local Drop server stopped."
                )
            )
        }
    }

    fun setDropNfcEnabled(enabled: Boolean) {
        localDropServer.setNfcEnabled(enabled)
        _uiState.update { st -> st.copy(appleZeroRoot = st.appleZeroRoot.copy(dropNfcHceActive = enabled)) }
    }

    fun updateLocalDropClipboard(text: String) {
        localDropServer.updateSharedClipboard(text)
        _uiState.update { st -> st.copy(appleZeroRoot = st.appleZeroRoot.copy(dropSharedClipboard = text)) }
    }

    fun stageOutboundDropFile(uri: Uri) {
        viewModelScope.launch {
            localDropServer.addOutboundFileFromUri(uri)
        }
    }

    // --- 4. AirTag 1/2 + IETF DULT (0xFCB2) + Find Hub + Auracast (0x1856) Radar ---
    fun startRadarScan() {
        val ok = trackerRadar.startScan(
            onUpdate = { trackers, auracast, cont, motion ->
                _uiState.update { st ->
                    st.copy(
                        appleZeroRoot = st.appleZeroRoot.copy(
                            radarScanning = true,
                            trackers = trackers,
                            auracastStreams = auracast,
                            continuityFeed = cont,
                            phoneMotionEvents = motion,
                            radarStatus = "Live radar active • ${trackers.size} tracker(s), ${auracast.size} Auracast stream(s)"
                        )
                    )
                }
            },
            onLog = { d, p, s, h -> appendLog(d, p, s, h) },
            onError = { err ->
                _uiState.update { st ->
                    st.copy(appleZeroRoot = st.appleZeroRoot.copy(radarScanning = false, radarStatus = err))
                }
            }
        )
        if (ok) {
            _uiState.update { st ->
                st.copy(appleZeroRoot = st.appleZeroRoot.copy(radarScanning = true, radarStatus = "Scanning AirTag/DULT/FindHub/SmartTag/Tile + Auracast 0x1856..."))
            }
        }
    }

    fun stopRadarScan() {
        trackerRadar.stopScan()
        _uiState.update { st ->
            st.copy(appleZeroRoot = st.appleZeroRoot.copy(radarScanning = false, radarStatus = "Radar scan stopped."))
        }
    }

    fun ringSeparatedTracker(tracker: TrackedBleDevice) {
        viewModelScope.launch {
            val outcome = trackerRadar.ringSeparatedTracker(tracker) { d, p, s, h -> appendLog(d, p, s, h) }
            _uiState.update { st ->
                val updated = st.appleZeroRoot.trackers.map {
                    if (it.key == tracker.key) it.copy(ringStatus = outcome) else it
                }
                st.copy(appleZeroRoot = st.appleZeroRoot.copy(trackers = updated, radarStatus = outcome))
            }
        }
    }

    fun loadRadarPreviewSamples() {
        val now = System.currentTimeMillis()
        // Decode realistic AirTag 1, AirTag 2 (IETF DULT 0xFCB2), and Auracast PBA through Rust JNI!
        val airtagRaw = ByteArray(27).also {
            it[0] = 0x12; it[1] = 0x19; it[2] = 0x10; it[3] = 0xAB.toByte(); it[4] = 0xCD.toByte()
        }
        val dultRaw = byteArrayOf(0x01, 0x00, 0x42, 0x99.toByte())
        val pbaRaw = byteArrayOf(0x06, 13, 12, 0x03) + "Lounge TV 4K".toByteArray()

        val t1 = NativeProtocolBridge.decodeTrackerFrame(0x004C, airtagRaw)
        val t2 = NativeProtocolBridge.decodeTrackerFrame(0xFCB2, dultRaw)
        val pba = NativeProtocolBridge.decodeAuracastPba(pbaRaw, "")

        val previewTrackers = listOfNotNull(
            t1?.let {
                TrackedBleDevice(
                    key = "SIM:AT1",
                    macAddress = "SIM:AA:11:22:33:44",
                    ecosystemCode = it.ecosystemCode,
                    ecosystemLabel = it.ecosystemLabel,
                    deviceKind = it.deviceKind,
                    separatedFromOwner = it.separatedFromOwner,
                    canNonOwnerRing = it.canNonOwnerRing,
                    batteryState = it.batteryState,
                    fingerprintHex = it.fingerprintHex,
                    rawRssiDbm = -54,
                    smoothedRssiDbm = -54f,
                    firstSeenMs = now - 60_000L,
                    lastSeenMs = now,
                    seenCount = 12,
                    seenAcrossMotion = true
                )
            },
            t2?.let {
                TrackedBleDevice(
                    key = "SIM:DULT2",
                    macAddress = "SIM:BB:55:66:77:88",
                    ecosystemCode = it.ecosystemCode,
                    ecosystemLabel = it.ecosystemLabel,
                    deviceKind = it.deviceKind,
                    separatedFromOwner = it.separatedFromOwner,
                    canNonOwnerRing = it.canNonOwnerRing,
                    batteryState = it.batteryState,
                    fingerprintHex = it.fingerprintHex,
                    rawRssiDbm = -67,
                    smoothedRssiDbm = -67f,
                    firstSeenMs = now - 20_000L,
                    lastSeenMs = now,
                    seenCount = 4,
                    seenAcrossMotion = false
                )
            }
        )
        val previewAuracast = listOfNotNull(
            pba?.let {
                AuracastBroadcastEntry(
                    macAddress = "SIM:AU:RA:CA:57:01",
                    broadcastName = it.broadcastName,
                    encrypted = it.encrypted,
                    standardQuality = it.standardQuality,
                    highQuality = it.highQuality,
                    rssiDbm = -58,
                    metadataHex = it.metadataHex,
                    lastSeenMs = now
                )
            }
        )
        val previewCont = listOf(
            ContinuitySighting("SIM:IP:16:PR:00:01", "NearbyInfo", "iPhone / iPad (Unlocked)", -49, "10 05 0B 1C", now)
        )
        _uiState.update { st ->
            st.copy(
                appleZeroRoot = st.appleZeroRoot.copy(
                    trackers = previewTrackers,
                    auracastStreams = previewAuracast,
                    continuityFeed = previewCont,
                    phoneMotionEvents = 2,
                    radarStatus = "Loaded offline preview decoded live through Rust tracker_radar.rs"
                )
            )
        }
    }

    override fun onCleared() {
        airPodsManager.stopBleScan()
        airPodsManager.closeAap()
        appleHid.stopHidProfile()
        localDropServer.stop()
        trackerRadar.stopScan()
        NfcTapDropBus.onTapRead = null
        opticalAnalyzer.stopCapture()
        usbOtgHci.disconnect()
        tcpHciBridge.disconnect()
        watchBleScanner.stopScan()
        QuickTileStateBus.onAncModeRequested = null
        transport.shutdown()
        btManager.release()
        dspEngine.release()
        super.onCleared()
    }
}
