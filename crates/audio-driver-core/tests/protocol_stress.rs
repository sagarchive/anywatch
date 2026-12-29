use audio_driver_core::harman_jbl;
use audio_driver_core::qualcomm_gaia;
use audio_driver_core::samsung_buds;
use audio_driver_core::sony_mdr::{self, MdrSessionState, MdrVersion};
use audio_driver_core::tier2::{bose_bmap, nothing_rfcomm, soundcore};
use audio_driver_core::usb_hid::{self, UsbHidVendor};
use audio_driver_core::{
    bytes_to_hex, decode_rx_frame, dispatch_anc, dispatch_battery_query, dispatch_eq_preset,
    dispatch_init_handshake, AncMode, BatteryTelemetry, CommandMaturity, DecodedEvent,
    ProtocolError, ProtocolFamily,
};

/// Fast deterministic xorshift64 PRNG for zero-dependency 150,000-frame fuzzing.
struct XorShift64(u64);
impl XorShift64 {
    fn next_u64(&mut self) -> u64 {
        let mut x = self.0;
        x ^= x << 13;
        x ^= x >> 7;
        x ^= x << 17;
        self.0 = x;
        x
    }
    fn next_u8(&mut self) -> u8 {
        (self.next_u64() & 0xFF) as u8
    }
    fn next_range(&mut self, max_exclusive: usize) -> usize {
        if max_exclusive == 0 {
            0
        } else {
            (self.next_u64() as usize) % max_exclusive
        }
    }
}

#[test]
fn test_sony_mdr_byte_stuffing_and_roundtrip() {
    // Payload intentionally containing 0x3C, 0x3D, 0x3E to verify 0x3D escape prefix
    let payload = [0x68, 0x3E, 0x3D, 0x3C, 0x00, 0x3C, 0x3E];
    let encoded = sony_mdr::encode_frame(sony_mdr::DATA_TYPE_MDR, 1, &payload);
    assert_eq!(encoded.first(), Some(&0x3E));
    assert_eq!(encoded.last(), Some(&0x3C));
    // Inner bytes must NEVER contain raw unescaped 0x3E or 0x3C
    let inner = &encoded[1..encoded.len() - 1];
    assert!(!inner.contains(&0x3E), "raw 0x3E leaked into escaped MDR frame");
    assert!(!inner.contains(&0x3C), "raw 0x3C leaked into escaped MDR frame");

    let decoded = sony_mdr::decode_frame(&encoded).expect("round-trip decode must succeed");
    assert_eq!(decoded.data_type, sony_mdr::DATA_TYPE_MDR);
    assert_eq!(decoded.seq_no, 1);
    assert_eq!(decoded.payload, payload);

    // Explicitly force checksum == 0x3C, 0x3D, and 0x3E to ensure checksum itself is escaped
    for target in [0x3Cu8, 0x3Du8, 0x3Eu8] {
        // data_type(0x0C) + seq(0) + len(0,0,0,1) = 0x0D; choose single payload byte so sum == target
        let b = target.wrapping_sub(0x0D);
        let frame = sony_mdr::encode_frame(sony_mdr::DATA_TYPE_MDR, 0, &[b]);
        let inner = &frame[1..frame.len() - 1];
        assert!(!inner.contains(&0x3C));
        assert!(!inner.contains(&0x3E));
        let dec = sony_mdr::decode_frame(&frame).expect("escaped checksum round-trip");
        assert_eq!(dec.payload, vec![b]);
    }
}

