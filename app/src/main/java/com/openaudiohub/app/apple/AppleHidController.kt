package com.openaudiohub.app.apple

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import com.openaudiohub.app.drivers.NativeProtocolBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/**
 * Zero-Root, Zero-ADB, Zero-Cable, **Zero-App-on-Apple-Side** Bluetooth HID Controller (API 28+).
 *
 * Registers this Android phone with stock Android's `BluetoothHidDevice` profile using our
 * frozen Rust Composite HID Report Descriptor:
 * - Report ID 1: 6KRO Keyboard (Universal Clipboard-to-Keystroke push + macOS/iOS ⌘ shortcuts)
 * - Report ID 2: 5-Button Mouse + Scroll + AC Pan (Trackpad for iPad / Mac / Apple TV)
 * - Report ID 3: Consumer Control Page `0x0C` (Volume Up = Native iOS/watchOS Camera Shutter,
 *   Play/Pause, Next/Prev, Mute, Brightness, Siri)
 *
 * Works natively with iPhone, iPad, Mac, Apple TV, and Apple Watch (AssistiveTouch/Keyboard)
 * with ZERO third-party app installed on the Apple device.
 */
class AppleHidController(private val context: Context) {
    private val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? get() = btManager?.adapter
    private val hidExecutor = Executors.newSingleThreadExecutor()

    private var hidDevice: BluetoothHidDevice? = null
    private var connectedHost: BluetoothDevice? = null
    private var isRegistered = false

    private var onStateChanged: ((registered: Boolean, hostName: String?, hostMac: String?, status: String) -> Unit)? = null
    private var onLog: ((String, String, String, String) -> Unit)? = null

    fun setListeners(
        onState: (Boolean, String?, String?, String) -> Unit,
        onPacketLog: (String, String, String, String) -> Unit
    ) {
        onStateChanged = onState
        onLog = onPacketLog
    }

    @SuppressLint("MissingPermission")
    fun listBondedHosts(): List<HidHostCandidate> {
        val bt = adapter ?: return emptyList()
        return runCatching {
            bt.bondedDevices.map { dev ->
                HidHostCandidate(
                    name = dev.name?.ifBlank { dev.address } ?: dev.address,
                    macAddress = dev.address,
                    isConnected = connectedHost?.address == dev.address
                )
            }.sortedByDescending { it.isConnected }
        }.getOrElse { emptyList() }
    }

    @SuppressLint("MissingPermission")
    fun startHidProfile(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            onStateChanged?.invoke(false, null, null, "BluetoothHidDevice requires Android 9 (API 28)+.")
            return false
        }
        val bt = adapter ?: run {
            onStateChanged?.invoke(false, null, null, "Bluetooth adapter unavailable.")
            return false
        }
        val descriptor = NativeProtocolBridge.getAppleHidDescriptorBytes() ?: run {
            onStateChanged?.invoke(false, null, null, "Rust HID descriptor unavailable.")
            return false
        }

        val serviceListener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                if (profile != BluetoothProfile.HID_DEVICE) return
                val hid = proxy as BluetoothHidDevice
                hidDevice = hid
                val sdp = BluetoothHidDeviceAppSdpSettings(
                    "OpenAudioHub Remote",
                    "Zero-App Keyboard, Trackpad & Camera Shutter",
                    "OpenAudioHub",
                    BluetoothHidDevice.SUBCLASS1_COMBO,
                    descriptor
                )
                val callback = object : BluetoothHidDevice.Callback() {
                    override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
                        isRegistered = registered
                        if (registered && pluggedDevice != null) {
                            connectedHost = pluggedDevice
                        }
                        val status = if (registered) {
                            "HID Registered! Pair this phone in iPhone / iPad / Mac / Apple TV Bluetooth settings (zero app needed on Apple side)."
                        } else {
                            "Bluetooth HID profile unregistered."
                        }
                        onLog?.invoke("INFO", "BT_HID", status, "DESC=${descriptor.size}B")
                        onStateChanged?.invoke(
                            registered,
                            connectedHost?.name,
                            connectedHost?.address,
                            status
                        )
                    }

