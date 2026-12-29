package com.openaudiohub.app.drivers

import com.openaudiohub.app.data.AncMode
import com.openaudiohub.app.data.BatteryTelemetry
import java.util.UUID

enum class CommandMaturity {
    VERIFIED,
    EXPERIMENTAL
}

sealed class DecodedRxEvent {
    data class Battery(val telemetry: BatteryTelemetry) : DecodedRxEvent()
    data class AncState(val mode: AncMode, val ambientLevel: Int?) : DecodedRxEvent()
    data class Ack(val seqNo: Int) : DecodedRxEvent()
    data class ProtocolInfo(val version: String, val ackSeqNeeded: Int?) : DecodedRxEvent()
    data class SupportedFeatures(val vendorHex: String, val features: List<String>) : DecodedRxEvent()
    data class Unknown(val summary: String) : DecodedRxEvent()
    data class Error(val message: String) : DecodedRxEvent()
}

/**
 * JNI bridge to the canonical `#![forbid(unsafe_code)]` Rust crate (`crates/audio-driver-core`
 * via `crates/audio-driver-jni` -> `libaudio_driver_jni.so`).
 */
object NativeProtocolBridge {
    @Volatile
    var isNativeLoaded: Boolean = false
        private set

    init {
        isNativeLoaded = try {
            System.loadLibrary("audio_driver_jni")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    @JvmStatic
    external fun nativeBuildAncCommand(
        protocolFamily: String,
        modeCode: Int,
        ambientLevel: Int,
        seqNo: Int
    ): String

    @JvmStatic
    external fun nativeBuildEqPresetCommand(
        protocolFamily: String,
        presetIndex: Int,
        seqNo: Int
    ): String

    @JvmStatic
    external fun nativeBuildBatteryQuery(
        protocolFamily: String,
        dualBud: Boolean,
        seqNo: Int
    ): String

    @JvmStatic
    external fun nativeBuildInitHandshake(
        protocolFamily: String,
        seqNo: Int
    ): String

    @JvmStatic
    external fun nativeDecodeRxFrame(
        protocolFamily: String,
        rawBytes: ByteArray
    ): String

    @JvmStatic
    external fun nativeBuildSonyAck(nextExpectedSeq: Int): String

    @JvmStatic
    external fun nativeBuildUsbHidQuery(vendorId: Int): String

    @JvmStatic
    external fun nativeDecodeUsbHidReport(vendorId: Int, rawBytes: ByteArray): String

    @JvmStatic
    external fun nativeDecodeAppleContinuity(mfgData: ByteArray): String

    @JvmStatic
    external fun nativeBuildWatchBtClFrame(opcode: Int, flags: Int, seq: Int, payload: ByteArray): String

    @JvmStatic
    external fun nativeBuildWatchNetworkRelayEsp(
        linkClass: Int,
        espSpi: Int,
        espSeq: Int,
        payload: ByteArray
    ): String

    @JvmStatic
    external fun nativeValidateWatchPin(pin: String): Boolean

    @JvmStatic
    external fun nativeAnalyzeOpticalChromaBatch(
        gridSize: Int,
        cbBytes: ByteArray,
        crBytes: ByteArray
    ): String

    @JvmStatic
    external fun nativeRunOpticalSelfTest(gridSize: Int, frameCount: Int): String

    @JvmStatic
    external fun nativeWrapL2capOverH4Acl(connHandle: Int, l2capCid: Int, payload: ByteArray): String

    @JvmStatic
    external fun nativeDecodeH4Packet(rawBytes: ByteArray): String

    @JvmStatic
    external fun nativeBuildRtl8761PatchChunk(
        chunkIndex: Int,
        isLast: Boolean,
        chunkData: ByteArray
    ): String

    @JvmStatic
    external fun nativeDissectWatchLayer(layerName: String, rawBytes: ByteArray): String

    @JvmStatic
    external fun nativeBuildSampleWatchPacket(layerName: String): String

    // Zero-Root, Zero-ADB, Zero-Cable, Zero-Apple-App Ecosystem JNI Bridges
    @JvmStatic
    external fun nativeDecodeAirPodsProximity(mfgData: ByteArray): String

    @JvmStatic
    external fun nativeBuildAirPodsAapCommand(cmdKind: String, argValue: Int): String

    @JvmStatic
    external fun nativeDecodeAirPodsAapEvent(rawBytes: ByteArray): String

    @JvmStatic
    external fun nativeDecodeTrackerFrame(sourceUuid16: Int, rawBytes: ByteArray): String

    @JvmStatic
    external fun nativeDecodeAuracastPba(serviceData: ByteArray, nameHint: String): String

    @JvmStatic
    external fun nativeGetAppleHidDescriptor(): String

    @JvmStatic
    external fun nativeEncodeHidTextReports(text: String): String

    @JvmStatic
    external fun nativeEncodeHidShortcut(shortcutName: String): String

    @JvmStatic
    external fun nativeEncodeHidConsumer(usageName: String): String

    @JvmStatic
    external fun nativeEncodeHidMouse(buttons: Int, dx: Int, dy: Int, wheel: Int, hwheel: Int): String

    @JvmStatic
    external fun nativeBuildNdefUriFile(uri: String): String

    @JvmStatic
    external fun nativeProcessNfcType4Apdu(selectedFile: Int, ndefFile: ByteArray, commandApdu: ByteArray): String

    data class OpticalDemodResult(
        val gridSize: Int,
        val frameCount: Int,
        val snrScore: Int,
        val locked: Boolean,
        val bitPayloadHex: String,
        val heatmap: IntArray
    )

    fun analyzeOpticalChromaBatch(
        gridSize: Int,
        cbBytes: ByteArray,
        crBytes: ByteArray
    ): OpticalDemodResult? {
        if (!isNativeLoaded) return null
        return parseOpticalWire(nativeAnalyzeOpticalChromaBatch(gridSize, cbBytes, crBytes))
    }

    fun runOpticalSelfTest(gridSize: Int = 16, frameCount: Int = 24): OpticalDemodResult? {
        if (!isNativeLoaded) return null
        return parseOpticalWire(nativeRunOpticalSelfTest(gridSize, frameCount))
    }

    fun wrapL2capOverH4AclHex(connHandle: Int, l2capCid: Int, payload: ByteArray): String? {
        if (!isNativeLoaded) return null
        return nativeWrapL2capOverH4Acl(connHandle, l2capCid, payload)
    }

    fun decodeH4Packet(rawBytes: ByteArray): String {
        if (!isNativeLoaded) return "ERR|Rust JNI not loaded"
        return nativeDecodeH4Packet(rawBytes)
    }

    fun buildRtl8761PatchChunkHex(chunkIndex: Int, isLast: Boolean, chunkData: ByteArray): String? {
        if (!isNativeLoaded) return null
        return nativeBuildRtl8761PatchChunk(chunkIndex, isLast, chunkData)
    }

    fun dissectWatchLayer(layerName: String, rawBytes: ByteArray): String {
        if (!isNativeLoaded) return "ERR|Rust JNI not loaded"
        return nativeDissectWatchLayer(layerName, rawBytes)
    }

    fun buildSampleWatchPacketHex(layerName: String): String? {
        if (!isNativeLoaded) return null
        return nativeBuildSampleWatchPacket(layerName)
    }

    private fun parseOpticalWire(wire: String): OpticalDemodResult? {
        val p = wire.split("|")
        if (p.size < 7 || p[0] != "OK") return null
        val heatBytes = p[6].trim().split(" ").filter { it.length == 2 }
            .map { it.toIntOrNull(16) ?: 0 }.toIntArray()
        return OpticalDemodResult(
            gridSize = p[1].toIntOrNull() ?: 16,
            frameCount = p[2].toIntOrNull() ?: 0,
            snrScore = p[3].toIntOrNull() ?: 0,
            locked = p[4] == "1",
            bitPayloadHex = p[5],
            heatmap = heatBytes
        )
    }

    data class AppleContinuityDecoded(
        val tlvType: Int,
        val tlvLabel: String,
        val isWatchCandidate: Boolean,
        val inPairingSetupMode: Boolean,
        val modelHint: String,
        val batteryHintPercent: Int?
    )

    fun decodeAppleContinuity(mfgData: ByteArray): AppleContinuityDecoded? {
        if (!isNativeLoaded) return null
        val wire = nativeDecodeAppleContinuity(mfgData)
        val p = wire.split("|")
        if (p.size < 7 || p[0] != "OK") return null
        return AppleContinuityDecoded(
            tlvType = p[1].toIntOrNull() ?: 0,
            tlvLabel = p[2],
            isWatchCandidate = p[3] == "1",
            inPairingSetupMode = p[4] == "1",
            modelHint = p[5],
            batteryHintPercent = p[6].toIntOrNull()
        )
    }

    fun buildWatchBtClFrameHex(opcode: Int, flags: Int, seq: Int, payload: ByteArray): String? {
        if (!isNativeLoaded) return null
        return nativeBuildWatchBtClFrame(opcode, flags, seq, payload)
    }

    fun buildWatchNetworkRelayEspHex(linkClass: Int, espSpi: Int, espSeq: Int, payload: ByteArray): String? {
        if (!isNativeLoaded) return null
        return nativeBuildWatchNetworkRelayEsp(linkClass, espSpi, espSeq, payload)
    }

    fun validateWatchPin(pin: String): Boolean {
        if (isNativeLoaded) return nativeValidateWatchPin(pin)
        return pin.trim().length == 6 && pin.trim().all { it.isDigit() }
    }

    fun buildAncCommand(
        protocolFamily: String,
        mode: AncMode,
        ambientLevel: Int = 20,
        seqNo: Int = 0
    ): DriverCommandResult? {
        if (!isNativeLoaded) return null
        val modeCode = when (mode) {
            AncMode.OFF -> 0
            AncMode.ANC_ON -> 1
            AncMode.TRANSPARENCY -> 2
        }
        return parseCommandWire(nativeBuildAncCommand(protocolFamily, modeCode, ambientLevel, seqNo))
    }

    fun buildEqPresetCommand(
        protocolFamily: String,
        presetIndex: Int,
        seqNo: Int = 0
    ): DriverCommandResult? {
        if (!isNativeLoaded) return null
        return parseCommandWire(nativeBuildEqPresetCommand(protocolFamily, presetIndex, seqNo))
    }

    fun buildBatteryQuery(
        protocolFamily: String,
        dualBud: Boolean = true,
        seqNo: Int = 0
    ): DriverCommandResult? {
        if (!isNativeLoaded) return null
        return parseCommandWire(nativeBuildBatteryQuery(protocolFamily, dualBud, seqNo))
    }

    fun buildInitHandshake(protocolFamily: String, seqNo: Int = 0): DriverCommandResult? {
        if (!isNativeLoaded) return null
        val raw = nativeBuildInitHandshake(protocolFamily, seqNo)
        if (raw.isBlank()) return null
        return parseCommandWire(raw)
    }

    fun decodeRxFrame(protocolFamily: String, rawBytes: ByteArray): DecodedRxEvent {
        if (!isNativeLoaded) {
            return DecodedRxEvent.Unknown("Native Rust JNI library not loaded (${rawBytes.size}B)")
        }
        return parseDecodedEventWire(nativeDecodeRxFrame(protocolFamily, rawBytes))
    }

    fun buildSonyAckHex(nextExpectedSeq: Int): String? {
        if (!isNativeLoaded) return null
        return nativeBuildSonyAck(nextExpectedSeq and 1)
    }

    fun buildUsbHidQueryHex(vendorId: Int): String? {
        if (!isNativeLoaded) return null
        return nativeBuildUsbHidQuery(vendorId)
    }

    fun decodeUsbHidReport(vendorId: Int, rawBytes: ByteArray): DecodedRxEvent {
        if (!isNativeLoaded) {
            return DecodedRxEvent.Unknown("Native Rust JNI library not loaded (${rawBytes.size}B)")
        }
        return parseDecodedEventWire(nativeDecodeUsbHidReport(vendorId, rawBytes))
    }

    private fun parseCommandWire(wire: String): DriverCommandResult? {
        val parts = wire.split("|")
        if (parts.size < 7) return null
        val uuid = parts[2].takeIf { it.isNotBlank() }?.let {
            runCatching { UUID.fromString(it) }.getOrNull()
        }
        val maturity = if (parts[6] == "EXPERIMENTAL") {
            CommandMaturity.EXPERIMENTAL
        } else {
            CommandMaturity.VERIFIED
        }
        return DriverCommandResult(
            protocolName = parts[0],
            transport = parts[1],
            serviceUuid = uuid,
            payloadHex = parts[3],
            description = parts[4],
            supported = parts[5] == "1",
            maturity = maturity,
            fromRustCore = true
        )
    }

    private fun parseDecodedEventWire(wire: String): DecodedRxEvent {
        val p = wire.split("|")
        if (p.size < 2) return DecodedRxEvent.Error("Malformed native response")
        if (p[0] == "ERR") return DecodedRxEvent.Error(p[1])
        return when (p[1]) {
            "BATTERY" -> DecodedRxEvent.Battery(
                BatteryTelemetry(
                    single = p.getOrNull(2)?.toIntOrNull(),
                    left = p.getOrNull(3)?.toIntOrNull(),
                    right = p.getOrNull(4)?.toIntOrNull(),
                    case = p.getOrNull(5)?.toIntOrNull(),
                    charging = p.getOrNull(6)?.takeIf { it.isNotBlank() }?.let { it == "1" }
                )
            )
            "ANC" -> {
                val mode = when (p.getOrNull(2)) {
                    "ANC_ON" -> AncMode.ANC_ON
                    "TRANSPARENCY" -> AncMode.TRANSPARENCY
                    else -> AncMode.OFF
                }
                DecodedRxEvent.AncState(mode, p.getOrNull(3)?.toIntOrNull())
            }
            "ACK" -> DecodedRxEvent.Ack(p.getOrNull(2)?.toIntOrNull() ?: 0)
            "PROTO_INFO" -> DecodedRxEvent.ProtocolInfo(
                version = p.getOrNull(2) ?: "Unknown",
                ackSeqNeeded = p.getOrNull(3)?.toIntOrNull()
            )
            "FEATURES" -> DecodedRxEvent.SupportedFeatures(
                vendorHex = p.getOrNull(2) ?: "0x001D",
                features = p.getOrNull(3)?.split(",")?.filter { it.isNotBlank() } ?: emptyList()
            )
            else -> DecodedRxEvent.Unknown(p.getOrNull(2) ?: "Unknown frame")
        }
    }

    // =========================================================================
    // Typed Kotlin Wrappers: Zero-Root, Zero-Apple-App Ecosystem Suite
    // =========================================================================

    data class AirPodsProximityDecoded(
        val modelIdHex: String,
        val modelName: String,
        val isSingleHeadset: Boolean,
        val leftPercent: Int?,
        val rightPercent: Int?,
        val casePercent: Int?,
        val leftCharging: Boolean,
        val rightCharging: Boolean,
        val caseCharging: Boolean,
        val leftInEar: Boolean,
        val rightInEar: Boolean,
        val lidOpen: Boolean
    )

    data class TrackerDecoded(
        val ecosystemCode: String,
        val ecosystemLabel: String,
        val deviceKind: String,
        val separatedFromOwner: Boolean,
        val canNonOwnerRing: Boolean,
        val batteryState: String,
        val fingerprintHex: String
    )

    data class AuracastBroadcastDecoded(
        val encrypted: Boolean,
        val standardQuality: Boolean,
        val highQuality: Boolean,
        val broadcastName: String,
        val metadataHex: String
    )

    fun hexToBytes(hex: String): ByteArray {
        val tokens = hex.trim().split(Regex("""\s+""")).filter { it.length == 2 }
        return ByteArray(tokens.size) { tokens[it].toIntOrNull(16)?.toByte() ?: 0 }
    }

    fun decodeAirPodsProximity(mfgData: ByteArray): AirPodsProximityDecoded? {
        if (!isNativeLoaded) return null
        val p = nativeDecodeAirPodsProximity(mfgData).split("|")
        if (p.size < 13 || p[0] != "OK") return null
        return AirPodsProximityDecoded(
            modelIdHex = p[1],
            modelName = p[2],
            isSingleHeadset = p[3] == "1",
            leftPercent = p[4].toIntOrNull(),
            rightPercent = p[5].toIntOrNull(),
            casePercent = p[6].toIntOrNull(),
            leftCharging = p[7] == "1",
            rightCharging = p[8] == "1",
            caseCharging = p[9] == "1",
            leftInEar = p[10] == "1",
            rightInEar = p[11] == "1",
            lidOpen = p[12] == "1"
        )
    }

    fun buildAirPodsAapCommandBytes(cmdKind: String, argValue: Int = 0): Pair<String, ByteArray>? {
        if (!isNativeLoaded) return null
        val hex = nativeBuildAirPodsAapCommand(cmdKind, argValue)
        if (hex.isBlank()) return null
        return hex to hexToBytes(hex)
    }

    fun decodeAirPodsAapEvent(rawBytes: ByteArray): String {
        if (!isNativeLoaded) return "ERR|Rust JNI not loaded"
        return nativeDecodeAirPodsAapEvent(rawBytes)
    }

    fun decodeTrackerFrame(sourceUuid16: Int, rawBytes: ByteArray): TrackerDecoded? {
        if (!isNativeLoaded) return null
        val p = nativeDecodeTrackerFrame(sourceUuid16, rawBytes).split("|")
        if (p.size < 8 || p[0] != "OK") return null
        return TrackerDecoded(
            ecosystemCode = p[1],
            ecosystemLabel = p[2],
            deviceKind = p[3],
            separatedFromOwner = p[4] == "1",
            canNonOwnerRing = p[5] == "1",
            batteryState = p[6],
            fingerprintHex = p[7]
        )
    }

    fun decodeAuracastPba(serviceData: ByteArray, nameHint: String = ""): AuracastBroadcastDecoded? {
        if (!isNativeLoaded) return null
        val p = nativeDecodeAuracastPba(serviceData, nameHint).split("|")
        if (p.size < 6 || p[0] != "OK") return null
        return AuracastBroadcastDecoded(
            encrypted = p[1] == "1",
            standardQuality = p[2] == "1",
            highQuality = p[3] == "1",
            broadcastName = p[4],
            metadataHex = p[5]
        )
    }

    fun getAppleHidDescriptorBytes(): ByteArray? {
        if (!isNativeLoaded) return null
        val hex = nativeGetAppleHidDescriptor()
        return if (hex.isBlank()) null else hexToBytes(hex)
    }

    fun encodeHidTextReports(text: String): List<ByteArray> {
        if (!isNativeLoaded) return emptyList()
        val raw = nativeEncodeHidTextReports(text)
        if (raw.isBlank()) return emptyList()
        return raw.split(";").filter { it.isNotBlank() }.map { hexToBytes(it) }
    }

    fun encodeHidShortcutBytes(shortcutName: String): ByteArray? {
        if (!isNativeLoaded) return null
        val hex = nativeEncodeHidShortcut(shortcutName)
        return if (hex.isBlank()) null else hexToBytes(hex)
    }

    fun encodeHidConsumerBytes(usageName: String): ByteArray? {
        if (!isNativeLoaded) return null
        val hex = nativeEncodeHidConsumer(usageName)
        return if (hex.isBlank()) null else hexToBytes(hex)
    }

    fun encodeHidMouseBytes(buttons: Int, dx: Int, dy: Int, wheel: Int = 0, hwheel: Int = 0): ByteArray? {
        if (!isNativeLoaded) return null
        val hex = nativeEncodeHidMouse(buttons, dx, dy, wheel, hwheel)
        return if (hex.isBlank()) null else hexToBytes(hex)
    }

    fun buildNdefUriFileBytes(uri: String): ByteArray? {
        if (!isNativeLoaded) return null
        val hex = nativeBuildNdefUriFile(uri)
        return if (hex.isBlank()) null else hexToBytes(hex)
    }

    fun processNfcType4Apdu(selectedFile: Int, ndefFile: ByteArray, commandApdu: ByteArray): Pair<Int, ByteArray> {
        if (!isNativeLoaded) return selectedFile to byteArrayOf(0x6F, 0x00)
        val raw = nativeProcessNfcType4Apdu(selectedFile, ndefFile, commandApdu)
        val p = raw.split("|")
        if (p.size < 2) return selectedFile to byteArrayOf(0x6F, 0x00)
        return (p[0].toIntOrNull() ?: selectedFile) to hexToBytes(p[1])
    }
}
