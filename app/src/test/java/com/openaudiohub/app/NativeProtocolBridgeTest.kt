package com.openaudiohub.app

import com.openaudiohub.app.bluetooth.PcapNgExporter
import com.openaudiohub.app.data.AncMode
import com.openaudiohub.app.data.PacketLogEntry
import com.openaudiohub.app.drivers.CommandMaturity
import com.openaudiohub.app.drivers.DecodedRxEvent
import com.openaudiohub.app.drivers.DriverRegistry
import com.openaudiohub.app.drivers.NativeProtocolBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class NativeProtocolBridgeTest {

    @Test
    fun testRustJniBridgeLoadedAndRoundTrips() {
        assertTrue(
            "Expected Rust libaudio_driver_jni.so to load via java.library.path",
            NativeProtocolBridge.isNativeLoaded
        )

        // Tier 1: Sony MDR v2 ANC + ACK
        val sony = DriverRegistry.resolve("SONY_MDR_V2")
        val sonyAnc = sony.buildAncCommand(AncMode.ANC_ON, ambientLevel = 15)
        assertTrue(sonyAnc.fromRustCore)
        assertTrue(sonyAnc.payloadHex.startsWith("3E "))
        assertTrue(sonyAnc.payloadHex.endsWith(" 3C"))

        val ackHex = NativeProtocolBridge.buildSonyAckHex(1)
        assertNotNull(ackHex)
        val ackBytes = ackHex!!.split(" ").map { it.toInt(16).toByte() }.toByteArray()
        assertEquals(DecodedRxEvent.Ack(1), sony.decodeRx(ackBytes))

        // Tier 1: Samsung Buds SPP CRC16
        val buds = DriverRegistry.resolve("SAMSUNG_SPP_BUDS")
        val budsAnc = buds.buildAncCommand(AncMode.TRANSPARENCY)
        assertTrue(budsAnc.payloadHex.startsWith("FD "))
        assertTrue(budsAnc.payloadHex.endsWith(" FE"))

        // Tier 1: Qualcomm GAIA v3 + Sennheiser Vendor ID handshake
        val senn = DriverRegistry.resolve("SENNHEISER_GAIA")
        val hs = senn.buildInitHandshake()
        assertNotNull(hs)
        assertTrue(hs!!.payloadHex.startsWith("FF 03 00 00 04 95"))

        // Tier 2: Soundcore verified & Nothing/Oplus EXPERIMENTAL maturity
        val sc = DriverRegistry.resolve("SOUNDCORE_A39XX").buildAncCommand(AncMode.ANC_ON)
        assertEquals(CommandMaturity.VERIFIED, sc.maturity)
        assertTrue(sc.payloadHex.startsWith("08 EE 00 00 00"))

        val oplus = DriverRegistry.resolve("OPLUS_HEYMELODY").buildAncCommand(AncMode.ANC_ON)
        assertEquals(CommandMaturity.EXPERIMENTAL, oplus.maturity)

        // Tier 3: USB-C HID Logitech LIGHTSPEED battery decode
        val logiRx = byteArrayOf(0x11, 0x01, 0x06, 0x00, 88, 50, 0x00)
        val decodedLogi = NativeProtocolBridge.decodeUsbHidReport(0x046D, logiRx)
        assertTrue(decodedLogi is DecodedRxEvent.Battery)
        assertEquals(88, (decodedLogi as DecodedRxEvent.Battery).telemetry.single)

        // Standard BLE Battery 0x180F / 0x2A19
        val bleBatt = NativeProtocolBridge.decodeRxFrame("STANDARD_BLE_HFP", byteArrayOf(73))
        assertTrue(bleBatt is DecodedRxEvent.Battery)
        assertEquals(73, (bleBatt as DecodedRxEvent.Battery).telemetry.single)
    }

    @Test
    fun testPcapNgExporterProducesValidWiresharkFormat() {
        val entries = listOf(
            PacketLogEntry(1_700_000_000_100L, "RX", "HARMAN_JBL_GATT", "Battery 85%", "AA 01 01 55"),
            PacketLogEntry(1_700_000_000_000L, "TX", "HARMAN_JBL_GATT", "ANC On", "AA 11 01 01")
        )
        val bytes = PcapNgExporter.exportToBytes(entries)
        assertTrue("PCAPNG output too small", bytes.size > 60)

        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x0A0D0D0A, bb.int) // SHB block type
        val shbLen = bb.int
        assertEquals(28, shbLen)
        assertEquals(0x1A2B3C4D, bb.int) // Little-endian byte order magic
    }

    @Test
    fun testAppleWatchNativeRustJniBindings() {
        assertTrue(NativeProtocolBridge.isNativeLoaded)

        // BLE 0x004C NearbyAction Watch Setup Mode (type=0x0F, len=5, flags=0x05, action=0x06)
        val setupAdv = byteArrayOf(0x0F, 0x05, 0x05, 0x06, 0x11, 0x22, 0x33)
        val decoded = NativeProtocolBridge.decodeAppleContinuity(setupAdv)
        assertNotNull(decoded)
        assertTrue(decoded!!.isWatchCandidate)
        assertTrue(decoded.inPairingSetupMode)
        assertEquals("NearbyAction", decoded.tlvLabel)

        // 6-digit manual PIN validator via Rust JNI
        assertTrue(NativeProtocolBridge.validateWatchPin("123456"))
        assertTrue(!NativeProtocolBridge.validateWatchPin("12AB56"))

        // L2CAP BT_CL fixed CID 0x003A header (little-endian: 3A 00)
        val btClHex = NativeProtocolBridge.buildWatchBtClFrameHex(0x01, 0x02, 1, "123456".toByteArray())
        assertNotNull(btClHex)
        assertTrue("Expected CID 0x003A LE prefix, got $btClHex", btClHex!!.startsWith("3A 00 "))

        // NetworkRelay Class-C IPsec/ESP envelope (magic 4E 52 01 03)
        val nrHex = NativeProtocolBridge.buildWatchNetworkRelayEspHex(3, 0x0A0B0C0D, 1, byteArrayOf(0x60, 0x00))
        assertNotNull(nrHex)
        assertTrue("Expected NetworkRelay magic + Class-C, got $nrHex", nrHex!!.startsWith("4E 52 01 03 "))
    }

    @Test
    fun testOpticalDemodulatorHciAndWatchDissectorsViaJni() {
        assertTrue(NativeProtocolBridge.isNativeLoaded)

        // 1. Clean-room temporal chrominance optical self-test (24 frames, 16x16 matrix)
        val opt = NativeProtocolBridge.runOpticalSelfTest(gridSize = 16, frameCount = 24)
        assertNotNull(opt)
        assertTrue("Expected optical SNR lock, got SNR=${opt!!.snrScore}", opt.locked)
        assertEquals(256, opt.heatmap.size)
        assertTrue(opt.bitPayloadHex.isNotBlank())

        // 2. Wrap Magnet CID 0x003A inside H4 HCI ACL and decode back through Rust
        val h4Hex = NativeProtocolBridge.wrapL2capOverH4AclHex(0x0040, 0x003A, byteArrayOf(0x10, 0x01, 0xAA.toByte()))
        assertNotNull(h4Hex)
        assertTrue(h4Hex!!.startsWith("02 40 00 "))
        val h4Bytes = h4Hex.split(" ").map { it.toInt(16).toByte() }.toByteArray()
        val decodedH4 = NativeProtocolBridge.decodeH4Packet(h4Bytes)
        assertTrue("Expected ACL_L2CAP CID 0x003A, got $decodedH4", decodedH4.contains("ACL_L2CAP|0x0040|0x003A"))

        // 3. Realtek RTL8761BU 0xFC20 firmware patch chunker
        val rtlHex = NativeProtocolBridge.buildRtl8761PatchChunkHex(3, true, byteArrayOf(0x11, 0x22))
        assertEquals("20 FC 03 83 11 22", rtlHex)

        // 4. Round-trip sample WatchWitch layers (MAGNET, NRLP, ESP, ALLOY, SHOES)
        for (layer in listOf("MAGNET", "NRLP", "ESP", "ALLOY", "SHOES")) {
            val sampleHex = NativeProtocolBridge.buildSampleWatchPacketHex(layer)
            assertNotNull("Expected sample packet for $layer", sampleHex)
            val bytes = sampleHex!!.split(" ").map { it.toInt(16).toByte() }.toByteArray()
            val dissected = NativeProtocolBridge.dissectWatchLayer(layer, bytes)
            assertTrue("Expected OK dissection for $layer, got $dissected", dissected.startsWith("OK|"))
        }
    }

    @Test
    fun testZeroRootAppleEcosystemSuiteViaJni() {
        assertTrue(NativeProtocolBridge.isNativeLoaded)

        // 1. AirPods Pro 2 USB-C BLE 0x004C/0x07 Proximity Pairing + AAP PSM 0x1001 Mode round-trip
        val apPkt = byteArrayOf(
            0x07, 0x19, 0x01, 0x24, 0x20, 0x0A, 0x89.toByte(), 0x47, 0x01,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00
        )
        val ap = NativeProtocolBridge.decodeAirPodsProximity(apPkt)
        assertNotNull(ap)
        assertEquals("AirPods Pro 2 (USB-C)", ap!!.modelName)
        assertEquals(90, ap.leftPercent)
        assertEquals(80, ap.rightPercent)
        assertEquals(70, ap.casePercent)
        assertTrue(ap.caseCharging)

        val aapMode = NativeProtocolBridge.buildAirPodsAapCommandBytes("MODE", 4)
        assertNotNull(aapMode)
        assertEquals("OK|MODE|ADAPTIVE", NativeProtocolBridge.decodeAirPodsAapEvent(aapMode!!.second))

        // 2. Tracker Radar: Separated AirTag (0x004C/0x12) + AirTag 2 IETF DULT (0xFCB2) + Auracast (0x1856)
        val airtagRaw = ByteArray(27).also {
            it[0] = 0x12; it[1] = 0x19; it[2] = 0x10; it[3] = 0xCA.toByte(); it[4] = 0xFE.toByte()
        }
        val at = NativeProtocolBridge.decodeTrackerFrame(0x004C, airtagRaw)
        assertNotNull(at)
        assertTrue(at!!.separatedFromOwner)
        assertTrue(at.canNonOwnerRing)

        val dult = NativeProtocolBridge.decodeTrackerFrame(0xFCB2, byteArrayOf(0x01, 0x00, 0x11, 0x22))
        assertNotNull(dult)
        assertEquals("DULT_APPLE", dult!!.ecosystemCode)
        assertTrue(dult.separatedFromOwner)

        val pba = NativeProtocolBridge.decodeAuracastPba(byteArrayOf(0x06, 9, 8, 0x03) + "Gate A1".toByteArray(), "")
        assertNotNull(pba)
        assertEquals("Gate A1", pba!!.broadcastName)
        assertTrue(pba.highQuality)

        // 3. Zero-App Apple HID Descriptor, Clipboard Keystrokes & Camera Shutter
        val desc = NativeProtocolBridge.getAppleHidDescriptorBytes()
        assertNotNull(desc)
        assertTrue(desc!!.size > 100)
        val kbReports = NativeProtocolBridge.encodeHidTextReports("OTP:4829\n")
        assertEquals(18, kbReports.size) // 9 chars * (press + release)
        val shutter = NativeProtocolBridge.encodeHidConsumerBytes("SHUTTER")
        assertNotNull(shutter)
        assertEquals(0xE9.toByte(), shutter!![0])

        // 4. NFC Forum Type 4 Tag NDEF URI + ISO-DEP APDU Read Sequence (iPhone Safari Tap-Drop)
        val ndefFile = NativeProtocolBridge.buildNdefUriFileBytes("http://192.168.1.50:8765/d/abcdef01")
        assertNotNull(ndefFile)
        val selAid = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, 0x07, 0xD2.toByte(), 0x76, 0x00, 0x00, 0x85.toByte(), 0x01, 0x01, 0x00)
        val (st1, r1) = NativeProtocolBridge.processNfcType4Apdu(0, ndefFile!!, selAid)
        assertEquals(0, st1)
        assertEquals(0x90.toByte(), r1[0])
        val selNdef = byteArrayOf(0x00, 0xA4.toByte(), 0x00, 0x0C, 0x02, 0xE1.toByte(), 0x04)
        val (st2, r2) = NativeProtocolBridge.processNfcType4Apdu(st1, ndefFile, selNdef)
        assertEquals(2, st2)
        assertEquals(0x90.toByte(), r2[0])
    }
}
