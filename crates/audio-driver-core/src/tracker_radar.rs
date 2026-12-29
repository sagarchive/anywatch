//! Zero-Root Cross-Ecosystem BLE Tracker Radar & LE Audio Auracast Public Broadcast Decoder.
//!
//! Covers:
//! - Apple Find My / AirTag (`0x004C` Type `0x12`, separated len `0x19` vs near-owner `0x02`)
//! - IETF DULT (`0xFCB2` Service Data — handles AirTag 2 & cross-platform unwanted tracker spec)
//! - Google Find Hub / FMDN (`0xFEAA` Service Data — `0x40` near owner, `0x41` separated)
//! - Samsung SmartTag / SmartTag2 (`0xFD5A` Service Data)
//! - Tile (`0xFEED` / `0xFEEC` / `0xFE84`)
//! - BLE Audio Auracast Public Broadcast Announcement (`0x1856` Service Data)

use crate::{bytes_to_hex, ProtocolError};

pub const UUID_DULT_16: u16 = 0xFCB2;
pub const UUID_APPLE_FINDMY_GATT_16: u16 = 0xFD44;
pub const UUID_GOOGLE_FMDN_16: u16 = 0xFEAA;
pub const UUID_SAMSUNG_SMARTTAG_16: u16 = 0xFD5A;
pub const UUID_TILE_ACTIVE_16: u16 = 0xFEED;
pub const UUID_TILE_PRE_16: u16 = 0xFEEC;
pub const UUID_TILE_LEGACY_16: u16 = 0xFE84;
pub const UUID_AURACAST_PBA_16: u16 = 0x1856;

/// Native AirTag non-owner sound command (GATT write to FindMy Sound characteristic when SEP).
pub const AIRTAG_NON_OWNER_RING_CMD: [u8; 1] = [0xAF];

/// IETF DULT non-owner Start Sound command (Opcode `0x0300` LE).
pub const DULT_START_SOUND_CMD: [u8; 2] = [0x00, 0x03];

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum TrackerEcosystem {
    AppleFindMy,
    IetfDultApple,
    IetfDultGoogle,
    IetfDultOther(u8),
    GoogleFindHub,
    SamsungSmartTag,
    Tile,
}

