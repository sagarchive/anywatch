package com.openaudiohub.app.drivers

import com.openaudiohub.app.data.AncMode
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

data class DriverCommandResult(
    val protocolName: String,
    val transport: String, // "RFCOMM" | "GATT" | "USB_HID" | "SYSTEM_AUDIOFX"
    val serviceUuid: UUID?,
    val payloadHex: String,
    val description: String,
    val supported: Boolean = true,
    val maturity: CommandMaturity = CommandMaturity.VERIFIED,
    val fromRustCore: Boolean = false
)

interface HeadphoneDriver {
    val protocolFamily: String
    val displayName: String
    val serviceUuid: UUID?
    val maturity: CommandMaturity

    fun buildInitHandshake(): DriverCommandResult?
    fun buildAncCommand(mode: AncMode, ambientLevel: Int = 20): DriverCommandResult
    fun buildEqPresetCommand(presetIndex: Int): DriverCommandResult
    fun buildBatteryQuery(dualBud: Boolean = true): DriverCommandResult
    fun decodeRx(rawBytes: ByteArray): DecodedRxEvent
}

internal fun ByteArray.toHexString(): String =
    joinToString(" ") { "%02X".format(it) }

/**
 * Unified Rust-backed HeadphoneDriver delegating canonical wire framing, byte-stuffing,
 * CRC16/checksums, and RX telemetry parsing to `crates/audio-driver-core` via JNI.
 */
class RustBackedHeadphoneDriver(
    override val protocolFamily: String,
    override val displayName: String,
    override val serviceUuid: UUID?,
    override val maturity: CommandMaturity = CommandMaturity.VERIFIED
) : HeadphoneDriver {
    private val seqCounter = AtomicInteger(0)

    private fun nextSeq(): Int = seqCounter.getAndIncrement() and 0xFF

    override fun buildInitHandshake(): DriverCommandResult? =
        NativeProtocolBridge.buildInitHandshake(protocolFamily, nextSeq())

    override fun buildAncCommand(mode: AncMode, ambientLevel: Int): DriverCommandResult {
        NativeProtocolBridge.buildAncCommand(protocolFamily, mode, ambientLevel, nextSeq())
            ?.let { return it }

        // Safe graceful degradation if native .so has not been built in a local IDE preview
        return DriverCommandResult(
            protocolName = displayName,
            transport = if (serviceUuid == null) "SYSTEM_AUDIOFX" else "RFCOMM",
            serviceUuid = serviceUuid,
            payloadHex = "",
            description = "Native Rust core (.so) required for live wire framing; use Control Cheat-Sheet",
            supported = false,
            maturity = maturity,
            fromRustCore = false
        )
    }

    override fun buildEqPresetCommand(presetIndex: Int): DriverCommandResult {
        NativeProtocolBridge.buildEqPresetCommand(protocolFamily, presetIndex, nextSeq())
            ?.let { return it }

        return DriverCommandResult(
            protocolName = displayName,
            transport = "SYSTEM_AUDIOFX",
            serviceUuid = null,
            payloadHex = "AUDIOFX_EQ_PRESET_$presetIndex",
            description = "Applied via Android DynamicsProcessing 10-Band Parametric EQ (#$presetIndex)",
            supported = true,
            maturity = CommandMaturity.VERIFIED,
            fromRustCore = false
        )
    }

    override fun buildBatteryQuery(dualBud: Boolean): DriverCommandResult {
        NativeProtocolBridge.buildBatteryQuery(protocolFamily, dualBud, nextSeq())
            ?.let { return it }

        return DriverCommandResult(
            protocolName = displayName,
            transport = if (serviceUuid != null) "GATT" else "SYSTEM_AUDIOFX",
            serviceUuid = serviceUuid,
            payloadHex = "",
            description = "Standard BLE Battery Service Read (0x180F / 0x2A19)",
            supported = serviceUuid != null,
            maturity = maturity,
            fromRustCore = false
        )
    }

    override fun decodeRx(rawBytes: ByteArray): DecodedRxEvent =
        NativeProtocolBridge.decodeRxFrame(protocolFamily, rawBytes)
}

