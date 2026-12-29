package com.openaudiohub.app.watch

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import com.openaudiohub.app.drivers.NativeProtocolBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Zero-Root Android USB-OTG Raw Bluetooth HCI Transport (`UsbManager` API).
 *
 * Follows the Apache-2.0 `multipaz-bthci` (`AndroidUsbHciPacketIo`) USB HCI framing
 * pattern + MIT `NullMagic2/tp-link-ub500` RTL8761BU recognition:
 *  - Claims USB Interface 0 of a plugged-in Bluetooth USB adapter (`0xE0/0x01/0x01`,
 *    TP-Link UB500 `2357:0604`, Realtek RTL8761B/BU `0BDA:*`, CSR8510 `0A12:0001`).
 *  - Sends raw HCI Commands over USB Control EP0 (`bmRequestType=0x20`, `bRequest=0x00`),
 *    reads HCI Events from Interrupt IN (`0x81`), and exchanges HCI ACL Data (carrying
 *    Apple Watch L2CAP fixed `CID 0x003A` & ERTM) over Bulk OUT/IN (`0x02` / `0x82`).
 *  - Works on 100% stock, unrooted Android while leaving the phone's internal BT intact.
 */
class UsbOtgHciTransport(private val context: Context) {

    data class UsbHciDongleInfo(
        val deviceName: String,
        val vendorId: Int,
        val productId: Int,
        val chipsetHint: String,
        val hasPermission: Boolean
    )

    private val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var connection: UsbDeviceConnection? = null
    @Volatile private var claimedInterface: UsbInterface? = null
    @Volatile private var epEvtIn: UsbEndpoint? = null
    @Volatile private var epAclIn: UsbEndpoint? = null
    @Volatile private var epAclOut: UsbEndpoint? = null
    private var evtReaderJob: Job? = null
    private var aclReaderJob: Job? = null

    fun scanBluetoothHciDongles(): List<UsbHciDongleInfo> {
        val mgr = usbManager ?: return emptyList()
        return mgr.deviceList.values.mapNotNull { dev ->
            val isBtClass = dev.deviceClass == USB_CLASS_WIRELESS_CONTROLLER ||
                (0 until dev.interfaceCount).any { idx ->
                    val intf = dev.getInterface(idx)
                    intf.interfaceClass == USB_CLASS_WIRELESS_CONTROLLER &&
                        intf.interfaceSubclass == 0x01 &&
                        intf.interfaceProtocol == 0x01
                }
            val knownChip = identifyChipset(dev.vendorId, dev.productId)
            if (!isBtClass && knownChip == null) return@mapNotNull null

            UsbHciDongleInfo(
                deviceName = dev.productName?.takeIf { it.isNotBlank() } ?: dev.deviceName,
                vendorId = dev.vendorId,
                productId = dev.productId,
                chipsetHint = knownChip ?: "Standard USB Bluetooth HCI",
                hasPermission = mgr.hasPermission(dev)
            )
        }
    }

    fun requestPermission(vendorId: Int, productId: Int): Boolean {
        val mgr = usbManager ?: return false
        val dev = mgr.deviceList.values.firstOrNull {
            it.vendorId == vendorId && it.productId == productId
        } ?: return false
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pi = PendingIntent.getBroadcast(context, 4109, Intent(ACTION_USB_HCI_PERMISSION), flags)
        mgr.requestPermission(dev, pi)
        return true
    }