#[test]
fn test_sony_mdr_ack_state_machine_and_battery_decode() {
    let mut sess = MdrSessionState::default();
    assert_eq!(sess.next_tx_seq(), 0);
    assert_eq!(sess.next_tx_seq(), 1);
    assert_eq!(sess.next_tx_seq(), 0);

    // Incoming notification with seq=0 expects ACK with seq=1
    let ack = sess.build_ack_for_rx(0);
    let ev = sony_mdr::decode_event(&ack).unwrap();
    assert_eq!(ev, DecodedEvent::Ack { seq_no: 1 });

    // Dual TWS + Case battery RX frame: [0x11, 0x02, L=85, chg=0, R=90, chg=1, Case=60, chg=0]
    let rx = sony_mdr::encode_frame(
        sony_mdr::DATA_TYPE_MDR,
        0,
        &[0x11, 0x02, 85, 0, 90, 1, 60, 0],
    );
    let decoded = sony_mdr::decode_event(&rx).unwrap();
    assert_eq!(
        decoded,
        DecodedEvent::Battery(BatteryTelemetry {
            single: None,
            left: Some(85),
            right: Some(90),
            case: Some(60),
            charging: Some(true),
        })
    );

    // Verify v1 vs v2 ANC encoding differences
    let v1 = sony_mdr::encode_anc(AncMode::AncOn, MdrVersion::V1, 20, 0);
    let v2 = sony_mdr::encode_anc(AncMode::AncOn, MdrVersion::V2, 20, 0);
    assert_ne!(v1, v2);
    assert!(sony_mdr::decode_frame(&v1).is_ok());
    assert!(sony_mdr::decode_frame(&v2).is_ok());
}

#[test]
fn test_samsung_buds_crc16_and_battery_masking() {
    let tx = samsung_buds::encode_anc(AncMode::AncOn);
    assert_eq!(tx.first(), Some(&0xFD));
    assert_eq!(tx.last(), Some(&0xFE));
    let dec = samsung_buds::decode_frame(&tx).unwrap();
    assert_eq!(dec.msg_id, 0x78);
    assert_eq!(dec.payload, vec![0x01]);

    // EXTENDED_STATUS_UPDATED (0x61) with left=78%, right=0 (disconnected), case=255 (closed)
    let rx = samsung_buds::encode_frame(
        samsung_buds::MSG_EXTENDED_STATUS_UPDATED,
        &[0x09, 0x00, 78, 0, 0x01, 0x00, 0x11, 255],
        false,
        true,
    );
    let ev = samsung_buds::decode_event(&rx).unwrap();
    assert_eq!(
        ev,
        DecodedEvent::Battery(BatteryTelemetry {
            single: None,
            left: Some(78),
            right: None,
            case: None,
            charging: None,
        })
    );

    // Corrupting CRC must fail cleanly with ChecksumMismatch
    let mut bad = rx.clone();
    bad[4] ^= 0xFF;
    assert!(matches!(
        samsung_buds::decode_frame(&bad),
        Err(ProtocolError::ChecksumMismatch { .. })
    ));
}

#[test]
fn test_harman_jbl_and_qualcomm_gaia_roundtrip() {
    let h_anc = harman_jbl::encode_anc(AncMode::Transparency);
    assert_eq!(h_anc, vec![0xAA, 0x11, 0x01, 0x02]);
    assert_eq!(
        harman_jbl::decode_event(&h_anc).unwrap(),
        DecodedEvent::AncState {
            mode: AncMode::Transparency,
            ambient_level: None,
        }
    );

    let smart_case_rx = harman_jbl::encode_frame(harman_jbl::CMD_SMART_CASE_STATE, &[82, 84, 95, 1]);
    assert_eq!(
        harman_jbl::decode_event(&smart_case_rx).unwrap(),
        DecodedEvent::Battery(BatteryTelemetry {
            single: None,
            left: Some(82),
            right: Some(84),
            case: Some(95),
            charging: Some(true),
        })
    );

    // GAIA v3 CORE_GET_SUPPORTED_FEATURES handshake & response
    let hs = dispatch_init_handshake(ProtocolFamily::SennheiserGaia, 0).unwrap();
    let hs_dec = qualcomm_gaia::decode_frame(&hs.payload).unwrap();
    assert_eq!(hs_dec.vendor_id, qualcomm_gaia::VENDOR_SENNHEISER);
    assert_eq!(hs_dec.feature_id, qualcomm_gaia::FEATURE_CORE);
    assert_eq!(hs_dec.cmd_id, qualcomm_gaia::CORE_CMD_GET_SUPPORTED_FEATURES);

    let feat_rx = qualcomm_gaia::encode_frame(
        qualcomm_gaia::VENDOR_QUALCOMM,
        qualcomm_gaia::FEATURE_CORE,
        qualcomm_gaia::PDU_RESPONSE,
        qualcomm_gaia::CORE_CMD_GET_SUPPORTED_FEATURES,
        &[0x00, 0x02, 0x01, 0x03, 0x02],
    );
    assert_eq!(
        qualcomm_gaia::decode_event(&feat_rx).unwrap(),
        DecodedEvent::SupportedFeatures {
            vendor_id: qualcomm_gaia::VENDOR_QUALCOMM,
            features: vec![(0x02, 0x01), (0x03, 0x02)],
        }
    );
}

