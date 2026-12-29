//! Zero-dependency Android JNI C-ABI bridge (`libanywatch_jni.so`) for `anywatch-core`.
//!
//! Exposes `#![forbid(unsafe_code)] anywatch_core` directly to `com.anywatch.app.nativebridge.AnyWatchNativeBridge`.

use std::ffi::{CStr, CString};
use std::os::raw::{c_char, c_int, c_void};

use anywatch_core::bytes_to_hex;

pub type JNIEnv = *const *const *const c_void;
pub type JClass = *mut c_void;
pub type JString = *mut c_void;
pub type JByteArray = *mut c_void;
pub type JBoolean = u8;
pub type JSize = c_int;

// Verified official JNI JNINativeInterface vtable slot indices (JDK 1.1 – JDK 21 / Android API 26–36)
const SLOT_NEW_STRING_UTF: usize = 167;
const SLOT_GET_STRING_UTF_CHARS: usize = 169;
const SLOT_RELEASE_STRING_UTF_CHARS: usize = 170;
const SLOT_GET_ARRAY_LENGTH: usize = 171;
const SLOT_GET_BYTE_ARRAY_REGION: usize = 200;

unsafe fn jni_new_string(env: JNIEnv, s: &str) -> JString {
    if env.is_null() {
        return std::ptr::null_mut();
    }
    let sanitized: String = s.chars().map(|c| if c == '\0' { ' ' } else { c }).collect();
    let cstr = match CString::new(sanitized) {
        Ok(c) => c,
        Err(_) => return std::ptr::null_mut(),
    };
    let table = *env;
    let func: extern "system" fn(JNIEnv, *const c_char) -> JString =
        std::mem::transmute(*table.add(SLOT_NEW_STRING_UTF));
    func(env, cstr.as_ptr())
}

unsafe fn jni_read_string(env: JNIEnv, jstr: JString) -> String {
    if env.is_null() || jstr.is_null() {
        return String::new();
    }
    let table = *env;
    let get_chars: extern "system" fn(JNIEnv, JString, *mut JBoolean) -> *const c_char =
        std::mem::transmute(*table.add(SLOT_GET_STRING_UTF_CHARS));
    let rel_chars: extern "system" fn(JNIEnv, JString, *const c_char) =
        std::mem::transmute(*table.add(SLOT_RELEASE_STRING_UTF_CHARS));

    let ptr = get_chars(env, jstr, std::ptr::null_mut());
    if ptr.is_null() {
        return String::new();
    }
    let result = CStr::from_ptr(ptr).to_string_lossy().into_owned();
    rel_chars(env, jstr, ptr);
    result
}

unsafe fn jni_read_bytes(env: JNIEnv, arr: JByteArray) -> Vec<u8> {
    if env.is_null() || arr.is_null() {
        return Vec::new();
    }
    let table = *env;
    let get_len: extern "system" fn(JNIEnv, JByteArray) -> JSize =
        std::mem::transmute(*table.add(SLOT_GET_ARRAY_LENGTH));
    let get_region: extern "system" fn(JNIEnv, JByteArray, JSize, JSize, *mut i8) =
        std::mem::transmute(*table.add(SLOT_GET_BYTE_ARRAY_REGION));

    let len = get_len(env, arr);
    if len <= 0 || len > 65_536 {
        return Vec::new();
    }
    let mut buf = vec![0i8; len as usize];
    get_region(env, arr, 0, len, buf.as_mut_ptr());
    buf.into_iter().map(|b| b as u8).collect()
}

fn sanitize_field(s: &str) -> String {
    s.replace('|', "/")
}

fn opt_u8_str(v: Option<u8>) -> String {
    v.map(|n| n.to_string()).unwrap_or_default()
}

// =========================================================================
// Apple Watch Native Connection (Continuity, Magnet 0x003A, HCI, Optical, Dissectors)
// =========================================================================