                    override fun onConnectionStateChanged(device: BluetoothDevice?, state: Int) {
                        when (state) {
                            BluetoothProfile.STATE_CONNECTED -> {
                                connectedHost = device
                                val label = device?.name ?: device?.address ?: "Apple Host"
                                onLog?.invoke("INFO", "BT_HID", "HID host connected: $label", "")
                                onStateChanged?.invoke(isRegistered, label, device?.address, "Connected to $label — Keyboard, Trackpad & Shutter live!")
                            }
                            BluetoothProfile.STATE_DISCONNECTED -> {
                                if (connectedHost?.address == device?.address) {
                                    connectedHost = null
                                }
                                onLog?.invoke("INFO", "BT_HID", "HID host disconnected", "")
                                onStateChanged?.invoke(isRegistered, null, null, "Disconnected. Tap a paired Apple device to reconnect.")
                            }
                        }
                    }
                }
                runCatching {
                    hid.registerApp(sdp, null, null, hidExecutor, callback)
                }.onFailure { e ->
                    onStateChanged?.invoke(false, null, null, "HID registerApp failed: ${e.message}")
                }
            }

            override fun onServiceDisconnected(profile: Int) {
                if (profile == BluetoothProfile.HID_DEVICE) {
                    hidDevice = null
                    connectedHost = null
                    isRegistered = false
                    onStateChanged?.invoke(false, null, null, "Bluetooth HID service disconnected.")
                }
            }
        }

        return try {
            bt.getProfileProxy(context, serviceListener, BluetoothProfile.HID_DEVICE)
        } catch (se: SecurityException) {
            onStateChanged?.invoke(false, null, null, "Grant Bluetooth Connect permission to start HID Remote.")
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun connectToHost(macAddress: String): Boolean {
        val hid = hidDevice ?: return false
        val bt = adapter ?: return false
        return runCatching {
            val dev = bt.getRemoteDevice(macAddress)
            val ok = hid.connect(dev)
            onLog?.invoke("INFO", "BT_HID", "Connect HID host $macAddress -> $ok", "")
            ok
        }.getOrElse { false }
    }

    @SuppressLint("MissingPermission")
    fun stopHidProfile() {
        runCatching { hidDevice?.unregisterApp() }
        hidDevice?.let { runCatching { adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, it) } }
        hidDevice = null
        connectedHost = null
        isRegistered = false
        onStateChanged?.invoke(false, null, null, "Bluetooth HID stopped.")
    }

    /**
     * Types an arbitrary clipboard string into the connected iPhone/iPad/Mac/Watch using
     * 15 ms paced press+release pairs so iOS never drops rapid duplicate characters.
     */
    @SuppressLint("MissingPermission")
    suspend fun pushTextAsKeystrokes(text: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val reports = NativeProtocolBridge.encodeHidTextReports(text)
        if (reports.isEmpty()) return@withContext false to "No printable ASCII characters to push."
        val hid = hidDevice
        val host = connectedHost
        val previewHex = reports.first().joinToString(" ") { "%02X".format(it) }
        onLog?.invoke("TX", "BT_HID_KB", "Push ${reports.size / 2} char(s) to ${host?.name ?: "Preview"}", previewHex)
        if (hid == null || host == null) {
            return@withContext false to "Generated ${reports.size} HID frames (connect an Apple host to inject live keystrokes)."
        }
        for (rep in reports) {
            hid.sendReport(host, 1, rep)
            delay(15L)
        }
        true to "Typed ${reports.size / 2} character(s) into ${host.name ?: host.address}."
    }

    @SuppressLint("MissingPermission")
    suspend fun sendShortcut(shortcutName: String): Boolean = withContext(Dispatchers.IO) {
        val report = NativeProtocolBridge.encodeHidShortcutBytes(shortcutName) ?: return@withContext false
        val hex = report.joinToString(" ") { "%02X".format(it) }
        onLog?.invoke("TX", "BT_HID_KB", "Shortcut $shortcutName", hex)
        val hid = hidDevice ?: return@withContext false
        val host = connectedHost ?: return@withContext false
        hid.sendReport(host, 1, report)
        delay(25L)
        hid.sendReport(host, 1, ByteArray(8))
        true
    }

    /**
     * Sends a Consumer Control Page `0x0C` press + release (Report ID 3).
     * `SHUTTER` sends `Volume Up` (`0x00E9`), which natively snaps a photo on iOS/watchOS Camera!
     */
    @SuppressLint("MissingPermission")
    suspend fun sendConsumerKey(usageName: String): Boolean = withContext(Dispatchers.IO) {
        val press = NativeProtocolBridge.encodeHidConsumerBytes(usageName) ?: return@withContext false
        val release = NativeProtocolBridge.encodeHidConsumerBytes("RELEASE") ?: byteArrayOf(0, 0)
        val hex = press.joinToString(" ") { "%02X".format(it) }
        onLog?.invoke("TX", "BT_HID_CC", "Consumer Control -> $usageName", hex)
        val hid = hidDevice ?: return@withContext false
        val host = connectedHost ?: return@withContext false
        hid.sendReport(host, 3, press)
        delay(35L)
        hid.sendReport(host, 3, release)
        true
    }

    @SuppressLint("MissingPermission")
    fun sendTrackpadDelta(buttons: Int, dx: Int, dy: Int, wheel: Int = 0, hwheel: Int = 0): Boolean {
        val rep = NativeProtocolBridge.encodeHidMouseBytes(buttons, dx, dy, wheel, hwheel) ?: return false
        val hid = hidDevice ?: return false
        val host = connectedHost ?: return false
        return runCatching { hid.sendReport(host, 2, rep) }.getOrElse { false }
    }
}