#[test]
fn test_tier2_and_tier3_protocols() {
    // Bose BMAP
    let bose_rx = bose_bmap::encode_frame(bose_bmap::BLOCK_STATUS, 0x02, bose_bmap::OP_STATUS, &[72]);
    assert_eq!(
        bose_bmap::decode_event(&bose_rx).unwrap(),
        DecodedEvent::Battery(BatteryTelemetry {
            single: Some(72),
            ..Default::default()
        })
    );

    // Soundcore A39xx
    let sc_tx = soundcore::encode_anc(AncMode::AncOn);
    assert_eq!(
        soundcore::decode_event(&sc_tx).unwrap(),
        DecodedEvent::AncState {
            mode: AncMode::AncOn,
            ambient_level: None,
        }
    );
    // Soundcore RX battery (scale 0..=5 -> x20%)
    let mut sc_rx = vec![0x09, 0xFF, 0x00, 0x00, 0x01, 0x01, 0x03, 15, 0x00, 4, 5, 0, 0, 3];
    let ck: u8 = sc_rx.iter().fold(0u8, |a, &b| a.wrapping_add(b));
    sc_rx.push(ck);
    assert_eq!(
        soundcore::decode_event(&sc_rx).unwrap(),
        DecodedEvent::Battery(BatteryTelemetry {
            single: None,
            left: Some(80),
            right: Some(100),
            case: Some(60),
            charging: Some(false),
        })
    );

    // Nothing RFCOMM CRC16-Modbus round-trip
    let n_rx = nothing_rfcomm::encode_frame(
        nothing_rfcomm::CMD_GET_BATTERY,
        1,
        &[3, 0x02, 0x80 | 95, 0x03, 90, 0x04, 65],
    );
    assert_eq!(
        nothing_rfcomm::decode_event(&n_rx).unwrap(),
        DecodedEvent::Battery(BatteryTelemetry {
            single: None,
            left: Some(95),
            right: Some(90),
            case: Some(65),
            charging: None,
        })
    );

    // Experimental protocols must be explicitly marked EXPERIMENTAL
    for fam in [
        ProtocolFamily::OplusHeyMelody,
        ProtocolFamily::HuaweiHiLink,
        ProtocolFamily::XiaomiMma,
        ProtocolFamily::NothingRfcomm,
    ] {
        let cmd = dispatch_anc(fam, AncMode::AncOn, 15, 0);
        assert_eq!(cmd.maturity, CommandMaturity::Experimental);
    }

    // USB-C HID SteelSeries & Logitech
    let mut ss_rx = vec![0u8; 64];
    ss_rx[0] = 0xB0;
    ss_rx[2] = 3; // 75%
    ss_rx[3] = 1; // charging
    assert_eq!(
        usb_hid::decode_usb_hid_report(UsbHidVendor::SteelSeries, &ss_rx).unwrap(),
        DecodedEvent::Battery(BatteryTelemetry {
            single: Some(75),
            charging: Some(true),
            ..Default::default()
        })
    );

    let logi_rx = [0x11, 0x01, 0x06, 0x00, 88, 50, 0x00];
    assert_eq!(
        usb_hid::decode_usb_hid_report(UsbHidVendor::LogitechLightspeed, &logi_rx).unwrap(),
        DecodedEvent::Battery(BatteryTelemetry {
            single: Some(88),
            charging: Some(false),
            ..Default::default()
        })
    );

    // Standard BLE Battery 0x180F / 0x2A19
    assert_eq!(
        usb_hid::decode_ble_battery_characteristic(&[64]).unwrap(),
        DecodedEvent::Battery(BatteryTelemetry {
            single: Some(64),
            ..Default::default()
        })
    );
    assert!(usb_hid::decode_ble_battery_characteristic(&[101]).is_err());
}

