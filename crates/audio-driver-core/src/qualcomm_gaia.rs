//! Qualcomm GAIA v3 protocol framing (used by B&W, Sennheiser, Cambridge Audio,
//! Noble, Denon, Focal, Creative, Master & Dynamic, Devialet).
//!
//! GATT Service UUID: `00001100-D102-11E1-9B23-00025B00A5A5`
//! Frame layout (GAIA v3):
//!   `[0xFF, 0x03, flags, len, vendor_hi, vendor_lo, feature_id, pdu_type_and_cmd_id, payload...]`
//!
//! Note: `vendor_id` defaults to `0x001D` (Qualcomm) but OEMs may use custom vendor IDs
//! and advertise supported features via `CORE_GET_SUPPORTED_FEATURES` (`feature=0x00, cmd=0x01`).

use crate::{AncMode, BatteryTelemetry, DecodedEvent, ProtocolError};

pub const SOF: u8 = 0xFF;
pub const VERSION_V3: u8 = 0x03;

pub const VENDOR_QUALCOMM: u16 = 0x001D;
pub const VENDOR_SENNHEISER: u16 = 0x0495;

pub const FEATURE_CORE: u8 = 0x00;
pub const FEATURE_EARBUD: u8 = 0x01;
pub const FEATURE_ANC: u8 = 0x02;
pub const FEATURE_AUDIO_CURATION: u8 = 0x02;
pub const FEATURE_EQ: u8 = 0x03;

pub const PDU_COMMAND: u8 = 0x00;
pub const PDU_NOTIFICATION: u8 = 0x01;
pub const PDU_RESPONSE: u8 = 0x02;
pub const PDU_ERROR: u8 = 0x03;

pub const CORE_CMD_GET_API_VERSION: u8 = 0x00;
pub const CORE_CMD_GET_SUPPORTED_FEATURES: u8 = 0x01;
pub const CORE_CMD_GET_BATTERY: u8 = 0x04;

pub const ANC_CMD_SET_STATE: u8 = 0x02;
pub const EQ_CMD_SET_PRESET: u8 = 0x01;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct GaiaV3Frame {
    pub flags: u8,
    pub vendor_id: u16,
    pub feature_id: u8,
    pub pdu_type: u8,
    pub cmd_id: u8,
    pub payload: Vec<u8>,
}

pub fn encode_frame(
    vendor_id: u16,
    feature_id: u8,
    pdu_type: u8,
    cmd_id: u8,
    payload: &[u8],
) -> Vec<u8> {
    let len = payload.len().min(255) as u8;
    let pdu_cmd = ((pdu_type & 0x03) << 6) | (cmd_id & 0x3F);
    let mut out = Vec::with_capacity(8 + len as usize);
    out.push(SOF);
    out.push(VERSION_V3);
    out.push(0x00); // flags (no checksum bit)
    out.push(len);
    out.push((vendor_id >> 8) as u8);
    out.push((vendor_id & 0xFF) as u8);
    out.push(feature_id);
    out.push(pdu_cmd);
    out.extend_from_slice(&payload[..len as usize]);
    out
}

pub fn decode_frame(raw: &[u8]) -> Result<GaiaV3Frame, ProtocolError> {
    if raw.len() < 8 {
        return Err(ProtocolError::FrameTooShort {
            expected_min: 8,
            actual: raw.len(),
        });
    }
    if raw[0] != SOF || raw[1] != VERSION_V3 {
        return Err(ProtocolError::InvalidSyncBytes);
    }
    let flags = raw[2];
    let has_checksum = (flags & 0x01) != 0;
    let declared_len = raw[3] as usize;
    let expected_total = 8 + declared_len + usize::from(has_checksum);
    if raw.len() != expected_total {
        return Err(ProtocolError::LengthMismatch {
            declared: declared_len,
            actual: raw.len().saturating_sub(8 + usize::from(has_checksum)),
        });
    }
    if has_checksum {
        let computed = raw[..raw.len() - 1].iter().fold(0u8, |acc, &b| acc ^ b);
        let expected = raw[raw.len() - 1];
        if computed != expected {
            return Err(ProtocolError::ChecksumMismatch {
                expected: expected as u16,
                actual: computed as u16,
            });
        }
    }

    let vendor_id = u16::from_be_bytes([raw[4], raw[5]]);
    let feature_id = raw[6];
    let pdu_type = (raw[7] >> 6) & 0x03;
    let cmd_id = raw[7] & 0x3F;
    let payload = raw[8..8 + declared_len].to_vec();

    Ok(GaiaV3Frame {
        flags,
        vendor_id,
        feature_id,
        pdu_type,
        cmd_id,
        payload,
    })
}

