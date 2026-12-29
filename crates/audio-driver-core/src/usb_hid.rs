//! Tier 3: USB-C 2.4 GHz Gaming Dongle HID reports (SteelSeries, Logitech LIGHTSPEED,
//! Razer HyperSpeed, HyperX, Audeze Maxwell, Corsair) + Standard BLE GATT Battery
//! (`0x180F`/`0x2A19`) and Device Information (`0x180A`) parsers.

use crate::{BatteryTelemetry, DecodedEvent, ProtocolError};

/// Recognized USB Vendor IDs for 2.4 GHz wireless audio dongles & audiophile USB-C DACs.
pub const VID_STEELSERIES: u16 = 0x1038;
pub const VID_LOGITECH: u16 = 0x046D;
pub const VID_RAZER: u16 = 0x1532;
pub const VID_HYPERX_KINGSTON: u16 = 0x0951;
pub const VID_HYPERX_HP: u16 = 0x03F0;
pub const VID_AUDEZE: u16 = 0x3329;
pub const VID_CORSAIR: u16 = 0x1B1C;
pub const VID_SONY: u16 = 0x054C;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum UsbHidVendor {
    SteelSeries,
    LogitechLightspeed,
    RazerHyperSpeed,
    HyperX,
    AudezeMaxwell,
    CorsairSlipstream,
    GenericAudioHid,
}

impl UsbHidVendor {
    pub fn from_vid(vid: u16) -> Self {
        match vid {
            VID_STEELSERIES => Self::SteelSeries,
            VID_LOGITECH => Self::LogitechLightspeed,
            VID_RAZER => Self::RazerHyperSpeed,
            VID_HYPERX_KINGSTON | VID_HYPERX_HP => Self::HyperX,
            VID_AUDEZE => Self::AudezeMaxwell,
            VID_CORSAIR => Self::CorsairSlipstream,
            _ => Self::GenericAudioHid,
        }
    }
}

/// Build a USB HID battery/status query report for known 2.4 GHz dongles.
pub fn encode_usb_hid_battery_query(vendor: UsbHidVendor) -> Vec<u8> {
    match vendor {
        // SteelSeries Arctis Nova / GameBuds 64-byte HID status request: [0x00, 0xB0, 0x00...]
        UsbHidVendor::SteelSeries => {
            let mut report = vec![0u8; 64];
            report[0] = 0x00;
            report[1] = 0xB0;
            report
        }
        // Logitech HID++ 2.0 short report (7B): [0x10, dev_idx=0xFF, feat_idx=0x06, fn=0x00, 0, 0, 0]
        UsbHidVendor::LogitechLightspeed => vec![0x10, 0xFF, 0x06, 0x00, 0x00, 0x00, 0x00],
        // HyperX Cloud Alpha/III Wireless 20-byte status query
        UsbHidVendor::HyperX => {
            let mut report = vec![0u8; 20];
            report[0] = 0x21;
            report[1] = 0xBB;
            report[2] = 0x0B;
            report
        }
        // Razer HyperSpeed 90-byte HID command packet (EXPERIMENTAL)
        UsbHidVendor::RazerHyperSpeed => {
            let mut report = vec![0u8; 90];
            report[0] = 0x00;
            report[1] = 0x1F;
            report[5] = 0x02;
            report[6] = 0x07;
            report[7] = 0x80;
            report
        }
        // Audeze Maxwell / Corsair / Generic status request
        UsbHidVendor::AudezeMaxwell | UsbHidVendor::CorsairSlipstream | UsbHidVendor::GenericAudioHid => {
            let mut report = vec![0u8; 64];
            report[0] = 0x06;
            report[1] = 0x00;
            report[2] = 0x02;
            report
        }
    }
}

/// Encode SteelSeries Arctis Nova sidetone level (`0..=3`: Off, Low, Med, High).
pub fn encode_steelseries_sidetone(level: u8) -> Vec<u8> {
    let mut report = vec![0u8; 64];
    report[0] = 0x00;
    report[1] = 0x39;
    report[2] = level.min(3);
    report
}

/// Decode an incoming USB HID report from a gaming dongle.
pub fn decode_usb_hid_report(vendor: UsbHidVendor, raw: &[u8]) -> Result<DecodedEvent, ProtocolError> {
    if raw.len() < 4 {
        return Err(ProtocolError::FrameTooShort {
            expected_min: 4,
            actual: raw.len(),
        });
    }
    match vendor {
        UsbHidVendor::SteelSeries => {
            // Arctis Nova status report: byte 0 = 0xB0 or 0x06, battery at [2] (0..4 or 0..100),
            // ChatMix game/chat balance at [4]/[5]
            let batt_raw = raw[2];
            let pct = if batt_raw <= 4 {
                Some(batt_raw * 25)
            } else if batt_raw <= 100 {
                Some(batt_raw)
            } else {
                None
            };
            let charging = raw.get(3).map(|&c| c == 0x01);
            Ok(DecodedEvent::Battery(BatteryTelemetry {
                single: pct,
                left: None,
                right: None,
                case: None,
                charging,
            }))
        }
        UsbHidVendor::LogitechLightspeed => {
            // HID++ 2.0 battery status response: [0x10|0x11, dev, feat, fn, level_pct, next_level, status]
            if raw.len() < 7 || (raw[0] != 0x10 && raw[0] != 0x11) {
                return Err(ProtocolError::InvalidSyncBytes);
            }
            let pct = if raw[4] <= 100 { Some(raw[4]) } else { None };
            let charging = Some(raw[6] == 0x01 || raw[6] == 0x02);
            Ok(DecodedEvent::Battery(BatteryTelemetry {
                single: pct,
                left: None,
                right: None,
                case: None,
                charging,
            }))
        }
        UsbHidVendor::HyperX => {
            if raw.len() < 8 {
                return Err(ProtocolError::PayloadTooShort {
                    expected_min: 8,
                    actual: raw.len(),
                });
            }
            let pct = if raw[7] <= 100 { Some(raw[7]) } else { None };
            Ok(DecodedEvent::Battery(BatteryTelemetry {
                single: pct,
                left: None,
                right: None,
                case: None,
                charging: None,
            }))
        }
        _ => Ok(DecodedEvent::UnknownFrame {
            summary: format!("USB HID {:?} ({} bytes)", vendor, raw.len()),
        }),
    }
}

/// Parse Standard BLE Battery Service (`0x180F` / Characteristic `0x2A19`).
pub fn decode_ble_battery_characteristic(raw: &[u8]) -> Result<DecodedEvent, ProtocolError> {
    let val = *raw.first().ok_or(ProtocolError::FrameTooShort {
        expected_min: 1,
        actual: 0,
    })?;
    if val > 100 {
        return Err(ProtocolError::InvalidFieldValue {
            field: "ble_battery_level",
            value: val,
        });
    }
    Ok(DecodedEvent::Battery(BatteryTelemetry {
        single: Some(val),
        left: None,
        right: None,
        case: None,
        charging: None,
    }))
}
