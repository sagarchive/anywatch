package com.openaudiohub.app.watch

import kotlinx.serialization.Serializable

enum class WatchLinkStage(val index: Int, val title: String, val detail: String) {
    IDLE(0, "Idle", "Ready to scan for Apple Watch BLE 0x004C Continuity advertisements"),
    BLE_DISCOVERED(1, "BLE 0x004C Discovery", "Apple Watch Continuity advertisement decoded via Rust core"),
    AUTH_STAGING(2, "Optical / 6-Digit PIN Auth", "Pairing candidate & manual 6-digit PIN / optical PSK staging"),
    L2CAP_BT_CL(3, "L2CAP BT_CL (CID 0x003A)", "Fixed signaling channel 0x003A handshake (requires Root BT HAL)"),
    UIKE_HANDSHAKE(4, "uIKE Security Handshake", "PIN / optical authenticated session key exchange"),
    NETWORK_RELAY_ESP(5, "L2CAP ERTM + NetworkRelay / IPsec ESP", "Class-C / Class-D authenticated ESP tunnel over ERTM"),
    IDS_CONNECTED(6, "Inner IPv6/TCP + Apple IDS V2", "Live watch battery, face metadata & Wi-Fi sync")
}

enum class WatchPairingMode(val label: String) {
    MANUAL_PIN("6-Digit Manual PIN"),
    OPTICAL_NEBULA("Optical Particle Cloud")
}

data class DiscoveredAppleWatch(
    val macAddress: String,
    val displayName: String,
    val rssiDbm: Int,
    val tlvLabel: String,
    val inPairingSetupMode: Boolean,
    val isWatchCandidate: Boolean,
    val batteryHintPercent: Int?,
    val rawContinuityHex: String,
    val lastSeenMs: Long,
    val isSimulated: Boolean = false
)

data class RootHalDiagnostics(
    val hasSuBinary: Boolean,
    val suPath: String?,
    val hasCustomBtHalSocket: Boolean,
    val androidVersionLabel: String,
    val summary: String
)

@Serializable
data class WatchPairingBackupRecord(
    val watchMac: String,
    val watchName: String,
    val pairedAtMs: Long,
    val pairingMode: String,
    val lastKnownStage: String,
    val watchOsHint: String
)

enum class WatchTransportMode(val label: String) {
    BLE_CONTINUITY("Stock BLE 0x004C"),
    USB_OTG_HCI("No-Root USB-OTG HCI"),
    POCKET_H4_TCP("Pocket Wi-Fi H4-TCP"),
    ROOT_BT_HAL("Root BT HAL")
}

data class OpticalCloudUiState(
    val isCameraActive: Boolean = false,
    val framesCaptured: Int = 0,
    val targetFrames: Int = 24,
    val snrScore: Int = 0,
    val locked: Boolean = false,
    val recoveredHex: String = "",
    val heatmap: IntArray = IntArray(0),
    val gridSize: Int = 16,
    val statusText: String = "Point camera at Apple Watch Particle Cloud (AE/AWB locked <= 1/240s) or run Self-Test."
)

data class AppleWatchUiState(
    val isScanning: Boolean = false,
    val transportMode: WatchTransportMode = WatchTransportMode.BLE_CONTINUITY,
    val diagnostics: RootHalDiagnostics? = null,
    val usbDongles: List<UsbOtgHciTransport.UsbHciDongleInfo> = emptyList(),
    val usbHciConnected: Boolean = false,
    val usbHciControllerInfo: String = "No USB-OTG BT adapter connected",
    val tcpBridgeHost: String = "192.168.43.10",
    val tcpBridgePort: String = "6402",
    val tcpBridgeConnected: Boolean = false,
    val tcpBridgeStatus: String = "Disconnected (supports Bumble H4-TCP & RootCanal)",
    val discoveredWatches: List<DiscoveredAppleWatch> = emptyList(),
    val selectedWatch: DiscoveredAppleWatch? = null,
    val pairingMode: WatchPairingMode = WatchPairingMode.MANUAL_PIN,
    val manualPinInput: String = "",
    val linkStage: WatchLinkStage = WatchLinkStage.IDLE,
    val watchBatteryPercent: Int? = null,
    val watchOsHint: String = "watchOS (Auto-detect)",
    val activeWatchFace: String = "—",
    val statusBanner: String = "Scan nearby BLE 0x004C advertisements, attach a USB-C BT dongle, or connect an H4-TCP bridge.",
    val hasSavedPairingRecord: Boolean = false,
    val lastBackupMessage: String? = null,
    val optical: OpticalCloudUiState = OpticalCloudUiState(),
    val dissectorLayer: String = "ALLOY",
    val dissectorHexInput: String = "",
    val dissectorOutput: String = "Tap 'Load Sample' or paste Watch wire hex to dissect via Rust core."
)