#[test]
fn fuzz_150k_random_and_malformed_frames_zero_panics() {
    let mut rng = XorShift64(0x0A0D_10B0_2026_CAFE);
    let families = [
        ProtocolFamily::SonyMdrV2,
        ProtocolFamily::SonyMdrV1,
        ProtocolFamily::SamsungSppBuds,
        ProtocolFamily::HarmanJblGatt,
        ProtocolFamily::QualcommGaiaV3,
        ProtocolFamily::SennheiserGaia,
        ProtocolFamily::BoseBmap,
        ProtocolFamily::SoundcoreA39xx,
        ProtocolFamily::NothingRfcomm,
        ProtocolFamily::OplusHeyMelody,
        ProtocolFamily::HuaweiHiLink,
        ProtocolFamily::XiaomiMma,
        ProtocolFamily::UsbHidGaming,
        ProtocolFamily::StandardBleHfp,
        ProtocolFamily::PassiveWired,
    ];

    // 1. 120,000 completely random / boundary-mutated RX buffers across all 15 protocol families
    let mut buf = Vec::with_capacity(256);
    for i in 0..120_000usize {
        let fam = families[i % families.len()];
        let len = match i % 10 {
            0 => 0,
            1 => 1,
            2 => rng.next_range(12),
            _ => rng.next_range(128),
        };
        buf.clear();
        for _ in 0..len {
            buf.push(rng.next_u8());
        }
        // Inject protocol sync bytes on 25% of frames to reach deeper parser branches
        if len >= 2 && i % 4 == 0 {
            match fam {
                ProtocolFamily::SonyMdrV2 | ProtocolFamily::SonyMdrV1 => {
                    buf[0] = 0x3E;
                    buf[len - 1] = 0x3C;
                }
                ProtocolFamily::SamsungSppBuds => {
                    buf[0] = 0xFD;
                    buf[len - 1] = 0xFE;
                }
                ProtocolFamily::HarmanJblGatt => buf[0] = 0xAA,
                ProtocolFamily::QualcommGaiaV3 | ProtocolFamily::SennheiserGaia => {
                    buf[0] = 0xFF;
                    buf[1] = 0x03;
                }
                ProtocolFamily::SoundcoreA39xx if len >= 5 => {
                    buf[..5].copy_from_slice(&soundcore::RX_PREFIX);
                }
                ProtocolFamily::NothingRfcomm if len >= 3 => {
                    buf[..3].copy_from_slice(&nothing_rfcomm::HEADER_MAGIC);
                }
                _ => {}
            }
        }
        let _ = decode_rx_frame(fam, &buf);
    }

    // 2. 30,000 randomized encode->decode round-trips verifying 100% parity
    for i in 0..30_000usize {
        let len = rng.next_range(48);
        buf.clear();
        for _ in 0..len {
            buf.push(rng.next_u8());
        }
        match i % 4 {
            0 => {
                let seq = (i & 1) as u8;
                let frame = sony_mdr::encode_frame(sony_mdr::DATA_TYPE_MDR, seq, &buf);
                let dec = sony_mdr::decode_frame(&frame).expect("Sony MDR fuzz round-trip");
                assert_eq!(dec.seq_no, seq);
                assert_eq!(dec.payload, buf);
            }
            1 => {
                let msg_id = rng.next_u8();
                let frame = samsung_buds::encode_frame(msg_id, &buf, (i & 2) != 0, (i & 4) != 0);
                let dec = samsung_buds::decode_frame(&frame).expect("Samsung Buds fuzz round-trip");
                assert_eq!(dec.msg_id, msg_id);
                assert_eq!(dec.payload, buf);
            }
            2 => {
                let cmd = rng.next_u8();
                let frame = harman_jbl::encode_frame(cmd, &buf);
                let dec = harman_jbl::decode_frame(&frame).expect("Harman fuzz round-trip");
                assert_eq!(dec.cmd_id, cmd);
                assert_eq!(dec.payload, buf);
            }
            _ => {
                let feat = rng.next_u8();
                let cmd = rng.next_u8() & 0x3F;
                let frame = qualcomm_gaia::encode_frame(0x001D, feat, 0x00, cmd, &buf);
                let dec = qualcomm_gaia::decode_frame(&frame).expect("GAIA v3 fuzz round-trip");
                assert_eq!(dec.feature_id, feat);
                assert_eq!(dec.cmd_id, cmd);
                assert_eq!(dec.payload, buf);
            }
        }
    }

    // 3. Exercise every dispatch function across all families
    for &fam in &families {
        for mode in [AncMode::AncOn, AncMode::Transparency, AncMode::Off] {
            let cmd = dispatch_anc(fam, mode, 12, 1);
            let _ = bytes_to_hex(&cmd.payload);
        }
        let _ = dispatch_eq_preset(fam, 2, 0);
        let _ = dispatch_battery_query(fam, true, 0);
        let _ = dispatch_init_handshake(fam, 0);
    }
}

