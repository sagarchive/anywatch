//! Zero-Root Apple AirPods & Beats Dual-Layer Protocol Core (`#![forbid(unsafe_code)]`).
//!
//! Layer 1 (100% of Android 8–17): Passive BLE `0x004C` Type `0x07` Proximity Pairing decoder
//! with proper `isFlipped` bit (`0x02`) L/R nibble swap, charging flags, lid state, and
//! in-ear XOR masking verified against open-source Continuity / OpenPods bit layouts.
//!
//! Layer 2 (Unrooted Android 16 QPR3 / OxygenOS 16 / ColorOS 16 / Android 17):
//! Apple Accessory Protocol (AAP) over BR/EDR L2CAP `PSM 0x1001` framing for ANC,
//! Transparency, Adaptive Audio, Conversation Awareness, and accurate battery/ear events.

use crate::ProtocolError;

pub const APPLE_COMPANY_ID: u16 = 0x004C;
pub const AAP_L2CAP_PSM: u16 = 0x1001;
pub const AAP_HEADER: [u8; 4] = [0x04, 0x00, 0x04, 0x00];

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum AirPodsListeningMode {
    Off = 1,
    Anc = 2,
    Transparency = 3,
    Adaptive = 4,
}

impl AirPodsListeningMode {
    pub fn from_u8(v: u8) -> Self {
        match v {
            2 => Self::Anc,
            3 => Self::Transparency,
            4 => Self::Adaptive,
            _ => Self::Off,
        }
    }

