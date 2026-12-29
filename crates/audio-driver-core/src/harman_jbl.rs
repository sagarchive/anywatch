//! Harman / JBL / AKG GATT protocol framing & Smart Case unsolicited status parser.
//!
//! GATT Service UUID: `65786365-6C70-6F69-6E74-2E636F6D0000`
//! Frame format: `[0xAA, cmd_id, payload_len, payload...]`

use crate::{AncMode, BatteryTelemetry, DecodedEvent, ProtocolError};

pub const SYNC_BYTE: u8 = 0xAA;
pub const CMD_BATTERY: u8 = 0x01;
pub const CMD_SMART_CASE_STATE: u8 = 0x02;
pub const CMD_ANC_MODE: u8 = 0x11;
pub const CMD_EQ_PRESET: u8 = 0x21;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct HarmanFrame {
    pub cmd_id: u8,
    pub payload: Vec<u8>,
}

pub fn encode_frame(cmd_id: u8, payload: &[u8]) -> Vec<u8> {
    let len = payload.len().min(255) as u8;
    let mut out = Vec::with_capacity(3 + len as usize);
    out.push(SYNC_BYTE);
    out.push(cmd_id);
    out.push(len);
    out.extend_from_slice(&payload[..len as usize]);
    out
}

pub fn decode_frame(raw: &[u8]) -> Result<HarmanFrame, ProtocolError> {
    if raw.len() < 3 {
        return Err(ProtocolError::FrameTooShort {
            expected_min: 3,
            actual: raw.len(),
        });
    }
    if raw[0] != SYNC_BYTE {
        return Err(ProtocolError::InvalidSyncBytes);
    }
    let cmd_id = raw[1];
    let declared = raw[2] as usize;
    let actual = raw.len() - 3;
    if declared != actual {
        return Err(ProtocolError::LengthMismatch {
            declared,
            actual,
        });
    }
    Ok(HarmanFrame {
        cmd_id,
        payload: raw[3..].to_vec(),
    })
}

pub fn encode_anc(mode: AncMode) -> Vec<u8> {
    let val = match mode {
        AncMode::Off => 0x00,
        AncMode::AncOn => 0x01,
        AncMode::Transparency => 0x02,
    };
    encode_frame(CMD_ANC_MODE, &[val])
}

pub fn encode_eq_preset(preset_index: u8) -> Vec<u8> {
    encode_frame(CMD_EQ_PRESET, &[preset_index])
}

pub fn encode_battery_query() -> Vec<u8> {
    encode_frame(CMD_BATTERY, &[])
}

pub fn decode_event(raw: &[u8]) -> Result<DecodedEvent, ProtocolError> {
    let frame = decode_frame(raw)?;
    let clean = |v: u8| if v <= 100 { Some(v) } else { None };
    match frame.cmd_id {
        CMD_BATTERY | CMD_SMART_CASE_STATE => {
            if frame.payload.len() >= 3 {
                // TWS + Smart Case (Tour Pro 3 / Live 3): [left, right, case, ...]
                Ok(DecodedEvent::Battery(BatteryTelemetry {
                    single: None,
                    left: clean(frame.payload[0]),
                    right: clean(frame.payload[1]),
                    case: clean(frame.payload[2]),
                    charging: frame.payload.get(3).map(|&c| c != 0),
                }))
            } else if frame.payload.len() == 1 {
                // Over-ear (Tour One M3 / AKG N9 Hybrid)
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
        CMD_ANC_MODE => {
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
            summary: format!("Harman/JBL cmd=0x{:02X} len={}", frame.cmd_id, frame.payload.len()),
        }),
    }
}
