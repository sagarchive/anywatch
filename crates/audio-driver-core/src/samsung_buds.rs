//! Samsung Galaxy Buds SPP RFCOMM protocol framing & telemetry decoder.
//!
//! Frame layout:
//!   `[0xFD, header_lo, header_hi, msg_id, payload..., crc_lo, crc_hi, 0xFE]`
//!
//! 16-bit Little-Endian Header bitfield:
//!   - bits 0..10  (mask `0x03FF`): payload_len = `1 (msg_id) + payload.len() + 2 (crc16)`
//!   - bit  11     (mask `0x0800`): `is_fragment`
//!   - bit  12     (mask `0x1000`): `is_response` (0 = request/indication, 1 = response)
//!
//! CRC16-CCITT (`poly = 0x1021`, `init = 0x0000`) computed over `[msg_id, payload...]`.

use crate::{AncMode, BatteryTelemetry, DecodedEvent, ProtocolError};

pub const SOM: u8 = 0xFD;
pub const EOM: u8 = 0xFE;

pub const MSG_EXTENDED_STATUS_UPDATED: u8 = 0x61;
pub const MSG_STATUS_UPDATED: u8 = 0x60;
pub const MSG_SET_NOISE_CONTROLS: u8 = 0x78;
pub const MSG_NOISE_CONTROLS_UPDATE: u8 = 0x77;
pub const MSG_EQUALIZER: u8 = 0x86;

/// Known Samsung Galaxy Buds RFCOMM SPP service UUIDs across generations.
pub const BUDS_SPP_UUIDS: [&str; 3] = [
    "00001101-0000-1000-8000-00805F9B34FB", // Standard SPP (Buds2/Pro, Buds3/Pro)
    "00001102-0000-1000-8000-00805F9B34FB", // Buds+ / Buds Live alternate RFCOMM
    "2E73A4AD-332D-41FC-90E2-16BEF06523F2", // Buds2 Pro / Buds3 Pro secondary channel
];

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SamsungBudsFrame {
    pub msg_id: u8,
    pub payload: Vec<u8>,
    pub is_fragment: bool,
    pub is_response: bool,
}

/// CRC16-CCITT (polynomial `0x1021`, initial value `0x0000`).
pub fn crc16_ccitt(data: &[u8]) -> u16 {
    let mut crc: u16 = 0x0000;
    for &b in data {
        crc ^= (b as u16) << 8;
        for _ in 0..8 {
            if (crc & 0x8000) != 0 {
                crc = (crc << 1) ^ 0x1021;
            } else {
                crc <<= 1;
            }
        }
    }
    crc
}

/// Encode a Samsung Buds SPP frame with header bitfield and CRC16-CCITT.
pub fn encode_frame(msg_id: u8, payload: &[u8], is_fragment: bool, is_response: bool) -> Vec<u8> {
    let mut inner = Vec::with_capacity(1 + payload.len());
    inner.push(msg_id);
    inner.extend_from_slice(payload);

    let crc = crc16_ccitt(&inner);
    let size = ((inner.len() + 2) as u16) & 0x03FF;
    let mut header = size;
    if is_fragment {
        header |= 0x0800;
    }
    if is_response {
        header |= 0x1000;
    }

    let mut frame = Vec::with_capacity(inner.len() + 6);
    frame.push(SOM);
    frame.push((header & 0xFF) as u8);
    frame.push((header >> 8) as u8);
    frame.extend_from_slice(&inner);
    frame.push((crc & 0xFF) as u8);
    frame.push((crc >> 8) as u8);
    frame.push(EOM);
    frame
}

