//! Tier 2 vendor protocols (Bose BMAP, Soundcore A39xx, Nothing RFCOMM,
//! Oplus/HeyMelody, Huawei HiLink, Xiaomi MMA).
//!
//! Per Engineering Rule #1, any opcode or firmware-gated framing that requires
//! device-specific nonces or varies across BES/Airoha chipset revisions is
//! explicitly flagged as `CommandMaturity::Experimental` at the dispatch layer.

use crate::{AncMode, BatteryTelemetry, DecodedEvent, ProtocolError};

/// CRC16-Modbus (`poly = 0xA001` reflected, `init = 0xFFFF`), used by Nothing RFCOMM & Huawei HiLink.
pub fn crc16_modbus(data: &[u8]) -> u16 {
    let mut crc: u16 = 0xFFFF;
    for &b in data {
        crc ^= b as u16;
        for _ in 0..8 {
            if (crc & 0x0001) != 0 {
                crc = (crc >> 1) ^ 0xA001;
            } else {
                crc >>= 1;
            }
        }
    }
    crc
}

// =============================================================================
// Bose BMAP (RFCOMM UUID: D417C028-9818-4354-99D1-2AC09D074591)
// Packet: [function_block, function_id, operator, payload_len, payload...]
// =============================================================================

pub mod bose_bmap {
    use super::*;

    pub const BLOCK_PRODUCT_INFO: u8 = 0x00;
    pub const BLOCK_SETTINGS: u8 = 0x01;
    pub const BLOCK_STATUS: u8 = 0x02;

    pub const OP_SET: u8 = 0x00;
    pub const OP_GET: u8 = 0x01;
    pub const OP_SET_GET: u8 = 0x02;
    pub const OP_STATUS: u8 = 0x03;

    pub fn encode_frame(block: u8, func: u8, op: u8, payload: &[u8]) -> Vec<u8> {
        let len = payload.len().min(255) as u8;
        let mut out = Vec::with_capacity(4 + len as usize);
        out.push(block);
        out.push(func);
        out.push(op);
        out.push(len);
        out.extend_from_slice(&payload[..len as usize]);
        out
    }

    pub fn encode_init_handshake() -> Vec<u8> {
        // BMAP_INIT: [0x00, 0x01, 0x01, 0x00] (Get BMAP version)
        encode_frame(BLOCK_PRODUCT_INFO, 0x01, OP_GET, &[])
    }

    pub fn encode_anc(mode: AncMode) -> Vec<u8> {
        // Function block 0x01 (Settings), func 0x06 (ANC/Noise Cancelling):
        // QC35/QC45/NC700/QC Ultra: 0x01=High ANC, 0x03=Low/Aware, 0x00=Off
        let level: u8 = match mode {
            AncMode::AncOn => 0x01,
            AncMode::Transparency => 0x03,
            AncMode::Off => 0x00,
        };
        encode_frame(BLOCK_SETTINGS, 0x06, OP_SET_GET, &[level])
    }

    pub fn encode_battery_query() -> Vec<u8> {
        // Status block (0x02), Battery level (0x02), Get (0x01)
        encode_frame(BLOCK_STATUS, 0x02, OP_GET, &[])
    }

    pub fn decode_event(raw: &[u8]) -> Result<DecodedEvent, ProtocolError> {
        if raw.len() < 4 {
            return Err(ProtocolError::FrameTooShort {
                expected_min: 4,
                actual: raw.len(),
            });
        }
        let block = raw[0];
        let func = raw[1];
        let op = raw[2];
        let len = raw[3] as usize;
        if raw.len() != 4 + len {
            return Err(ProtocolError::LengthMismatch {
                declared: len,
                actual: raw.len() - 4,
            });
        }
        let payload = &raw[4..];
        match (block, func, op) {
            (BLOCK_STATUS, 0x02, OP_STATUS) if !payload.is_empty() => {
                let level = if payload[0] <= 100 { Some(payload[0]) } else { None };
                Ok(DecodedEvent::Battery(BatteryTelemetry {
                    single: level,
                    left: None,
                    right: None,
                    case: None,
                    charging: None,
                }))
            }
            (BLOCK_SETTINGS, 0x06, OP_STATUS) if !payload.is_empty() => {
                let mode = match payload[0] {
                    0x01 => AncMode::AncOn,
                    0x03 => AncMode::Transparency,
                    _ => AncMode::Off,
                };
                Ok(DecodedEvent::AncState {
                    mode,
                    ambient_level: None,
                })
            }
            (BLOCK_PRODUCT_INFO, 0x01, OP_STATUS) => Ok(DecodedEvent::ProtocolInfo {
                version: format!("Bose BMAP ({} bytes)", payload.len()),
                ack_seq_needed: None,
            }),
            _ => Ok(DecodedEvent::UnknownFrame {
                summary: format!("Bose BMAP block=0x{:02X} func=0x{:02X} op=0x{:02X}", block, func, op),
            }),
        }
    }
}

