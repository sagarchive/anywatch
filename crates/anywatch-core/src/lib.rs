#![forbid(unsafe_code)]

//! AnyWatch Zero-Panic Protocol Core (`#![forbid(unsafe_code)]`, zero external dependencies).
//!
//! Single source of truth for Apple Watch & zero-root Apple ecosystem wire protocols on Android:
//! - `apple_watch`: BLE `0x004C` Continuity TLV, 6-digit PIN validation, Magnet `0x003A`, NRLP,
//!   NetworkRelay/ESP, Alloy (`61314`/`61315`), Shoes (`62742`)
//! - `hci_transport`: H4/USB raw HCI framing, L2CAP-over-ACL `0x003A`, Realtek `RTL8761BU 0xFC20`
//! - `optical_pairing`: Clean-room temporal chrominance (`ΔCb`/`ΔCr`) 11–36 frame demodulator
//! - `airpods_zero_root`: BLE `0x004C/0x07` Proximity Pairing & unrooted AAP L2CAP `PSM 0x1001`
//! - `apple_hid`: Zero-app composite Bluetooth HID descriptor (Keyboard, Trackpad, Camera Shutter)
//! - `nfc_ndef`: NFC Forum Type 4 Tag (`ISO-DEP`, AID `D2760000850101`) for iPhone Safari Tap-Drop
//! - `tracker_radar`: AirTag 1/2, IETF DULT (`0xFCB2`), Find Hub (`0xFEAA`), SmartTag, Tile, Auracast (`0x1856`)

pub mod airpods_zero_root;
pub mod apple_hid;
pub mod apple_watch;
pub mod hci_transport;
pub mod nfc_ndef;
pub mod optical_pairing;
pub mod tracker_radar;

use std::fmt;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ProtocolError {
    FrameTooShort { expected_min: usize, actual: usize },
    PayloadTooShort { expected_min: usize, actual: usize },
    InvalidSyncBytes,
    LengthMismatch { declared: usize, actual: usize },
    InvalidFieldValue { field: &'static str, value: u8 },
    UnsupportedProtocol,
}

impl fmt::Display for ProtocolError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::FrameTooShort {
                expected_min,
                actual,
            } => write!(f, "Frame too short: expected >= {expected_min}, got {actual}"),
            Self::PayloadTooShort {
                expected_min,
                actual,
            } => write!(
                f,
                "Payload too short: expected >= {expected_min}, got {actual}"
            ),
            Self::InvalidSyncBytes => write!(f, "Invalid frame sync/header bytes"),
            Self::LengthMismatch { declared, actual } => {
                write!(f, "Length mismatch: declared {declared}, actual {actual}")
            }
            Self::InvalidFieldValue { field, value } => {
                write!(f, "Invalid field {field}: 0x{value:02X}")
            }
            Self::UnsupportedProtocol => write!(f, "Unsupported protocol frame"),
        }
    }
}

pub fn bytes_to_hex(bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len() * 3);
    for (idx, b) in bytes.iter().enumerate() {
        if idx > 0 {
            out.push(' ');
        }
        use std::fmt::Write;
        let _ = write!(&mut out, "{:02X}", b);
    }
    out
}

pub fn hex_to_bytes(hex: &str) -> Result<Vec<u8>, ProtocolError> {
    let mut out = Vec::new();
    for token in hex.split_whitespace() {
        if token.len() != 2 {
            return Err(ProtocolError::InvalidSyncBytes);
        }
        let val = u8::from_str_radix(token, 16).map_err(|_| ProtocolError::InvalidSyncBytes)?;
        out.push(val);
    }
    Ok(out)
}