object DriverRegistry {
    private val drivers: Map<String, HeadphoneDriver> = mapOf(
        "SONY_MDR_V2" to RustBackedHeadphoneDriver(
            "SONY_MDR_V2",
            "Sony MDR v2 (RFCOMM)",
            UUID.fromString("96CC203E-5068-46AD-B32D-E316F5E069BA")
        ),
        "SONY_MDR_V1" to RustBackedHeadphoneDriver(
            "SONY_MDR_V1",
            "Sony MDR v1 (RFCOMM)",
            UUID.fromString("96CC203E-5068-46AD-B32D-E316F5E069BA")
        ),
        "SAMSUNG_SPP_BUDS" to RustBackedHeadphoneDriver(
            "SAMSUNG_SPP_BUDS",
            "Samsung Buds SPP (RFCOMM)",
            UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        ),
        "HARMAN_JBL_GATT" to RustBackedHeadphoneDriver(
            "HARMAN_JBL_GATT",
            "Harman / JBL / AKG GATT",
            UUID.fromString("65786365-6C70-6F69-6E74-2E636F6D0000")
        ),
        "QUALCOMM_GAIA_V3" to RustBackedHeadphoneDriver(
            "QUALCOMM_GAIA_V3",
            "Qualcomm GAIA v3 (GATT/RFCOMM)",
            UUID.fromString("00001100-D102-11E1-9B23-00025B00A5A5")
        ),
        "SENNHEISER_GAIA" to RustBackedHeadphoneDriver(
            "SENNHEISER_GAIA",
            "Sennheiser GAIA v3 (GATT/RFCOMM)",
            UUID.fromString("00001100-D102-11E1-9B23-00025B00A5A5")
        ),
        "BOSE_BMAP" to RustBackedHeadphoneDriver(
            "BOSE_BMAP",
            "Bose BMAP (RFCOMM)",
            UUID.fromString("D417C028-9818-4354-99D1-2AC09D074591")
        ),
        "SOUNDCORE_A39XX" to RustBackedHeadphoneDriver(
            "SOUNDCORE_A39XX",
            "Soundcore A39xx (RFCOMM/GATT)",
            UUID.fromString("011CF595-E056-4A4E-B85B-9E8861A9D366")
        ),
        "NOTHING_RFCOMM" to RustBackedHeadphoneDriver(
            "NOTHING_RFCOMM",
            "Nothing / CMF RFCOMM",
            UUID.fromString("AEAC4A03-DFF5-498F-843A-34487CF133EB"),
            CommandMaturity.EXPERIMENTAL
        ),
        "OPLUS_HEYMELODY" to RustBackedHeadphoneDriver(
            "OPLUS_HEYMELODY",
            "Oplus / HeyMelody (EXPERIMENTAL)",
            UUID.fromString("00001101-0000-1000-8000-00805F9B34FB"),
            CommandMaturity.EXPERIMENTAL
        ),
        "HUAWEI_HILINK" to RustBackedHeadphoneDriver(
            "HUAWEI_HILINK",
            "Huawei HiLink (EXPERIMENTAL)",
            UUID.fromString("00001101-0000-1000-8000-00805F9B34FB"),
            CommandMaturity.EXPERIMENTAL
        ),
        "XIAOMI_MMA" to RustBackedHeadphoneDriver(
            "XIAOMI_MMA",
            "Xiaomi MMA (EXPERIMENTAL)",
            UUID.fromString("0000FD2D-0000-1000-8000-00805F9B34FB"),
            CommandMaturity.EXPERIMENTAL
        ),
        "USB_HID_GAMING" to RustBackedHeadphoneDriver(
            "USB_HID_GAMING",
            "USB-C 2.4 GHz Gaming Dongle HID",
            null
        ),
        "PASSIVE_WIRED" to RustBackedHeadphoneDriver(
            "PASSIVE_WIRED",
            "Passive Wired + System Parametric EQ",
            null
        ),
        "STANDARD_BLE_HFP" to RustBackedHeadphoneDriver(
            "STANDARD_BLE_HFP",
            "Standard BLE/HFP + System DSP",
            UUID.fromString("0000180F-0000-1000-8000-00805F9B34FB")
        )
    )

    fun resolve(protocolFamily: String): HeadphoneDriver =
        drivers[protocolFamily] ?: drivers.getValue("STANDARD_BLE_HFP")

    fun allFamilies(): List<String> = drivers.keys.toList()
}
