package com.openaudiohub.app.watch

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.openaudiohub.app.drivers.NativeProtocolBridge

/**
 * Stock-Android compatible BLE scanner filtering on Apple Manufacturer ID (`0x004C`)
 * and decoding Continuity TLV payloads through the zero-panic Rust JNI core.
 *
 * Works on unrooted Android 8–16 to discover nearby Apple Watches in Setup/Pairing mode
 * or Paired/Active mode and stream raw BLE Continuity hex payloads to Packet Lab.
 */
class AppleWatchBleScanner(private val context: Context) {

    private val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private var activeCallback: ScanCallback? = null
    private val discoveredMap = LinkedHashMap<String, DiscoveredAppleWatch>()

    fun hasScanPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    @SuppressLint("MissingPermission")
    fun startScan(
        onDevicesUpdated: (List<DiscoveredAppleWatch>) -> Unit,
        onRawContinuityLogged: (mac: String, tlvLabel: String, hex: String) -> Unit,
        onError: (String) -> Unit
    ): Boolean {
        val adapter = btManager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            onError("Bluetooth adapter is off or unavailable.")
            return false
        }
        if (!hasScanPermission()) {
            onError("BLUETOOTH_SCAN permission is required to scan Apple 0x004C Continuity advertisements.")
            return false
        }
        val scanner = adapter.bluetoothLeScanner ?: run {
            onError("BLE scanner unavailable on this device.")
            return false
        }

        stopScan()
        discoveredMap.clear()

        val filter = ScanFilter.Builder()
            .setManufacturerData(APPLE_COMPANY_ID, byteArrayOf())
            .build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val mfg = result.scanRecord?.getManufacturerSpecificData(APPLE_COMPANY_ID) ?: return
                val mac = result.device?.address ?: return
                val hex = mfg.joinToString(" ") { "%02X".format(it) }
                val decoded = NativeProtocolBridge.decodeAppleContinuity(mfg)

                val advName = result.scanRecord?.deviceName?.takeIf { it.isNotBlank() }
                    ?: result.device?.name?.takeIf { it.isNotBlank() }
                val nameIndicatesWatch = advName?.contains("watch", ignoreCase = true) == true
                val isWatch = nameIndicatesWatch || (decoded?.isWatchCandidate == true)
                val inSetup = decoded?.inPairingSetupMode == true
                val label = decoded?.tlvLabel ?: "Continuity"

                // Show Apple Watch candidates and setup beacons; also surface strong nearby Apple Continuity devices
                if (!isWatch && !inSetup && result.rssi < -68) return

                val entry = DiscoveredAppleWatch(
                    macAddress = mac,
                    displayName = advName ?: decoded?.modelHint ?: "Apple Continuity Device",
                    rssiDbm = result.rssi,
                    tlvLabel = label,
                    inPairingSetupMode = inSetup,
                    isWatchCandidate = isWatch,
                    batteryHintPercent = decoded?.batteryHintPercent,
                    rawContinuityHex = hex,
                    lastSeenMs = System.currentTimeMillis(),
                    isSimulated = false
                )
                val isNew = !discoveredMap.containsKey(mac)
                discoveredMap[mac] = entry
                if (isNew) {
                    onRawContinuityLogged(mac, "$label (${entry.displayName})", hex)
                }
                val sorted = discoveredMap.values.sortedWith(
                    compareByDescending<DiscoveredAppleWatch> { it.inPairingSetupMode }
                        .thenByDescending { it.isWatchCandidate }
                        .thenByDescending { it.rssiDbm }
                )
                onDevicesUpdated(sorted)
            }

            override fun onScanFailed(errorCode: Int) {
                onError("BLE scan failed with Android error code $errorCode")
            }
        }

        activeCallback = cb
        return try {
            scanner.startScan(listOf(filter), settings, cb)
            true
        } catch (e: Exception) {
            onError("BLE scan exception: ${e.message}")
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        val cb = activeCallback ?: return
        activeCallback = null
        runCatching {
            btManager?.adapter?.bluetoothLeScanner?.stopScan(cb)
        }
    }

    companion object {
        const val APPLE_COMPANY_ID = 0x004C
    }
}