#[no_mangle]
pub unsafe extern "system" fn Java_com_anywatch_app_nativebridge_AnyWatchNativeBridge_nativeDecodeAppleContinuity(
    env: JNIEnv,
    _class: JClass,
    mfg_data: JByteArray,
) -> JString {
    let bytes = jni_read_bytes(env, mfg_data);
    let wire = match anywatch_core::apple_watch::decode_apple_continuity(&bytes) {
        Ok(info) => format!(
            "OK|{}|{}|{}|{}|{}|{}",
            info.tlv_type,
            info.tlv_label,
            if info.is_watch_candidate { "1" } else { "0" },
            if info.in_pairing_setup_mode { "1" } else { "0" },
            sanitize_field(&info.model_hint),
            opt_u8_str(info.battery_hint_percent)
        ),
        Err(e) => format!("ERR|{}", sanitize_field(&e.to_string())),
    };
    jni_new_string(env, &wire)
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_anywatch_app_nativebridge_AnyWatchNativeBridge_nativeBuildWatchBtClFrame(
    env: JNIEnv,
    _class: JClass,
    opcode: c_int,
    flags: c_int,
    seq: c_int,
    payload: JByteArray,
) -> JString {
    let bytes = jni_read_bytes(env, payload);
    let frame = anywatch_core::apple_watch::encode_bt_cl_frame(
        (opcode & 0xFF) as u8,
        (flags & 0xFF) as u8,
        (seq & 0xFF) as u8,
        &bytes,
    );
    jni_new_string(env, &bytes_to_hex(&frame))
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_anywatch_app_nativebridge_AnyWatchNativeBridge_nativeBuildWatchNetworkRelayEsp(
    env: JNIEnv,
    _class: JClass,
    link_class: c_int,
    esp_spi: c_int,
    esp_seq: c_int,
    payload: JByteArray,
) -> JString {
    let bytes = jni_read_bytes(env, payload);
    let cls = if link_class == 4 {
        anywatch_core::apple_watch::NetworkRelayClass::ClassD
    } else {
        anywatch_core::apple_watch::NetworkRelayClass::ClassC
    };
    let frame = anywatch_core::apple_watch::encode_network_relay_esp(
        cls,
        esp_spi as u32,
        esp_seq as u32,
        &bytes,
    );
    jni_new_string(env, &bytes_to_hex(&frame))
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_anywatch_app_nativebridge_AnyWatchNativeBridge_nativeValidateWatchPin(
    env: JNIEnv,
    _class: JClass,
    pin: JString,
) -> JBoolean {
    let s = jni_read_string(env, pin);
    if anywatch_core::apple_watch::validate_manual_pin(&s) {
        1
    } else {
        0
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_anywatch_app_nativebridge_AnyWatchNativeBridge_nativeAnalyzeOpticalChromaBatch(
    env: JNIEnv,
    _class: JClass,
    grid_size: c_int,
    cb_bytes: JByteArray,
    cr_bytes: JByteArray,
) -> JString {
    let cb: Vec<i8> = jni_read_bytes(env, cb_bytes).into_iter().map(|b| b as i8).collect();
    let cr: Vec<i8> = jni_read_bytes(env, cr_bytes).into_iter().map(|b| b as i8).collect();
    let wire = match anywatch_core::optical_pairing::demodulate_temporal_chroma(
        grid_size.clamp(4, 64) as usize,
        &cb,
        &cr,
    ) {
        Ok(r) => format!(
            "OK|{}|{}|{}|{}|{}|{}",
            r.grid_size,
            r.frame_count,
            r.snr_score,
            if r.locked { "1" } else { "0" },
            bytes_to_hex(&r.bit_payload),
            bytes_to_hex(&r.heatmap)
        ),
        Err(e) => format!("ERR|{}", sanitize_field(&e.to_string())),
    };
    jni_new_string(env, &wire)
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_anywatch_app_nativebridge_AnyWatchNativeBridge_nativeRunOpticalSelfTest(
    env: JNIEnv,
    _class: JClass,
    grid_size: c_int,
    frame_count: c_int,
) -> JString {
    let g = grid_size.clamp(4, 32) as usize;
    let f = frame_count.clamp(11, 36) as usize;
    let (_, cb, cr) =
        anywatch_core::optical_pairing::generate_synthetic_chroma_sequence(g, f, 0xCAFE_BABE_2026_1229);
    let wire = match anywatch_core::optical_pairing::demodulate_temporal_chroma(g, &cb, &cr) {
        Ok(r) => format!(
            "OK|{}|{}|{}|{}|{}|{}",
            r.grid_size,
            r.frame_count,
            r.snr_score,
            if r.locked { "1" } else { "0" },
            bytes_to_hex(&r.bit_payload),
            bytes_to_hex(&r.heatmap)
        ),
        Err(e) => format!("ERR|{}", sanitize_field(&e.to_string())),
    };
    jni_new_string(env, &wire)
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_anywatch_app_nativebridge_AnyWatchNativeBridge_nativeWrapL2capOverH4Acl(
    env: JNIEnv,
    _class: JClass,
    conn_handle: c_int,
    l2cap_cid: c_int,
    payload: JByteArray,
) -> JString {
    let bytes = jni_read_bytes(env, payload);
    let h4 = anywatch_core::hci_transport::encode_l2cap_over_h4_acl(
        (conn_handle & 0x0FFF) as u16,
        (l2cap_cid & 0xFFFF) as u16,
        &bytes,
    );
    jni_new_string(env, &bytes_to_hex(&h4))
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_anywatch_app_nativebridge_AnyWatchNativeBridge_nativeDecodeH4Packet(
    env: JNIEnv,
    _class: JClass,
    raw_bytes: JByteArray,
) -> JString {
    use anywatch_core::hci_transport::{self, DecodedH4Packet, HCI_OP_READ_BD_ADDR};
    let bytes = jni_read_bytes(env, raw_bytes);
    let wire = match hci_transport::decode_h4_packet(&bytes) {
        Ok(DecodedH4Packet::CommandComplete {
            opcode,
            status,
            return_params,
            ..
        }) => {
            let extra = if opcode == HCI_OP_READ_BD_ADDR {
                hci_transport::format_bd_addr_le(&return_params)
                    .map(|a| format!("BD_ADDR={a}"))
                    .unwrap_or_else(|| bytes_to_hex(&return_params))
            } else {
                bytes_to_hex(&return_params)
            };
            format!("OK|CMD_COMPLETE|0x{:04X}|0x{:02X}|{}", opcode, status, extra)
        }
        Ok(DecodedH4Packet::CommandStatus { status, opcode, .. }) => {
            format!("OK|CMD_STATUS|0x{:04X}|0x{:02X}|", opcode, status)
        }
        Ok(DecodedH4Packet::LeAdvertisingReport {
            subevent,
            payload_len,
        }) => format!("OK|LE_META|0x{:02X}|{}B|", subevent, payload_len),
        Ok(DecodedH4Packet::AclL2cap {
            conn_handle,
            l2cap_cid,
            l2cap_payload,
            ..
        }) => format!(
            "OK|ACL_L2CAP|0x{:04X}|0x{:04X}|{}",
            conn_handle,
            l2cap_cid,
            bytes_to_hex(&l2cap_payload)
        ),
        Ok(DecodedH4Packet::OtherEvent { event_code, params }) => {
            format!("OK|EVENT|0x{:02X}|{}B|{}", event_code, params.len(), bytes_to_hex(&params))
        }
        Err(e) => format!("ERR|{}", sanitize_field(&e.to_string())),
    };
    jni_new_string(env, &wire)
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_anywatch_app_nativebridge_AnyWatchNativeBridge_nativeBuildRtl8761PatchChunk(
    env: JNIEnv,
    _class: JClass,
    chunk_index: c_int,
    is_last: JBoolean,
    chunk_data: JByteArray,
) -> JString {
    let bytes = jni_read_bytes(env, chunk_data);
    let cmd = anywatch_core::hci_transport::encode_rtl8761_patch_chunk(
        (chunk_index & 0x7F) as u8,
        is_last != 0,
        &bytes,
    );
    jni_new_string(env, &bytes_to_hex(&cmd))
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_anywatch_app_nativebridge_AnyWatchNativeBridge_nativeDissectWatchLayer(
    env: JNIEnv,
    _class: JClass,
    layer_name: JString,
    raw_bytes: JByteArray,
) -> JString {
    use anywatch_core::apple_watch;
    let layer = jni_read_string(env, layer_name).to_ascii_uppercase();
    let bytes = jni_read_bytes(env, raw_bytes);
    let out = match layer.as_str() {
        "MAGNET" | "BT_CL" => match apple_watch::decode_bt_cl_frame(&bytes) {
            Ok(f) => format!(
                "OK|Magnet CID=0x{:04X} op=0x{:02X} flags=0x{:02X} seq={} payload={}B",
                f.cid, f.opcode, f.flags, f.seq, f.payload.len()
            ),
            Err(e) => format!("ERR|{}", sanitize_field(&e.to_string())),
        },
        "NRLP" => match apple_watch::decode_nrlp_frame(&bytes) {
            Ok(f) => format!(
                "OK|NRLP type=0x{:02X} seq={} ack={} payload={}B",
                f.packet_type, f.seq_no, f.ack_no, f.payload.len()
            ),
            Err(e) => format!("ERR|{}", sanitize_field(&e.to_string())),
        },
        "ESP" | "NETWORKRELAY" => match apple_watch::decode_network_relay_esp(&bytes) {
            Ok(f) => format!(
                "OK|NetworkRelay v{} {:?} ESP SPI=0x{:08X} seq={} payload={}B",
                f.version, f.link_class, f.esp_spi, f.esp_seq, f.payload.len()
            ),
            Err(e) => format!("ERR|{}", sanitize_field(&e.to_string())),
        },
        "ALLOY" => match apple_watch::decode_alloy_data_message(&bytes) {
            Ok(m) => format!(
                "OK|Alloy type=0x{:02X} seq={} stream={} topic={} uuid={} payload={}B",
                m.msg_type,
                m.sequence,
                m.stream_id,
                m.topic.as_deref().unwrap_or("(inferred)"),
                m.message_uuid,
                m.payload.len()
            ),
            Err(e) => format!("ERR|{}", sanitize_field(&e.to_string())),
        },
        "SHOES" => match apple_watch::decode_shoes_reply(&bytes) {
            Ok(s) => format!(
                "OK|Shoes domain={} code={} wifi={} cell={} exp={} denied={}",
                s.domain, s.code, s.wifi, s.cellular, s.expensive, s.denied
            ),
            Err(e) => format!("ERR|{}", sanitize_field(&e.to_string())),
        },
        "H4" | "HCI" => {
            return Java_com_anywatch_app_nativebridge_AnyWatchNativeBridge_nativeDecodeH4Packet(
                env, _class, raw_bytes,
            )
        }
        _ => "ERR|Unknown Watch layer (use MAGNET, NRLP, ESP, ALLOY, SHOES, H4)".to_string(),
    };
    jni_new_string(env, &out)
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_anywatch_app_nativebridge_AnyWatchNativeBridge_nativeBuildSampleWatchPacket(
    env: JNIEnv,
    _class: JClass,
    layer_name: JString,
) -> JString {
    use anywatch_core::apple_watch::{
        encode_alloy_data_message, encode_bt_cl_frame, encode_network_relay_esp, encode_nrlp_frame,
        encode_shoes_reply, AlloyDataMessage, NetworkRelayClass, NrlpPacketType, ShoesReply,
        ALLOY_FLAG_APP,
    };
    let layer = jni_read_string(env, layer_name).to_ascii_uppercase();
    let bytes = match layer.as_str() {
        "MAGNET" | "BT_CL" => encode_bt_cl_frame(0x10, 0x01, 1, &[0x01, 0x02, 0x03, 0x04]),
        "NRLP" => encode_nrlp_frame(NrlpPacketType::Esp as u8, 18, 17, &[0x09, 0x9A, 0x13, 0x2F]),
        "ESP" | "NETWORKRELAY" => encode_network_relay_esp(
            NetworkRelayClass::ClassC,
            0x099A_132F,
            51,
            &[0x60, 0x00, 0x00, 0x00],
        ),
        "ALLOY" => encode_alloy_data_message(&AlloyDataMessage {
            msg_type: 0x01,
            sequence: 1,
            stream_id: 1,
            flags: ALLOY_FLAG_APP,
            response_id: String::new(),
            message_uuid: "550E8400-E29B-41D4-A716-446655440000".to_string(),
            topic: Some("com.apple.private.alloy.health.sync.classc".to_string()),
            payload: vec![0x62, 0x70, 0x6C, 0x69, 0x73, 0x74],
            expiry_unix: None,
        }),
        "SHOES" => encode_shoes_reply(&ShoesReply {
            domain: 0,
            code: 0,
            expensive: false,
            cellular: false,
            wifi: true,
            constrained: false,
            denied: false,
        })
        .to_vec(),
        _ => anywatch_core::hci_transport::encode_hci_reset_h4(),
    };
    jni_new_string(env, &bytes_to_hex(&bytes))
}

// =========================================================================
// Zero-Root, Zero-ADB, Zero-Cable, Zero-Apple-App Ecosystem JNI Exports
// =========================================================================

#[no_mangle]
pub unsafe extern "system" fn Java_com_anywatch_app_nativebridge_AnyWatchNativeBridge_nativeDecodeAirPodsProximity(
    env: JNIEnv,
    _class: JClass,
    mfg_data: JByteArray,
) -> JString {
    let bytes = jni_read_bytes(env, mfg_data);
    let out = match anywatch_core::airpods_zero_root::decode_proximity_pairing(&bytes) {
        Ok(st) => format!(
            "OK|0x{:04X}|{}|{}|{}|{}|{}|{}|{}|{}|{}|{}|{}",
            st.model_id,
            sanitize_field(st.model_name),
            if st.is_single_headset { "1" } else { "0" },
            opt_u8_str(st.left_percent),
            opt_u8_str(st.right_percent),
            opt_u8_str(st.case_percent),
            if st.left_charging { "1" } else { "0" },
            if st.right_charging { "1" } else { "0" },
            if st.case_charging { "1" } else { "0" },
            if st.left_in_ear { "1" } else { "0" },
            if st.right_in_ear { "1" } else { "0" },
            if st.lid_open { "1" } else { "0" }
        ),
        Err(e) => format!("ERR|{}", sanitize_field(&e.to_string())),
    };
    jni_new_string(env, &out)
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_anywatch_app_nativebridge_AnyWatchNativeBridge_nativeBuildAirPodsAapCommand(
    env: JNIEnv,
    _class: JClass,
    cmd_kind: JString,
    arg_value: c_int,
) -> JString {
    use anywatch_core::airpods_zero_root::{
        encode_aap_adaptive_level, encode_aap_conversation_awareness, encode_aap_handshake,
        encode_aap_listening_mode, encode_aap_request_notifications, AirPodsListeningMode,
    };
    let kind = jni_read_string(env, cmd_kind).to_ascii_uppercase();
    let payload = match kind.as_str() {
        "HANDSHAKE" => encode_aap_handshake(),
        "NOTIFY" => encode_aap_request_notifications(),
        "MODE" => encode_aap_listening_mode(AirPodsListeningMode::from_u8(arg_value.clamp(1, 4) as u8)),
        "CONV_AWARE" => encode_aap_conversation_awareness(arg_value != 0),
        "ADAPTIVE_LEVEL" => encode_aap_adaptive_level(arg_value.clamp(0, 100) as u8),
        _ => Vec::new(),
    };
    jni_new_string(env, &bytes_to_hex(&payload))
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_anywatch_app_nativebridge_AnyWatchNativeBridge_nativeDecodeAirPodsAapEvent(
    env: JNIEnv,
    _class: JClass,
    raw_bytes: JByteArray,
) -> JString {
    use anywatch_core::airpods_zero_root::{decode_aap_frame, AapEvent};
    let bytes = jni_read_bytes(env, raw_bytes);
    let out = match decode_aap_frame(&bytes) {
        Ok(AapEvent::Battery {
            left,
            right,
            case,
            left_charging,
            right_charging,
            case_charging,
        }) => format!(
            "OK|BATTERY|{}|{}|{}|{}|{}|{}",
            opt_u8_str(left),
            opt_u8_str(right),
            opt_u8_str(case),
            if left_charging { "1" } else { "0" },
            if right_charging { "1" } else { "0" },
            if case_charging { "1" } else { "0" }
        ),
        Ok(AapEvent::ListeningMode(m)) => format!("OK|MODE|{}", m.as_str()),
        Ok(AapEvent::EarDetection {
            primary_in_ear,
            secondary_in_ear,
        }) => format!(
            "OK|EAR|{}|{}",
            if primary_in_ear { "1" } else { "0" },
            if secondary_in_ear { "1" } else { "0" }
        ),
        Ok(AapEvent::ConversationAwareness(on)) => {
            format!("OK|CONV_AWARE|{}", if on { "1" } else { "0" })
        }
        Ok(AapEvent::HeadGesture { nod_accept }) => {
            format!("OK|HEAD_GESTURE|{}", if nod_accept { "NOD" } else { "SHAKE" })
        }
        Ok(AapEvent::Unknown {
            opcode,
            payload_len,
        }) => format!("OK|UNKNOWN|0x{:04X}|{}B", opcode, payload_len),
        Err(e) => format!("ERR|{}", sanitize_field(&e.to_string())),
    };
    jni_new_string(env, &out)
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_anywatch_app_nativebridge_AnyWatchNativeBridge_nativeDecodeTrackerFrame(
    env: JNIEnv,
    _class: JClass,
    source_uuid_16: c_int,
    raw_bytes: JByteArray,
) -> JString {
    use anywatch_core::tracker_radar::{decode_apple_findmy, decode_service_tracker};
    let bytes = jni_read_bytes(env, raw_bytes);
    let res = if source_uuid_16 == 0x004C {
        decode_apple_findmy(&bytes)
    } else {
        decode_service_tracker((source_uuid_16 & 0xFFFF) as u16, &bytes)
    };
    let out = match res {
        Ok(det) => format!(
            "OK|{}|{}|{}|{}|{}|{}|{}",
            det.ecosystem.as_str(),
            sanitize_field(det.ecosystem.display_label()),
            sanitize_field(det.device_kind),
            if det.separated_from_owner { "1" } else { "0" },
            if det.can_non_owner_ring { "1" } else { "0" },
            sanitize_field(det.battery_state),
            det.fingerprint_hex
        ),
        Err(e) => format!("ERR|{}", sanitize_field(&e.to_string())),
    };
    jni_new_string(env, &out)
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_anywatch_app_nativebridge_AnyWatchNativeBridge_nativeDecodeAuracastPba(
    env: JNIEnv,
    _class: JClass,
    service_data: JByteArray,
    name_hint: JString,
) -> JString {
    let bytes = jni_read_bytes(env, service_data);
    let hint = jni_read_string(env, name_hint);
    let out = match anywatch_core::tracker_radar::decode_auracast_pba(&bytes, &hint) {
        Ok(info) => format!(
            "OK|{}|{}|{}|{}|{}",
            if info.encrypted { "1" } else { "0" },
            if info.standard_quality { "1" } else { "0" },
            if info.high_quality { "1" } else { "0" },
            sanitize_field(&info.broadcast_name),
            info.metadata_hex
        ),
        Err(e) => format!("ERR|{}", sanitize_field(&e.to_string())),
    };
    jni_new_string(env, &out)
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_anywatch_app_nativebridge_AnyWatchNativeBridge_nativeGetAppleHidDescriptor(
    env: JNIEnv,
    _class: JClass,
) -> JString {
    jni_new_string(
        env,
        &bytes_to_hex(anywatch_core::apple_hid::COMPOSITE_HID_DESCRIPTOR),
    )
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_anywatch_app_nativebridge_AnyWatchNativeBridge_nativeEncodeHidTextReports(
    env: JNIEnv,
    _class: JClass,
    text: JString,
) -> JString {
    let s = jni_read_string(env, text);
    let reports = anywatch_core::apple_hid::encode_text_to_hid_reports(&s);
    let joined: Vec<String> = reports.iter().map(|r| bytes_to_hex(r)).collect();
    jni_new_string(env, &joined.join(";"))
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_anywatch_app_nativebridge_AnyWatchNativeBridge_nativeEncodeHidShortcut(
    env: JNIEnv,
    _class: JClass,
    shortcut_name: JString,
) -> JString {
    let name = jni_read_string(env, shortcut_name);
    let out = match anywatch_core::apple_hid::encode_apple_shortcut(&name) {
        Some(r) => bytes_to_hex(&r),
        None => String::new(),
    };
    jni_new_string(env, &out)
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_anywatch_app_nativebridge_AnyWatchNativeBridge_nativeEncodeHidConsumer(
    env: JNIEnv,
    _class: JClass,
    usage_name: JString,
) -> JString {
    let name = jni_read_string(env, usage_name);
    let out = match anywatch_core::apple_hid::encode_consumer_usage(&name) {
        Some(r) => bytes_to_hex(&r),
        None => String::new(),
    };
    jni_new_string(env, &out)
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_anywatch_app_nativebridge_AnyWatchNativeBridge_nativeEncodeHidMouse(
    env: JNIEnv,
    _class: JClass,
    buttons: c_int,
    dx: c_int,
    dy: c_int,
    wheel: c_int,
    hwheel: c_int,
) -> JString {
    let rep = anywatch_core::apple_hid::encode_mouse_report(
        (buttons & 0x1F) as u8,
        dx.clamp(-127, 127) as i8,
        dy.clamp(-127, 127) as i8,
        wheel.clamp(-127, 127) as i8,
        hwheel.clamp(-127, 127) as i8,
    );
    jni_new_string(env, &bytes_to_hex(&rep))
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_anywatch_app_nativebridge_AnyWatchNativeBridge_nativeBuildNdefUriFile(
    env: JNIEnv,
    _class: JClass,
    uri: JString,
) -> JString {
    let u = jni_read_string(env, uri);
    let file = anywatch_core::nfc_ndef::build_ndef_uri_file(&u);
    jni_new_string(env, &bytes_to_hex(&file))
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_anywatch_app_nativebridge_AnyWatchNativeBridge_nativeProcessNfcType4Apdu(
    env: JNIEnv,
    _class: JClass,
    selected_file: c_int,
    ndef_file: JByteArray,
    command_apdu: JByteArray,
) -> JString {
    let ndef = jni_read_bytes(env, ndef_file);
    let apdu = jni_read_bytes(env, command_apdu);
    let (next_sel, resp) =
        anywatch_core::nfc_ndef::process_type4_apdu((selected_file & 0xFF) as u8, &ndef, &apdu);
    jni_new_string(env, &format!("{}|{}", next_sel, bytes_to_hex(&resp)))
}