// =============================================================================
// Soundcore A39xx (Anker RFCOMM/BLE)
// Open-source verified wire spec (OpenSCQ30 / Soundcore protocol):
//   TX: [0x08, 0xEE, 0x00, 0x00, 0x00, group, cmd, len_lo, len_hi, payload..., checksum]
//   RX: [0x09, 0xFF, 0x00, 0x00, 0x01, group, cmd, len_lo, len_hi, payload..., checksum]
//   where `len` = total frame length including header (9B), payload, and checksum (1B),
//   and `checksum` = sum(all preceding bytes) & 0xFF.
// =============================================================================

pub mod soundcore {
    use super::*;

    pub const TX_PREFIX: [u8; 5] = [0x08, 0xEE, 0x00, 0x00, 0x00];
    pub const RX_PREFIX: [u8; 5] = [0x09, 0xFF, 0x00, 0x00, 0x01];

    pub fn encode_frame(group: u8, cmd: u8, payload: &[u8]) -> Vec<u8> {
        let total_len = (10 + payload.len()) as u16;
        let mut frame = Vec::with_capacity(total_len as usize);
        frame.extend_from_slice(&TX_PREFIX);
        frame.push(group);
        frame.push(cmd);
        frame.push((total_len & 0xFF) as u8);
        frame.push((total_len >> 8) as u8);
        frame.extend_from_slice(payload);
        let checksum: u8 = frame.iter().fold(0u8, |acc, &b| acc.wrapping_add(b));
        frame.push(checksum);
        frame
    }

    pub fn encode_anc(mode: AncMode) -> Vec<u8> {
        // Group 0x06 (Sound Modes), Cmd 0x81 (Set Sound Modes):
        // [sound_mode, anc_mode_byte, transparency_mode_byte, custom_anc_level]
        // sound_mode: 0x00=ANC, 0x01=Transparency, 0x02=Normal/Off
        let payload = match mode {
            AncMode::AncOn => [0x00, 0x00, 0x01, 0x00],
            AncMode::Transparency => [0x01, 0x00, 0x00, 0x00],
            AncMode::Off => [0x02, 0x00, 0x01, 0x00],
        };
        encode_frame(0x06, 0x81, &payload)
    }

    pub fn encode_eq_preset(preset_index: u8) -> Vec<u8> {
        // Group 0x02 (EQ), Cmd 0x81 (Set EQ preset ID, 2B LE)
        encode_frame(0x02, 0x81, &[preset_index, 0x00])
    }

    pub fn encode_battery_query() -> Vec<u8> {
        // Group 0x01 (Device Info), Cmd 0x01 (Get State)
        encode_frame(0x01, 0x01, &[])
    }

    pub fn decode_event(raw: &[u8]) -> Result<DecodedEvent, ProtocolError> {
        if raw.len() < 10 {
            return Err(ProtocolError::FrameTooShort {
                expected_min: 10,
                actual: raw.len(),
            });
        }
        let is_rx = raw[..5] == RX_PREFIX;
        let is_tx = raw[..5] == TX_PREFIX;
        if !is_rx && !is_tx {
            return Err(ProtocolError::InvalidSyncBytes);
        }
        let declared_len = u16::from_le_bytes([raw[7], raw[8]]) as usize;
        if declared_len != raw.len() {
            return Err(ProtocolError::LengthMismatch {
                declared: declared_len,
                actual: raw.len(),
            });
        }
        let expected_ck = raw[raw.len() - 1];
        let computed_ck: u8 = raw[..raw.len() - 1].iter().fold(0u8, |acc, &b| acc.wrapping_add(b));
        if expected_ck != computed_ck {
            return Err(ProtocolError::ChecksumMismatch {
                expected: expected_ck as u16,
                actual: computed_ck as u16,
            });
        }
        let group = raw[5];
        let cmd = raw[6];
        let payload = &raw[9..raw.len() - 1];
        match (group, cmd) {
            // Battery Level Update (0x01, 0x03) or State (0x01, 0x01)
            (0x01, 0x03) if payload.len() >= 4 => {
                // Soundcore reports battery in 0..=5 scale (x20%) or direct 0..=100%
                let to_pct = |v: u8| -> Option<u8> {
                    if v <= 5 {
                        Some(v * 20)
                    } else if v <= 100 {
                        Some(v)
                    } else {
                        None
                    }
                };
                Ok(DecodedEvent::Battery(BatteryTelemetry {
                    single: None,
                    left: to_pct(payload[0]),
                    right: to_pct(payload[1]),
                    case: payload.get(4).and_then(|&v| to_pct(v)),
                    charging: Some(payload[2] != 0 || payload[3] != 0),
                }))
            }
            (0x06, 0x81 | 0x01) if !payload.is_empty() => {
                let mode = match payload[0] {
                    0x00 => AncMode::AncOn,
                    0x01 => AncMode::Transparency,
                    _ => AncMode::Off,
                };
                Ok(DecodedEvent::AncState {
                    mode,
                    ambient_level: None,
                })
            }
            _ => Ok(DecodedEvent::UnknownFrame {
                summary: format!("Soundcore group=0x{:02X} cmd=0x{:02X} len={}", group, cmd, payload.len()),
            }),
        }
    }
}