    suspend fun openAndProbe(
        vendorId: Int,
        productId: Int,
        onLog: (dir: String, proto: String, summary: String, hex: String) -> Unit,
        onControllerReady: (bdAddrOrInfo: String) -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        disconnect()
        val mgr = usbManager ?: return@withContext false
        val dev = mgr.deviceList.values.firstOrNull {
            it.vendorId == vendorId && it.productId == productId
        } ?: run {
            onLog("WARN", "USB_HCI", "USB Bluetooth dongle %04X:%04X not found".format(vendorId, productId), "")
            return@withContext false
        }

        if (!mgr.hasPermission(dev)) {
            requestPermission(vendorId, productId)
            onLog("INFO", "USB_HCI", "Requested Android USB permission for %04X:%04X — tap Connect again after granting".format(vendorId, productId), "")
            return@withContext false
        }

        val intf = findHciInterface(dev) ?: run {
            onLog("WARN", "USB_HCI", "No HCI interface (0xE0/0x01/0x01) found on USB device", "")
            return@withContext false
        }

        var intIn: UsbEndpoint? = null
        var bulkIn: UsbEndpoint? = null
        var bulkOut: UsbEndpoint? = null
        for (i in 0 until intf.endpointCount) {
            val ep = intf.getEndpoint(i)
            when {
                ep.type == UsbConstants.USB_ENDPOINT_XFER_INT && ep.direction == UsbConstants.USB_DIR_IN -> intIn = ep
                ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK && ep.direction == UsbConstants.USB_DIR_IN -> bulkIn = ep
                ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK && ep.direction == UsbConstants.USB_DIR_OUT -> bulkOut = ep
            }
        }

        val conn = mgr.openDevice(dev) ?: return@withContext false
        if (!conn.claimInterface(intf, true)) {
            conn.close()
            onLog("WARN", "USB_HCI", "Failed to claim USB HCI interface 0", "")
            return@withContext false
        }

        connection = conn
        claimedInterface = intf
        epEvtIn = intIn
        epAclIn = bulkIn
        epAclOut = bulkOut

        onLog(
            "INFO",
            "USB_HCI",
            "Opened Zero-Root USB-OTG HCI (%04X:%04X • %s)".format(
                vendorId, productId, identifyChipset(vendorId, productId) ?: "Generic HCI"
            ),
            ""
        )

        startReaders(conn, onLog, onControllerReady)

        // Probe controller: HCI_Reset (0x0C03) -> Read_Local_Version (0x1001) -> Read_BD_ADDR (0x1009)
        sendHciCommand(byteArrayOf(0x03, 0x0C, 0x00), "HCI_Reset (0x0C03)", onLog)
        sendHciCommand(byteArrayOf(0x01, 0x10, 0x00), "Read_Local_Version (0x1001)", onLog)
        sendHciCommand(byteArrayOf(0x09, 0x10, 0x00), "Read_BD_ADDR (0x1009)", onLog)
        true
    }

    suspend fun sendHciCommand(
        rawCmdWithoutH4: ByteArray,
        label: String,
        onLog: (dir: String, proto: String, summary: String, hex: String) -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        val conn = connection ?: return@withContext false
        val hex = rawCmdWithoutH4.joinToString(" ") { "%02X".format(it) }
        onLog("TX", "USB_HCI_CMD", label, "01 $hex")
        // Bluetooth Core Vol 4 Part B §2.2: Class-specific Host-to-Device Interface Control Transfer
        val sent = conn.controlTransfer(
            0x20, // USB_TYPE_CLASS | USB_RECIP_DEVICE (BT HCI command)
            0x00,
            0x0000,
            0x0000,
            rawCmdWithoutH4,
            rawCmdWithoutH4.size,
            1000
        )
        sent >= 0
    }

    suspend fun sendRawL2capAcl(
        connHandle: Int,
        l2capCid: Int,
        l2capPayload: ByteArray,
        onLog: (dir: String, proto: String, summary: String, hex: String) -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        val conn = connection ?: return@withContext false
        val outEp = epAclOut ?: return@withContext false
        val h4Hex = NativeProtocolBridge.wrapL2capOverH4AclHex(connHandle, l2capCid, l2capPayload)
            ?: return@withContext false
        val h4Bytes = h4Hex.split(" ").filter { it.length == 2 }.map { it.toInt(16).toByte() }.toByteArray()
        if (h4Bytes.size <= 1) return@withContext false
        // USB Bulk OUT carries ACL payload without leading H4 indicator byte (0x02)
        val aclOnly = h4Bytes.copyOfRange(1, h4Bytes.size)
        onLog("TX", "USB_HCI_ACL", "L2CAP CID=0x%04X (%dB)".format(l2capCid, l2capPayload.size), h4Hex)
        conn.bulkTransfer(outEp, aclOnly, aclOnly.size, 1000) >= 0
    }