/// Must be called on connect before sending ANC/EQ commands to discover OEM feature IDs.
pub fn encode_get_supported_features(vendor_id: u16) -> Vec<u8> {
    encode_frame(vendor_id, FEATURE_CORE, PDU_COMMAND, CORE_CMD_GET_SUPPORTED_FEATURES, &[])
}

pub fn encode_anc(mode: AncMode, vendor_id: u16) -> Vec<u8> {
    let val = match mode {
        AncMode::Off => 0x00,
        AncMode::AncOn => 0x01,
        AncMode::Transparency => 0x02,
    };
    encode_frame(vendor_id, FEATURE_ANC, PDU_COMMAND, ANC_CMD_SET_STATE, &[val])
}

pub fn encode_eq_preset(preset_index: u8, vendor_id: u16) -> Vec<u8> {
    encode_frame(vendor_id, FEATURE_EQ, PDU_COMMAND, EQ_CMD_SET_PRESET, &[preset_index])
}

pub fn encode_battery_query(vendor_id: u16) -> Vec<u8> {
    encode_frame(vendor_id, FEATURE_CORE, PDU_COMMAND, CORE_CMD_GET_BATTERY, &[])
}

pub fn decode_event(raw: &[u8]) -> Result<DecodedEvent, ProtocolError> {
    let frame = decode_frame(raw)?;
    if frame.pdu_type == PDU_ERROR {
        let code = frame.payload.first().copied().unwrap_or(0xFF);
        return Ok(DecodedEvent::UnknownFrame {
            summary: format!(
                "GAIA v3 Error feature=0x{:02X} cmd=0x{:02X} code=0x{:02X}",
                frame.feature_id, frame.cmd_id, code
            ),
        });
    }

    match (frame.feature_id, frame.cmd_id) {
        // CORE_GET_SUPPORTED_FEATURES response: [more_data, (feature_id, version)...]
        (FEATURE_CORE, CORE_CMD_GET_SUPPORTED_FEATURES) => {
            let mut features = Vec::new();
            let slice = if !frame.payload.is_empty() {
                &frame.payload[1..]
            } else {
                &[]
            };
            for pair in slice.chunks_exact(2) {
                features.push((pair[0], pair[1]));
            }
            Ok(DecodedEvent::SupportedFeatures {
                vendor_id: frame.vendor_id,
                features,
            })
        }
        // CORE_GET_BATTERY response: [level] or [left, right, case]
        (FEATURE_CORE, CORE_CMD_GET_BATTERY) => {
            let clean = |v: u8| if v <= 100 { Some(v) } else { None };
            if frame.payload.len() >= 3 {
                Ok(DecodedEvent::Battery(BatteryTelemetry {
                    single: None,
                    left: clean(frame.payload[0]),
                    right: clean(frame.payload[1]),
                    case: clean(frame.payload[2]),
                    charging: None,
                }))
            } else if frame.payload.len() == 1 {
                Ok(DecodedEvent::Battery(BatteryTelemetry {
                    single: clean(frame.payload[0]),
                    left: None,
                    right: None,
                    case: None,
                    charging: None,
                }))
            } else {
                Err(ProtocolError::PayloadTooShort {
                    expected_min: 1,
                    actual: frame.payload.len(),
                })
            }
        }
        (FEATURE_ANC, ANC_CMD_SET_STATE) => {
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
                ambient_level: frame.payload.get(1).copied(),
            })
        }
        _ => Ok(DecodedEvent::UnknownFrame {
            summary: format!(
                "GAIA v3 vendor=0x{:04X} feature=0x{:02X} pdu={} cmd=0x{:02X} len={}",
                frame.vendor_id,
                frame.feature_id,
                frame.pdu_type,
                frame.cmd_id,
                frame.payload.len()
            ),
        }),
    }
}
