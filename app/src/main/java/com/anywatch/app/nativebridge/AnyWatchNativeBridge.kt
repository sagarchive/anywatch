package com.anywatch.app.nativebridge

/**
 * JNI bridge to `#![forbid(unsafe_code)] anywatch-core` (via `libanywatch_jni.so`).
 * Single canonical source of truth for Apple Watch wire protocols, Optical Cloud chroma
 * demodulation, AirPods BLE+AAP, Apple HID Remote, NFC Type-4 NDEF, and Tracker/Auracast radar.
 */
object AnyWatchNativeBridge {
    @Volatile
    var isNativeLoaded: Boolean = false
        private set

    init {
        isNativeLoaded = try {
            System.loadLibrary("anywatch_jni")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    // --- Apple Watch Native Connection ---
    @JvmStatic external fun nativeDecodeAppleContinuity(mfgData: ByteArray): String
    @JvmStatic external fun nativeBuildWatchBtClFrame(opcode: Int, flags: Int, seq: Int, payload: ByteArray): String
    @JvmStatic external fun nativeBuildWatchNetworkRelayEsp(linkClass: Int, espSpi: Int, espSeq: Int, payload: ByteArray): String
    @JvmStatic external fun nativeValidateWatchPin(pin: String): Boolean
    @JvmStatic external fun nativeAnalyzeOpticalChromaBatch(gridSize: Int, cbBytes: ByteArray, crBytes: ByteArray): String
    @JvmStatic external fun nativeRunOpticalSelfTest(gridSize: Int, frameCount: Int): String
    @JvmStatic external fun nativeWrapL2capOverH4Acl(connHandle: Int, l2capCid: Int, payload: ByteArray): String
    @JvmStatic external fun nativeDecodeH4Packet(rawBytes: ByteArray): String
    @JvmStatic external fun nativeBuildRtl8761PatchChunk(chunkIndex: Int, isLast: Boolean, chunkData: ByteArray): String
    @JvmStatic external fun nativeDissectWatchLayer(layerName: String, rawBytes: ByteArray): String
    @JvmStatic external fun nativeBuildSampleWatchPacket(layerName: String): String

    // --- Zero-Root, Zero-ADB, Zero-Cable, Zero-Apple-App Ecosystem ---
    @JvmStatic external fun nativeDecodeAirPodsProximity(mfgData: ByteArray): String
    @JvmStatic external fun nativeBuildAirPodsAapCommand(cmdKind: String, argValue: Int): String
    @JvmStatic external fun nativeDecodeAirPodsAapEvent(rawBytes: ByteArray): String
    @JvmStatic external fun nativeDecodeTrackerFrame(sourceUuid16: Int, rawBytes: ByteArray): String
    @JvmStatic external fun nativeDecodeAuracastPba(serviceData: ByteArray, nameHint: String): String
    @JvmStatic external fun nativeGetAppleHidDescriptor(): String
    @JvmStatic external fun nativeEncodeHidTextReports(text: String): String
    @JvmStatic external fun nativeEncodeHidShortcut(shortcutName: String): String
    @JvmStatic external fun nativeEncodeHidConsumer(usageName: String): String
    @JvmStatic external fun nativeEncodeHidMouse(buttons: Int, dx: Int, dy: Int, wheel: Int, hwheel: Int): String
    @JvmStatic external fun nativeBuildNdefUriFile(uri: String): String
    @JvmStatic external fun nativeProcessNfcType4Apdu(selectedFile: Int, ndefFile: ByteArray, commandApdu: ByteArray): String

    data class OpticalDemodResult(
        val gridSize: Int,
        val frameCount: Int,
        val snrScore: Int,
        val locked: Boolean,
        val bitPayloadHex: String,
        val heatmap: IntArray
    )

    data class AppleContinuityDecoded(
        val tlvType: Int,
        val tlvLabel: String,
        val isWatchCandidate: Boolean,
        val inPairingSetupMode: Boolean,
        val modelHint: String,
        val batteryHintPercent: Int?
    )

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

    fun decodeAppleContinuity(mfgData: ByteArray): AppleContinuityDecoded? {
        if (!isNativeLoaded) return null
        val p = nativeDecodeAppleContinuity(mfgData).split("|")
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

    fun buildWatchBtClFrameHex(opcode: Int, flags: Int, seq: Int, payload: ByteArray): String? =
        if (isNativeLoaded) nativeBuildWatchBtClFrame(opcode, flags, seq, payload) else null

    fun buildWatchNetworkRelayEspHex(linkClass: Int, espSpi: Int, espSeq: Int, payload: ByteArray): String? =
        if (isNativeLoaded) nativeBuildWatchNetworkRelayEsp(linkClass, espSpi, espSeq, payload) else null

    fun validateWatchPin(pin: String): Boolean =
        if (isNativeLoaded) nativeValidateWatchPin(pin)
        else pin.trim().length == 6 && pin.trim().all { it.isDigit() }

    fun analyzeOpticalChromaBatch(gridSize: Int, cbBytes: ByteArray, crBytes: ByteArray): OpticalDemodResult? =
        if (isNativeLoaded) parseOpticalWire(nativeAnalyzeOpticalChromaBatch(gridSize, cbBytes, crBytes)) else null

    fun runOpticalSelfTest(gridSize: Int = 16, frameCount: Int = 24): OpticalDemodResult? =
        if (isNativeLoaded) parseOpticalWire(nativeRunOpticalSelfTest(gridSize, frameCount)) else null

    fun wrapL2capOverH4AclHex(connHandle: Int, l2capCid: Int, payload: ByteArray): String? =
        if (isNativeLoaded) nativeWrapL2capOverH4Acl(connHandle, l2capCid, payload) else null

    fun decodeH4Packet(rawBytes: ByteArray): String =
        if (isNativeLoaded) nativeDecodeH4Packet(rawBytes) else "ERR|Rust JNI not loaded"

    fun buildRtl8761PatchChunkHex(chunkIndex: Int, isLast: Boolean, chunkData: ByteArray): String? =
        if (isNativeLoaded) nativeBuildRtl8761PatchChunk(chunkIndex, isLast, chunkData) else null

    fun dissectWatchLayer(layerName: String, rawBytes: ByteArray): String =
        if (isNativeLoaded) nativeDissectWatchLayer(layerName, rawBytes) else "ERR|Rust JNI not loaded"

    fun buildSampleWatchPacketHex(layerName: String): String? =
        if (isNativeLoaded) nativeBuildSampleWatchPacket(layerName) else null

    private fun parseOpticalWire(wire: String): OpticalDemodResult? {
        val p = wire.split("|")
        if (p.size < 7 || p[0] != "OK") return null
        val heat = p[6].trim().split(" ").filter { it.length == 2 }
            .map { it.toIntOrNull(16) ?: 0 }.toIntArray()
        return OpticalDemodResult(
            gridSize = p[1].toIntOrNull() ?: 16,
            frameCount = p[2].toIntOrNull() ?: 0,
            snrScore = p[3].toIntOrNull() ?: 0,
            locked = p[4] == "1",
            bitPayloadHex = p[5],
            heatmap = heat
        )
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
        return if (hex.isBlank()) null else hex to hexToBytes(hex)
    }

    fun decodeAirPodsAapEvent(rawBytes: ByteArray): String =
        if (isNativeLoaded) nativeDecodeAirPodsAapEvent(rawBytes) else "ERR|Rust JNI not loaded"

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
        return if (raw.isBlank()) emptyList() else raw.split(";").filter { it.isNotBlank() }.map { hexToBytes(it) }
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
