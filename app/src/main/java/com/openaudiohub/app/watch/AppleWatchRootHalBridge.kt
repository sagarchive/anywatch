package com.openaudiohub.app.watch

import android.content.Context
import android.os.Build
import com.openaudiohub.app.drivers.NativeProtocolBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Capability probe & experimental native Apple Watch transport coordinator for:
 *  - L2CAP BT_CL fixed signaling channel (CID 0x003A)
 *  - uIKE handshake & L2CAP ERTM dynamic channels
 *  - NetworkRelay framing + IPsec/ESP (Class-C / Class-D)
 *  - Persistent pairing record backup/export
 *
 * Strictly read-only environment detection (never exploits or bypasses OS security).
 * On stock, unrooted Android, clearly reports `UNROOTED_STOCK_ANDROID` and runs
 * safe Rust frame staging/dry-run logging into Packet Lab.
 */
class AppleWatchRootHalBridge(private val context: Context) {

    private val prefs = context.getSharedPreferences("openaudiohub_watch_pair_v1", Context.MODE_PRIVATE)
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

    fun probeEnvironment(): RootHalDiagnostics {
        val suCandidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su",
            "/data/adb/ap/bin/su"
        )
        val foundSu = suCandidates.firstOrNull { File(it).exists() }
        // Check for a local custom root BT HAL Unix socket (when user installs a root L2CAP helper daemon)
        val customHalSocket = listOf(
            "/data/local/tmp/openaudiohub_bt_cl.sock",
            "/dev/socket/apple_watch_bt_hal"
        ).any { File(it).exists() }