// =============================================================================
// Nothing / CMF by Nothing RFCOMM SPP
// Frame: [0x55, 0x60, 0x01, cmd_lo, cmd_hi, payload_len, 0x00, op_id, payload..., crc16_lo, crc16_hi]
// =============================================================================

pub mod nothing_rfcomm {
    use super::*;

    pub const HEADER_MAGIC: [u8; 3] = [0x55, 0x60, 0x01];
    pub const CMD_GET_BATTERY: u16 = 0xC007;
    pub const CMD_SET_ANC: u16 = 0xF00F;
    pub const CMD_SET_EQ: u16 = 0xF01F;

    pub fn encode_frame(cmd: u16, op_id: u8, payload: &[u8]) -> Vec<u8> {
        let len = payload.len().min(255) as u8;
        let mut frame = Vec::with_capacity(10 + len as usize);
        frame.extend_from_slice(&HEADER_MAGIC);
        frame.push((cmd & 0xFF) as u8);
        frame.push((cmd >> 8) as u8);
        frame.push(len);
        frame.push(0x00);
        frame.push(op_id);
        frame.extend_from_slice(&payload[..len as usize]);
        let crc = crc16_modbus(&frame);
        frame.push((crc & 0xFF) as u8);
        frame.push((crc >> 8) as u8);
        frame
    }

    pub fn encode_anc(mode: AncMode, op_id: u8) -> Vec<u8> {
        // Nothing Ear ANC modes: 0x01=ANC High, 0x07=Transparency, 0x05=Off
        let val = match mode {
            AncMode::AncOn => 0x01,
            AncMode::Transparency => 0x07,
            AncMode::Off => 0x05,
        };
        encode_frame(CMD_SET_ANC, op_id, &[0x01, val, 0x00])
    }

    pub fn encode_eq_preset(preset_index: u8, op_id: u8) -> Vec<u8> {
        encode_frame(CMD_SET_EQ, op_id, &[preset_index, 0x00])
    }

    pub fn encode_battery_query(op_id: u8) -> Vec<u8> {
        encode_frame(CMD_GET_BATTERY, op_id, &[])
    }

    pub fn decode_event(raw: &[u8]) -> Result<DecodedEvent, ProtocolError> {
        if raw.len() < 10 {
            return Err(ProtocolError::FrameTooShort {
                expected_min: 10,
                actual: raw.len(),
            });
        }
        if raw[..3] != HEADER_MAGIC {
            return Err(ProtocolError::InvalidSyncBytes);
        }
        let declared_len = raw[5] as usize;
        if raw.len() != 10 + declared_len {
            return Err(ProtocolError::LengthMismatch {
                declared: declared_len,
                actual: raw.len().saturating_sub(10),
            });
        }
        let expected_crc = u16::from_le_bytes([raw[raw.len() - 2], raw[raw.len() - 1]]);
        let computed_crc = crc16_modbus(&raw[..raw.len() - 2]);
        if expected_crc != computed_crc {
            return Err(ProtocolError::ChecksumMismatch {
                expected: expected_crc,
                actual: computed_crc,
            });
        }
        let cmd = u16::from_le_bytes([raw[3], raw[4]]);
        let payload = &raw[8..8 + declared_len];
        match cmd {
            CMD_GET_BATTERY | 0x4007 if !payload.is_empty() => {
                // Nothing battery tuples: [count, (id, level_with_chg_bit)...]
                // id 0x02=Left, 0x03=Right, 0x04=Case; bit 7 = charging, bits 0..6 = %
                let mut batt = BatteryTelemetry::default();
                let count = payload[0] as usize;
                for pair in payload[1..].chunks_exact(2).take(count) {
                    let level = pair[1] & 0x7F;
                    let pct = if level <= 100 { Some(level) } else { None };
                    match pair[0] {
                        0x02 => batt.left = pct,
                        0x03 => batt.right = pct,
                        0x04 => batt.case = pct,
                        _ => batt.single = pct,
                    }
                }
                Ok(DecodedEvent::Battery(batt))
            }
            CMD_SET_ANC | 0x401E if payload.len() >= 2 => {
                let mode = match payload[1] {
                    0x01..=0x04 => AncMode::AncOn,
                    0x07 => AncMode::Transparency,
                    _ => AncMode::Off,
                };
                Ok(DecodedEvent::AncState {
                    mode,
                    ambient_level: None,
                })
            }
            _ => Ok(DecodedEvent::UnknownFrame {
                summary: format!("Nothing RFCOMM cmd=0x{:04X} len={}", cmd, payload.len()),
            }),
        }
    }
}

