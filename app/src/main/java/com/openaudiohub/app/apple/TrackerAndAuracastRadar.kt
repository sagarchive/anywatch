package com.openaudiohub.app.apple

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.os.Build
import android.os.ParcelUuid
import com.openaudiohub.app.drivers.NativeProtocolBridge
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Zero-Root Unified BLE Radar:
 * 1. Cross-Ecosystem Unwanted Tracker Detection:
 *    - Apple AirTag / Find My (`0x004C` Type `0x12`)
 *    - IETF DULT (`0xFCB2` — catches AirTag 2 & cross-platform tags!)
 *    - Google Find Hub / FMDN (`0xFEAA` frames `0x40`/`0x41`)
 *    - Samsung SmartTag (`0xFD5A`) & Tile (`0xFEED`/`0xFEEC`/`0xFE84`)
 * 2. Motion-Correlated Stalking Detection:
 *    - Subscribes to Android `Sensor.TYPE_SIGNIFICANT_MOTION` so stationary cafe tags
 *      don't false-alarm, while separated tags moving WITH the phone are flagged immediately.
 * 3. Non-Owner GATT Active Ringing (`0xAF` AirTag / `0x0300` DULT) with honest `SEP` gating.
 * 4. LE Audio Auracast Public Broadcast Announcement (`0x1856` PBA) + Apple Continuity feed.
 */
class TrackerAndAuracastRadar(private val context: Context) {
    private val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? get() = btManager?.adapter
    private val scanner: BluetoothLeScanner? get() = adapter?.bluetoothLeScanner
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager

    private var scanCallback: ScanCallback? = null
    private val motionCounter = AtomicInteger(0)
    private val trackerMap = ConcurrentHashMap<String, TrackedBleDevice>()
    private val auracastMap = ConcurrentHashMap<String, AuracastBroadcastEntry>()
    private val continuityMap = ConcurrentHashMap<String, ContinuitySighting>()
    private val trackerFirstMotionEpoch = ConcurrentHashMap<String, Int>()

    private var motionTriggerListener: TriggerEventListener? = null

    private val pbaUuid = ParcelUuid.fromString("00001856-0000-1000-8000-00805F9B34FB")
    private val trackerServiceUuids = listOf(
        0xFCB2 to ParcelUuid.fromString("0000FCB2-0000-1000-8000-00805F9B34FB"),
        0xFEAA to ParcelUuid.fromString("0000FEAA-0000-1000-8000-00805F9B34FB"),
        0xFD5A to ParcelUuid.fromString("0000FD5A-0000-1000-8000-00805F9B34FB"),
        0xFEED to ParcelUuid.fromString("0000FEED-0000-1000-8000-00805F9B34FB"),
        0xFEEC to ParcelUuid.fromString("0000FEEC-0000-1000-8000-00805F9B34FB"),
        0xFE84 to ParcelUuid.fromString("0000FE84-0000-1000-8000-00805F9B34FB")
    )

    // Standard AirTag / FindMy & DULT GATT sound UUIDs
    private val airTagSoundService = UUID.fromString("7DFC9000-7D1C-4951-86AA-8D9728F8D66C")
    private val airTagSoundChar = UUID.fromString("7DFC9001-7D1C-4951-86AA-8D9728F8D66C")
    private val dultService = UUID.fromString("15190001-12F4-C226-88ED-2AC5579F2A85")
    private val dultControlChar = UUID.fromString("8E0C0001-1D68-FB92-BF61-48377421680E")

