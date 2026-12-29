package com.openaudiohub.app.apple

data class ApexBluetoothVerdict(
    val apiLevel: Int,
    val buildId: String,
    val apexPackageName: String,
    val apexVersionCode: Long,
    val isGoogleMainlineApex: Boolean,
    val unrootedAapLikelySupported: Boolean,
    val verdictTitle: String,
    val verdictDetail: String
)

data class AirPodsLiveState(
    val modelIdHex: String = "",
    val modelName: String = "No AirPods / Beats Detected",
    val macAddress: String = "",
    val rssiDbm: Int = 0,
    val isSingleHeadset: Boolean = false,
    val leftPercent: Int? = null,
    val rightPercent: Int? = null,
    val casePercent: Int? = null,
    val leftCharging: Boolean = false,
    val rightCharging: Boolean = false,
    val caseCharging: Boolean = false,
    val leftInEar: Boolean = false,
    val rightInEar: Boolean = false,
    val lidOpen: Boolean = false,
    val listeningMode: String = "ANC",
    val conversationAwareness: Boolean = false,
    val aapConnected: Boolean = false,
    val isSimulated: Boolean = false,
    val lastSeenMs: Long = 0L
)

data class HidHostCandidate(
    val name: String,
    val macAddress: String,
    val isConnected: Boolean
)

data class DroppedFileEntry(
    val id: String,
    val name: String,
    val sizeBytes: Long,
    val direction: String, // "OUTBOUND" (Android -> iPhone) or "INBOUND" (iPhone -> Android)
    val localPath: String,
    val timestampMs: Long
)

data class TrackedBleDevice(
    val key: String,
    val macAddress: String,
    val ecosystemCode: String,
    val ecosystemLabel: String,
    val deviceKind: String,
    val separatedFromOwner: Boolean,
    val canNonOwnerRing: Boolean,
    val batteryState: String,
    val fingerprintHex: String,
    val rawRssiDbm: Int,
    val smoothedRssiDbm: Float,
    val firstSeenMs: Long,
    val lastSeenMs: Long,
    val seenCount: Int,
    val seenAcrossMotion: Boolean,
    val ringStatus: String? = null
)

data class AuracastBroadcastEntry(
    val macAddress: String,
    val broadcastName: String,
    val encrypted: Boolean,
    val standardQuality: Boolean,
    val highQuality: Boolean,
    val rssiDbm: Int,
    val metadataHex: String,
    val lastSeenMs: Long
)

data class ContinuitySighting(
    val macAddress: String,
    val tlvLabel: String,
    val modelHint: String,
    val rssiDbm: Int,
    val rawHex: String,
    val lastSeenMs: Long
)

data class AppleZeroRootUiState(
    // Sub-tab 0: AirPods / Beats
    val apexVerdict: ApexBluetoothVerdict? = null,
    val airPodsScanning: Boolean = false,
    val airPods: AirPodsLiveState = AirPodsLiveState(),
    val airPodsStatus: String = "Tap Scan AirPods (BLE 0x004C/0x07 works on 100% of phones; AAP PSM 0x1001 unlocks ANC on A16 QPR3+ / OOS16 / A17).",

    // Sub-tab 1: Zero-App Bluetooth HID Remote
    val hidRegistered: Boolean = false,
    val hidStatus: String = "Bluetooth HID idle. Start HID mode to pair natively with iPhone, iPad, Mac, Apple TV, or Apple Watch — zero app on Apple side.",
    val hidConnectedHostName: String? = null,
    val hidConnectedHostMac: String? = null,
    val hidBondedHosts: List<HidHostCandidate> = emptyList(),
    val hidClipboardDraft: String = "",

    // Sub-tab 2: Zero-App Tap Drop (NFC HCE Type-4 + Local Wi-Fi Safari Server)
    val dropServerRunning: Boolean = false,
    val dropSessionUrl: String = "",
    val dropSessionToken: String = "",
    val dropNfcHceActive: Boolean = false,
    val dropStatus: String = "Start Local Drop Server, then tap iPhone to the back of this phone (NFC Type 4 NDEF) or scan the QR in iPhone Camera.",
    val dropSharedClipboard: String = "",
    val dropFiles: List<DroppedFileEntry> = emptyList(),
    val dropNfcTapCount: Int = 0,

    // Sub-tab 3: Tracker Radar + Auracast + Continuity
    val radarScanning: Boolean = false,
    val radarStatus: String = "Scans AirTag 1/2, IETF DULT (0xFCB2), Google Find Hub (0xFEAA), SmartTag, Tile, Apple Continuity & Auracast (0x1856).",
    val phoneMotionEvents: Int = 0,
    val trackers: List<TrackedBleDevice> = emptyList(),
    val auracastStreams: List<AuracastBroadcastEntry> = emptyList(),
    val continuityFeed: List<ContinuitySighting> = emptyList()
)
