package com.openaudiohub.app.bluetooth

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbManager
import com.openaudiohub.app.data.BatteryTelemetry
import com.openaudiohub.app.data.ConnectedAudioDevice
import com.openaudiohub.app.data.DatabaseRepository
import com.openaudiohub.app.data.HeadphoneDatabase
import com.openaudiohub.app.drivers.DecodedRxEvent
import com.openaudiohub.app.drivers.NativeProtocolBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * USB-C 2.4 GHz Gaming Dongle & USB-C Audiophile DAC detector and safe HID transport.
 *
 * Strictly claims ONLY `USB_CLASS_HID` interfaces (`force = true` only on HID, NEVER
 * touching `USB_CLASS_AUDIO` UAC interfaces) so audio playback continues uninterrupted.
 */
class UsbAudioHidManager(
    private val context: Context,
    private val repository: DatabaseRepository
) {
    private val usbManager: UsbManager? =
        context.getSystemService(Context.USB_SERVICE) as? UsbManager

    data class KnownUsbHint(val brandHint: String, val modelHint: String)

    private val knownVendors: Map<Int, String> = mapOf(
        0x1038 to "SteelSeries",
        0x046D to "Logitech G",
        0x1532 to "Razer",
        0x0951 to "HyperX",
        0x03F0 to "HyperX",
        0x3329 to "Audeze",
        0x1B1C to "Corsair",
        0x054C to "Sony",
        0x2972 to "FiiO",
        0x2FC6 to "Moondrop",
        0x18D1 to "Google"
    )

    private val knownVidPids: Map<Pair<Int, Int>, KnownUsbHint> = mapOf(
        (0x1038 to 0x2202) to KnownUsbHint("SteelSeries", "Arctis Nova 7"),
        (0x1038 to 0x2206) to KnownUsbHint("SteelSeries", "Arctis Nova Pro Wireless"),
        (0x1038 to 0x2258) to KnownUsbHint("SteelSeries", "Arctis GameBuds"),
        (0x1038 to 0x2232) to KnownUsbHint("SteelSeries", "Arctis Nova 5"),
        (0x046D to 0x0AF7) to KnownUsbHint("Logitech G", "PRO X 2 LIGHTSPEED"),
        (0x046D to 0x0B10) to KnownUsbHint("Logitech G", "ASTRO A50 X"),
        (0x1532 to 0x0555) to KnownUsbHint("Razer", "BlackShark V2 Pro"),
        (0x1532 to 0x054C) to KnownUsbHint("Razer", "Hammerhead Pro HyperSpeed"),
        (0x0951 to 0x1718) to KnownUsbHint("HyperX", "Cloud Alpha Wireless"),
        (0x03F0 to 0x05B7) to KnownUsbHint("HyperX", "Cloud III Wireless"),
        (0x3329 to 0x4B19) to KnownUsbHint("Audeze", "Maxwell"),
        (0x1B1C to 0x0A97) to KnownUsbHint("Corsair", "HS80 MAX Wireless"),
        (0x054C to 0x0EE5) to KnownUsbHint("Sony", "INZONE Buds")
    )

    fun scanConnectedUsbAudioDevices(db: HeadphoneDatabase): List<ConnectedAudioDevice> {
        val mgr = usbManager ?: return emptyList()
        val devices = mgr.deviceList?.values ?: return emptyList()
        val out = mutableListOf<ConnectedAudioDevice>()

        for (dev in devices) {
            val hasAudio = hasInterfaceClass(dev, UsbConstants.USB_CLASS_AUDIO)
            val hasHid = hasInterfaceClass(dev, UsbConstants.USB_CLASS_HID)
            val vendorBrand = knownVendors[dev.vendorId]
            if (!hasAudio && vendorBrand == null) continue

            val hint = knownVidPids[dev.vendorId to dev.productId]
            val productName = dev.productName?.takeIf { it.isNotBlank() }
                ?: hint?.let { "${it.brandHint} ${it.modelHint}" }
                ?: "${vendorBrand ?: "USB"} Audio Device"

            val queryName = hint?.let { "${it.brandHint} ${it.modelHint}" }
                ?: listOfNotNull(vendorBrand, dev.productName).joinToString(" ")

            val matched = repository.matchBluetoothName(queryName, db)
            val deviceKey = "USB:%04X:%04X".format(dev.vendorId, dev.productId)

            out.add(
                ConnectedAudioDevice(
                    macAddress = deviceKey,
                    btName = productName,
                    batteryPercent = null,
                    activeCodec = if (hasHid && vendorBrand != null) "2.4 GHz USB-C HID" else "USB-C UAC Audio",
                    sampleRateLabel = "48 kHz / 24-bit USB",
                    matchedModel = matched,
                    isSimulated = false,
                    battery = BatteryTelemetry(),
                    transportType = if (hasHid) "USB_HID" else "USB_UAC",
                    usbVendorId = dev.vendorId,
                    usbProductId = dev.productId
                )
            )
        }
        return out
    }

    /**
     * Queries a connected 2.4 GHz USB-C gaming dongle over its HID interface ONLY
     * (leaving the UAC audio streaming interface untouched).
     */
    suspend fun queryUsbHidBattery(
        vendorId: Int,
        productId: Int,
        onLog: (dir: String, summary: String, hex: String) -> Unit
    ): BatteryTelemetry? = withContext(Dispatchers.IO) {
        val mgr = usbManager ?: return@withContext null
        val dev = mgr.deviceList?.values?.firstOrNull {
            it.vendorId == vendorId && it.productId == productId
        } ?: return@withContext null

        if (!mgr.hasPermission(dev)) {
            onLog("WARN", "USB permission not yet granted for %04X:%04X".format(vendorId, productId), "")
            return@withContext null
        }

        val hidInterface = (0 until dev.interfaceCount)
            .map { dev.getInterface(it) }
            .firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_HID }
            ?: return@withContext null

        var inEp: UsbEndpoint? = null
        var outEp: UsbEndpoint? = null
        for (i in 0 until hidInterface.endpointCount) {
            val ep = hidInterface.getEndpoint(i)
            if (ep.direction == UsbConstants.USB_DIR_IN) inEp = ep
            if (ep.direction == UsbConstants.USB_DIR_OUT) outEp = ep
        }

        val queryHex = NativeProtocolBridge.buildUsbHidQueryHex(vendorId) ?: return@withContext null
        val queryBytes = queryHex.split(" ").filter { it.length == 2 }.map { it.toInt(16).toByte() }.toByteArray()

        val conn = mgr.openDevice(dev) ?: return@withContext null
        try {
            // Claim ONLY the HID interface; never claim or detach USB_CLASS_AUDIO!
            if (!conn.claimInterface(hidInterface, true)) {
                onLog("WARN", "Could not claim USB HID interface", "")
                return@withContext null
            }
            try {
                onLog("TX", "USB HID Battery Query (VID=0x%04X)".format(vendorId), queryHex)
                if (outEp != null) {
                    conn.bulkTransfer(outEp, queryBytes, queryBytes.size, 800)
                } else {
                    // HID SET_REPORT over Control Endpoint 0
                    conn.controlTransfer(0x21, 0x09, 0x0200, hidInterface.id, queryBytes, queryBytes.size, 800)
                }

                val rxBuf = ByteArray(64)
                val read = if (inEp != null) {
                    conn.bulkTransfer(inEp, rxBuf, rxBuf.size, 1000)
                } else {
                    -1
                }
                if (read > 0) {
                    val slice = rxBuf.copyOf(read)
                    val rxHex = slice.joinToString(" ") { "%02X".format(it) }
                    val decoded = NativeProtocolBridge.decodeUsbHidReport(vendorId, slice)
                    onLog("RX", "USB HID Report ($decoded)", rxHex)
                    if (decoded is DecodedRxEvent.Battery) {
                        return@withContext decoded.telemetry
                    }
                }
            } finally {
                conn.releaseInterface(hidInterface)
            }
        } catch (e: Exception) {
            onLog("WARN", "USB HID error: ${e.message}", "")
        } finally {
            conn.close()
        }
        null
    }

    private fun hasInterfaceClass(dev: UsbDevice, cls: Int): Boolean {
        for (i in 0 until dev.interfaceCount) {
            if (dev.getInterface(i).interfaceClass == cls) return true
        }
        return false
    }
}