/// Decode and CRC-verify a Samsung Buds SPP frame.
pub fn decode_frame(raw: &[u8]) -> Result<SamsungBudsFrame, ProtocolError> {
    // Minimum frame: SOM(1) + HDR(2) + MSG_ID(1) + CRC(2) + EOM(1) = 7 bytes
    if raw.len() < 7 {
        return Err(ProtocolError::FrameTooShort {
            expected_min: 7,
            actual: raw.len(),
        });
    }
    if raw[0] != SOM || raw[raw.len() - 1] != EOM {
        return Err(ProtocolError::InvalidSyncBytes);
    }

    let header = u16::from_le_bytes([raw[1], raw[2]]);
    let declared_size = (header & 0x03FF) as usize;
    let is_fragment = (header & 0x0800) != 0;
    let is_response = (header & 0x1000) != 0;

    let actual_size = raw.len() - 4; // exclude SOM(1), HDR(2), EOM(1)
    if declared_size != actual_size || declared_size < 3 {
        return Err(ProtocolError::LengthMismatch {
            declared: declared_size,
            actual: actual_size,
        });
    }

    let inner = &raw[3..raw.len() - 3]; // [msg_id, payload...]
    let crc_lo = raw[raw.len() - 3];
    let crc_hi = raw[raw.len() - 2];
    let expected_crc = u16::from_le_bytes([crc_lo, crc_hi]);
    let computed_crc = crc16_ccitt(inner);
    if expected_crc != computed_crc {
        return Err(ProtocolError::ChecksumMismatch {
            expected: expected_crc,
            actual: computed_crc,
        });
    }

    Ok(SamsungBudsFrame {
        msg_id: inner[0],
        payload: inner[1..].to_vec(),
        is_fragment,
        is_response,
    })
}

pub fn encode_anc(mode: AncMode) -> Vec<u8> {
    let val = match mode {
        AncMode::Off => 0x00,
        AncMode::AncOn => 0x01,
        AncMode::Transparency => 0x02,
    };
    encode_frame(MSG_SET_NOISE_CONTROLS, &[val], false, false)
}

pub fn encode_eq_preset(preset_index: u8) -> Vec<u8> {
    // 0=Normal, 1=Bass Boost, 2=Soft, 3=Dynamic, 4=Clear, 5=Treble Boost
    encode_frame(MSG_EQUALIZER, &[preset_index.min(5)], false, false)
}

pub fn encode_extended_status_query() -> Vec<u8> {
    encode_frame(MSG_EXTENDED_STATUS_UPDATED, &[], false, false)
}

/// Mask disconnected Samsung bud/case battery values (`0` or `> 100` like `255` -> `None`).
fn mask_buds_battery(raw: u8) -> Option<u8> {
    if raw == 0 || raw > 100 {
        None
    } else {
        Some(raw)
    }
}

/// Decode Samsung Buds SPP RX telemetry (`EXTENDED_STATUS_UPDATED 0x61`,
/// `STATUS_UPDATED 0x60`, `NOISE_CONTROLS_UPDATE 0x77`).
pub fn decode_event(raw: &[u8]) -> Result<DecodedEvent, ProtocolError> {
    let frame = decode_frame(raw)?;
    match frame.msg_id {
        MSG_EXTENDED_STATUS_UPDATED | MSG_STATUS_UPDATED => {
            // Typical layout for Buds+/Live/Pro/Buds2/Buds3:
            // payload[0]: revision
            // payload[1]: ear_type
            // payload[2]: battery_left (0 or 255 if disconnected)
            // payload[3]: battery_right (0 or 255 if disconnected)
            // payload[4]: coupled
            // payload[5]: primary_earbud
            // payload[6]: placement_left_right
            // payload[7]: battery_case (0 or 255 if disconnected/closed)
            if frame.payload.len() < 4 {
                return Err(ProtocolError::PayloadTooShort {
                    expected_min: 4,
                    actual: frame.payload.len(),
                });
            }
            let left = mask_buds_battery(frame.payload[2]);
            let right = mask_buds_battery(frame.payload[3]);
            let case = frame.payload.get(7).and_then(|&v| mask_buds_battery(v));
            Ok(DecodedEvent::Battery(BatteryTelemetry {
                single: None,
                left,
                right,
                case,
                charging: None,
            }))
        }
        MSG_NOISE_CONTROLS_UPDATE | MSG_SET_NOISE_CONTROLS => {
            let val = *frame.payload.first().ok_or(ProtocolError::PayloadTooShort {
                expected_min: 1,
                actual: 0,
            })?;
            let mode = match val {
                0x01 => AncMode::AncOn,
                0x02 => AncMode::Transparency,
                _ => AncMode::Off,
            };
            Ok(DecodedEvent::AncState {
                mode,
                ambient_level: None,
            })
        }
        _ => Ok(DecodedEvent::UnknownFrame {
            summary: format!("Samsung Buds msg=0x{:02X} len={}", frame.msg_id, frame.payload.len()),
        }),
    }
}
