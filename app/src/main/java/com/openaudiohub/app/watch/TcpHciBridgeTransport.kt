package com.openaudiohub.app.watch

import com.openaudiohub.app.drivers.NativeProtocolBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Zero-Root, Zero-Cable Wireless Pocket HCI Bridge (`H4-over-TCP`).
 *
 * Connects over a standard unprivileged Android TCP socket to:
 *  - A pocket Raspberry Pi Zero 2 W / Linux host running `google/bumble` H4-over-TCP bridge
 *  - A local or LAN `google/rootcanal` virtual dual-PHY Bluetooth controller (default port 6402)
 *
 * Implements exact H4 framing (`0x01` Cmd, `0x02` ACL, `0x03` SCO, `0x04` Event) over TCP
 * so the Android app can send raw L2CAP fixed `CID 0x003A` (`Magnet`) & ERTM packets
 * with zero root and zero cables attached to the phone.
 */
class TcpHciBridgeTransport {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var socket: Socket? = null
    @Volatile private var output: OutputStream? = null
    private var readerJob: Job? = null

    fun isConnected(): Boolean = socket?.isConnected == true && socket?.isClosed == false

    suspend fun connect(
        host: String,
        port: Int,
        onLog: (dir: String, proto: String, summary: String, hex: String) -> Unit,
        onStatus: (connected: Boolean, detail: String) -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        disconnect()
        return@withContext try {
            val s = Socket()
            s.connect(InetSocketAddress(host.trim(), port), 4000)
            s.tcpNoDelay = true
            socket = s
            output = s.getOutputStream()
            onStatus(true, "Connected to H4-TCP bridge $host:$port")
            onLog("INFO", "H4_TCP", "Connected to wireless Pocket HCI / RootCanal at $host:$port", "")
            startH4Reader(s, onLog, onStatus)

            // Send initial HCI_Reset (0x0C03) and Read_BD_ADDR (0x1009)
            sendRawH4(byteArrayOf(0x01, 0x03, 0x0C, 0x00), "HCI_Reset (0x0C03)", onLog)
            sendRawH4(byteArrayOf(0x01, 0x09, 0x10, 0x00), "Read_BD_ADDR (0x1009)", onLog)
            true
        } catch (e: Exception) {
            onStatus(false, "H4-TCP connect failed ($host:$port): ${e.message}")
            onLog("WARN", "H4_TCP", "Connect failed: ${e.message}", "")
            false
        }
    }

    suspend fun sendRawH4(
        h4Frame: ByteArray,
        label: String,
        onLog: (dir: String, proto: String, summary: String, hex: String) -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        val out = output ?: return@withContext false
        return@withContext try {
            val hex = h4Frame.joinToString(" ") { "%02X".format(it) }
            out.write(h4Frame)
            out.flush()
            onLog("TX", "H4_TCP", label, hex)
            true
        } catch (e: Exception) {
            onLog("WARN", "H4_TCP", "TX error: ${e.message}", "")
            false
        }
    }

    suspend fun sendL2capOverH4Acl(
        connHandle: Int,
        l2capCid: Int,
        payload: ByteArray,
        onLog: (dir: String, proto: String, summary: String, hex: String) -> Unit
    ): Boolean {
        val h4Hex = NativeProtocolBridge.wrapL2capOverH4AclHex(connHandle, l2capCid, payload)
            ?: return false
        val bytes = h4Hex.split(" ").filter { it.length == 2 }.map { it.toInt(16).toByte() }.toByteArray()
        return sendRawH4(bytes, "L2CAP CID=0x%04X (%dB)".format(l2capCid, payload.size), onLog)
    }

    private fun startH4Reader(
        s: Socket,
        onLog: (dir: String, proto: String, summary: String, hex: String) -> Unit,
        onStatus: (Boolean, String) -> Unit
    ) {
        readerJob?.cancel()
        readerJob = scope.launch {
            try {
                val dis = DataInputStream(s.getInputStream())
                while (isActive && !s.isClosed) {
                    val indicator = dis.readUnsignedByte()
                    val frame: ByteArray = when (indicator) {
                        0x04 -> { // HCI Event: [evt_code(1), len(1), params(len)]
                            val hdr = ByteArray(2)
                            dis.readFully(hdr)
                            val len = hdr[1].toInt() and 0xFF
                            val body = ByteArray(len)
                            dis.readFully(body)
                            byteArrayOf(0x04) + hdr + body
                        }
                        0x02 -> { // HCI ACL: [handle(2), len_le(2), data(len)]
                            val hdr = ByteArray(4)
                            dis.readFully(hdr)
                            val len = (hdr[2].toInt() and 0xFF) or ((hdr[3].toInt() and 0xFF) shl 8)
                            val body = ByteArray(len.coerceAtMost(65_535))
                            dis.readFully(body)
                            byteArrayOf(0x02) + hdr + body
                        }
                        0x03 -> { // HCI SCO: [handle(2), len(1), data(len)]
                            val hdr = ByteArray(3)
                            dis.readFully(hdr)
                            val len = hdr[2].toInt() and 0xFF
                            val body = ByteArray(len)
                            dis.readFully(body)
                            byteArrayOf(0x03) + hdr + body
                        }
                        0x01 -> { // HCI Command loopback: [opcode(2), len(1), params(len)]
                            val hdr = ByteArray(3)
                            dis.readFully(hdr)
                            val len = hdr[2].toInt() and 0xFF
                            val body = ByteArray(len)
                            dis.readFully(body)
                            byteArrayOf(0x01) + hdr + body
                        }
                        else -> continue
                    }
                    val hex = frame.joinToString(" ") { "%02X".format(it) }
                    val decoded = NativeProtocolBridge.decodeH4Packet(frame)
                    onLog("RX", "H4_TCP", decoded, hex)
                }
            } catch (_: Exception) {
                if (isActive) {
                    onStatus(false, "H4-TCP bridge disconnected")
                }
            }
        }
    }

    fun disconnect() {
        readerJob?.cancel()
        readerJob = null
        runCatching { output?.close() }
        runCatching { socket?.close() }
        output = null
        socket = null
    }
}