#[test]
fn test_apple_watch_continuity_l2cap_and_network_relay_fuzz() {
    use audio_driver_core::apple_watch::{
        self, NetworkRelayClass, CONTINUITY_NEARBY_ACTION, CONTINUITY_NEARBY_INFO, L2CAP_CID_BT_CL,
    };

    // 1. Apple Watch Setup/Pairing Mode BLE 0x004C Nearby Action (type=0x0F, len=5, flags=0x05, action=0x06)
    let setup_adv = [CONTINUITY_NEARBY_ACTION, 0x05, 0x05, 0x06, 0xAA, 0xBB, 0xCC];
    let info = apple_watch::decode_apple_continuity(&setup_adv).expect("valid setup adv");
    assert!(info.is_watch_candidate);
    assert!(info.in_pairing_setup_mode);
    assert_eq!(info.tlv_label, "NearbyAction");

    // 2. Paired Apple Watch Nearby Info (type=0x10, len=5, status=0x0B, data_flags=0x04)
    let paired_adv = [CONTINUITY_NEARBY_INFO, 0x05, 0x0B, 0x04, 0x11, 0x22, 0x33];
    let info2 = apple_watch::decode_apple_continuity(&paired_adv).expect("valid paired adv");
    assert!(info2.is_watch_candidate);
    assert!(!info2.in_pairing_setup_mode);

    // 3. 6-digit manual PIN validator
    assert!(apple_watch::validate_manual_pin("482910"));
    assert!(!apple_watch::validate_manual_pin("48291"));
    assert!(!apple_watch::validate_manual_pin("48291A"));

    // 4. L2CAP BT_CL (CID 0x003A) round-trip
    let bt_cl = apple_watch::encode_bt_cl_frame(0x01, 0x00, 7, &[0xDE, 0xAD, 0xBE, 0xEF]);
    let dec_cl = apple_watch::decode_bt_cl_frame(&bt_cl).expect("BT_CL round-trip");
    assert_eq!(dec_cl.cid, L2CAP_CID_BT_CL);
    assert_eq!(dec_cl.opcode, 0x01);
    assert_eq!(dec_cl.seq, 7);
    assert_eq!(dec_cl.payload, vec![0xDE, 0xAD, 0xBE, 0xEF]);

    // 5. NetworkRelay + IPsec ESP Class-C envelope round-trip
    let nr = apple_watch::encode_network_relay_esp(
        NetworkRelayClass::ClassC,
        0x1122_3344,
        42,
        &[0x60, 0x00, 0x00, 0x00],
    );
    let dec_nr = apple_watch::decode_network_relay_esp(&nr).expect("NetworkRelay round-trip");
    assert_eq!(dec_nr.link_class, NetworkRelayClass::ClassC);
    assert_eq!(dec_nr.esp_spi, 0x1122_3344);
    assert_eq!(dec_nr.esp_seq, 42);
    assert_eq!(dec_nr.payload, vec![0x60, 0x00, 0x00, 0x00]);

    // 6. 20,000 random malformed inputs across all three Apple Watch decoders: 0 panics
    let mut rng = XorShift64(0xABCD_1234_5678_90EF);
    let mut buf = Vec::with_capacity(64);
    for _ in 0..20_000 {
        buf.clear();
        let n = rng.next_range(64);
        for _ in 0..n {
            buf.push(rng.next_u8());
        }
        let _ = apple_watch::decode_apple_continuity(&buf);
        let _ = apple_watch::decode_bt_cl_frame(&buf);
        let _ = apple_watch::decode_network_relay_esp(&buf);
        let _ = apple_watch::decode_nrlp_frame(&buf);
        let _ = apple_watch::decode_alloy_data_message(&buf);
        let _ = apple_watch::decode_shoes_reply(&buf);
    }
}