    private fun startReaders(
        conn: UsbDeviceConnection,
        onLog: (dir: String, proto: String, summary: String, hex: String) -> Unit,
        onControllerReady: (String) -> Unit
    ) {
        evtReaderJob?.cancel()
        aclReaderJob?.cancel()

        epEvtIn?.let { evtEp ->
            evtReaderJob = scope.launch {
                val buf = ByteArray(260)
                while (isActive && connection === conn) {
                    val read = conn.bulkTransfer(evtEp, buf, buf.size, 500)
                    if (read > 0) {
                        val h4 = byteArrayOf(0x04) + buf.copyOf(read)
                        val hex = h4.joinToString(" ") { "%02X".format(it) }
                        val decoded = NativeProtocolBridge.decodeH4Packet(h4)
                        onLog("RX", "USB_HCI_EVT", decoded, hex)
                        if (decoded.contains("BD_ADDR=")) {
                            onControllerReady(decoded.substringAfter("BD_ADDR="))
                        }
                    }
                }
            }
        }

        epAclIn?.let { aclEp ->
            aclReaderJob = scope.launch {
                val buf = ByteArray(1024)
                while (isActive && connection === conn) {
                    val read = conn.bulkTransfer(aclEp, buf, buf.size, 500)
                    if (read > 0) {
                        val h4 = byteArrayOf(0x02) + buf.copyOf(read)
                        val hex = h4.joinToString(" ") { "%02X".format(it) }
                        val decoded = NativeProtocolBridge.decodeH4Packet(h4)
                        onLog("RX", "USB_HCI_ACL", decoded, hex)
                    }
                }
            }
        }
    }

    fun isConnected(): Boolean = connection != null

    fun disconnect() {
        evtReaderJob?.cancel()
        aclReaderJob?.cancel()
        evtReaderJob = null
        aclReaderJob = null
        val conn = connection
        val intf = claimedInterface
        connection = null
        claimedInterface = null
        epEvtIn = null
        epAclIn = null
        epAclOut = null
        if (conn != null) {
            if (intf != null) runCatching { conn.releaseInterface(intf) }
            runCatching { conn.close() }
        }
    }

    private fun findHciInterface(dev: UsbDevice): UsbInterface? {
        for (i in 0 until dev.interfaceCount) {
            val intf = dev.getInterface(i)
            if (intf.interfaceClass == USB_CLASS_WIRELESS_CONTROLLER &&
                intf.interfaceSubclass == 0x01 &&
                intf.interfaceProtocol == 0x01
            ) {
                return intf
            }
        }
        return if (dev.interfaceCount > 0) dev.getInterface(0) else null
    }

    private fun identifyChipset(vid: Int, pid: Int): String? = when {
        vid == 0x2357 && pid == 0x0604 -> "TP-Link UB500 / Plus (RTL8761BU)"
        vid == 0x0BDA && (pid == 0x8771 || pid == 0xB00E || pid == 0xA725) -> "Realtek RTL8761B / RTL8852B"
        vid == 0x0BDA -> "Realtek USB Bluetooth"
        vid == 0x0A12 && pid == 0x0001 -> "CSR8510 A10 USB Bluetooth"
        vid == 0x8087 -> "Intel Wireless Bluetooth"
        vid == 0x1915 -> "Nordic nRF52/nRF54 HCI USB"
        else -> null
    }

    companion object {
        const val USB_CLASS_WIRELESS_CONTROLLER = 0xE0
        const val ACTION_USB_HCI_PERMISSION = "com.openaudiohub.app.USB_HCI_PERMISSION"
    }
}