impl TrackerEcosystem {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::AppleFindMy => "APPLE_FINDMY",
            Self::IetfDultApple => "DULT_APPLE",
            Self::IetfDultGoogle => "DULT_GOOGLE",
            Self::IetfDultOther(_) => "DULT_OTHER",
            Self::GoogleFindHub => "GOOGLE_FINDHUB",
            Self::SamsungSmartTag => "SAMSUNG_SMARTTAG",
            Self::Tile => "TILE",
        }
    }

    pub fn display_label(&self) -> &'static str {
        match self {
            Self::AppleFindMy => "Apple AirTag / Find My",
            Self::IetfDultApple => "AirTag 2 / Apple (IETF DULT 0xFCB2)",
            Self::IetfDultGoogle => "Find Hub Tag (IETF DULT 0xFCB2)",
            Self::IetfDultOther(_) => "IETF DULT Tracker (0xFCB2)",
            Self::GoogleFindHub => "Google Find Hub (0xFEAA)",
            Self::SamsungSmartTag => "Samsung SmartTag (0xFD5A)",
            Self::Tile => "Tile Tracker (0xFEED)",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TrackerDetection {
    pub ecosystem: TrackerEcosystem,
    pub device_kind: &'static str,
    pub separated_from_owner: bool,
    pub can_non_owner_ring: bool,
    pub battery_state: &'static str,
    pub fingerprint_hex: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AuracastBroadcastInfo {
    pub encrypted: bool,
    pub standard_quality: bool,
    pub high_quality: bool,
    pub broadcast_name: String,
    pub metadata_hex: String,
}

/// Decodes Apple `0x004C` Manufacturer Data Type `0x12` (Offline Finding / AirTag).
pub fn decode_apple_findmy(mfg_payload: &[u8]) -> Result<TrackerDetection, ProtocolError> {
    if mfg_payload.len() < 4 {
        return Err(ProtocolError::FrameTooShort {
            expected_min: 4,
            actual: mfg_payload.len(),
        });
    }
    // Find Type 0x12 TLV inside manufacturer payload
    let mut off = 0usize;
    let mut found: Option<(u8, &[u8])> = None;
    while off + 2 <= mfg_payload.len() {
        let t = mfg_payload[off];
        let l = mfg_payload[off + 1] as usize;
        let rem = mfg_payload.len().saturating_sub(off + 2);
        if t == 0x12 {
            let take = l.min(rem);
            found = Some((l as u8, &mfg_payload[off + 2..off + 2 + take]));
            break;
        }
        if l == 0 || off + 2 + l > mfg_payload.len() {
            break;
        }
        off += 2 + l;
    }

    let (declared_len, body) = found.ok_or(ProtocolError::InvalidSyncBytes)?;
    if body.is_empty() {
        return Err(ProtocolError::PayloadTooShort {
            expected_min: 1,
            actual: 0,
        });
    }

    let status = body[0];
    // Status byte bits [6..7] encode battery state on AirTag/FindMy accessories:
    // 00 = Full, 01 = Medium, 10 = Low, 11 = Critically Low
    let battery_state = match (status >> 6) & 0x03 {
        0 => "Full",
        1 => "Medium",
        2 => "Low",
        _ => "Critical",
    };
    // Status byte bits [4..5] distinguish device class (AirTag vs Find My accessory vs Apple device)
    let device_kind = match (status >> 4) & 0x03 {
        0x01 => "Apple AirTag",
        0x02 => "Find My Accessory / AirPods",
        0x03 => "Find My Third-Party Tag",
        _ => "Apple Device (Offline Finding)",
    };

    // Separated mode carries full 25-byte (0x19) payload (status + 22B key + topBits + hint).
    // Near-owner mode uses compact 2-byte (0x02) payload or sets maintained bit (0x04).
    let maintained_near_owner = (status & 0x04) != 0;
    let separated = declared_len >= 0x19 && !maintained_near_owner;

    let fp_slice = if body.len() >= 9 {
        &body[1..9]
    } else {
        body
    };
    let fingerprint_hex = bytes_to_hex(fp_slice);

    Ok(TrackerDetection {
        ecosystem: TrackerEcosystem::AppleFindMy,
        device_kind,
        separated_from_owner: separated,
        can_non_owner_ring: separated && ((status >> 4) & 0x03) != 0,
        battery_state,
        fingerprint_hex,
    })
}

/// Decodes standard BLE 16-bit Service Data payloads (`0xFCB2`, `0xFEAA`, `0xFD5A`, `0xFEED`).
pub fn decode_service_tracker(
    service_uuid_16: u16,
    service_data: &[u8],
) -> Result<TrackerDetection, ProtocolError> {
    match service_uuid_16 {
        UUID_DULT_16 => {
            if service_data.len() < 2 {
                return Err(ProtocolError::PayloadTooShort {
                    expected_min: 2,
                    actual: service_data.len(),
                });
            }
            let network_id = service_data[0];
            let near_owner = (service_data[1] & 0x01) != 0;
            let separated = !near_owner;
            let ecosystem = match network_id {
                1 => TrackerEcosystem::IetfDultApple,
                2 => TrackerEcosystem::IetfDultGoogle,
                other => TrackerEcosystem::IetfDultOther(other),
            };
            let fp_end = service_data.len().min(10);
            Ok(TrackerDetection {
                ecosystem,
                device_kind: if network_id == 1 {
                    "AirTag 2 / Apple DULT"
                } else if network_id == 2 {
                    "Google Find Hub DULT"
                } else {
                    "DULT Location Tracker"
                },
                separated_from_owner: separated,
                can_non_owner_ring: separated,
                battery_state: "See DULT GATT",
                fingerprint_hex: bytes_to_hex(&service_data[..fp_end]),
            })
        }
        UUID_GOOGLE_FMDN_16 => {
            if service_data.is_empty() {
                return Err(ProtocolError::PayloadTooShort {
                    expected_min: 1,
                    actual: 0,
                });
            }
            let frame_type = service_data[0];
            if frame_type != 0x40 && frame_type != 0x41 {
                return Err(ProtocolError::InvalidFieldValue {
                    field: "fmdn_frame_type",
                    value: frame_type,
                });
            }
            let separated = frame_type == 0x41;
            let fp_end = service_data.len().min(9);
            Ok(TrackerDetection {
                ecosystem: TrackerEcosystem::GoogleFindHub,
                device_kind: if separated {
                    "Find Hub Tag (Unwanted-Tracking Mode)"
                } else {
                    "Find Hub Tag (Near Owner)"
                },
                separated_from_owner: separated,
                can_non_owner_ring: separated,
                battery_state: "Standard",
                fingerprint_hex: bytes_to_hex(&service_data[..fp_end]),
            })
        }
        UUID_SAMSUNG_SMARTTAG_16 => {
            if service_data.is_empty() {
                return Err(ProtocolError::PayloadTooShort {
                    expected_min: 1,
                    actual: 0,
                });
            }
            let state = service_data[0] & 0x07;
            // SmartTag state: 3 = premature offline, 5 = offline, 6 = overmature offline (separated)
            let separated = state == 5 || state == 6;
            let fp_end = service_data.len().min(9);
            Ok(TrackerDetection {
                ecosystem: TrackerEcosystem::SamsungSmartTag,
                device_kind: "Samsung Galaxy SmartTag",
                separated_from_owner: separated,
                can_non_owner_ring: false,
                battery_state: "SmartThings",
                fingerprint_hex: bytes_to_hex(&service_data[..fp_end]),
            })
        }
        UUID_TILE_ACTIVE_16 | UUID_TILE_PRE_16 | UUID_TILE_LEGACY_16 => {
            let fp_end = service_data.len().min(8);
            Ok(TrackerDetection {
                ecosystem: TrackerEcosystem::Tile,
                device_kind: if service_uuid_16 == UUID_TILE_PRE_16 {
                    "Tile (Unactivated)"
                } else {
                    "Tile Tracker"
                },
                separated_from_owner: false,
                can_non_owner_ring: false,
                battery_state: "Static MAC",
                fingerprint_hex: bytes_to_hex(&service_data[..fp_end]),
            })
        }
        _ => Err(ProtocolError::UnsupportedProtocol),
    }
}

/// Decodes BLE Audio **Auracast Public Broadcast Announcement** (`0x1856` Service Data).
/// Layout per Bluetooth SIG PBP v1.0:
/// `[0]` features bitfield (bit 0 = encrypted, bit 1 = SQ 16/24 kHz, bit 2 = HQ 48 kHz)
/// `[1]` metadata_len
/// `[2..]` LTV metadata (plus optional AD Type `0x30` Broadcast Name passed separately)
pub fn decode_auracast_pba(
    pba_service_data: &[u8],
    broadcast_name_hint: &str,
) -> Result<AuracastBroadcastInfo, ProtocolError> {
    if pba_service_data.len() < 2 {
        return Err(ProtocolError::PayloadTooShort {
            expected_min: 2,
            actual: pba_service_data.len(),
        });
    }
    let features = pba_service_data[0];
    let meta_len = pba_service_data[1] as usize;
    let encrypted = (features & 0x01) != 0;
    let standard_quality = (features & 0x02) != 0;
    let high_quality = (features & 0x04) != 0;

    let avail = pba_service_data.len().saturating_sub(2);
    let meta_slice = &pba_service_data[2..2 + meta_len.min(avail)];

    // Try extracting UTF-8 Program Info (LTV type 0x03) from metadata if no explicit broadcast name
    let mut name = broadcast_name_hint.trim().to_string();
    if name.is_empty() {
        let mut idx = 0usize;
        while idx + 2 <= meta_slice.len() {
            let ltv_len = meta_slice[idx] as usize;
            if ltv_len == 0 || idx + 1 + ltv_len > meta_slice.len() {
                break;
            }
            let ltv_type = meta_slice[idx + 1];
            let val = &meta_slice[idx + 2..idx + 1 + ltv_len];
            if ltv_type == 0x03 {
                if let Ok(s) = std::str::from_utf8(val) {
                    name = s.trim().to_string();
                    break;
                }
            }
            idx += 1 + ltv_len;
        }
    }
    if name.is_empty() {
        name = "Unnamed Auracast Stream".to_string();
    }

    Ok(AuracastBroadcastInfo {
        encrypted,
        standard_quality,
        high_quality,
        broadcast_name: name,
        metadata_hex: bytes_to_hex(meta_slice),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn decode_airtag_separated_and_dult_airtag2() {
        // Separated AirTag: type=0x12, len=0x19, status=0x10 (AirTag, Full batt, not maintained), + 24 bytes
        let mut frame = [0u8; 27];
        frame[0] = 0x12;
        frame[1] = 0x19;
        frame[2] = 0x10;
        frame[3] = 0xDE;
        frame[4] = 0xAD;
        frame[5] = 0xBE;
        frame[6] = 0xEF;
        let det = decode_apple_findmy(&frame).expect("valid airtag");
        assert!(det.separated_from_owner);
        assert!(det.can_non_owner_ring);
        assert_eq!(det.device_kind, "Apple AirTag");
        assert_eq!(det.battery_state, "Full");

        // IETF DULT 0xFCB2 AirTag 2 separated (network=1 Apple, flags=0x00 separated)
        let dult = decode_service_tracker(UUID_DULT_16, &[0x01, 0x00, 0xAA, 0xBB]).expect("dult");
        assert_eq!(dult.ecosystem, TrackerEcosystem::IetfDultApple);
        assert!(dult.separated_from_owner);
        assert!(dult.can_non_owner_ring);

        // Google Find Hub 0xFEAA separated (0x41)
        let fmdn = decode_service_tracker(UUID_GOOGLE_FMDN_16, &[0x41, 0x11, 0x22, 0x33]).expect("fmdn");
        assert!(fmdn.separated_from_owner);
        assert!(fmdn.can_non_owner_ring);
    }

    #[test]
    fn decode_auracast_pba_program_info() {
        // features=0x06 (unencrypted + SQ + HQ), meta_len=11, LTV: len=10, type=0x03(ProgramInfo), "Gate B12!"
        let mut pba = vec![0x06, 11, 10, 0x03];
        pba.extend_from_slice(b"Gate B12!");
        let info = decode_auracast_pba(&pba, "").expect("pba");
        assert!(!info.encrypted);
        assert!(info.standard_quality);
        assert!(info.high_quality);
        assert_eq!(info.broadcast_name, "Gate B12!");
    }

    #[test]
    fn tracker_and_auracast_fuzz_zero_panics() {
        let mut seed: u64 = 0x9E37_79B9_7F4A_7C15;
        let mut buf = [0u8; 40];
        let uuids = [
            UUID_DULT_16,
            UUID_GOOGLE_FMDN_16,
            UUID_SAMSUNG_SMARTTAG_16,
            UUID_TILE_ACTIVE_16,
            0xFFFF,
        ];
        for i in 0..25_000 {
            let len = (i % 40) as usize;
            for b in buf[..len].iter_mut() {
                seed = seed.wrapping_mul(6364136223846793005).wrapping_add(1);
                *b = (seed >> 32) as u8;
            }
            let _ = decode_apple_findmy(&buf[..len]);
            let _ = decode_service_tracker(uuids[i % uuids.len()], &buf[..len]);
            let _ = decode_auracast_pba(&buf[..len], "");
        }
    }
}
