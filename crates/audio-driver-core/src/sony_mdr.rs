//! Sony MDR v1 & v2 RFCOMM SPP protocol framing, byte-stuffing (`0x3D`),
//! sequence-number (`seq_no` 0/1) ACK state machine, and RX telemetry decoding.
//!
//! Service UUID: `96CC203E-5068-46AD-B32D-E316F5E069BA`
//!
//! Wire format (before byte-stuffing):
//!   `[0x3E, data_type, seq_no, len(4B BE), payload..., checksum(sum(body) & 0xFF), 0x3C]`
//!
//! Byte-stuffing rule (applied to everything strictly between `0x3E` and `0x3C`,
//! including `checksum`):
//!   - `0x3C` -> `0x3D, 0x2C`
//!   - `0x3D` -> `0x3D, 0x2D`
//!   - `0x3E` -> `0x3D, 0x2E`
//!   (i.e. escape prefix `0x3D` followed by `byte ^ 0x10`).

use crate::{AncMode, BatteryTelemetry, DecodedEvent, ProtocolError};

pub const START_MARKER: u8 = 0x3E;
pub const END_MARKER: u8 = 0x3C;
pub const ESCAPE_MARKER: u8 = 0x3D;

pub const DATA_TYPE_ACK: u8 = 0x01;
pub const DATA_TYPE_MDR: u8 = 0x0C;
pub const DATA_TYPE_MDR_NO2: u8 = 0x0E;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum MdrVersion {
    V1,
    V2,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SonyMdrFrame {
    pub data_type: u8,
    pub seq_no: u8,
    pub payload: Vec<u8>,
}

/// Stateful sequence-number (0/1) tracker and v1/v2 version detector.
#[derive(Debug, Clone)]
pub struct MdrSessionState {
    pub tx_seq: u8,
    pub last_rx_seq: Option<u8>,
    pub version: MdrVersion,
}

impl Default for MdrSessionState {
    fn default() -> Self {
        Self {
            tx_seq: 0,
            last_rx_seq: None,
            version: MdrVersion::V2,
        }
    }
}

impl MdrSessionState {
    pub fn next_tx_seq(&mut self) -> u8 {
        let current = self.tx_seq & 0x01;
        self.tx_seq = (current + 1) & 0x01;
        current
    }

    /// Per Sony MDR wire spec, an incoming frame with `seq_no` expects an ACK
    /// echoing `(seq_no ^ 1)` as the next expected sequence number.
    pub fn build_ack_for_rx(&mut self, rx_seq: u8) -> Vec<u8> {
        self.last_rx_seq = Some(rx_seq & 0x01);
        encode_ack((rx_seq ^ 0x01) & 0x01)
    }
}

/// Escape bytes inside a Sony MDR frame body + checksum.
pub fn escape_body(raw: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(raw.len() + 4);
    for &b in raw {
        if b == START_MARKER || b == END_MARKER || b == ESCAPE_MARKER {
            out.push(ESCAPE_MARKER);
            out.push(b ^ 0x10);
        } else {
            out.push(b);
        }
    }
    out
}

/// Unescape bytes strictly between `0x3E` and `0x3C`.
pub fn unescape_body(escaped: &[u8]) -> Result<Vec<u8>, ProtocolError> {
    let mut out = Vec::with_capacity(escaped.len());
    let mut i = 0;
    while i < escaped.len() {
        let b = escaped[i];
        if b == ESCAPE_MARKER {
            i += 1;
            if i >= escaped.len() {
                return Err(ProtocolError::MalformedEscape);
            }
            let unescaped = escaped[i] ^ 0x10;
            if unescaped != START_MARKER && unescaped != END_MARKER && unescaped != ESCAPE_MARKER {
                return Err(ProtocolError::MalformedEscape);
            }
            out.push(unescaped);
        } else {
            out.push(b);
        }
        i += 1;
    }
    Ok(out)
}

/// Build a fully byte-stuffed Sony MDR frame.
pub fn encode_frame(data_type: u8, seq_no: u8, payload: &[u8]) -> Vec<u8> {
    let len = payload.len() as u32;
    let mut body = Vec::with_capacity(6 + payload.len() + 1);
    body.push(data_type);
    body.push(seq_no & 0x01);
    body.extend_from_slice(&len.to_be_bytes());
    body.extend_from_slice(payload);
    let checksum: u8 = body.iter().fold(0u8, |acc, &b| acc.wrapping_add(b));
    body.push(checksum);

    let escaped = escape_body(&body);
    let mut frame = Vec::with_capacity(escaped.len() + 2);
    frame.push(START_MARKER);
    frame.extend_from_slice(&escaped);
    frame.push(END_MARKER);
    frame
}

/// Decode and validate a Sony MDR frame (handles byte-unstuffing & checksum).
pub fn decode_frame(raw: &[u8]) -> Result<SonyMdrFrame, ProtocolError> {
    if raw.len() < 9 {
        return Err(ProtocolError::FrameTooShort {
            expected_min: 9,
            actual: raw.len(),
        });
    }
    if raw[0] != START_MARKER || raw[raw.len() - 1] != END_MARKER {
        return Err(ProtocolError::InvalidSyncBytes);
    }
    let inner = unescape_body(&raw[1..raw.len() - 1])?;
    if inner.len() < 7 {
        return Err(ProtocolError::FrameTooShort {
            expected_min: 7,
            actual: inner.len(),
        });
    }
    let body = &inner[..inner.len() - 1];
    let expected_checksum = inner[inner.len() - 1];
    let computed_checksum: u8 = body.iter().fold(0u8, |acc, &b| acc.wrapping_add(b));
    if computed_checksum != expected_checksum {
        return Err(ProtocolError::ChecksumMismatch {
            expected: expected_checksum as u16,
            actual: computed_checksum as u16,
        });
    }

    let data_type = body[0];
    let seq_no = body[1];
    let payload_len = u32::from_be_bytes([body[2], body[3], body[4], body[5]]) as usize;
    let payload_slice = &body[6..];
    if payload_slice.len() != payload_len {
        return Err(ProtocolError::LengthMismatch {
            declared: payload_len,
            actual: payload_slice.len(),
        });
    }

    Ok(SonyMdrFrame {
        data_type,
        seq_no,
        payload: payload_slice.to_vec(),
    })
}

/// Build `DATA_ACK` (`0x01`) for incoming Sony MDR notifications.
pub fn encode_ack(next_expected_seq: u8) -> Vec<u8> {
    encode_frame(DATA_TYPE_ACK, next_expected_seq & 0x01, &[])
}

/// Query `PROTOCOL_INFO` (`0x00, 0x00`) to detect MDR v1 (XM3) vs v2 (XM4/XM5/XM6/LinkBuds).
pub fn encode_protocol_info_query(seq: u8) -> Vec<u8> {
    encode_frame(DATA_TYPE_MDR, seq, &[0x00, 0x00])
}

/// Encode ANC / Ambient Sound Mode command for MDR v1 or v2.
/// `ambient_level`: 0..=20 (used when `mode == AncMode::Transparency`).
pub fn encode_anc(mode: AncMode, version: MdrVersion, ambient_level: u8, seq: u8) -> Vec<u8> {
    let clamped_level = ambient_level.min(20);
    let payload: Vec<u8> = match version {
        MdrVersion::V2 => match mode {
            // NCASM_SET_PARAM (0x68), NC_AMBIENT_VALUE (0x17), mode_out=0x02, value_change=0x01
            AncMode::AncOn => vec![0x68, 0x17, 0x02, 0x01, 0x01, 0x00, 0x00],
            AncMode::Transparency => vec![0x68, 0x17, 0x02, 0x01, 0x00, 0x01, clamped_level],
            AncMode::Off => vec![0x68, 0x17, 0x00, 0x00, 0x00, 0x00, 0x00],
        },
        MdrVersion::V1 => match mode {
            // Legacy MDR v1 (WH-1000XM3): NCASM_SET_PARAM (0x68), NC_AMBIENT (0x02)
            AncMode::AncOn => vec![0x68, 0x02, 0x01, 0x01, 0x02, 0x00, 0x00],
            AncMode::Transparency => vec![0x68, 0x02, 0x01, 0x00, 0x01, 0x00, clamped_level],
            AncMode::Off => vec![0x68, 0x02, 0x00, 0x00, 0x00, 0x00, 0x00],
        },
    };
    encode_frame(DATA_TYPE_MDR, seq, &payload)
}

/// Encode MDR EQ Preset selection (`0x58`).
pub fn encode_eq_preset(preset_index: u8, seq: u8) -> Vec<u8> {
    encode_frame(DATA_TYPE_MDR, seq, &[0x58, 0x00, preset_index])
}

/// Encode MDR Battery Inquiry (`0x10`).
/// `inquired_type`: `0x01` = single/cradle, `0x02` = left+right+cradle (TWS).
pub fn encode_battery_query(dual_bud: bool, seq: u8) -> Vec<u8> {
    let inquired = if dual_bud { 0x02 } else { 0x01 };
    encode_frame(DATA_TYPE_MDR, seq, &[0x10, inquired])
}

/// Parse an incoming Sony MDR RX frame into a structured `DecodedEvent`.
pub fn decode_event(raw: &[u8]) -> Result<DecodedEvent, ProtocolError> {
    let frame = decode_frame(raw)?;
    if frame.data_type == DATA_TYPE_ACK {
        return Ok(DecodedEvent::Ack {
            seq_no: frame.seq_no,
        });
    }
    if frame.payload.is_empty() {
        return Ok(DecodedEvent::UnknownFrame {
            summary: format!("Empty MDR payload (type=0x{:02X}, seq={})", frame.data_type, frame.seq_no),
        });
    }

    let cmd = frame.payload[0];
    match cmd {
        // CONNECT_RET_PROTOCOL_INFO (0x01)
        0x01 if frame.payload.len() >= 4 => {
            let major = u16::from_be_bytes([frame.payload[2], frame.payload[3]]);
            let version_label = if major >= 0x0200 { "MDR v2" } else { "MDR v1" };
            Ok(DecodedEvent::ProtocolInfo {
                version: format!("{} (0x{:04X})", version_label, major),
                ack_seq_needed: Some((frame.seq_no ^ 0x01) & 0x01),
            })
        }
        // COMMON_RET_BATTERY_LEVEL / NTFY_BATTERY_LEVEL (0x11 / 0x13)
        0x11 | 0x13 if frame.payload.len() >= 3 => {
            let batt_type = frame.payload[1];
            let clean = |v: u8| if v <= 100 { Some(v) } else { None };
            let telemetry = match batt_type {
                // Single headset battery: [cmd, 0x00/0x01, level, charging]
                0x00 | 0x01 => BatteryTelemetry {
                    single: clean(frame.payload[2]),
                    left: None,
                    right: None,
                    case: None,
                    charging: frame.payload.get(3).map(|&c| c != 0),
                },
                // Dual TWS (L/R + optional case): [cmd, 0x02, left, left_chg, right, right_chg, (case, case_chg)]
                0x02 if frame.payload.len() >= 6 => BatteryTelemetry {
                    single: None,
                    left: clean(frame.payload[2]),
                    right: clean(frame.payload[4]),
                    case: frame.payload.get(6).and_then(|&v| clean(v)),
                    charging: Some(frame.payload[3] != 0 || frame.payload[5] != 0),
                },
                // Case / Cradle only: [cmd, 0x08/0x0A, case, case_chg]
                0x08 | 0x0A => BatteryTelemetry {
                    single: None,
                    left: None,
                    right: None,
                    case: clean(frame.payload[2]),
                    charging: frame.payload.get(3).map(|&c| c != 0),
                },
                _ => BatteryTelemetry {
                    single: clean(frame.payload[2]),
                    left: None,
                    right: None,
                    case: None,
                    charging: None,
                },
            };
            Ok(DecodedEvent::Battery(telemetry))
        }
        // NCASM_RET_PARAM / NTFY_PARAM (0x67 / 0x69 / 0x68)
        0x67 | 0x68 | 0x69 if frame.payload.len() >= 7 => {
            let mode = if frame.payload[2] == 0x00 {
                AncMode::Off
            } else if frame.payload[4] == 0x01 {
                AncMode::AncOn
            } else {
                AncMode::Transparency
            };
            let ambient = frame.payload[6].min(20);
            Ok(DecodedEvent::AncState {
                mode,
                ambient_level: Some(ambient),
            })
        }
        _ => Ok(DecodedEvent::UnknownFrame {
            summary: format!("Sony MDR cmd=0x{:02X} len={} seq={}", cmd, frame.payload.len(), frame.seq_no),
        }),
    }
}