// =============================================================================
// Experimental Tier 2 Protocols (Oplus/HeyMelody, Huawei HiLink, Xiaomi MMA)
// Tagged `CommandMaturity::Experimental` because newer firmware revisions gate
// writes behind BLE bond / chipset handshake nonces (BES / Airoha).
// =============================================================================

pub mod experimental {
    use super::*;

    /// Oplus / HeyMelody (OnePlus, OPPO, Realme) BES/GATT framing (EXPERIMENTAL).
    pub fn encode_oplus_anc(mode: AncMode) -> Vec<u8> {
        let val = match mode {
            AncMode::Off => 0x01,
            AncMode::AncOn => 0x02,
            AncMode::Transparency => 0x04,
        };
        let mut frame = vec![0xAA, 0x05, 0x00, 0x04, 0x01, val];
        let ck = frame.iter().fold(0u8, |acc, &b| acc ^ b);
        frame.push(ck);
        frame
    }

    pub fn encode_oplus_battery_query() -> Vec<u8> {
        let mut frame = vec![0xAA, 0x02, 0x00, 0x01, 0x00];
        let ck = frame.iter().fold(0u8, |acc, &b| acc ^ b);
        frame.push(ck);
        frame
    }

    /// Huawei HiLink `0x5A` TLV framing with CRC16-Modbus (EXPERIMENTAL).
    pub fn encode_huawei_hilink(service_id: u8, command_id: u8, tlv: &[u8]) -> Vec<u8> {
        let len = (2 + tlv.len()) as u16;
        let mut frame = Vec::with_capacity(7 + tlv.len());
        frame.push(0x5A);
        frame.push((len >> 8) as u8);
        frame.push((len & 0xFF) as u8);
        frame.push(0x00);
        frame.push(service_id);
        frame.push(command_id);
        frame.extend_from_slice(tlv);
        let crc = crc16_modbus(&frame);
        frame.push((crc >> 8) as u8);
        frame.push((crc & 0xFF) as u8);
        frame
    }

    pub fn encode_huawei_anc(mode: AncMode) -> Vec<u8> {
        // Service 0x2B (ANC), Command 0x04: TLV [0x01, 0x02, mode, submode]
        let (m, sub) = match mode {
            AncMode::Off => (0x00, 0x00),
            AncMode::AncOn => (0x01, 0x02),
            AncMode::Transparency => (0x02, 0x00),
        };
        encode_huawei_hilink(0x2B, 0x04, &[0x01, 0x02, m, sub])
    }

    pub fn encode_huawei_battery_query() -> Vec<u8> {
        // Service 0x01, Command 0x08 (Battery)
        encode_huawei_hilink(0x01, 0x08, &[])
    }

    /// Xiaomi MMA (`0xFE 0xDC 0xBA ... 0xEF`) framing (EXPERIMENTAL).
    pub fn encode_xiaomi_mma(opcode: u8, payload: &[u8]) -> Vec<u8> {
        let len = payload.len().min(255) as u8;
        let mut frame = Vec::with_capacity(7 + len as usize);
        frame.extend_from_slice(&[0xFE, 0xDC, 0xBA]);
        frame.push(0xC0); // flag: command requiring response
        frame.push(opcode);
        frame.push(len);
        frame.extend_from_slice(&payload[..len as usize]);
        frame.push(0xEF);
        frame
    }

    pub fn encode_xiaomi_anc(mode: AncMode) -> Vec<u8> {
        let val = match mode {
            AncMode::Off => 0x00,
            AncMode::AncOn => 0x01,
            AncMode::Transparency => 0x02,
        };
        encode_xiaomi_mma(0x0D, &[0x01, val])
    }

    pub fn encode_xiaomi_battery_query() -> Vec<u8> {
        encode_xiaomi_mma(0x02, &[])
    }
}
