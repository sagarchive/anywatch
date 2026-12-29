package com.openaudiohub.app.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.Build
import com.openaudiohub.app.data.GattCharacteristicSnapshot
import com.openaudiohub.app.data.GattServiceSnapshot
import com.openaudiohub.app.drivers.DecodedRxEvent
import com.openaudiohub.app.drivers.DriverCommandResult
import com.openaudiohub.app.drivers.NativeProtocolBridge
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID

/**
 * Production non-blocking RFCOMM (SPP) & BLE GATT transport engine.
 *
 * Addresses Android BT stack pitfalls:
 *  - RFCOMM secure -> insecure fallback with coroutine connect timeout & OEM contention warning
 *  - Continuous background RX reader coroutine with automatic Sony MDR DATA_ACK (seqNo 0/1)
 *  - Exponential backoff reconnect on transient socket drop
 *  - Strict sequential Channel-backed BLE GATT operation queue (2000ms per-op timeout)
 *  - Automatic MTU 517 negotiation & CCCD (0x2902) notification subscription
 *  - Live GATT Service/Characteristic discovery snapshot for the Packet Lab walker
 */
class BluetoothTransport(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val rfcommMutex = Mutex()

    @Volatile
    private var activeSocket: BluetoothSocket? = null
    @Volatile
    private var activeSocketMac: String? = null
    @Volatile
    private var activeSocketUuid: UUID? = null
    @Volatile
    private var activeProtocolFamily: String = "STANDARD_BLE_HFP"
    private var rfcommReaderJob: Job? = null

    @Volatile
    private var activeGatt: BluetoothGatt? = null
    @Volatile
    private var activeGattMac: String? = null
    private var gattConnectedDeferred: CompletableDeferred<Boolean>? = null
    private var gattOpDeferred: CompletableDeferred<Boolean>? = null

    private sealed class GattOp {
        data class WriteChar(val serviceUuid: UUID, val charUuid: UUID?, val payload: ByteArray) : GattOp()
        data class ReadChar(val serviceUuid: UUID, val charUuid: UUID) : GattOp()
        data class EnableNotify(val serviceUuid: UUID, val charUuid: UUID) : GattOp()
    }

    private val gattQueue = Channel<GattOp>(capacity = 64)
    private var gattWorkerJob: Job? = null

    private val _gattServices = MutableStateFlow<List<GattServiceSnapshot>>(emptyList())
    val gattServices: StateFlow<List<GattServiceSnapshot>> = _gattServices.asStateFlow()

    private val _connectionState = MutableStateFlow("IDLE")
    val connectionState: StateFlow<String> = _connectionState.asStateFlow()

    private var rxCallback: ((protocolFamily: String, hex: String, decoded: DecodedRxEvent) -> Unit)? = null
    private var statusCallback: ((level: String, message: String) -> Unit)? = null

    init {
        startGattQueueWorker()
    }

    fun setListeners(
        onRx: (protocolFamily: String, hex: String, decoded: DecodedRxEvent) -> Unit,
        onStatus: (level: String, message: String) -> Unit
    ) {
        rxCallback = onRx
        statusCallback = onStatus
    }

    @SuppressLint("MissingPermission")
    suspend fun sendCommand(
        adapter: BluetoothAdapter?,
        macAddress: String,
        protocolFamily: String,
        command: DriverCommandResult
    ): Boolean = withContext(Dispatchers.IO) {
        if (!command.supported || adapter == null || macAddress.startsWith("SIM:") || macAddress.startsWith("USB:")) {
            return@withContext false
        }
        val device = try {
            adapter.getRemoteDevice(macAddress)
        } catch (_: IllegalArgumentException) {
            return@withContext false
        }

        activeProtocolFamily = protocolFamily
        val rawBytes = hexToBytes(command.payloadHex)
        val uuid = command.serviceUuid ?: return@withContext false

        when (command.transport) {
            "RFCOMM" -> sendRfcomm(device, uuid, rawBytes)
            "GATT" -> {
                val connected = ensureGattConnected(device)
                if (!connected) return@withContext false
                if (rawBytes.isEmpty() && uuid == BATTERY_SERVICE_UUID) {
                    gattQueue.trySend(GattOp.ReadChar(BATTERY_SERVICE_UUID, BATTERY_LEVEL_CHAR_UUID)).isSuccess
                } else {
                    gattQueue.trySend(GattOp.WriteChar(uuid, null, rawBytes)).isSuccess
                }
            }
            else -> false
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun sendRawHex(
        adapter: BluetoothAdapter?,
        macAddress: String,
        transport: String,
        serviceUuid: UUID,
        charUuid: UUID?,
        hexPayload: String,
        protocolFamily: String
    ): Boolean = withContext(Dispatchers.IO) {
        if (adapter == null || macAddress.startsWith("SIM:") || macAddress.startsWith("USB:")) return@withContext false
        val device = runCatching { adapter.getRemoteDevice(macAddress) }.getOrNull() ?: return@withContext false
        activeProtocolFamily = protocolFamily
        val bytes = hexToBytes(hexPayload)
        if (bytes.isEmpty()) return@withContext false
        when (transport) {
            "RFCOMM" -> sendRfcomm(device, serviceUuid, bytes)
            "GATT" -> {
                if (!ensureGattConnected(device)) return@withContext false
                gattQueue.trySend(GattOp.WriteChar(serviceUuid, charUuid, bytes)).isSuccess
            }
            else -> false
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun inspectGattServices(adapter: BluetoothAdapter?, macAddress: String): Boolean =
        withContext(Dispatchers.IO) {
            if (adapter == null || macAddress.startsWith("SIM:") || macAddress.startsWith("USB:")) return@withContext false
            val device = runCatching { adapter.getRemoteDevice(macAddress) }.getOrNull() ?: return@withContext false
            ensureGattConnected(device)
        }

    fun requestGattRead(serviceUuid: UUID, charUuid: UUID) {
        gattQueue.trySend(GattOp.ReadChar(serviceUuid, charUuid))
    }

    fun requestGattNotify(serviceUuid: UUID, charUuid: UUID) {
        gattQueue.trySend(GattOp.EnableNotify(serviceUuid, charUuid))
    }

    @SuppressLint("MissingPermission")
    private suspend fun sendRfcomm(
        device: BluetoothDevice,
        uuid: UUID,
        payload: ByteArray
    ): Boolean = rfcommMutex.withLock {
        val sock = ensureRfcommConnected(device, uuid) ?: return@withLock false
        return@withLock try {
            sock.outputStream.write(payload)
            sock.outputStream.flush()
            true
        } catch (e: IOException) {
            statusCallback?.invoke("WARN", "RFCOMM TX failed (${e.message}); scheduling reconnect")
            closeRfcommOnly()
            false
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun ensureRfcommConnected(device: BluetoothDevice, uuid: UUID): BluetoothSocket? {
        if (activeSocket?.isConnected == true && activeSocketMac == device.address && activeSocketUuid == uuid) {
            return activeSocket
        }
        closeRfcommOnly()
        _connectionState.value = "CONNECTING_RFCOMM"

        // Attempt 1: Secure RFCOMM with 6s coroutine timeout
        val secureSock = connectRfcommWithTimeout(device, uuid, secure = true)
        val sock = secureSock ?: run {
            statusCallback?.invoke("INFO", "Secure RFCOMM failed; trying insecure SPP fallback")
            connectRfcommWithTimeout(device, uuid, secure = false)
        }

        if (sock == null) {
            _connectionState.value = "DISCONNECTED"
            statusCallback?.invoke(
                "WARN",
                "RFCOMM connect failed. If the vendor companion app is running, force-stop it to free the SPP channel."
            )
            return null
        }

        activeSocket = sock
        activeSocketMac = device.address
        activeSocketUuid = uuid
        _connectionState.value = "CONNECTED_RFCOMM"
        startRfcommReader(device, uuid, sock)
        return sock
    }

    @SuppressLint("MissingPermission")
    private suspend fun connectRfcommWithTimeout(
        device: BluetoothDevice,
        uuid: UUID,
        secure: Boolean
    ): BluetoothSocket? {
        var candidate: BluetoothSocket? = null
        return withTimeoutOrNull(6000L) {
            withContext(Dispatchers.IO) {
                try {
                    candidate = if (secure) {
                        device.createRfcommSocketToServiceRecord(uuid)
                    } else {
                        device.createInsecureRfcommSocketToServiceRecord(uuid)
                    }
                    candidate?.connect()
                    candidate
                } catch (_: Exception) {
                    runCatching { candidate?.close() }
                    null
                }
            }
        } ?: run {
            runCatching { candidate?.close() }
            null
        }
    }

    @SuppressLint("MissingPermission")
    private fun startRfcommReader(device: BluetoothDevice, uuid: UUID, sock: BluetoothSocket) {
        rfcommReaderJob?.cancel()
        rfcommReaderJob = scope.launch {
            val buf = ByteArray(1024)
            var backoffMs = 1000L
            try {
                val input = sock.inputStream
                while (isActive && sock.isConnected) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    val slice = buf.copyOf(read)
                    val hex = slice.joinToString(" ") { "%02X".format(it) }
                    val decoded = NativeProtocolBridge.decodeRxFrame(activeProtocolFamily, slice)
                    rxCallback?.invoke(activeProtocolFamily, hex, decoded)

                    // Sony MDR v1/v2 requires DATA_ACK (0x01) with toggled seqNo for incoming notifications
                    if (activeProtocolFamily.startsWith("SONY_MDR") &&
                        decoded is DecodedRxEvent.ProtocolInfo &&
                        decoded.ackSeqNeeded != null
                    ) {
                        val ackHex = NativeProtocolBridge.buildSonyAckHex(decoded.ackSeqNeeded)
                        if (ackHex != null) {
                            runCatching {
                                sock.outputStream.write(hexToBytes(ackHex))
                                sock.outputStream.flush()
                            }
                        }
                    }
                }
            } catch (_: IOException) {
                if (isActive) {
                    _connectionState.value = "RECONNECTING"
                    // Bounded exponential backoff reconnect (1s -> 2s -> 4s -> 8s)
                    for (attempt in 1..4) {
                        if (!isActive) break
                        delay(backoffMs)
                        val reconnected = rfcommMutex.withLock {
                            connectRfcommWithTimeout(device, uuid, secure = false)
                        }
                        if (reconnected != null) {
                            activeSocket = reconnected
                            _connectionState.value = "CONNECTED_RFCOMM"
                            statusCallback?.invoke("INFO", "RFCOMM reconnected (attempt #$attempt)")
                            startRfcommReader(device, uuid, reconnected)
                            return@launch
                        }
                        backoffMs = (backoffMs * 2).coerceAtMost(8000L)
                    }
                    _connectionState.value = "DISCONNECTED"
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun ensureGattConnected(device: BluetoothDevice): Boolean {
        if (activeGatt != null && activeGattMac == device.address && _gattServices.value.isNotEmpty()) {
            return true
        }
        closeGattOnly()
        _connectionState.value = "CONNECTING_GATT"
        val ready = CompletableDeferred<Boolean>()
        gattConnectedDeferred = ready

        activeGattMac = device.address
        activeGatt = device.connectGatt(context, false, object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    _connectionState.value = "NEGOTIATING_MTU"
                    // Request MTU 517 before discovering services so multi-byte vendor frames never truncate
                    if (!gatt.requestMtu(517)) {
                        gatt.discoverServices()
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    _connectionState.value = "DISCONNECTED"
                    if (!ready.isCompleted) ready.complete(false)
                    gattOpDeferred?.complete(false)
                }
            }

            override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
                statusCallback?.invoke("INFO", "BLE GATT MTU negotiated: $mtu bytes (status=$status)")
                gatt.discoverServices()
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    _connectionState.value = "CONNECTED_GATT"
                    _gattServices.value = snapshotGattServices(gatt)
                    if (!ready.isCompleted) ready.complete(true)

                    // Auto-subscribe to Standard BLE Battery (0x180F / 0x2A19) if present
                    val battSvc = gatt.getService(BATTERY_SERVICE_UUID)
                    if (battSvc?.getCharacteristic(BATTERY_LEVEL_CHAR_UUID) != null) {
                        gattQueue.trySend(GattOp.ReadChar(BATTERY_SERVICE_UUID, BATTERY_LEVEL_CHAR_UUID))
                        gattQueue.trySend(GattOp.EnableNotify(BATTERY_SERVICE_UUID, BATTERY_LEVEL_CHAR_UUID))
                    }
                } else {
                    if (!ready.isCompleted) ready.complete(false)
                }
            }

            override fun onCharacteristicWrite(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int
            ) {
                gattOpDeferred?.complete(status == BluetoothGatt.GATT_SUCCESS)
            }

            override fun onCharacteristicRead(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray,
                status: Int
            ) {
                handleGattIncoming(characteristic, value)
                gattOpDeferred?.complete(status == BluetoothGatt.GATT_SUCCESS)
            }

            @Suppress("DEPRECATION")
            @Deprecated("Deprecated in Android 13")
            override fun onCharacteristicRead(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int
            ) {
                val value = characteristic.value ?: ByteArray(0)
                handleGattIncoming(characteristic, value)
                gattOpDeferred?.complete(status == BluetoothGatt.GATT_SUCCESS)
            }

            override fun onDescriptorWrite(
                gatt: BluetoothGatt,
                descriptor: BluetoothGattDescriptor,
                status: Int
            ) {
                gattOpDeferred?.complete(status == BluetoothGatt.GATT_SUCCESS)
            }

            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray
            ) {
                handleGattIncoming(characteristic, value)
            }

            @Suppress("DEPRECATION")
            @Deprecated("Deprecated in Android 13")
            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic
            ) {
                handleGattIncoming(characteristic, characteristic.value ?: ByteArray(0))
            }
        }, BluetoothDevice.TRANSPORT_LE)

        return withTimeoutOrNull(8000L) { ready.await() } ?: false
    }

    private fun handleGattIncoming(characteristic: BluetoothGattCharacteristic, value: ByteArray) {
        val hex = value.joinToString(" ") { "%02X".format(it) }
        val family = if (characteristic.uuid == BATTERY_LEVEL_CHAR_UUID) {
            "STANDARD_BLE_HFP"
        } else {
            activeProtocolFamily
        }
        val decoded = NativeProtocolBridge.decodeRxFrame(family, value)
        rxCallback?.invoke(family, hex, decoded)

        // Update Packet Lab characteristic value snapshot
        _gattServices.value = _gattServices.value.map { svc ->
            svc.copy(
                characteristics = svc.characteristics.map { ch ->
                    if (ch.uuid.equals(characteristic.uuid.toString(), ignoreCase = true)) {
                        ch.copy(lastValueHex = hex)
                    } else ch
                }
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun startGattQueueWorker() {
        gattWorkerJob?.cancel()
        gattWorkerJob = scope.launch {
            for (op in gattQueue) {
                val gatt = activeGatt ?: continue
                val done = CompletableDeferred<Boolean>()
                gattOpDeferred = done

                val started = when (op) {
                    is GattOp.WriteChar -> executeGattWrite(gatt, op)
                    is GattOp.ReadChar -> executeGattRead(gatt, op)
                    is GattOp.EnableNotify -> executeEnableNotify(gatt, op)
                }

                if (started) {
                    // Strict per-op timeout (2000ms) so queue never deadlocks on flaky firmware
                    withTimeoutOrNull(2000L) { done.await() }
                }
                gattOpDeferred = null
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun executeGattWrite(gatt: BluetoothGatt, op: GattOp.WriteChar): Boolean {
        val svc = gatt.getService(op.serviceUuid) ?: return false
        val ch = if (op.charUuid != null) {
            svc.getCharacteristic(op.charUuid)
        } else {
            svc.characteristics.firstOrNull {
                (it.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0 ||
                    (it.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
            }
        } ?: return false

        val writeType = if ((ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeCharacteristic(ch, op.payload, writeType) == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            ch.writeType = writeType
            @Suppress("DEPRECATION")
            ch.value = op.payload
            @Suppress("DEPRECATION")
            gatt.writeCharacteristic(ch)
        }
    }

    @SuppressLint("MissingPermission")
    private fun executeGattRead(gatt: BluetoothGatt, op: GattOp.ReadChar): Boolean {
        val svc = gatt.getService(op.serviceUuid) ?: return false
        val ch = svc.getCharacteristic(op.charUuid) ?: return false
        return gatt.readCharacteristic(ch)
    }

    @SuppressLint("MissingPermission")
    private fun executeEnableNotify(gatt: BluetoothGatt, op: GattOp.EnableNotify): Boolean {
        val svc = gatt.getService(op.serviceUuid) ?: return false
        val ch = svc.getCharacteristic(op.charUuid) ?: return false
        gatt.setCharacteristicNotification(ch, true)
        val cccd = ch.getDescriptor(CCCD_UUID) ?: return false
        val enableVal = if ((ch.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0) {
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        } else {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(cccd, enableVal) == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            cccd.value = enableVal
            @Suppress("DEPRECATION")
            gatt.writeDescriptor(cccd)
        }
    }

    private fun snapshotGattServices(gatt: BluetoothGatt): List<GattServiceSnapshot> {
        return gatt.services.map { svc ->
            val svcLabel = knownServiceLabel(svc.uuid)
            val chars = svc.characteristics.map { ch ->
                val p = ch.properties
                val canR = (p and BluetoothGattCharacteristic.PROPERTY_READ) != 0
                val canW = (p and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0 ||
                    (p and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                val canN = (p and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0 ||
                    (p and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                val props = buildList {
                    if (canR) add("READ")
                    if (canW) add("WRITE")
                    if (canN) add("NOTIFY")
                }.joinToString(" / ").ifBlank { "OTHER" }

                GattCharacteristicSnapshot(
                    uuid = ch.uuid.toString(),
                    propertiesLabel = props,
                    canRead = canR,
                    canWrite = canW,
                    canNotify = canN
                )
            }
            GattServiceSnapshot(svc.uuid.toString(), svcLabel, chars)
        }
    }

    private fun knownServiceLabel(uuid: UUID): String = when (uuid.toString().uppercase()) {
        "0000180F-0000-1000-8000-00805F9B34FB" -> "Battery Service (0x180F)"
        "0000180A-0000-1000-8000-00805F9B34FB" -> "Device Information (0x180A)"
        "00001100-D102-11E1-9B23-00025B00A5A5" -> "Qualcomm GAIA v3"
        "65786365-6C70-6F69-6E74-2E636F6D0000" -> "Harman / JBL / AKG Control"
        "0000184F-0000-1000-8000-00805F9B34FB" -> "LE Audio BASS (Auracast)"
        "00001850-0000-1000-8000-00805F9B34FB" -> "LE Audio PACS"
        else -> "Vendor GATT Service"
    }

    private fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim().split(Regex("""\s+""")).filter { it.length == 2 }
        return ByteArray(clean.size) { clean[it].toInt(16).toByte() }
    }

    @SuppressLint("MissingPermission")
    private fun closeRfcommOnly() {
        rfcommReaderJob?.cancel()
        rfcommReaderJob = null
        runCatching { activeSocket?.close() }
        activeSocket = null
        activeSocketMac = null
        activeSocketUuid = null
    }

    @SuppressLint("MissingPermission")
    private fun closeGattOnly() {
        runCatching { activeGatt?.disconnect() }
        runCatching { activeGatt?.close() }
        activeGatt = null
        activeGattMac = null
        _gattServices.value = emptyList()
    }

    @SuppressLint("MissingPermission")
    fun close() {
        closeRfcommOnly()
        closeGattOnly()
        _connectionState.value = "IDLE"
    }

    fun shutdown() {
        close()
        gattWorkerJob?.cancel()
        gattQueue.close()
    }

    companion object {
        val BATTERY_SERVICE_UUID: UUID = UUID.fromString("0000180F-0000-1000-8000-00805F9B34FB")
        val BATTERY_LEVEL_CHAR_UUID: UUID = UUID.fromString("00002A19-0000-1000-8000-00805F9B34FB")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")
    }
}
