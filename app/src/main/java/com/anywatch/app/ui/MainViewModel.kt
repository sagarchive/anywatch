package com.anywatch.app.ui

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.anywatch.app.apple.AirPodsLiveState
import com.anywatch.app.apple.AirPodsZeroRootManager
import com.anywatch.app.apple.ApexBluetoothProbe
import com.anywatch.app.apple.AppleHidController
import com.anywatch.app.apple.AppleZeroRootUiState
import com.anywatch.app.apple.AuracastBroadcastEntry
import com.anywatch.app.apple.ContinuitySighting
import com.anywatch.app.apple.LocalAirDropServer
import com.anywatch.app.apple.NfcTapDropBus
import com.anywatch.app.apple.TrackedBleDevice
import com.anywatch.app.apple.TrackerAndAuracastRadar
import com.anywatch.app.capture.PacketLogEntry
import com.anywatch.app.capture.PcapNgExporter
import com.anywatch.app.nativebridge.AnyWatchNativeBridge
import com.anywatch.app.service.AnyWatchService
import com.anywatch.app.watch.AppleWatchBleScanner
import com.anywatch.app.watch.AppleWatchRootHalBridge
import com.anywatch.app.watch.AppleWatchUiState
import com.anywatch.app.watch.DiscoveredAppleWatch
import com.anywatch.app.watch.OpticalCloudAnalyzer
import com.anywatch.app.watch.TcpHciBridgeTransport
import com.anywatch.app.watch.UsbOtgHciTransport
import com.anywatch.app.watch.WatchLinkStage
import com.anywatch.app.watch.WatchPairingMode
import com.anywatch.app.watch.WatchTransportMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