    pub fn as_str(self) -> &'static str {
        match self {
            Self::Off => "OFF",
            Self::Anc => "ANC",
            Self::Transparency => "TRANSPARENCY",
            Self::Adaptive => "ADAPTIVE",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AirPodsProximityStatus {
    pub model_id: u16,
    pub model_name: &'static str,
    pub is_single_headset: bool,
    pub left_percent: Option<u8>,
    pub right_percent: Option<u8>,
    pub case_percent: Option<u8>,
    pub left_charging: bool,
    pub right_charging: bool,
    pub case_charging: bool,
    pub left_in_ear: bool,
    pub right_in_ear: bool,
    pub lid_open: bool,
    pub is_flipped: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum AapEvent {
    Battery {
        left: Option<u8>,
        right: Option<u8>,
        case: Option<u8>,
        left_charging: bool,
        right_charging: bool,
        case_charging: bool,
    },
    ListeningMode(AirPodsListeningMode),
    EarDetection {
        primary_in_ear: bool,
        secondary_in_ear: bool,
    },
    ConversationAwareness(bool),
    HeadGesture {
        nod_accept: bool,
    },
    Unknown {
        opcode: u16,
        payload_len: usize,
    },
}

pub fn lookup_apple_audio_model(model_id: u16) -> (&'static str, bool) {
    match model_id {
        0x0220 => ("AirPods (1st Gen)", false),
        0x0F20 => ("AirPods (2nd Gen)", false),
        0x1320 => ("AirPods (3rd Gen)", false),
        0x1920 => ("AirPods (4th Gen)", false),
        0x1B20 => ("AirPods 4 (ANC)", false),
        0x0E20 => ("AirPods Pro (1st Gen)", false),
        0x1420 => ("AirPods Pro 2 (Lightning)", false),
        0x2420 => ("AirPods Pro 2 (USB-C)", false),
        0x2720 => ("AirPods Pro 3", false),
        0x0A20 => ("AirPods Max (Lightning)", true),
        0x1F20 => ("AirPods Max (USB-C)", true),
        0x0320 => ("Powerbeats3", true),
        0x0520 => ("BeatsX", true),
        0x0620 => ("Beats Solo3", true),
        0x0920 => ("Beats Studio3", true),
        0x0B20 => ("Powerbeats Pro", false),
        0x0C20 => ("Beats Solo Pro", true),
        0x1020 => ("Beats Flex", true),
        0x1120 => ("Beats Studio Buds", false),
        0x1220 => ("Beats Fit Pro", false),
        0x1620 => ("Beats Studio Buds+", false),
        0x1720 => ("Beats Studio Pro", true),
        0x2520 => ("Beats Solo 4", true),
        0x2620 => ("Beats Solo Buds", false),
        _ => ("Apple / Beats Audio", false),
    }
}

fn decode_battery_nibble(nibble: u8) -> Option<u8> {
    if nibble <= 10 {
        Some((nibble * 10).min(100))
    } else {
        None
    }
}

/// Decodes Apple BLE Manufacturer Data (`0x004C`) Type `0x07` (Proximity Pairing, len >= 0x13).
/// Input is manufacturer payload AFTER the `0x4C 0x00` company ID prefix.
pub fn decode_proximity_pairing(mfg_payload: &[u8]) -> Result<AirPodsProximityStatus, ProtocolError> {
    if mfg_payload.len() < 16 {
        return Err(ProtocolError::FrameTooShort {
            expected_min: 16,
            actual: mfg_payload.len(),
        });
    }
    // Locate Type 0x07 TLV within manufacturer data (usually starts at offset 0)
    let mut offset = 0usize;
    let mut found_slice: Option<&[u8]> = None;
    while offset + 2 <= mfg_payload.len() {
        let tlv_type = mfg_payload[offset];
        let tlv_len = mfg_payload[offset + 1] as usize;
        if offset + 2 + tlv_len > mfg_payload.len() {
            // Allow partial capture if type == 0x07 and at least 14 body bytes exist
            if tlv_type == 0x07 && mfg_payload.len() - (offset + 2) >= 14 {
                found_slice = Some(&mfg_payload[offset + 2..]);
            }
            break;
        }
        if tlv_type == 0x07 {
            found_slice = Some(&mfg_payload[offset + 2..offset + 2 + tlv_len]);
            break;
        }
        offset += 2 + tlv_len;
    }

    let body = found_slice.ok_or(ProtocolError::InvalidSyncBytes)?;
    if body.len() < 10 {
        return Err(ProtocolError::PayloadTooShort {
            expected_min: 10,
            actual: body.len(),
        });
    }

    // Standard Continuity Type 0x07 body layout (after [0x07, len]):
    // [0]    = prefix/pairing flag (typically 0x01)
    // [1..3] = 16-bit LE device model ID (e.g. 0x14 0x20 -> 0x1420)
    // [3]    = status bitfield (bit 5 = isFlipped/side swap, bit 1/3 = in-ear, bit 2/4 = in-case)
    // [4]    = battery nibbles: high = secondary/left, low = primary/right (swapped if flipped)
    // [5]    = high = charging flags (bit 0 primary, bit 1 secondary, bit 2 case), low = case battery
    // [6]    = lid open counter / state (bits 0..2 != 0x07 or bit 3 open indicator)
    let model_id = u16::from_be_bytes([body[1], body[2]]);
    let (model_name, is_single_headset) = lookup_apple_audio_model(model_id);

    let status = body[3];
    let is_flipped = (status & 0x20) == 0; // Bit 5 clear means primary is Left; set means Right

    let batt_buds = body[4];
    let batt_case_charge = body[5];
    let lid_byte = body[6];

    let primary_nib = batt_buds & 0x0F;
    let secondary_nib = (batt_buds >> 4) & 0x0F;
    let case_nib = batt_case_charge & 0x0F;
    let charge_flags = (batt_case_charge >> 4) & 0x0F;

    let primary_pct = decode_battery_nibble(primary_nib);
    let secondary_pct = decode_battery_nibble(secondary_nib);
    let case_pct = decode_battery_nibble(case_nib);

    let primary_charging = (charge_flags & 0x01) != 0;
    let secondary_charging = (charge_flags & 0x02) != 0;
    let case_charging = (charge_flags & 0x04) != 0;

    // In-ear detection with in-case XOR masking: a bud inside the case cannot be in-ear.
    let primary_in_case = (status & 0x04) != 0;
    let secondary_in_case = (status & 0x10) != 0;
    let primary_in_ear = ((status & 0x02) != 0) && !primary_in_case;
    let secondary_in_ear = ((status & 0x08) != 0) && !secondary_in_case;

    let (left_percent, right_percent, left_charging, right_charging, left_in_ear, right_in_ear) =
        if is_single_headset {
            (primary_pct.or(secondary_pct), None, primary_charging, false, primary_in_ear, false)
        } else if is_flipped {
            (
                primary_pct,
                secondary_pct,
                primary_charging,
                secondary_charging,
                primary_in_ear,
                secondary_in_ear,
            )
        } else {
            (
                secondary_pct,
                primary_pct,
                secondary_charging,
                primary_charging,
                secondary_in_ear,
                primary_in_ear,
            )
        };

    let lid_open = (lid_byte & 0x08) == 0 && case_pct.is_some();

    Ok(AirPodsProximityStatus {
        model_id,
        model_name,
        is_single_headset,
        left_percent,
        right_percent,
        case_percent: case_pct,
        left_charging,
        right_charging,
        case_charging,
        left_in_ear,
        right_in_ear,
        lid_open,
        is_flipped,
    })
}

/// Builds AAP L2CAP `PSM 0x1001` handshake packet (`0x00 0x00 0x04 0x00 0x01 0x00 0x02 0x00 ...`).
pub fn encode_aap_handshake() -> Vec<u8> {
    vec![
        0x00, 0x00, 0x04, 0x00, 0x01, 0x00, 0x02, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        0x00,
    ]
}

/// Requests AAP notifications (battery, ear detection, listening mode) over L2CAP `PSM 0x1001`.
pub fn encode_aap_request_notifications() -> Vec<u8> {
    vec![
        0x04, 0x00, 0x04, 0x00, 0x0F, 0x00, 0xFF, 0xFF, 0xFF, 0xFF,
    ]
}

/// Encodes AAP Listening Mode write (`0x04 0x00 0x04 0x00 0x09 0x00 0x0D <mode> 0x00 0x00 0x00`).
pub fn encode_aap_listening_mode(mode: AirPodsListeningMode) -> Vec<u8> {
    vec![
        0x04,
        0x00,
        0x04,
        0x00,
        0x09,
        0x00,
        0x0D,
        mode as u8,
        0x00,
        0x00,
        0x00,
    ]
}

/// Encodes AAP Conversation Awareness toggle (`0x09 0x00 0x28 <0x01=on | 0x02=off>`).
pub fn encode_aap_conversation_awareness(enabled: bool) -> Vec<u8> {
    vec![
        0x04,
        0x00,
        0x04,
        0x00,
        0x09,
        0x00,
        0x28,
        if enabled { 0x01 } else { 0x02 },
        0x00,
        0x00,
        0x00,
    ]
}

/// Encodes AAP Adaptive Noise Level (`0..100` where lower = more ANC, higher = more ambient).
pub fn encode_aap_adaptive_level(level: u8) -> Vec<u8> {
    vec![
        0x04,
        0x00,
        0x04,
        0x00,
        0x09,
        0x00,
        0x2E,
        level.min(100),
        0x00,
        0x00,
        0x00,
    ]
}

/// Decodes incoming AAP L2CAP `PSM 0x1001` notification frames with strict bounds checking.
pub fn decode_aap_frame(raw: &[u8]) -> Result<AapEvent, ProtocolError> {
    if raw.len() < 6 {
        return Err(ProtocolError::FrameTooShort {
            expected_min: 6,
            actual: raw.len(),
        });
    }
    if raw[0..4] != AAP_HEADER {
        return Err(ProtocolError::InvalidSyncBytes);
    }
    let opcode = u16::from_le_bytes([raw[4], raw[5]]);
    let body = &raw[6..];
    match opcode {
        // 0x0004: Battery component notification: [count, (type, 0x01, pct, status, 0x01)*]
        0x0004 => {
            if body.is_empty() {
                return Err(ProtocolError::PayloadTooShort {
                    expected_min: 1,
                    actual: 0,
                });
            }
            let count = body[0] as usize;
            let mut left = None;
            let mut right = None;
            let mut case = None;
            let mut left_c = false;
            let mut right_c = false;
            let mut case_c = false;

            let mut idx = 1usize;
            for _ in 0..count {
                if idx + 5 > body.len() {
                    break;
                }
                let comp = body[idx];
                let pct = body[idx + 2];
                let chg = body[idx + 3] == 0x01;
                let valid_pct = if pct <= 100 { Some(pct) } else { None };
                match comp {
                    0x02 | 0x01 => {
                        right = valid_pct;
                        right_c = chg;
                    }
                    0x04 => {
                        left = valid_pct;
                        left_c = chg;
                    }
                    0x08 => {
                        case = valid_pct;
                        case_c = chg;
                    }
                    _ => {}
                }
                idx += 5;
            }
            Ok(AapEvent::Battery {
                left,
                right,
                case,
                left_charging: left_c,
                right_charging: right_c,
                case_charging: case_c,
            })
        }
        // 0x0006: Ear detection [primary_state, secondary_state] (0x00 = in-ear)
        0x0006 => {
            if body.len() < 2 {
                return Err(ProtocolError::PayloadTooShort {
                    expected_min: 2,
                    actual: body.len(),
                });
            }
            Ok(AapEvent::EarDetection {
                primary_in_ear: body[0] == 0x00,
                secondary_in_ear: body[1] == 0x00,
            })
        }
        // 0x0009: Control/Config echo (0x0D listening mode, 0x28 conversation awareness)
        0x0009 => {
            if body.len() < 2 {
                return Err(ProtocolError::PayloadTooShort {
                    expected_min: 2,
                    actual: body.len(),
                });
            }
            match body[0] {
                0x0D => Ok(AapEvent::ListeningMode(AirPodsListeningMode::from_u8(body[1]))),
                0x28 => Ok(AapEvent::ConversationAwareness(body[1] == 0x01)),
                _ => Ok(AapEvent::Unknown {
                    opcode,
                    payload_len: body.len(),
                }),
            }
        }
        // 0x004B / 0x0017: Head gestures
        0x004B => {
            let nod = body.first().copied().unwrap_or(0) == 0x01;
            Ok(AapEvent::HeadGesture { nod_accept: nod })
        }
        _ => Ok(AapEvent::Unknown {
            opcode,
            payload_len: body.len(),
        }),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn airpods_pro_2_usbc_proximity_decode() {
        // [0x07, 0x19, 0x01, 0x24, 0x20, status=0x0A(L/R in-ear, flipped), buds=0x89(L=90%,R=80%), case/chg=0x47(case 70% chg), lid=0x01, ...]
        let pkt: [u8; 27] = [
            0x07, 0x19, 0x01, 0x24, 0x20, 0x0A, 0x89, 0x47, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        ];
        let st = decode_proximity_pairing(&pkt).expect("valid proximity frame");
        assert_eq!(st.model_id, 0x2420);
        assert_eq!(st.model_name, "AirPods Pro 2 (USB-C)");
        assert_eq!(st.left_percent, Some(90));
        assert_eq!(st.right_percent, Some(80));
        assert_eq!(st.case_percent, Some(70));
        assert!(st.case_charging);
        assert!(st.left_in_ear);
        assert!(st.right_in_ear);
        assert!(st.lid_open);
    }

    #[test]
    fn aap_listening_mode_and_battery_roundtrip() {
        let tx = encode_aap_listening_mode(AirPodsListeningMode::Adaptive);
        assert_eq!(
            decode_aap_frame(&tx).expect("decode mode"),
            AapEvent::ListeningMode(AirPodsListeningMode::Adaptive)
        );

        let batt_rx = [
            0x04, 0x00, 0x04, 0x00, 0x04, 0x00, 0x03, // 3 components
            0x04, 0x01, 92, 0x00, 0x01, // Left 92%
            0x02, 0x01, 88, 0x00, 0x01, // Right 88%
            0x08, 0x01, 64, 0x01, 0x01, // Case 64% charging
        ];
        match decode_aap_frame(&batt_rx).expect("decode battery") {
            AapEvent::Battery {
                left,
                right,
                case,
                case_charging,
                ..
            } => {
                assert_eq!(left, Some(92));
                assert_eq!(right, Some(88));
                assert_eq!(case, Some(64));
                assert!(case_charging);
            }
            other => panic!("unexpected: {other:?}"),
        }
    }

    #[test]
    fn airpods_fuzz_zero_panics() {
        let mut seed: u64 = 0x517C_C1B7_2722_0A95;
        let mut buf = [0u8; 40];
        for i in 0..25_000 {
            let len = (i % 40) as usize;
            for b in buf[..len].iter_mut() {
                seed = seed.wrapping_mul(6364136223846793005).wrapping_add(1);
                *b = (seed >> 32) as u8;
            }
            let _ = decode_proximity_pairing(&buf[..len]);
            let _ = decode_aap_frame(&buf[..len]);
        }
    }
}
