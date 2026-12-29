//! Apple Watch Native Connection Protocol Core (Experimental / Research Stack).
//!
//! Covers two cleanly separated layers:
//! 1. **Stock Unrooted Android Compatible (BLE `0x004C` Continuity Scanner):**
//!    Parses standard Apple Manufacturer Specific Data (`Company ID = 0x004C`) TLV records
//!    advertised over BLE so Android can detect nearby Apple Watches in Setup/Pairing mode
//!    vs Paired mode without root.
//!
//! 2. **Rooted Android Bluetooth HAL / Raw HCI Stack (Experimental):**
//!    Provides zero-panic, strictly bounds-checked wire framing for:
//!    - L2CAP `BT_CL` fixed channel (`CID = 0x003A`) signaling envelope
//!    - `NetworkRelay` framing (`Class-C` / `Class-D` link encapsulation)
//!    - IPsec ESP header inspection (`SPI` + `Seq`)
//!    - 6-digit manual PIN pairing validator
//!
//! Per Engineering Rule #1: Never fabricates Apple proprietary optical firmware tables,
//! private Albert activation signing keys, or undocumented uIKE crypto material.

use crate::ProtocolError;

pub const APPLE_COMPANY_ID: u16 = 0x004C;

/// Fixed L2CAP signaling channel used by Apple Watch `BT_CL` native transport.
pub const L2CAP_CID_BT_CL: u16 = 0x003A;

/// Apple BLE Continuity TLV type constants.
pub const CONTINUITY_AIRDROP: u8 = 0x05;
pub const CONTINUITY_PROXIMITY_PAIRING: u8 = 0x07;
pub const CONTINUITY_AIRPLAY: u8 = 0x09;
pub const CONTINUITY_HANDOFF: u8 = 0x0C;
pub const CONTINUITY_NEARBY_ACTION: u8 = 0x0F;
pub const CONTINUITY_NEARBY_INFO: u8 = 0x10;
pub const CONTINUITY_FINDMY: u8 = 0x12;