    @SuppressLint("MissingPermission")
    fun startScan(
        onUpdate: (List<TrackedBleDevice>, List<AuracastBroadcastEntry>, List<ContinuitySighting>, Int) -> Unit,
        onLog: (String, String, String, String) -> Unit,
        onError: (String) -> Unit
    ): Boolean {
        val le = scanner ?: run {
            onError("Bluetooth LE scanner unavailable (turn on Bluetooth).")
            return false
        }
        stopScan()
        armSignificantMotionSensor(onUpdate)

        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val rec = result.scanRecord ?: return
                val mac = result.device?.address ?: return
                val rssi = result.rssi
                val now = System.currentTimeMillis()
                var changed = false

                // 1. Apple 0x004C Manufacturer Data -> Find My (0x12) + Continuity Feed
                val appleMfg = rec.getManufacturerSpecificData(0x004C)
                if (appleMfg != null && appleMfg.isNotEmpty()) {
                    NativeProtocolBridge.decodeTrackerFrame(0x004C, appleMfg)?.let { det ->
                        upsertTracker(mac, det, rssi, now)
                        changed = true
                    }
                    NativeProtocolBridge.decodeAppleContinuity(appleMfg)?.let { cont ->
                        val hex = appleMfg.take(14).joinToString(" ") { "%02X".format(it) }
                        continuityMap[mac] = ContinuitySighting(
                            macAddress = mac,
                            tlvLabel = cont.tlvLabel,
                            modelHint = cont.modelHint,
                            rssiDbm = rssi,
                            rawHex = hex,
                            lastSeenMs = now
                        )
                        changed = true
                    }
                }

                // 2. Service-Data Trackers (IETF DULT 0xFCB2, Find Hub 0xFEAA, SmartTag 0xFD5A, Tile)
                for ((uuid16, parcelUuid) in trackerServiceUuids) {
                    val data = rec.getServiceData(parcelUuid) ?: continue
                    NativeProtocolBridge.decodeTrackerFrame(uuid16, data)?.let { det ->
                        upsertTracker(mac, det, rssi, now)
                        changed = true
                    }
                }

                // 3. BLE Audio Auracast Public Broadcast Announcement (0x1856)
                val pbaData = rec.getServiceData(pbaUuid)
                if (pbaData != null) {
                    val nameHint = extractBroadcastNameAd30(rec.bytes) ?: rec.deviceName ?: ""
                    NativeProtocolBridge.decodeAuracastPba(pbaData, nameHint)?.let { pba ->
                        auracastMap[mac] = AuracastBroadcastEntry(
                            macAddress = mac,
                            broadcastName = pba.broadcastName,
                            encrypted = pba.encrypted,
                            standardQuality = pba.standardQuality,
                            highQuality = pba.highQuality,
                            rssiDbm = rssi,
                            metadataHex = pba.metadataHex,
                            lastSeenMs = now
                        )
                        changed = true
                    }
                }

                if (changed) {
                    emitSnapshot(onUpdate)
                }
            }