        val androidVer = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) • ${Build.MANUFACTURER} ${Build.MODEL}"
        val summary = when {
            foundSu != null && customHalSocket ->
                "Root + BT_CL L2CAP HAL socket detected — native CID 0x003A & ERTM tunnel available."
            foundSu != null ->
                "Root binary detected ($foundSu), but custom L2CAP BT_CL HAL daemon socket is not running. BLE 0x004C discovery & Packet Lab staging active."
            else ->
                "Stock unrooted Android — BLE 0x004C Continuity discovery, GATT read, and Rust protocol staging active. Native L2CAP CID 0x003A / ERTM requires a rooted BT HAL."
        }
        return RootHalDiagnostics(
            hasSuBinary = foundSu != null,
            suPath = foundSu,
            hasCustomBtHalSocket = customHalSocket,
            androidVersionLabel = androidVer,
            summary = summary
        )
    }

    /**
     * Stages an experimental native L2CAP BT_CL (0x003A) + NetworkRelay ESP handshake sequence
     * using the zero-panic Rust core, emitting every frame to Packet Lab for inspection/pcapng export.
     */
    suspend fun stageNativeHandshake(
        watch: DiscoveredAppleWatch,
        pairingMode: WatchPairingMode,
        manualPin: String,
        diagnostics: RootHalDiagnostics,
        onStageChanged: (WatchLinkStage, String) -> Unit,
        onPacketLog: (dir: String, proto: String, summary: String, hex: String) -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        if (pairingMode == WatchPairingMode.MANUAL_PIN && !NativeProtocolBridge.validateWatchPin(manualPin)) {
            onStageChanged(WatchLinkStage.AUTH_STAGING, "Enter the valid 6-digit PIN shown on your Apple Watch.")
            return@withContext false
        }

        onStageChanged(
            WatchLinkStage.AUTH_STAGING,
            if (pairingMode == WatchPairingMode.MANUAL_PIN) {
                "Validated 6-digit PIN via Rust core for ${watch.displayName}"
            } else {
                "Optical Particle Cloud selected (clean open-source builds do not bundle proprietary optical firmware tables; use 6-digit manual PIN or preview)"
            }
        )

        // Stage 3: Build canonical L2CAP BT_CL (CID 0x003A) signaling envelope via Rust JNI
        val pinAscii = if (pairingMode == WatchPairingMode.MANUAL_PIN) manualPin.toByteArray() else byteArrayOf(0x00)
        val btClHex = NativeProtocolBridge.buildWatchBtClFrameHex(
            opcode = 0x01,
            flags = if (pairingMode == WatchPairingMode.MANUAL_PIN) 0x02 else 0x01,
            seq = 1,
            payload = pinAscii
        ).orEmpty()
        onStageChanged(WatchLinkStage.L2CAP_BT_CL, "Framed L2CAP BT_CL fixed CID 0x003A signaling packet")
        onPacketLog("TX", "WATCH_BT_CL_003A", "L2CAP BT_CL (CID 0x003A) Init -> ${watch.macAddress}", btClHex)

        // Stage 4/5: Build NetworkRelay Class-C IPsec/ESP envelope via Rust JNI
        val nrHex = NativeProtocolBridge.buildWatchNetworkRelayEspHex(
            linkClass = 3, // Class-C control channel
            espSpi = 0x0A0B0C0D,
            espSeq = 1,
            payload = byteArrayOf(0x60, 0x00, 0x00, 0x00) // Inner IPv6 header marker
        ).orEmpty()
        onPacketLog("TX", "WATCH_NETRELAY_ESP", "NetworkRelay Class-C IPsec/ESP Envelope", nrHex)

        if (watch.isSimulated) {
            onStageChanged(WatchLinkStage.UIKE_HANDSHAKE, "Preview: uIKE PIN/PSK authenticated")
            onStageChanged(WatchLinkStage.NETWORK_RELAY_ESP, "Preview: L2CAP ERTM + NetworkRelay Class-C/D ESP established")
            onStageChanged(WatchLinkStage.IDS_CONNECTED, "Preview: Apple IDS V2 session online (Battery & Face sync active)")
            savePairingRecord(
                WatchPairingBackupRecord(
                    watchMac = watch.macAddress,
                    watchName = watch.displayName,
                    pairedAtMs = System.currentTimeMillis(),
                    pairingMode = pairingMode.name,
                    lastKnownStage = WatchLinkStage.IDS_CONNECTED.name,
                    watchOsHint = "watchOS 26.2 (Preview)"
                )
            )
            return@withContext true
        }

        if (!diagnostics.hasSuBinary || !diagnostics.hasCustomBtHalSocket) {
            onStageChanged(
                WatchLinkStage.L2CAP_BT_CL,
                "Stopped at L2CAP CID 0x003A: stock Android blocks fixed-CID & ERTM sockets. Frames logged to Packet Lab for analysis."
            )
            onPacketLog(
                "WARN",
                "WATCH_HAL",
                "Live L2CAP BT_CL (0x003A) transmission requires a rooted Android Bluetooth HAL daemon.",
                ""
            )
            return@withContext false
        }

        // Root BT HAL socket detected: preserve pairing record & log ready state
        savePairingRecord(
            WatchPairingBackupRecord(
                watchMac = watch.macAddress,
                watchName = watch.displayName,
                pairedAtMs = System.currentTimeMillis(),
                pairingMode = pairingMode.name,
                lastKnownStage = WatchLinkStage.L2CAP_BT_CL.name,
                watchOsHint = "watchOS (Root BT HAL)"
            )
        )
        onStageChanged(
            WatchLinkStage.UIKE_HANDSHAKE,
            "Root BT HAL socket present — BT_CL 0x003A frame ready for uIKE exchange."
        )
        true
    }

    fun savePairingRecord(record: WatchPairingBackupRecord) {
        prefs.edit().putString("active_watch_record", json.encodeToString(record)).apply()
    }

    fun loadPairingRecord(): WatchPairingBackupRecord? {
        val raw = prefs.getString("active_watch_record", null) ?: return null
        return runCatching { json.decodeFromString<WatchPairingBackupRecord>(raw) }.getOrNull()
    }

    fun exportPairingRecordJson(): File? {
        val record = loadPairingRecord() ?: return null
        return try {
            val dir = File(context.cacheDir, "pcapng").apply { mkdirs() }
            val out = File(dir, "apple_watch_pairing_backup_${System.currentTimeMillis()}.json")
            out.writeText(json.encodeToString(record))
            out
        } catch (_: Exception) {
            null
        }
    }
}