#[test]
fn test_optical_temporal_chroma_demodulator_100pct_recovery() {
    use audio_driver_core::optical_pairing::{
        demodulate_temporal_chroma, generate_synthetic_chroma_sequence, DEFAULT_GRID_SIZE,
    };

    let (expected_bits, cb, cr) = generate_synthetic_chroma_sequence(DEFAULT_GRID_SIZE, 24, 0xCAFE_BABE_1234_5678);
    let res = demodulate_temporal_chroma(DEFAULT_GRID_SIZE, &cb, &cr).expect("demod must succeed");
    assert_eq!(res.grid_size, DEFAULT_GRID_SIZE);
    assert_eq!(res.frame_count, 24);
    assert!(res.locked, "expected lock with SNR >= 55, got {}", res.snr_score);
    assert_eq!(res.heatmap.len(), DEFAULT_GRID_SIZE * DEFAULT_GRID_SIZE);

    // Note: global sign polarity has 180-degree ambiguity depending on first frame phase,
    // so recovered bits match either `expected_bits` or bitwise-inverted `!expected_bits`.
    let inverted: Vec<u8> = expected_bits.iter().map(|&b| !b).collect();
    assert!(
        res.bit_payload == expected_bits || res.bit_payload == inverted,
        "recovered optical bit matrix must match ground truth up to global phase polarity"
    );
}

