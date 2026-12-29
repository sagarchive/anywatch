package com.openaudiohub.app.data

import kotlinx.serialization.Serializable

@Serializable
data class HeadphoneDatabase(
    val schemaVersion: Int,
    val generatedDate: String,
    val brandCount: Int,
    val modelCount: Int,
    val brands: List<BrandSummary>,
    val models: List<HeadphoneModel>
)

@Serializable
data class BrandSummary(
    val id: Int,
    val name: String,
    val modelCount: Int
)

@Serializable
data class HeadphoneModel(
    val id: String,
    val brandId: Int,
    val brand: String,
    val modelName: String,
    val modelNumber: String,
    val formFactor: String,
    val year: String,
    val anc: String,
    val callNc: String,
    val transparency: String,
    val controlHardware: String,
    val controlMapping: String,
    val spatialAudio: String,
    val connectivityCodecs: String,
    val keyExtras: String,
    val hasAnc: Boolean,
    val hasTransparency: Boolean,
    val hasSpatial: Boolean,
    val hasHeadTracking: Boolean,
    val isWireless: Boolean,
    val hasUsbDongle: Boolean = false,
    val codecs: List<String>,
    val protocolFamily: String,
    val aliases: List<String> = emptyList()
)

@Serializable
data class AutoEqDatabase(
    val schemaVersion: Int,
    val bandsHz: List<Int>,
    val defaultsByFormFactor: Map<String, AutoEqCurvePair>,
    val modelProfiles: Map<String, AutoEqModelProfile>
)

@Serializable
data class AutoEqCurvePair(
    val harman: List<Float>,
    val ief: List<Float>
)

@Serializable
data class AutoEqModelProfile(
    val source: String,
    val preampDb: Float,
    val harman2019: List<Float>,
    val iefNeutral: List<Float>
)

enum class AncMode(val label: String) {
    ANC_ON("ANC On"),
    TRANSPARENCY("Ambient / Aware"),
    OFF("Off")
}

data class BatteryTelemetry(
    val single: Int? = null,
    val left: Int? = null,
    val right: Int? = null,
    val case: Int? = null,
    val charging: Boolean? = null
) {
    fun primaryPercent(): Int? = single ?: listOfNotNull(left, right).minOrNull() ?: case
    fun hasSplitBuds(): Boolean = left != null || right != null || case != null
}

data class ConnectedAudioDevice(
    val macAddress: String,
    val btName: String,
    val batteryPercent: Int?,
    val activeCodec: String,
    val sampleRateLabel: String,
    val matchedModel: HeadphoneModel?,
    val isSimulated: Boolean = false,
    val battery: BatteryTelemetry = BatteryTelemetry(single = batteryPercent),
    val transportType: String = if (isSimulated) "PREVIEW" else "BLUETOOTH",
    val usbVendorId: Int? = null,
    val usbProductId: Int? = null,
    val isManualOverride: Boolean = false
)

data class PacketLogEntry(
    val timestampMs: Long,
    val direction: String, // "TX" | "RX" | "INFO" | "WARN"
    val protocol: String,
    val summary: String,
    val hexPayload: String
)

data class GattCharacteristicSnapshot(
    val uuid: String,
    val propertiesLabel: String,
    val canRead: Boolean,
    val canWrite: Boolean,
    val canNotify: Boolean,
    val lastValueHex: String = ""
)

data class GattServiceSnapshot(
    val uuid: String,
    val label: String,
    val characteristics: List<GattCharacteristicSnapshot>
)

data class SavedEqProfile(
    val bandsDb: List<Float>,
    val preampDb: Float = -2.0f,
    val presetName: String = "Custom"
)
