package com.openaudiohub.app.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothCodecConfig
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.openaudiohub.app.data.BatteryTelemetry
import com.openaudiohub.app.data.ConnectedAudioDevice
import com.openaudiohub.app.data.DatabaseRepository
import com.openaudiohub.app.data.DevicePreferencesStore
import com.openaudiohub.app.data.HeadphoneDatabase
import com.openaudiohub.app.data.HeadphoneModel

/**
 * Multi-transport discovery manager (Bluetooth Classic A2DP/SPP + BLE + USB-C HID dongles).
 *
 * Implements 3-tier Battery & Codec fallback to survive Android 14–16 hidden API restrictions:
 *   1. Native vendor protocol telemetry (pushed from BluetoothTransport / UsbAudioHidManager)
 *   2. ACTION_BATTERY_LEVEL_CHANGED system broadcast + Standard BLE GATT 0x180F/0x2A19
 *   3. Safe try/catch reflection fallback for getBatteryLevel() and getCodecStatus()
 */
class BluetoothAudioManager(
    private val context: Context,
    private val repository: DatabaseRepository,
    private val prefs: DevicePreferencesStore
) {
    private val btManager: BluetoothManager? =
        context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    val adapter: BluetoothAdapter? get() = btManager?.adapter
    val usbManager = UsbAudioHidManager(context, repository)

    private val broadcastBatteryCache = HashMap<String, Int>()
    private var receiverRegistered = false
    private var onHardwareChangeCallback: (() -> Unit)? = null

    private val hardwareReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            when (action) {
                ACTION_BATTERY_LEVEL_CHANGED -> {
                    val dev = getDeviceExtra(intent) ?: return
                    val level = intent.getIntExtra(EXTRA_BATTERY_LEVEL, -1)
                    if (level in 0..100 && !dev.address.isNullOrBlank()) {
                        broadcastBatteryCache[dev.address] = level
                        onHardwareChangeCallback?.invoke()
                    }
                }
                BluetoothDevice.ACTION_ACL_CONNECTED,
                BluetoothDevice.ACTION_ACL_DISCONNECTED,
                UsbManager.ACTION_USB_DEVICE_ATTACHED,
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    onHardwareChangeCallback?.invoke()
                }
            }
        }
    }

    fun registerHardwareListeners(onChanged: () -> Unit) {
        onHardwareChangeCallback = onChanged
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(ACTION_BATTERY_LEVEL_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(context, hardwareReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
        receiverRegistered = true
    }

    fun hasBluetoothPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    @SuppressLint("MissingPermission")
    fun scanAllAudioDevices(db: HeadphoneDatabase, onResult: (List<ConnectedAudioDevice>) -> Unit) {
        // Always include connected USB-C 2.4 GHz gaming dongles / DACs even if BT is off
        val usbDevices = usbManager.scanConnectedUsbAudioDevices(db).map { dev ->
            applyManualBinding(dev, db)
        }

        val btAdapter = adapter
        if (btAdapter == null || !btAdapter.isEnabled || !hasBluetoothPermission()) {
            onResult(usbDevices)
            return
        }

        val bonded = btAdapter.bondedDevices.orEmpty()
        val matched = bonded.map { dev ->
            val mac = dev.address ?: "00:00:00:00:00:00"
            val name = dev.name ?: "Unknown Audio Device"
            val battery = readBatteryWithFallback(dev)
            val boundModel = resolveModelWithOverride(mac, name, db)
            ConnectedAudioDevice(
                macAddress = mac,
                btName = name,
                batteryPercent = battery,
                activeCodec = boundModel.first?.codecs?.firstOrNull() ?: "AAC / SBC",
                sampleRateLabel = "48 kHz / 24-bit",
                matchedModel = boundModel.first,
                battery = BatteryTelemetry(single = battery),
                transportType = "BLUETOOTH",
                isManualOverride = boundModel.second
            )
        }.sortedByDescending { it.matchedModel != null }

        try {
            btAdapter.getProfileProxy(context, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                    val a2dp = proxy as? BluetoothA2dp
                    val connected = a2dp?.connectedDevices.orEmpty()
                    if (connected.isNotEmpty()) {
                        val active = connected.map { dev ->
                            val mac = dev.address ?: ""
                            val name = dev.name ?: "Connected A2DP Device"
                            val boundModel = resolveModelWithOverride(mac, name, db)
                            val battery = readBatteryWithFallback(dev)
                            val codecName = readA2dpCodecName(a2dp, dev)
                                ?: (boundModel.first?.codecs?.firstOrNull() ?: "SBC")
                            ConnectedAudioDevice(
                                macAddress = mac,
                                btName = name,
                                batteryPercent = battery,
                                activeCodec = codecName,
                                sampleRateLabel = "Active A2DP Stream",
                                matchedModel = boundModel.first,
                                battery = BatteryTelemetry(single = battery),
                                transportType = "BLUETOOTH",
                                isManualOverride = boundModel.second
                            )
                        }
                        val rest = matched.filter { m -> active.none { it.macAddress == m.macAddress } }
                        onResult(usbDevices + active + rest)
                    } else {
                        onResult(usbDevices + matched)
                    }
                    btAdapter.closeProfileProxy(BluetoothProfile.A2DP, proxy)
                }

                override fun onServiceDisconnected(profile: Int) {}
            }, BluetoothProfile.A2DP)
        } catch (_: Exception) {
            onResult(usbDevices + matched)
        }
    }

    private fun applyManualBinding(dev: ConnectedAudioDevice, db: HeadphoneDatabase): ConnectedAudioDevice {
        val boundId = prefs.getBoundModelId(dev.macAddress) ?: return dev
        val model = repository.findModelById(boundId, db) ?: return dev
        return dev.copy(matchedModel = model, isManualOverride = true)
    }

    private fun resolveModelWithOverride(
        mac: String,
        btName: String,
        db: HeadphoneDatabase
    ): Pair<HeadphoneModel?, Boolean> {
        val boundId = prefs.getBoundModelId(mac)
        if (boundId != null) {
            repository.findModelById(boundId, db)?.let { return Pair(it, true) }
        }
        return Pair(repository.matchBluetoothName(btName, db), false)
    }

    private fun readBatteryWithFallback(device: BluetoothDevice): Int? {
        // Tier 2: OS broadcast cache (safe on Android 14-16)
        device.address?.let { broadcastBatteryCache[it] }?.let { return it }
        // Tier 3: Safe reflection fallback
        return try {
            val method = device.javaClass.getMethod("getBatteryLevel")
            val level = method.invoke(device) as? Int
            if (level != null && level in 0..100) level else null
        } catch (_: Exception) {
            null
        }
    }

    private fun readA2dpCodecName(a2dp: BluetoothA2dp?, device: BluetoothDevice): String? {
        if (a2dp == null) return null
        return try {
            val method = a2dp.javaClass.getMethod("getCodecStatus", BluetoothDevice::class.java)
            val status = method.invoke(a2dp, device) ?: return null
            val cfgMethod = status.javaClass.getMethod("getCodecConfig")
            val cfg = cfgMethod.invoke(status) as? BluetoothCodecConfig ?: return null
            when (cfg.codecType) {
                BluetoothCodecConfig.SOURCE_CODEC_TYPE_SBC -> "SBC"
                BluetoothCodecConfig.SOURCE_CODEC_TYPE_AAC -> "AAC"
                BluetoothCodecConfig.SOURCE_CODEC_TYPE_APTX -> "aptX"
                BluetoothCodecConfig.SOURCE_CODEC_TYPE_APTX_HD -> "aptX HD"
                BluetoothCodecConfig.SOURCE_CODEC_TYPE_LDAC -> "LDAC"
                else -> "Vendor / LE Audio (${cfg.codecType})"
            }
        } catch (_: Exception) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun getDeviceExtra(intent: Intent): BluetoothDevice? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }
    }

    fun release() {
        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(hardwareReceiver) }
            receiverRegistered = false
        }
    }

    companion object {
        private const val ACTION_BATTERY_LEVEL_CHANGED = "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED"
        private const val EXTRA_BATTERY_LEVEL = "android.bluetooth.device.extra.BATTERY_LEVEL"
    }
}