            override fun onScanFailed(errorCode: Int) {
                onError("Radar BLE scan failed (code $errorCode)")
            }
        }
        scanCallback = cb

        return try {
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build()
            le.startScan(null, settings, cb)
            onLog("INFO", "RADAR", "Started AirTag/DULT/FindHub/SmartTag/Tile + Auracast 0x1856 radar", "")
            true
        } catch (se: SecurityException) {
            onError("Grant Bluetooth Scan permission first.")
            false
        } catch (e: Exception) {
            onError("Radar scan error: ${e.message}")
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        val cb = scanCallback
        scanCallback = null
        if (cb != null) {
            runCatching { scanner?.stopScan(cb) }
        }
        motionTriggerListener?.let { l ->
            val sensor = sensorManager?.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)
            if (sensor != null) runCatching { sensorManager?.cancelTriggerSensor(l, sensor) }
        }
        motionTriggerListener = null
    }

    private fun armSignificantMotionSensor(
        onUpdate: (List<TrackedBleDevice>, List<AuracastBroadcastEntry>, List<ContinuitySighting>, Int) -> Unit
    ) {
        val sensor = sensorManager?.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION) ?: return
        val listener = object : TriggerEventListener() {
            override fun onTrigger(event: TriggerEvent?) {
                motionCounter.incrementAndGet()
                emitSnapshot(onUpdate)
                // Re-arm one-shot significant motion sensor
                runCatching { sensorManager?.requestTriggerSensor(this, sensor) }
            }
        }
        motionTriggerListener = listener
        runCatching { sensorManager?.requestTriggerSensor(listener, sensor) }
    }

    private fun upsertTracker(
        mac: String,
        det: NativeProtocolBridge.TrackerDecoded,
        rssi: Int,
        now: Long
    ) {
        val key = "${det.ecosystemCode}:${det.fingerprintHex.ifBlank { mac }}"
        val currentMotion = motionCounter.get()
        val firstMotion = trackerFirstMotionEpoch.putIfAbsent(key, currentMotion) ?: currentMotion
        val prev = trackerMap[key]
        // Exponential moving average / 1D Kalman smoothing for Hot/Cold RSSI finder
        val smoothed = if (prev == null) rssi.toFloat() else (prev.smoothedRssiDbm * 0.72f + rssi * 0.28f)
        val seenAcrossMotion = (prev?.seenAcrossMotion == true) || (currentMotion > firstMotion && (now - (prev?.firstSeenMs ?: now)) > 15_000L)

        trackerMap[key] = TrackedBleDevice(
            key = key,
            macAddress = mac,
            ecosystemCode = det.ecosystemCode,
            ecosystemLabel = det.ecosystemLabel,
            deviceKind = det.deviceKind,
            separatedFromOwner = det.separatedFromOwner,
            canNonOwnerRing = det.canNonOwnerRing,
            batteryState = det.batteryState,
            fingerprintHex = det.fingerprintHex,
            rawRssiDbm = rssi,
            smoothedRssiDbm = smoothed,
            firstSeenMs = prev?.firstSeenMs ?: now,
            lastSeenMs = now,
            seenCount = (prev?.seenCount ?: 0) + 1,
            seenAcrossMotion = seenAcrossMotion,
            ringStatus = prev?.ringStatus
        )
    }

    private fun emitSnapshot(
        onUpdate: (List<TrackedBleDevice>, List<AuracastBroadcastEntry>, List<ContinuitySighting>, Int) -> Unit
    ) {
        val trackers = trackerMap.values.sortedWith(
            compareByDescending<TrackedBleDevice> { it.separatedFromOwner && it.seenAcrossMotion }
                .thenByDescending { it.separatedFromOwner }
                .thenByDescending { it.smoothedRssiDbm }
        ).take(40)
        val auracast = auracastMap.values.sortedByDescending { it.rssiDbm }.take(20)
        val continuity = continuityMap.values.sortedByDescending { it.lastSeenMs }.take(25)
        onUpdate(trackers, auracast, continuity, motionCounter.get())
    }

    /**
     * Connects via stock unprivileged BLE GATT to trigger a separated tracker's anti-stalking
     * buzzer (`0xAF` for native AirTag, `0x00 0x03` for IETF DULT).
     *
     * Handles the real-world AirTag quirk: native AirTags disconnect silently after receiving `0xAF`
     * instead of returning a GATT write response, whereas tags near their owner refuse silently.
     */
    @SuppressLint("MissingPermission")
    suspend fun ringSeparatedTracker(
        tracker: TrackedBleDevice,
        onLog: (String, String, String, String) -> Unit
    ): String = withContext(Dispatchers.IO) {
        if (!tracker.separatedFromOwner) {
            return@withContext "Refused locally: Tag is NEAR OWNER (not separated). Non-owner ringing only works once separated (SEP)."
        }
        val bt = adapter ?: return@withContext "Bluetooth unavailable."
        val device = runCatching { bt.getRemoteDevice(tracker.macAddress) }.getOrNull()
            ?: return@withContext "Invalid BLE address ${tracker.macAddress}."

        val resultDeferred = CompletableDeferred<String>()
        var gatt: BluetoothGatt? = null
        var ringSent = false

        val cb = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    g.discoverServices()
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    if (ringSent && !resultDeferred.isCompleted) {
                        // Native AirTag disconnects immediately while playing sound!
                        resultDeferred.complete("Ring command accepted (tag disconnected to play sound).")
                    } else if (!resultDeferred.isCompleted) {
                        resultDeferred.complete("Disconnected before ring completed (status=$status).")
                    }
                    runCatching { g.close() }
                }
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                val airTagChar = g.getService(airTagSoundService)?.getCharacteristic(airTagSoundChar)
                val dultChar = g.getService(dultService)?.getCharacteristic(dultControlChar)
                val (targetChar, payload, label) = when {
                    airTagChar != null -> Triple(airTagChar, byteArrayOf(0xAF.toByte()), "AirTag 0xAF Ring")
                    dultChar != null -> Triple(dultChar, byteArrayOf(0x00, 0x03), "IETF DULT 0x0300 Start Sound")
                    else -> {
                        if (!resultDeferred.isCompleted) {
                            resultDeferred.complete("Tracker did not expose AirTag/DULT sound service.")
                        }
                        g.disconnect()
                        return
                    }
                }
                ringSent = true
                onLog("TX", "TRACKER_RING", "$label -> ${tracker.macAddress}", payload.joinToString(" ") { "%02X".format(it) })
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    g.writeCharacteristic(targetChar, payload, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
                } else {
                    @Suppress("DEPRECATION")
                    targetChar.value = payload
                    @Suppress("DEPRECATION")
                    g.writeCharacteristic(targetChar)
                }
            }

            override fun onCharacteristicWrite(
                g: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int
            ) {
                if (!resultDeferred.isCompleted) {
                    resultDeferred.complete(
                        if (status == BluetoothGatt.GATT_SUCCESS) "Ring command acknowledged by tracker!"
                        else "Tracker rejected ring (GATT status=$status — may still be near owner)."
                    )
                }
                g.disconnect()
            }
        }

        gatt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            device.connectGatt(context, false, cb, BluetoothDevice.TRANSPORT_LE)
        } else {
            device.connectGatt(context, false, cb)
        }

        val outcome = withTimeoutOrNull(7_000L) { resultDeferred.await() }
            ?: "Timed out waiting for tracker GATT response."
        runCatching { gatt?.close() }
        outcome
    }

    /** Extracts BLE AD Type `0x30` (Broadcast Name) from raw advertisement bytes if present. */
    private fun extractBroadcastNameAd30(raw: ByteArray?): String? {
        if (raw == null) return null
        var idx = 0
        while (idx + 2 <= raw.size) {
            val len = raw[idx].toInt() and 0xFF
            if (len == 0 || idx + 1 + len > raw.size) break
            val type = raw[idx + 1].toInt() and 0xFF
            if (type == 0x30 && len > 1) {
                return String(raw, idx + 2, len - 1, Charsets.UTF_8).trim()
            }
            idx += 1 + len
        }
        return null
    }
}
