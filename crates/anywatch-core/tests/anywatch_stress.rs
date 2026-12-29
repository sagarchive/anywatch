use anywatch_core::{
    airpods_zero_root, apple_hid, apple_watch, hci_transport, nfc_ndef, optical_pairing,
    tracker_radar,
};

#[test]
fn test_apple_watch_stack_roundtrip_and_fuzz() {
    // 1. BLE 0x004C NearbyAction Watch setup beacon
    let setup_adv = [0x0F, 0x05, 0x05, 0x06, 0x4A, 0x7C, 0x91];
    let info = apple_watch::decode_apple_continuity(&setup_adv).expect("watch continuity");
    assert!(info.is_watch_candidate);
    assert!(info.in_pairing_setup_mode);
    assert!(apple_watch::validate_manual_pin("482910"));
    assert!(!apple_watch::validate_manual_pin("48A910"));

    // 2. Magnet BT_CL (0x003A), NRLP, NetworkRelay/ESP, Alloy, Shoes
    let magnet = apple_watch::encode_bt_cl_frame(0x10, 0x01, 1, &[1, 2, 3, 4]);
    let dm = apple_watch::decode_bt_cl_frame(&magnet).expect("magnet");
    assert_eq!(dm.cid, 0x003A);
    assert_eq!(dm.payload, vec![1, 2, 3, 4]);

    let nrlp = apple_watch::encode_nrlp_frame(apple_watch::NrlpPacketType::Esp as u8, 9, 8, &[0xAA, 0xBB]);
    let dn = apple_watch::decode_nrlp_frame(&nrlp).expect("nrlp");
    assert_eq!(dn.seq_no, 9);
    assert_eq!(dn.ack_no, 8);

    let esp = apple_watch::encode_network_relay_esp(
        apple_watch::NetworkRelayClass::ClassC,
        0x1122_3344,
        7,
        &[0x60, 0x00],
    );
    let de = apple_watch::decode_network_relay_esp(&esp).expect("esp");
    assert_eq!(de.esp_spi, 0x1122_3344);

    let alloy = apple_watch::encode_alloy_data_message(&apple_watch::AlloyDataMessage {
        msg_type: 0x01,
        sequence: 3,
        stream_id: 1,
        flags: apple_watch::ALLOY_FLAG_APP,
        response_id: String::new(),
        message_uuid: "550E8400-E29B-41D4-A716-446655440000".to_string(),
        topic: Some("com.apple.private.alloy.health.sync.classc".to_string()),
        payload: vec![0x62, 0x70, 0x6C, 0x69, 0x73, 0x74],
        expiry_unix: None,
    });
    let da = apple_watch::decode_alloy_data_message(&alloy).expect("alloy");
    assert_eq!(da.sequence, 3);
    assert_eq!(da.topic.as_deref(), Some("com.apple.private.alloy.health.sync.classc"));

    let shoes = apple_watch::encode_shoes_reply(&apple_watch::ShoesReply {
        domain: 0,
        code: 0,
        expensive: false,
        cellular: false,
        wifi: true,
        constrained: false,
        denied: false,
    });
    let ds = apple_watch::decode_shoes_reply(&shoes).expect("shoes");
    assert!(ds.wifi);

    // 3. H4 HCI L2CAP 0x003A + RTL8761BU 0xFC20 chunker
    let h4 = hci_transport::encode_l2cap_over_h4_acl(0x0040, 0x003A, &[0x10, 0x01, 0xAA]);
    match hci_transport::decode_h4_packet(&h4).expect("h4") {
        hci_transport::DecodedH4Packet::AclL2cap {
            conn_handle,
            l2cap_cid,
            l2cap_payload,
            ..
        } => {
            assert_eq!(conn_handle, 0x0040);
            assert_eq!(l2cap_cid, 0x003A);
            assert_eq!(l2cap_payload, vec![0x10, 0x01, 0xAA]);
        }
        other => panic!("unexpected: {other:?}"),
    }
    let patch = hci_transport::encode_rtl8761_patch_chunk(2, true, &[0xDE, 0xAD]);
    assert_eq!(patch, vec![0x20, 0xFC, 0x03, 0x82, 0xDE, 0xAD]);
}

#[test]
fn test_optical_temporal_chroma_100pct_recovery() {
    let (truth, cb, cr) =
        optical_pairing::generate_synthetic_chroma_sequence(16, 24, 0xDEAD_BEEF_2026);
    let demod = optical_pairing::demodulate_temporal_chroma(16, &cb, &cr).expect("demod");
    assert!(demod.locked);
    assert!(demod.snr_score >= 60);
    let direct = demod.bit_payload == truth;
    let inverted: Vec<u8> = demod.bit_payload.iter().map(|b| !b).collect();
    assert!(direct || inverted == truth);
}

#[test]
fn test_fuzz_100k_frames_all_anywatch_decoders_zero_panics() {
    let mut seed: u64 = 0x2026_1229_ABCD_EF01;
    let mut buf = [0u8; 64];
    let ndef = nfc_ndef::build_ndef_uri_file("http://192.168.1.42:8765/d/token123");
    let mut sel = 0u8;

    for i in 0..100_000 {
        let len = (i % 64) as usize;
        for b in buf[..len].iter_mut() {
            seed = seed.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
            *b = (seed >> 32) as u8;
        }
        let s = &buf[..len];
        let _ = apple_watch::decode_apple_continuity(s);
        let _ = apple_watch::decode_bt_cl_frame(s);
        let _ = apple_watch::decode_nrlp_frame(s);
        let _ = apple_watch::decode_network_relay_esp(s);
        let _ = apple_watch::decode_alloy_data_message(s);
        let _ = apple_watch::decode_shoes_reply(s);
        let _ = hci_transport::decode_h4_packet(s);
        let _ = airpods_zero_root::decode_proximity_pairing(s);
        let _ = airpods_zero_root::decode_aap_frame(s);
        let _ = tracker_radar::decode_apple_findmy(s);
        let _ = tracker_radar::decode_service_tracker(tracker_radar::UUID_DULT_16, s);
        let _ = tracker_radar::decode_auracast_pba(s, "");
        let (next_sel, resp) = nfc_ndef::process_type4_apdu(sel, &ndef, s);
        assert!(resp.len() >= 2);
        sel = next_sel;
    }
    assert!(apple_hid::COMPOSITE_HID_DESCRIPTOR.len() > 100);
}