/// NetworkRelay link classes observed in Apple Watch Companion over L2CAP ERTM.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum NetworkRelayClass {
    ClassC = 0x03, // Control / IDS signaling
    ClassD = 0x04, // Bulk / Sync data
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AppleContinuityInfo {
    pub tlv_type: u8,
    pub tlv_label: &'static str,
    pub is_watch_candidate: bool,
    pub in_pairing_setup_mode: bool,
    pub model_hint: String,
    pub action_flags: u8,
    pub battery_hint_percent: Option<u8>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BtClSignalingFrame {
    pub cid: u16,
    pub opcode: u8,
    pub flags: u8,
    pub seq: u8,
    pub payload: Vec<u8>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct NetworkRelayEnvelope {
    pub version: u8,
    pub link_class: NetworkRelayClass,
    pub esp_spi: u32,
    pub esp_seq: u32,
    pub payload: Vec<u8>,
}

/// Parse Apple BLE Manufacturer Specific Data (`Company ID 0x004C`, bytes after the 2-byte CID).
/// Zero-panic across arbitrary malformed BLE advertisement payloads.
pub fn decode_apple_continuity(mfg_data: &[u8]) -> Result<AppleContinuityInfo, ProtocolError> {
    if mfg_data.len() < 2 {
        return Err(ProtocolError::FrameTooShort {
            expected_min: 2,
            actual: mfg_data.len(),
        });
    }

    let mut offset = 0usize;
    let mut best: Option<AppleContinuityInfo> = None;

    while offset + 2 <= mfg_data.len() {
        let tlv_type = mfg_data[offset];
        let tlv_len = mfg_data[offset + 1] as usize;
        let payload_start = offset + 2;
        let payload_end = payload_start.saturating_add(tlv_len).min(mfg_data.len());
        let payload = &mfg_data[payload_start..payload_end];

        let parsed = match tlv_type {
            CONTINUITY_NEARBY_ACTION => {
                // Nearby Action (0x0F): [flags, action_type, auth_tag...]
                // Apple Watch setup/pairing advertises Nearby Action 0x06 (Apple Watch Setup)
                // or 0x0B / 0x09 (Setup / Pairing triggers).
                let flags = payload.first().copied().unwrap_or(0);
                let action_type = payload.get(1).copied().unwrap_or(0);
                let is_watch_setup = action_type == 0x06 || action_type == 0x0B;
                AppleContinuityInfo {
                    tlv_type,
                    tlv_label: "NearbyAction",
                    is_watch_candidate: is_watch_setup,
                    in_pairing_setup_mode: is_watch_setup,
                    model_hint: if is_watch_setup {
                        "Apple Watch (Setup / Pairing Mode)".to_string()
                    } else {
                        format!("Apple Nearby Action (0x{:02X})", action_type)
                    },
                    action_flags: flags,
                    battery_hint_percent: None,
                }
            }
            CONTINUITY_PROXIMITY_PAIRING => {
                // Proximity Pairing (0x07): [prefix(1B), model_be(2B), status, batt_bytes...]
                let model_id = if payload.len() >= 3 {
                    u16::from_be_bytes([payload[1], payload[2]])
                } else {
                    0
                };
                let status = payload.get(3).copied().unwrap_or(0);
                let batt_nibble = payload.get(5).map(|&b| b & 0x0F).filter(|&n| n <= 10);
                let is_watch = matches!(model_id, 0x0000..=0xFFFF) && (payload.first().copied() == Some(0x01) && model_id == 0x0055);
                AppleContinuityInfo {
                    tlv_type,
                    tlv_label: "ProximityPairing",
                    is_watch_candidate: is_watch,
                    in_pairing_setup_mode: (status & 0x01) != 0,
                    model_hint: format!("Apple Proximity Device (0x{:04X})", model_id),
                    action_flags: status,
                    battery_hint_percent: batt_nibble.map(|n| n * 10),
                }
            }
            CONTINUITY_NEARBY_INFO => {
                // Nearby Info (0x10): [status_flags, data_flags, auth_tag...]
                // Paired Apple Watches advertise Nearby Info continuously for Auto Unlock / IDS presence.
                let status_flags = payload.first().copied().unwrap_or(0);
                let data_flags = payload.get(1).copied().unwrap_or(0);
                // Bitmask heuristic for wearable / watch presence on Nearby Info
                let watch_hint = (data_flags & 0x04) != 0 || (status_flags & 0x0F) == 0x0B;
                AppleContinuityInfo {
                    tlv_type,
                    tlv_label: "NearbyInfo",
                    is_watch_candidate: watch_hint,
                    in_pairing_setup_mode: false,
                    model_hint: if watch_hint {
                        "Apple Watch (Paired / Active)".to_string()
                    } else {
                        "Apple Continuity Device".to_string()
                    },
                    action_flags: status_flags,
                    battery_hint_percent: None,
                }
            }
            CONTINUITY_HANDOFF => AppleContinuityInfo {
                tlv_type,
                tlv_label: "Handoff",
                is_watch_candidate: false,
                in_pairing_setup_mode: false,
                model_hint: "Apple Handoff".to_string(),
                action_flags: payload.first().copied().unwrap_or(0),
                battery_hint_percent: None,
            },
            CONTINUITY_FINDMY => AppleContinuityInfo {
                tlv_type,
                tlv_label: "FindMy",
                is_watch_candidate: false,
                in_pairing_setup_mode: false,
                model_hint: "Apple FindMy Beacon".to_string(),
                action_flags: payload.first().copied().unwrap_or(0),
                battery_hint_percent: None,
            },
            CONTINUITY_AIRDROP => AppleContinuityInfo {
                tlv_type,
                tlv_label: "AirDrop",
                is_watch_candidate: false,
                in_pairing_setup_mode: false,
                model_hint: "Apple AirDrop".to_string(),
                action_flags: 0,
                battery_hint_percent: None,
            },
            CONTINUITY_AIRPLAY => AppleContinuityInfo {
                tlv_type,
                tlv_label: "AirPlay",
                is_watch_candidate: false,
                in_pairing_setup_mode: false,
                model_hint: "Apple AirPlay".to_string(),
                action_flags: 0,
                battery_hint_percent: None,
            },
            _ => AppleContinuityInfo {
                tlv_type,
                tlv_label: "UnknownContinuity",
                is_watch_candidate: false,
                in_pairing_setup_mode: false,
                model_hint: format!("Apple Continuity TLV 0x{:02X}", tlv_type),
                action_flags: 0,
                battery_hint_percent: None,
            },
        };

        // Prefer watch setup / candidate TLVs if multiple TLVs exist in one BLE packet
        let replace = match &best {
            None => true,
            Some(prev) => {
                (!prev.in_pairing_setup_mode && parsed.in_pairing_setup_mode)
                    || (!prev.is_watch_candidate && parsed.is_watch_candidate)
            }
        };
        if replace {
            best = Some(parsed);
        }

        if tlv_len == 0 && payload_end == payload_start {
            offset += 2;
        } else {
            offset = payload_end;
        }
    }

    best.ok_or(ProtocolError::InvalidSyncBytes)
}

/// Validate a 6-digit manual Apple Watch pairing PIN (displayed via "Pair Manually").
pub fn validate_manual_pin(pin: &str) -> bool {
    let trimmed = pin.trim();
    trimmed.len() == 6 && trimmed.bytes().all(|b| b.is_ascii_digit())
}

/// Encode an EXPERIMENTAL L2CAP `BT_CL` fixed-CID (`0x003A`) signaling frame envelope
/// for transport through a rooted Android Bluetooth HAL / raw HCI socket.
///
/// Format: `[cid_lo, cid_hi (0x003A), len_lo, len_hi, opcode, flags, seq, payload...]`
pub fn encode_bt_cl_frame(opcode: u8, flags: u8, seq: u8, payload: &[u8]) -> Vec<u8> {
    let body_len = (3 + payload.len()).min(u16::MAX as usize) as u16;
    let payload_cap = (body_len as usize).saturating_sub(3);
    let mut out = Vec::with_capacity(4 + body_len as usize);
    out.extend_from_slice(&L2CAP_CID_BT_CL.to_le_bytes());
    out.extend_from_slice(&body_len.to_le_bytes());
    out.push(opcode);
    out.push(flags);
    out.push(seq);
    out.extend_from_slice(&payload[..payload_cap]);
    out
}

/// Decode and bounds-check an L2CAP `BT_CL` (`CID = 0x003A`) signaling frame.
pub fn decode_bt_cl_frame(raw: &[u8]) -> Result<BtClSignalingFrame, ProtocolError> {
    if raw.len() < 7 {
        return Err(ProtocolError::FrameTooShort {
            expected_min: 7,
            actual: raw.len(),
        });
    }
    let cid = u16::from_le_bytes([raw[0], raw[1]]);
    if cid != L2CAP_CID_BT_CL {
        return Err(ProtocolError::InvalidSyncBytes);
    }
    let declared_len = u16::from_le_bytes([raw[2], raw[3]]) as usize;
    let actual_len = raw.len() - 4;
    if declared_len != actual_len || declared_len < 3 {
        return Err(ProtocolError::LengthMismatch {
            declared: declared_len,
            actual: actual_len,
        });
    }
    Ok(BtClSignalingFrame {
        cid,
        opcode: raw[4],
        flags: raw[5],
        seq: raw[6],
        payload: raw[7..].to_vec(),
    })
}

/// Encode an EXPERIMENTAL `NetworkRelay` + IPsec ESP header envelope (RFC 4303 ESP prefix)
/// used over L2CAP ERTM Class-C / Class-D channels.
///
/// Format: `[0x4E, 0x52 ("NR"), version(1B), class(1B), len_be(2B), spi_be(4B), seq_be(4B), payload...]`
pub fn encode_network_relay_esp(
    link_class: NetworkRelayClass,
    esp_spi: u32,
    esp_seq: u32,
    payload: &[u8],
) -> Vec<u8> {
    let esp_len = (8 + payload.len()).min(u16::MAX as usize) as u16;
    let payload_cap = (esp_len as usize).saturating_sub(8);
    let mut out = Vec::with_capacity(6 + esp_len as usize);
    out.push(0x4E);
    out.push(0x52);
    out.push(0x01); // NetworkRelay envelope v1
    out.push(link_class as u8);
    out.extend_from_slice(&esp_len.to_be_bytes());
    out.extend_from_slice(&esp_spi.to_be_bytes());
    out.extend_from_slice(&esp_seq.to_be_bytes());
    out.extend_from_slice(&payload[..payload_cap]);
    out
}

/// Decode and validate a `NetworkRelay` + IPsec ESP header envelope.
pub fn decode_network_relay_esp(raw: &[u8]) -> Result<NetworkRelayEnvelope, ProtocolError> {
    if raw.len() < 14 {
        return Err(ProtocolError::FrameTooShort {
            expected_min: 14,
            actual: raw.len(),
        });
    }
    if raw[0] != 0x4E || raw[1] != 0x52 {
        return Err(ProtocolError::InvalidSyncBytes);
    }
    let version = raw[2];
    let link_class = match raw[3] {
        0x03 => NetworkRelayClass::ClassC,
        0x04 => NetworkRelayClass::ClassD,
        v => {
            return Err(ProtocolError::InvalidFieldValue {
                field: "network_relay_class",
                value: v,
            })
        }
    };
    let declared_len = u16::from_be_bytes([raw[4], raw[5]]) as usize;
    let actual_len = raw.len() - 6;
    if declared_len != actual_len || declared_len < 8 {
        return Err(ProtocolError::LengthMismatch {
            declared: declared_len,
            actual: actual_len,
        });
    }
    let esp_spi = u32::from_be_bytes([raw[6], raw[7], raw[8], raw[9]]);
    let esp_seq = u32::from_be_bytes([raw[10], raw[11], raw[12], raw[13]]);
    Ok(NetworkRelayEnvelope {
        version,
        link_class,
        esp_spi,
        esp_seq,
        payload: raw[14..].to_vec(),
    })
}

// =============================================================================
// Full WatchWitch-Aligned Apple Watch Wire Codecs
// (Magnet 0x003A -> NRLP -> NWSC -> Alloy 61314/61315 -> Shoes 62742)
// =============================================================================

pub const ALLOY_PORT_DATA: u16 = 61314;
pub const ALLOY_PORT_CONTROL: u16 = 61315;
pub const SHOES_PORT_PROXY: u16 = 62742;

/// NRLP payload types observed over Bluetooth L2CAP ERTM (arXiv:2507.07210 / watchwitch-tools).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum NrlpPacketType {
    Echo = 0x03,
    IkeV2 = 0x04,
    Esp = 0x64,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct NrlpFrame {
    pub seq_no: u16,
    pub ack_no: u16,
    pub packet_type: u8,
    pub payload: Vec<u8>,
}

/// Encode an NRLP (Network Relay Link Protocol) frame carrying IKEv2/ESP over L2CAP ERTM.
/// Header: `[type(1B), flags(1B), seq_le(2B), ack_le(2B), len_le(2B), payload...]`
pub fn encode_nrlp_frame(packet_type: u8, seq_no: u16, ack_no: u16, payload: &[u8]) -> Vec<u8> {
    let plen = payload.len().min(u16::MAX as usize) as u16;
    let mut out = Vec::with_capacity(8 + plen as usize);
    out.push(packet_type);
    out.push(0x00); // flags (single unfragmented PDU)
    out.extend_from_slice(&seq_no.to_le_bytes());
    out.extend_from_slice(&ack_no.to_le_bytes());
    out.extend_from_slice(&plen.to_le_bytes());
    out.extend_from_slice(&payload[..plen as usize]);
    out
}

pub fn decode_nrlp_frame(raw: &[u8]) -> Result<NrlpFrame, ProtocolError> {
    if raw.len() < 8 {
        return Err(ProtocolError::FrameTooShort {
            expected_min: 8,
            actual: raw.len(),
        });
    }
    let packet_type = raw[0];
    let seq_no = u16::from_le_bytes([raw[2], raw[3]]);
    let ack_no = u16::from_le_bytes([raw[4], raw[5]]);
    let declared = u16::from_le_bytes([raw[6], raw[7]]) as usize;
    let actual = raw.len() - 8;
    if declared != actual {
        return Err(ProtocolError::LengthMismatch { declared, actual });
    }
    Ok(NrlpFrame {
        seq_no,
        ack_no,
        packet_type,
        payload: raw[8..].to_vec(),
    })
}

/// Alloy application data message (WatchWitch Fig. 3, TCP 61314/61315).
/// Flags lower 5 bits: bit0=EPR, bit1=CPR, bit2=APP, bit3=EXP, bit4=TOP.
pub const ALLOY_FLAG_EPR: u8 = 0x01;
pub const ALLOY_FLAG_CPR: u8 = 0x02;
pub const ALLOY_FLAG_APP: u8 = 0x04;
pub const ALLOY_FLAG_EXP: u8 = 0x08;
pub const ALLOY_FLAG_TOP: u8 = 0x10;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AlloyDataMessage {
    pub msg_type: u8,
    pub sequence: u32,
    pub stream_id: u16,
    pub flags: u8,
    pub response_id: String,
    pub message_uuid: String,
    pub topic: Option<String>,
    pub payload: Vec<u8>,
    pub expiry_unix: Option<u32>,
}

pub fn encode_alloy_data_message(msg: &AlloyDataMessage) -> Vec<u8> {
    let mut flags = msg.flags & 0x07;
    if msg.topic.is_some() {
        flags |= ALLOY_FLAG_TOP;
    }
    if msg.expiry_unix.is_some() {
        flags |= ALLOY_FLAG_EXP;
    }

    let mut body = Vec::new();
    body.extend_from_slice(&msg.sequence.to_be_bytes());
    body.extend_from_slice(&msg.stream_id.to_be_bytes());
    body.push(flags);

    let put_str = |buf: &mut Vec<u8>, s: &str| {
        let b = s.as_bytes();
        let len = b.len().min(u32::MAX as usize) as u32;
        buf.extend_from_slice(&len.to_be_bytes());
        buf.extend_from_slice(&b[..len as usize]);
    };

    put_str(&mut body, &msg.response_id);
    put_str(&mut body, &msg.message_uuid);
    if let Some(ref topic) = msg.topic {
        put_str(&mut body, topic);
    }
    body.extend_from_slice(&msg.payload);
    if let Some(exp) = msg.expiry_unix {
        body.extend_from_slice(&exp.to_be_bytes());
    }

    let mut frame = Vec::with_capacity(5 + body.len());
    frame.push(msg.msg_type);
    frame.extend_from_slice(&(body.len() as u32).to_be_bytes());
    frame.extend_from_slice(&body);
    frame
}

pub fn decode_alloy_data_message(raw: &[u8]) -> Result<AlloyDataMessage, ProtocolError> {
    // Min: type(1) + len(4) + seq(4) + stream(2) + flags(1) + resp_len(4) + uuid_len(4) = 20 bytes
    if raw.len() < 20 {
        return Err(ProtocolError::FrameTooShort {
            expected_min: 20,
            actual: raw.len(),
        });
    }
    let msg_type = raw[0];
    let declared_len = u32::from_be_bytes([raw[1], raw[2], raw[3], raw[4]]) as usize;
    let body = &raw[5..];
    if body.len() != declared_len || body.len() < 15 {
        return Err(ProtocolError::LengthMismatch {
            declared: declared_len,
            actual: body.len(),
        });
    }
    let sequence = u32::from_be_bytes([body[0], body[1], body[2], body[3]]);
    let stream_id = u16::from_be_bytes([body[4], body[5]]);
    let flags = body[6];
    let mut off = 7usize;

    let read_str = |buf: &[u8], cursor: &mut usize| -> Result<String, ProtocolError> {
        if *cursor + 4 > buf.len() {
            return Err(ProtocolError::PayloadTooShort {
                expected_min: *cursor + 4,
                actual: buf.len(),
            });
        }
        let len = u32::from_be_bytes([
            buf[*cursor],
            buf[*cursor + 1],
            buf[*cursor + 2],
            buf[*cursor + 3],
        ]) as usize;
        *cursor += 4;
        if *cursor + len > buf.len() {
            return Err(ProtocolError::LengthMismatch {
                declared: len,
                actual: buf.len().saturating_sub(*cursor),
            });
        }
        let s = String::from_utf8_lossy(&buf[*cursor..*cursor + len]).into_owned();
        *cursor += len;
        Ok(s)
    };

    let response_id = read_str(body, &mut off)?;
    let message_uuid = read_str(body, &mut off)?;
    let topic = if (flags & ALLOY_FLAG_TOP) != 0 {
        Some(read_str(body, &mut off)?)
    } else {
        None
    };

    let (payload_end, expiry_unix) = if (flags & ALLOY_FLAG_EXP) != 0 {
        if body.len() < off + 4 {
            return Err(ProtocolError::PayloadTooShort {
                expected_min: off + 4,
                actual: body.len(),
            });
        }
        let end = body.len() - 4;
        let exp = u32::from_be_bytes([body[end], body[end + 1], body[end + 2], body[end + 3]]);
        (end, Some(exp))
    } else {
        (body.len(), None)
    };

    Ok(AlloyDataMessage {
        msg_type,
        sequence,
        stream_id,
        flags,
        response_id,
        message_uuid,
        topic,
        payload: body[off..payload_end].to_vec(),
        expiry_unix,
    })
}

/// Shoes internet-sharing proxy reply (WatchWitch Fig. 7, TCP 62742).
/// Flags byte bits: bit7=E(expensive), bit6=M(cellular), bit5=W(wifi), bit4=C(constrained), bit3=D(denied).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ShoesReply {
    pub domain: u8,
    pub code: u8,
    pub expensive: bool,
    pub cellular: bool,
    pub wifi: bool,
    pub constrained: bool,
    pub denied: bool,
}

pub fn encode_shoes_reply(reply: &ShoesReply) -> [u8; 8] {
    let mut flags = 0u8;
    if reply.expensive {
        flags |= 0x80;
    }
    if reply.cellular {
        flags |= 0x40;
    }
    if reply.wifi {
        flags |= 0x20;
    }
    if reply.constrained {
        flags |= 0x10;
    }
    if reply.denied {
        flags |= 0x08;
    }
    // [len_be(2B)=6, domain(1B), code(1B), tlv_type=4, tlv_len_be(2B)=1, flags(1B)]
    [0x00, 0x06, reply.domain, reply.code, 0x04, 0x00, 0x01, flags]
}

pub fn decode_shoes_reply(raw: &[u8]) -> Result<ShoesReply, ProtocolError> {
    if raw.len() < 8 {
        return Err(ProtocolError::FrameTooShort {
            expected_min: 8,
            actual: raw.len(),
        });
    }
    let len = u16::from_be_bytes([raw[0], raw[1]]);
    if len != 6 || raw[4] != 0x04 {
        return Err(ProtocolError::InvalidSyncBytes);
    }
    let flags = raw[7];
    Ok(ShoesReply {
        domain: raw[2],
        code: raw[3],
        expensive: (flags & 0x80) != 0,
        cellular: (flags & 0x40) != 0,
        wifi: (flags & 0x20) != 0,
        constrained: (flags & 0x10) != 0,
        denied: (flags & 0x08) != 0,
    })
}