data class MainUiState(
    val rustNativeLoaded: Boolean = AnyWatchNativeBridge.isNativeLoaded,
    val appleWatch: AppleWatchUiState = AppleWatchUiState(),
    val appleZeroRoot: AppleZeroRootUiState = AppleZeroRootUiState(),
    val packetLogs: List<PacketLogEntry> = emptyList(),
    val lastExportMessage: String? = null
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val watchBleScanner = AppleWatchBleScanner(application)
    private val watchHalBridge = AppleWatchRootHalBridge(application)
    val usbOtgHci = UsbOtgHciTransport(application)
    val tcpHciBridge = TcpHciBridgeTransport()
    val opticalAnalyzer = OpticalCloudAnalyzer(application)

    private val airPodsManager = AirPodsZeroRootManager(application)
    private val appleHid = AppleHidController(application)
    private val localDropServer = LocalAirDropServer(application)
    private val trackerRadar = TrackerAndAuracastRadar(application)

    private val _uiState = MutableStateFlow(
        MainUiState(
            rustNativeLoaded = AnyWatchNativeBridge.isNativeLoaded,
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
                if (hostName != null) {
                    AnyWatchService.startOrUpdate(getApplication(), "AnyWatch HID Remote", "Connected to $hostName")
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

        appendLog(
            "INFO",
            "ANYWATCH",
            "AnyWatch core initialized • Rust JNI=${AnyWatchNativeBridge.isNativeLoaded} • 0 external deps",
            ""
        )
    }

    fun hasBluetoothPermission(): Boolean {
        val ctx = getApplication<Application>()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
        } else true
    }

    private fun appendLog(dir: String, proto: String, summary: String, hex: String) {
        val entry = PacketLogEntry(System.currentTimeMillis(), dir, proto, summary, hex)
        _uiState.update { it.copy(packetLogs = (listOf(entry) + it.packetLogs).take(300)) }
    }

    fun clearLogs() {
        _uiState.update { it.copy(packetLogs = emptyList()) }
    }

    fun exportPcapNgIntent(): Intent? {
        val bytes = PcapNgExporter.exportToBytes(_uiState.value.packetLogs)
        return try {
            val ctx = getApplication<Application>()
            val dir = File(ctx.cacheDir, "pcapng").apply { mkdirs() }
            val file = File(dir, "anywatch_capture_${System.currentTimeMillis()}.pcapng")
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

    // =========================================================================
    // 1. Apple Watch Native Connection (BLE 0x004C, USB-OTG HCI, H4-TCP, Optical, Dissectors)
    // =========================================================================

    fun refreshAppleWatchDiagnostics() {
        val diag = watchHalBridge.probeEnvironment()
        _uiState.update { st -> st.copy(appleWatch = st.appleWatch.copy(diagnostics = diag)) }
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
            appendLog("INFO", "APPLE_BLE_004C", "Started Apple Watch BLE 0x004C radar scan", "")
        }
    }

    fun stopAppleWatchScan() {
        watchBleScanner.stopScan()
        _uiState.update { st ->
            st.copy(appleWatch = st.appleWatch.copy(isScanning = false, statusBanner = "BLE scan stopped."))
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
        val decoded = AnyWatchNativeBridge.decodeAppleContinuity(sampleAdv)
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
                AnyWatchService.startOrUpdate(getApplication(), "AnyWatch Linked", target.displayName)
                appendLog("INFO", "WATCH_IDS", "Native Apple Watch handshake stage complete for ${target.displayName}", "")
            }
        }
    }

    fun exportWatchPairingBackupIntent(): Intent? {
        val file = watchHalBridge.exportPairingRecordJson() ?: return null
        return try {
            val ctx = getApplication<Application>()
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
            _uiState.update { st -> st.copy(appleWatch = st.appleWatch.copy(lastBackupMessage = "Exported ${file.name}")) }
            Intent(Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } catch (e: Exception) {
            _uiState.update { st -> st.copy(appleWatch = st.appleWatch.copy(lastBackupMessage = "Backup failed: ${e.message}")) }
            null
        }
    }

    fun setWatchTransportMode(mode: WatchTransportMode) {
        _uiState.update { st -> st.copy(appleWatch = st.appleWatch.copy(transportMode = mode)) }
        if (mode == WatchTransportMode.USB_OTG_HCI) scanUsbOtgBtDongles()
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
            st.copy(appleWatch = st.appleWatch.copy(usbHciConnected = false, usbHciControllerInfo = "USB-OTG HCI disconnected"))
        }
    }

    fun setTcpBridgeHost(host: String) {
        _uiState.update { st -> st.copy(appleWatch = st.appleWatch.copy(tcpBridgeHost = host)) }
    }

    fun setTcpBridgePort(port: String) {
        _uiState.update { st -> st.copy(appleWatch = st.appleWatch.copy(tcpBridgePort = port.filter { it.isDigit() }.take(5))) }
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
                        st.copy(appleWatch = st.appleWatch.copy(tcpBridgeConnected = connected, tcpBridgeStatus = detail))
                    }
                }
            )
        }
    }

    fun disconnectTcpHciBridge() {
        tcpHciBridge.disconnect()
        _uiState.update { st ->
            st.copy(appleWatch = st.appleWatch.copy(tcpBridgeConnected = false, tcpBridgeStatus = "H4-TCP bridge disconnected"))
        }
    }

    fun sendMagnet003aProbeOverActiveHci() {
        val magnetInit = byteArrayOf(0x10, 0x01, 0x00, 0x00)
        viewModelScope.launch {
            when {
                usbOtgHci.isConnected() -> usbOtgHci.sendRawL2capAcl(0x0040, 0x003A, magnetInit) { d, p, s, h -> appendLog(d, p, s, h) }
                tcpHciBridge.isConnected() -> tcpHciBridge.sendL2capOverH4Acl(0x0040, 0x003A, magnetInit) { d, p, s, h -> appendLog(d, p, s, h) }
                else -> appendLog("WARN", "WATCH_HCI", "Connect USB-OTG HCI or Pocket H4-TCP first", "")
            }
        }
    }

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
                    st.copy(appleWatch = st.appleWatch.copy(optical = st.appleWatch.optical.copy(isCameraActive = false, statusText = err)))
                }
                appendLog("WARN", "OPTICAL_CLOUD", err, "")
            }
        )
        if (ok) appendLog("INFO", "OPTICAL_CLOUD", "Started Camera2 AE/AWB-locked optical chroma demodulator", "")
    }

    fun stopOpticalCloudCapture() {
        opticalAnalyzer.stopCapture()
        _uiState.update { st ->
            st.copy(appleWatch = st.appleWatch.copy(optical = st.appleWatch.optical.copy(isCameraActive = false, statusText = "Camera2 optical capture stopped.")))
        }
    }

    fun runOpticalSelfTest() {
        val res = AnyWatchNativeBridge.runOpticalSelfTest(gridSize = 16, frameCount = 24)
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

    fun setWatchDissectorLayer(layer: String) {
        _uiState.update { st -> st.copy(appleWatch = st.appleWatch.copy(dissectorLayer = layer)) }
    }

    fun setWatchDissectorHex(hex: String) {
        _uiState.update { st -> st.copy(appleWatch = st.appleWatch.copy(dissectorHexInput = hex)) }
    }

    fun loadSampleWatchLayerPacket(layer: String) {
        val sample = AnyWatchNativeBridge.buildSampleWatchPacketHex(layer).orEmpty()
        _uiState.update { st -> st.copy(appleWatch = st.appleWatch.copy(dissectorLayer = layer, dissectorHexInput = sample)) }
        if (sample.isNotBlank()) dissectCurrentWatchPacket()
    }

    fun dissectCurrentWatchPacket() {
        val ws = _uiState.value.appleWatch
        val bytes = AnyWatchNativeBridge.hexToBytes(ws.dissectorHexInput)
        if (bytes.isEmpty()) {
            _uiState.update { st -> st.copy(appleWatch = st.appleWatch.copy(dissectorOutput = "ERR|Enter space-separated hex bytes")) }
            return
        }
        val result = AnyWatchNativeBridge.dissectWatchLayer(ws.dissectorLayer, bytes)
        _uiState.update { st -> st.copy(appleWatch = st.appleWatch.copy(dissectorOutput = result)) }
        appendLog("INFO", "WATCH_${ws.dissectorLayer}", result, ws.dissectorHexInput.uppercase())
    }

    // =========================================================================
    // 2. Zero-Root AirPods / Beats (BLE 0x004C/0x07 + Unrooted AAP PSM 0x1001)
    // =========================================================================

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
                _uiState.update { st -> st.copy(appleZeroRoot = st.appleZeroRoot.copy(airPodsScanning = false, airPodsStatus = err)) }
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
        _uiState.update { st -> st.copy(appleZeroRoot = st.appleZeroRoot.copy(airPodsScanning = false, airPodsStatus = "AirPods BLE scan stopped.")) }
    }

    fun simulateAirPodsPro2UsbC() {
        val pkt = byteArrayOf(0x07, 0x19, 0x01, 0x24, 0x20, 0x0A, 0x89.toByte(), 0x47, 0x01, 0, 0, 0, 0, 0, 0, 0, 0)
        val dec = AnyWatchNativeBridge.decodeAirPodsProximity(pkt)
        appendLog("RX", "AIRPODS_BLE", "Preview 0x004C/0x07 decoded via Rust core", pkt.joinToString(" ") { "%02X".format(it) })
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
                st.copy(appleZeroRoot = st.appleZeroRoot.copy(airPods = st.appleZeroRoot.airPods.copy(aapConnected = ok), airPodsStatus = msg))
            }
        }
    }

    fun setAirPodsListeningMode(modeCode: Int, label: String) {
        _uiState.update { st ->
            st.copy(appleZeroRoot = st.appleZeroRoot.copy(airPods = st.appleZeroRoot.airPods.copy(listeningMode = label)))
        }
        viewModelScope.launch {
            airPodsManager.sendAapCommand("MODE", modeCode, "AAP Listening Mode -> $label") { d, p, s, h -> appendLog(d, p, s, h) }
        }
    }

    fun setAirPodsConversationAwareness(enabled: Boolean) {
        _uiState.update { st ->
            st.copy(appleZeroRoot = st.appleZeroRoot.copy(airPods = st.appleZeroRoot.airPods.copy(conversationAwareness = enabled)))
        }
        viewModelScope.launch {
            airPodsManager.sendAapCommand("CONV_AWARE", if (enabled) 1 else 0, "AAP Conversation Awareness -> $enabled") { d, p, s, h -> appendLog(d, p, s, h) }
        }
    }

    // =========================================================================
    // 3. Zero-App Bluetooth HID Remote (iPhone / iPad / Mac / Apple TV / Watch)
    // =========================================================================

    fun startAppleHid() {
        refreshHidBondedHosts()
        appleHid.startHidProfile()
    }

    fun stopAppleHid() = appleHid.stopHidProfile()

    fun refreshHidBondedHosts() {
        _uiState.update { st -> st.copy(appleZeroRoot = st.appleZeroRoot.copy(hidBondedHosts = appleHid.listBondedHosts())) }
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

    // =========================================================================
    // 4. Zero-App Tap Drop (NFC Type-4 HCE + Local Wi-Fi Safari AirDrop Server)
    // =========================================================================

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
            st.copy(appleZeroRoot = st.appleZeroRoot.copy(dropServerRunning = false, dropSessionUrl = "", dropNfcHceActive = false, dropStatus = "Local Drop server stopped."))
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
        viewModelScope.launch { localDropServer.addOutboundFileFromUri(uri) }
    }

    // =========================================================================
    // 5. AirTag 1/2 + IETF DULT (0xFCB2) + Find Hub + Auracast (0x1856) Radar
    // =========================================================================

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
                _uiState.update { st -> st.copy(appleZeroRoot = st.appleZeroRoot.copy(radarScanning = false, radarStatus = err)) }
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
        _uiState.update { st -> st.copy(appleZeroRoot = st.appleZeroRoot.copy(radarScanning = false, radarStatus = "Radar scan stopped.")) }
    }

    fun ringSeparatedTracker(tracker: TrackedBleDevice) {
        viewModelScope.launch {
            val outcome = trackerRadar.ringSeparatedTracker(tracker) { d, p, s, h -> appendLog(d, p, s, h) }
            _uiState.update { st ->
                val updated = st.appleZeroRoot.trackers.map { if (it.key == tracker.key) it.copy(ringStatus = outcome) else it }
                st.copy(appleZeroRoot = st.appleZeroRoot.copy(trackers = updated, radarStatus = outcome))
            }
        }
    }

    fun loadRadarPreviewSamples() {
        val now = System.currentTimeMillis()
        val airtagRaw = ByteArray(27).also { it[0] = 0x12; it[1] = 0x19; it[2] = 0x10; it[3] = 0xAB.toByte(); it[4] = 0xCD.toByte() }
        val dultRaw = byteArrayOf(0x01, 0x00, 0x42, 0x99.toByte())
        val pbaRaw = byteArrayOf(0x06, 13, 12, 0x03) + "Lounge TV 4K".toByteArray()

        val t1 = AnyWatchNativeBridge.decodeTrackerFrame(0x004C, airtagRaw)
        val t2 = AnyWatchNativeBridge.decodeTrackerFrame(0xFCB2, dultRaw)
        val pba = AnyWatchNativeBridge.decodeAuracastPba(pbaRaw, "")

        val previewTrackers = listOfNotNull(
            t1?.let {
                TrackedBleDevice(
                    "SIM:AT1", "SIM:AA:11:22:33:44", it.ecosystemCode, it.ecosystemLabel, it.deviceKind,
                    it.separatedFromOwner, it.canNonOwnerRing, it.batteryState, it.fingerprintHex,
                    -54, -54f, now - 60_000L, now, 12, true
                )
            },
            t2?.let {
                TrackedBleDevice(
                    "SIM:DULT2", "SIM:BB:55:66:77:88", it.ecosystemCode, it.ecosystemLabel, it.deviceKind,
                    it.separatedFromOwner, it.canNonOwnerRing, it.batteryState, it.fingerprintHex,
                    -67, -67f, now - 20_000L, now, 4, false
                )
            }
        )
        val previewAuracast = listOfNotNull(
            pba?.let {
                AuracastBroadcastEntry("SIM:AU:RA:CA:57:01", it.broadcastName, it.encrypted, it.standardQuality, it.highQuality, -58, it.metadataHex, now)
            }
        )
        val previewCont = listOf(
            ContinuitySighting("SIM:AW:U2:00:00:01", "NearbyAction", "Apple Watch Setup Beacon", -43, "0F 05 05 06 4A 7C", now)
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
        super.onCleared()
    }
}
