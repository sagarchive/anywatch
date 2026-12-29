package com.anywatch.app

import com.anywatch.app.capture.PacketLogEntry
import com.anywatch.app.capture.PcapNgExporter
import com.anywatch.app.nativebridge.AnyWatchNativeBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AnyWatchNativeBridgeTest {

    @Test
    fun testAppleWatchNativeStackViaJni() {
        assertTrue("Expected libanywatch_jni.so to load", AnyWatchNativeBridge.isNativeLoaded)

        // 1. BLE 0x004C NearbyAction Watch setup beacon
        val setupAdv = byteArrayOf(0x0F, 0x05, 0x05, 0x06, 0x11, 0x22, 0x33)
        val decoded = AnyWatchNativeBridge.decodeAppleContinuity(setupAdv)
        assertNotNull(decoded)
        assertTrue(decoded!!.isWatchCandidate)
        assertTrue(decoded.inPairingSetupMode)
        assertEquals("NearbyAction", decoded.tlvLabel)

        // 2. Manual 6-digit PIN + L2CAP BT_CL 0x003A + NetworkRelay/ESP
        assertTrue(AnyWatchNativeBridge.validateWatchPin("482910"))
        assertTrue(!AnyWatchNativeBridge.validateWatchPin("12AB56"))

        val btClHex = AnyWatchNativeBridge.buildWatchBtClFrameHex(0x01, 0x02, 1, "482910".toByteArray())
        assertNotNull(btClHex)
        assertTrue(btClHex!!.startsWith("3A 00 "))

        val nrHex = AnyWatchNativeBridge.buildWatchNetworkRelayEspHex(3, 0x0A0B0C0D, 1, byteArrayOf(0x60, 0x00))
        assertNotNull(nrHex)
        assertTrue(nrHex!!.startsWith("4E 52 01 03 "))

        // 3. Clean-room optical temporal chrominance demodulator self-test
        val opt = AnyWatchNativeBridge.runOpticalSelfTest(gridSize = 16, frameCount = 24)
        assertNotNull(opt)
        assertTrue(opt!!.locked)
        assertEquals(256, opt.heatmap.size)

        // 4. H4 HCI ACL L2CAP 0x003A + RTL8761BU 0xFC20 chunker
        val h4Hex = AnyWatchNativeBridge.wrapL2capOverH4AclHex(0x0040, 0x003A, byteArrayOf(0x10, 0x01, 0xAA.toByte()))
        assertNotNull(h4Hex)
        val h4Bytes = AnyWatchNativeBridge.hexToBytes(h4Hex!!)
        assertTrue(AnyWatchNativeBridge.decodeH4Packet(h4Bytes).contains("ACL_L2CAP|0x0040|0x003A"))
        assertEquals("20 FC 03 83 11 22", AnyWatchNativeBridge.buildRtl8761PatchChunkHex(3, true, byteArrayOf(0x11, 0x22)))

        // 5. WatchWitch layer dissectors
        for (layer in listOf("MAGNET", "NRLP", "ESP", "ALLOY", "SHOES")) {
            val sampleHex = AnyWatchNativeBridge.buildSampleWatchPacketHex(layer)
            assertNotNull(sampleHex)
            val res = AnyWatchNativeBridge.dissectWatchLayer(layer, AnyWatchNativeBridge.hexToBytes(sampleHex!!))
            assertTrue("Expected OK for $layer, got $res", res.startsWith("OK|"))
        }
    }

    @Test
    fun testZeroRootAppleEcosystemViaJni() {
        assertTrue(AnyWatchNativeBridge.isNativeLoaded)

        // 1. AirPods Pro 2 USB-C BLE 0x004C/0x07 + AAP PSM 0x1001 Mode
        val apPkt = byteArrayOf(
            0x07, 0x19, 0x01, 0x24, 0x20, 0x0A, 0x89.toByte(), 0x47, 0x01,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00
        )
        val ap = AnyWatchNativeBridge.decodeAirPodsProximity(apPkt)
        assertNotNull(ap)
        assertEquals("AirPods Pro 2 (USB-C)", ap!!.modelName)
        assertEquals(90, ap.leftPercent)
        assertEquals(80, ap.rightPercent)
        assertEquals(70, ap.casePercent)

        val aapMode = AnyWatchNativeBridge.buildAirPodsAapCommandBytes("MODE", 4)
        assertEquals("OK|MODE|ADAPTIVE", AnyWatchNativeBridge.decodeAirPodsAapEvent(aapMode!!.second))

        // 2. AirTag + IETF DULT (0xFCB2) + Auracast (0x1856)
        val airtagRaw = ByteArray(27).also {
            it[0] = 0x12; it[1] = 0x19; it[2] = 0x10; it[3] = 0xCA.toByte(); it[4] = 0xFE.toByte()
        }
        val at = AnyWatchNativeBridge.decodeTrackerFrame(0x004C, airtagRaw)
        assertTrue(at!!.separatedFromOwner && at.canNonOwnerRing)

        val dult = AnyWatchNativeBridge.decodeTrackerFrame(0xFCB2, byteArrayOf(0x01, 0x00, 0x11, 0x22))
        assertEquals("DULT_APPLE", dult!!.ecosystemCode)
        assertTrue(dult.separatedFromOwner)

        val pba = AnyWatchNativeBridge.decodeAuracastPba(byteArrayOf(0x06, 9, 8, 0x03) + "Gate A1".toByteArray(), "")
        assertEquals("Gate A1", pba!!.broadcastName)

        // 3. Zero-App Apple HID Descriptor, Clipboard Keystrokes & Camera Shutter
        assertTrue(AnyWatchNativeBridge.getAppleHidDescriptorBytes()!!.size > 100)
        assertEquals(18, AnyWatchNativeBridge.encodeHidTextReports("OTP:4829\n").size)
        assertEquals(0xE9.toByte(), AnyWatchNativeBridge.encodeHidConsumerBytes("SHUTTER")!![0])

        // 4. NFC Forum Type 4 Tag NDEF URI + ISO-DEP APDU State Machine
        val ndef = AnyWatchNativeBridge.buildNdefUriFileBytes("http://192.168.1.50:8765/d/abcdef01")!!
        val selAid = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, 0x07, 0xD2.toByte(), 0x76, 0x00, 0x00, 0x85.toByte(), 0x01, 0x01, 0x00)
        val (st1, r1) = AnyWatchNativeBridge.processNfcType4Apdu(0, ndef, selAid)
        assertEquals(0, st1)
        assertEquals(0x90.toByte(), r1[0])
        val selNdef = byteArrayOf(0x00, 0xA4.toByte(), 0x00, 0x0C, 0x02, 0xE1.toByte(), 0x04)
        val (st2, r2) = AnyWatchNativeBridge.processNfcType4Apdu(st1, ndef, selNdef)
        assertEquals(2, st2)
        assertEquals(0x90.toByte(), r2[0])
    }

    @Test
    fun testPcapNgExporterProducesValidWiresharkFormat() {
        val entries = listOf(
            PacketLogEntry(1_700_000_000_100L, "RX", "APPLE_BLE_004C", "Watch Setup Beacon", "0F 05 05 06 11 22 33"),
            PacketLogEntry(1_700_000_000_000L, "TX", "WATCH_HCI", "Magnet 0x003A Probe", "02 40 00 08 00 04 00 3A 00 10 01 00 00")
        )
        val bytes = PcapNgExporter.exportToBytes(entries)
        assertTrue(bytes.size > 60)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x0A0D0D0A, bb.int)
        assertEquals(28, bb.int)
        assertEquals(0x1A2B3C4D, bb.int)
    }
}
