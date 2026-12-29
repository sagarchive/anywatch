package com.openaudiohub.app.bluetooth

import com.openaudiohub.app.data.PacketLogEntry
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Standard Wireshark-compatible PCAPNG exporter for Packet Lab reverse-engineering captures.
 *
 * Writes:
 *  - Section Header Block (SHB, 0x0A0D0D0A, little-endian magic 0x1A2B3C4D)
 *  - Interface Description Block (IDB, LinkType 147 = DLT_USER0 for vendor HCI/SPP/GATT/HID frames)
 *  - Enhanced Packet Blocks (EPB, microsecond timestamps + UTF-8 packet comment option)
 */
object PcapNgExporter {

    private const val BLOCK_SHB = 0x0A0D0D0A
    private const val BLOCK_IDB = 0x00000001
    private const val BLOCK_EPB = 0x00000006
    private const val BYTE_ORDER_MAGIC = 0x1A2B3C4D
    private const val LINKTYPE_USER0 = 147

    fun exportToBytes(entries: List<PacketLogEntry>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(buildShb())
        out.write(buildIdb())

        // Chronological order (oldest first)
        for (entry in entries.reversed()) {
            val payload = parseHex(entry.hexPayload)
            if (payload.isEmpty()) continue
            val comment = "[${entry.direction}] ${entry.protocol}: ${entry.summary}"
            out.write(buildEpb(entry.timestampMs, payload, comment))
        }
        return out.toByteArray()
    }

    private fun buildShb(): ByteArray {
        val body = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(BYTE_ORDER_MAGIC)
            .putShort(1) // major
            .putShort(0) // minor
            .putLong(-1L) // unspecified section length
            .array()
        return wrapBlock(BLOCK_SHB, body)
    }

    private fun buildIdb(): ByteArray {
        val body = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(LINKTYPE_USER0.toShort())
            .putShort(0) // reserved
            .putInt(65535) // snaplen
            .array()
        return wrapBlock(BLOCK_IDB, body)
    }

    private fun buildEpb(timestampMs: Long, payload: ByteArray, comment: String): ByteArray {
        val tsMicros = timestampMs * 1000L
        val tsHigh = (tsMicros ushr 32).toInt()
        val tsLow = (tsMicros and 0xFFFF_FFFFL).toInt()
        val paddedPayloadLen = pad4(payload.size)

        val commentBytes = comment.toByteArray(Charsets.UTF_8)
        val paddedCommentLen = pad4(commentBytes.size)
        // Option 1 (opt_comment): 4B header + paddedComment + Option 0 (opt_endofopt): 4B
        val optionsLen = 4 + paddedCommentLen + 4

        val body = ByteBuffer.allocate(20 + paddedPayloadLen + optionsLen)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0) // interface_id
            .putInt(tsHigh)
            .putInt(tsLow)
            .putInt(payload.size) // captured len
            .putInt(payload.size) // original len
            .put(payload)
            .put(ByteArray(paddedPayloadLen - payload.size))
            // opt_comment (code=1)
            .putShort(1)
            .putShort(commentBytes.size.toShort())
            .put(commentBytes)
            .put(ByteArray(paddedCommentLen - commentBytes.size))
            // opt_endofopt (code=0, len=0)
            .putShort(0)
            .putShort(0)
            .array()

        return wrapBlock(BLOCK_EPB, body)
    }

    private fun wrapBlock(blockType: Int, body: ByteArray): ByteArray {
        val totalLen = 12 + body.size
        return ByteBuffer.allocate(totalLen)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(blockType)
            .putInt(totalLen)
            .put(body)
            .putInt(totalLen)
            .array()
    }

    private fun pad4(n: Int): Int = (n + 3) and 3.inv()

    private fun parseHex(hex: String): ByteArray {
        val parts = hex.trim().split(Regex("""\s+""")).filter { it.length == 2 }
        return ByteArray(parts.size) { parts[it].toIntOrNull(16)?.toByte() ?: 0 }
    }
}