#[test]
fn test_h4_hci_l2cap_003a_rtl8761_and_watch_dissectors() {
    use audio_driver_core::apple_watch::{
        decode_alloy_data_message, decode_nrlp_frame, decode_shoes_reply, encode_alloy_data_message,
        encode_nrlp_frame, encode_shoes_reply, AlloyDataMessage, NrlpPacketType, ShoesReply,
        ALLOY_FLAG_APP, L2CAP_CID_BT_CL,
    };
    use audio_driver_core::hci_transport::{
        self, DecodedH4Packet, HCI_OP_RESET, HCI_OP_RTL_DOWNLOAD_PATCH,
    };

    // 1. H4 HCI_Reset + Command Complete decode
    let reset = hci_transport::encode_hci_reset_h4();
    assert_eq!(reset, vec![0x01, 0x03, 0x0C, 0x00]);
    let cc = [0x04, 0x0E, 0x04, 0x01, 0x03, 0x0C, 0x00];
    assert_eq!(
        hci_transport::decode_h4_packet(&cc).unwrap(),
        DecodedH4Packet::CommandComplete {
            num_hci_packets: 1,
            opcode: HCI_OP_RESET,
            status: 0,
            return_params: vec![],
        }
    );

    // 2. Wrap Apple Watch Magnet (CID 0x003A) inside H4 HCI ACL and round-trip decode
    let acl = hci_transport::encode_l2cap_over_h4_acl(0x0040, L2CAP_CID_BT_CL, &[0x10, 0x01, 0xAA, 0xBB]);
    assert_eq!(
        hci_transport::decode_h4_packet(&acl).unwrap(),
        DecodedH4Packet::AclL2cap {
            conn_handle: 0x0040,
            pb_flag: 0,
            bc_flag: 0,
            l2cap_cid: L2CAP_CID_BT_CL,
            l2cap_payload: vec![0x10, 0x01, 0xAA, 0xBB],
        }
    );

    // 3. Realtek RTL8761BU 0xFC20 patch chunker (final chunk sets bit 0x80)
    let chunk = hci_transport::encode_rtl8761_patch_chunk(5, true, &[0xAA, 0xBB, 0xCC]);
    assert_eq!(u16::from_le_bytes([chunk[0], chunk[1]]), HCI_OP_RTL_DOWNLOAD_PATCH);
    assert_eq!(chunk[2], 4); // 1 index byte + 3 data bytes
    assert_eq!(chunk[3], 0x85); // 5 | 0x80

    // 4. NRLP round-trip
    let nrlp = encode_nrlp_frame(NrlpPacketType::Esp as u8, 18, 17, &[0x09, 0x9A, 0x13, 0x2F]);
    let dec_nrlp = decode_nrlp_frame(&nrlp).unwrap();
    assert_eq!(dec_nrlp.seq_no, 18);
    assert_eq!(dec_nrlp.ack_no, 17);
    assert_eq!(dec_nrlp.packet_type, 0x64);

    // 5. Alloy DataMessage round-trip (WatchWitch Fig. 3)
    let alloy = AlloyDataMessage {
        msg_type: 0x01,
        sequence: 99,
        stream_id: 7,
        flags: ALLOY_FLAG_APP,
        response_id: String::new(),
        message_uuid: "550E8400-E29B-41D4-A716-446655440000".to_string(),
        topic: Some("com.apple.private.alloy.health.sync.classc".to_string()),
        payload: vec![0x62, 0x70, 0x6C, 0x69, 0x73, 0x74],
        expiry_unix: Some(1_798_500_000),
    };
    let alloy_bytes = encode_alloy_data_message(&alloy);
    let dec_alloy = decode_alloy_data_message(&alloy_bytes).unwrap();
    assert_eq!(dec_alloy.sequence, 99);
    assert_eq!(dec_alloy.topic.as_deref(), Some("com.apple.private.alloy.health.sync.classc"));
    assert_eq!(dec_alloy.expiry_unix, Some(1_798_500_000));
    assert_eq!(dec_alloy.payload, alloy.payload);

    // 6. Shoes Reply round-trip (WatchWitch Fig. 7)
    let shoes = ShoesReply {
        domain: 0,
        code: 0,
        expensive: false,
        cellular: false,
        wifi: true,
        constrained: false,
        denied: false,
    };
    let shoes_raw = encode_shoes_reply(&shoes);
    assert_eq!(decode_shoes_reply(&shoes_raw).unwrap(), shoes);
}


