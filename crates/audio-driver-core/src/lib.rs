#![forbid(unsafe_code)]

//! OpenAudioHub Zero-Panic Cross-Brand Headphone Protocol Core.
//!
//! Single source of truth for wire framing, checksums, byte-stuffing, ACK state machines,
//! and RX telemetry decoding across:
//! - Tier 1: Sony MDR v1/v2, Samsung Galaxy Buds SPP, Harman/JBL/AKG GATT, Qualcomm GAIA v3
//! - Tier 2: Bose BMAP, Soundcore A39xx, Nothing RFCOMM, Oplus/HeyMelody, Huawei HiLink, Xiaomi MMA
//! - Tier 3: USB-C 2.4 GHz Gaming Dongle HID & Standard BLE GATT Battery (`0x180F`)

pub mod airpods_zero_root;
pub mod apple_hid;
pub mod apple_watch;
pub mod harman_jbl;
pub mod hci_transport;
pub mod nfc_ndef;
pub mod optical_pairing;
pub mod qualcomm_gaia;
pub mod samsung_buds;
pub mod sony_mdr;
pub mod tier2;
pub mod tracker_radar;
pub mod usb_hid;

use std::fmt;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum AncMode {
    Off,
    AncOn,
    Transparency,
}

impl AncMode {
    pub fn from_u8(v: u8) -> Self {
        match v {
            1 => Self::AncOn,
            2 => Self::Transparency,
            _ => Self::Off,
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            Self::Off => "Off",
            Self::AncOn => "ANC On",
            Self::Transparency => "Ambient / Aware",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TransportKind {
    Rfcomm,
    Gatt,
    UsbHid,
    SystemAudioFx,
}

impl TransportKind {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Rfcomm => "RFCOMM",
            Self::Gatt => "GATT",
            Self::UsbHid => "USB_HID",
            Self::SystemAudioFx => "SYSTEM_AUDIOFX",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum CommandMaturity {
    Verified,
    Experimental,
}

impl CommandMaturity {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Verified => "VERIFIED",
            Self::Experimental => "EXPERIMENTAL",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ProtocolFamily {
    SonyMdrV2,
    SonyMdrV1,
    SamsungSppBuds,
    HarmanJblGatt,
    QualcommGaiaV3,
    SennheiserGaia,
    BoseBmap,
    SoundcoreA39xx,
    NothingRfcomm,
    OplusHeyMelody,
    HuaweiHiLink,
    XiaomiMma,
    UsbHidGaming,
    StandardBleHfp,
    PassiveWired,
}

impl ProtocolFamily {
    pub fn parse(name: &str) -> Self {
        match name.trim().to_ascii_uppercase().as_str() {
            "SONY_MDR_V2" => Self::SonyMdrV2,
            "SONY_MDR_V1" => Self::SonyMdrV1,
            "SAMSUNG_SPP_BUDS" => Self::SamsungSppBuds,
            "HARMAN_JBL_GATT" => Self::HarmanJblGatt,
            "QUALCOMM_GAIA_V3" => Self::QualcommGaiaV3,
            "SENNHEISER_GAIA" => Self::SennheiserGaia,
            "BOSE_BMAP" => Self::BoseBmap,
            "SOUNDCORE_A39XX" => Self::SoundcoreA39xx,
            "NOTHING_RFCOMM" => Self::NothingRfcomm,
            "OPLUS_HEYMELODY" => Self::OplusHeyMelody,
            "HUAWEI_HILINK" => Self::HuaweiHiLink,
            "XIAOMI_MMA" => Self::XiaomiMma,
            "USB_HID_GAMING" => Self::UsbHidGaming,
            "PASSIVE_WIRED" => Self::PassiveWired,
            _ => Self::StandardBleHfp,
        }
    }

    pub fn display_name(self) -> &'static str {
        match self {
            Self::SonyMdrV2 => "Sony MDR v2 (RFCOMM)",
            Self::SonyMdrV1 => "Sony MDR v1 (RFCOMM)",
            Self::SamsungSppBuds => "Samsung Buds SPP (RFCOMM)",
            Self::HarmanJblGatt => "Harman / JBL / AKG GATT",
            Self::QualcommGaiaV3 => "Qualcomm GAIA v3 (GATT/RFCOMM)",
            Self::SennheiserGaia => "Sennheiser GAIA v3 (GATT/RFCOMM)",
            Self::BoseBmap => "Bose BMAP (RFCOMM)",
            Self::SoundcoreA39xx => "Soundcore A39xx (RFCOMM/GATT)",
            Self::NothingRfcomm => "Nothing / CMF RFCOMM",
            Self::OplusHeyMelody => "Oplus / HeyMelody (EXPERIMENTAL)",
            Self::HuaweiHiLink => "Huawei HiLink (EXPERIMENTAL)",
            Self::XiaomiMma => "Xiaomi MMA (EXPERIMENTAL)",
            Self::UsbHidGaming => "USB-C 2.4 GHz Gaming Dongle HID",
            Self::StandardBleHfp => "Standard BLE/HFP + System DSP",
            Self::PassiveWired => "Passive Wired + System Parametric EQ",
        }
    }

    pub fn service_uuid(self) -> Option<&'static str> {
        match self {
            Self::SonyMdrV2 | Self::SonyMdrV1 => Some("96CC203E-5068-46AD-B32D-E316F5E069BA"),
            Self::SamsungSppBuds => Some("00001101-0000-1000-8000-00805F9B34FB"),
            Self::HarmanJblGatt => Some("65786365-6C70-6F69-6E74-2E636F6D0000"),
            Self::QualcommGaiaV3 | Self::SennheiserGaia => Some("00001100-D102-11E1-9B23-00025B00A5A5"),
            Self::BoseBmap => Some("D417C028-9818-4354-99D1-2AC09D074591"),
            Self::SoundcoreA39xx => Some("011CF595-E056-4A4E-B85B-9E8861A9D366"),
            Self::NothingRfcomm => Some("AEAC4A03-DFF5-498F-843A-34487CF133EB"),
            Self::OplusHeyMelody => Some("00001101-0000-1000-8000-00805F9B34FB"),
            Self::HuaweiHiLink => Some("00001101-0000-1000-8000-00805F9B34FB"),
            Self::XiaomiMma => Some("0000FD2D-0000-1000-8000-00805F9B34FB"),
            Self::StandardBleHfp => Some("0000180F-0000-1000-8000-00805F9B34FB"),
            Self::UsbHidGaming | Self::PassiveWired => None,
        }
    }

    pub fn maturity(self) -> CommandMaturity {
        match self {
            Self::SonyMdrV2
            | Self::SonyMdrV1
            | Self::SamsungSppBuds
            | Self::HarmanJblGatt
            | Self::QualcommGaiaV3
            | Self::SennheiserGaia
            | Self::BoseBmap
            | Self::SoundcoreA39xx
            | Self::UsbHidGaming
            | Self::StandardBleHfp
            | Self::PassiveWired => CommandMaturity::Verified,
            Self::NothingRfcomm
            | Self::OplusHeyMelody
            | Self::HuaweiHiLink
            | Self::XiaomiMma => CommandMaturity::Experimental,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct EncodedCommand {
    pub protocol_name: String,
    pub transport: TransportKind,
    pub service_uuid: Option<String>,
    pub payload: Vec<u8>,
    pub description: String,
    pub supported: bool,
    pub maturity: CommandMaturity,
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct BatteryTelemetry {
    pub single: Option<u8>,
    pub left: Option<u8>,
    pub right: Option<u8>,
    pub case: Option<u8>,
    pub charging: Option<bool>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum DecodedEvent {
    Ack {
        seq_no: u8,
    },
    ProtocolInfo {
        version: String,
        ack_seq_needed: Option<u8>,
    },
    SupportedFeatures {
        vendor_id: u16,
        features: Vec<(u8, u8)>,
    },
    Battery(BatteryTelemetry),
    AncState {
        mode: AncMode,
        ambient_level: Option<u8>,
    },
    UnknownFrame {
        summary: String,
    },
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ProtocolError {
    FrameTooShort { expected_min: usize, actual: usize },
    PayloadTooShort { expected_min: usize, actual: usize },
    InvalidSyncBytes,
    MalformedEscape,
    LengthMismatch { declared: usize, actual: usize },
    ChecksumMismatch { expected: u16, actual: u16 },
    InvalidFieldValue { field: &'static str, value: u8 },
    UnsupportedProtocol,
}

impl fmt::Display for ProtocolError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::FrameTooShort { expected_min, actual } => {
                write!(f, "Frame too short: expected >= {expected_min}, got {actual}")
            }
            Self::PayloadTooShort { expected_min, actual } => {
                write!(f, "Payload too short: expected >= {expected_min}, got {actual}")
            }
            Self::InvalidSyncBytes => write!(f, "Invalid frame sync/header bytes"),
            Self::MalformedEscape => write!(f, "Malformed Sony MDR 0x3D escape sequence"),
            Self::LengthMismatch { declared, actual } => {
                write!(f, "Length mismatch: declared {declared}, actual {actual}")
            }
            Self::ChecksumMismatch { expected, actual } => {
                write!(f, "Checksum mismatch: expected 0x{expected:04X}, computed 0x{actual:04X}")
            }
            Self::InvalidFieldValue { field, value } => {
                write!(f, "Invalid field {field}: 0x{value:02X}")
            }
            Self::UnsupportedProtocol => write!(f, "Protocol does not support native RX decoding"),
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

/// Build an initial handshake/capability discovery packet on connect (e.g. Sony PROTOCOL_INFO,
/// GAIA CORE_GET_SUPPORTED_FEATURES, Bose BMAP init).
pub fn dispatch_init_handshake(family: ProtocolFamily, seq: u8) -> Option<EncodedCommand> {
    let uuid = family.service_uuid().map(str::to_string);
    match family {
        ProtocolFamily::SonyMdrV2 | ProtocolFamily::SonyMdrV1 => Some(EncodedCommand {
            protocol_name: family.display_name().to_string(),
            transport: TransportKind::Rfcomm,
            service_uuid: uuid,
            payload: sony_mdr::encode_protocol_info_query(seq),
            description: "MDR CONNECT_GET_PROTOCOL_INFO (v1/v2 detect)".to_string(),
            supported: true,
            maturity: CommandMaturity::Verified,
        }),
        ProtocolFamily::QualcommGaiaV3 => Some(EncodedCommand {
            protocol_name: family.display_name().to_string(),
            transport: TransportKind::Gatt,
            service_uuid: uuid,
            payload: qualcomm_gaia::encode_get_supported_features(qualcomm_gaia::VENDOR_QUALCOMM),
            description: "GAIA v3 CORE_GET_SUPPORTED_FEATURES".to_string(),
            supported: true,
            maturity: CommandMaturity::Verified,
        }),
        ProtocolFamily::SennheiserGaia => Some(EncodedCommand {
            protocol_name: family.display_name().to_string(),
            transport: TransportKind::Gatt,
            service_uuid: uuid,
            payload: qualcomm_gaia::encode_get_supported_features(qualcomm_gaia::VENDOR_SENNHEISER),
            description: "Sennheiser GAIA v3 CORE_GET_SUPPORTED_FEATURES".to_string(),
            supported: true,
            maturity: CommandMaturity::Verified,
        }),
        ProtocolFamily::BoseBmap => Some(EncodedCommand {
            protocol_name: family.display_name().to_string(),
            transport: TransportKind::Rfcomm,
            service_uuid: uuid,
            payload: tier2::bose_bmap::encode_init_handshake(),
            description: "Bose BMAP Get Version Handshake".to_string(),
            supported: true,
            maturity: CommandMaturity::Verified,
        }),
        _ => None,
    }
}

/// Canonical ANC / Ambient command builder across all protocol families.
pub fn dispatch_anc(
    family: ProtocolFamily,
    mode: AncMode,
    ambient_level: u8,
    seq: u8,
) -> EncodedCommand {
    let uuid = family.service_uuid().map(str::to_string);
    let name = family.display_name().to_string();
    let maturity = family.maturity();
    match family {
        ProtocolFamily::SonyMdrV2 => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Rfcomm,
            service_uuid: uuid,
            payload: sony_mdr::encode_anc(mode, sony_mdr::MdrVersion::V2, ambient_level, seq),
            description: format!("MDR v2 NCASM -> {} (ambient {})", mode.label(), ambient_level.min(20)),
            supported: true,
            maturity,
        },
        ProtocolFamily::SonyMdrV1 => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Rfcomm,
            service_uuid: uuid,
            payload: sony_mdr::encode_anc(mode, sony_mdr::MdrVersion::V1, ambient_level, seq),
            description: format!("MDR v1 NCASM -> {} (ambient {})", mode.label(), ambient_level.min(20)),
            supported: true,
            maturity,
        },
        ProtocolFamily::SamsungSppBuds => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Rfcomm,
            service_uuid: uuid,
            payload: samsung_buds::encode_anc(mode),
            description: format!("Buds SET_NOISE_CONTROLS -> {}", mode.label()),
            supported: true,
            maturity,
        },
        ProtocolFamily::HarmanJblGatt => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Gatt,
            service_uuid: uuid,
            payload: harman_jbl::encode_anc(mode),
            description: format!("Harman ANC/AmbientAware -> {}", mode.label()),
            supported: true,
            maturity,
        },
        ProtocolFamily::QualcommGaiaV3 => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Gatt,
            service_uuid: uuid,
            payload: qualcomm_gaia::encode_anc(mode, qualcomm_gaia::VENDOR_QUALCOMM),
            description: format!("GAIA v3 ANC_SET_STATE -> {}", mode.label()),
            supported: true,
            maturity,
        },
        ProtocolFamily::SennheiserGaia => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Gatt,
            service_uuid: uuid,
            payload: qualcomm_gaia::encode_anc(mode, qualcomm_gaia::VENDOR_SENNHEISER),
            description: format!("Sennheiser GAIA v3 ANC_SET_STATE -> {}", mode.label()),
            supported: true,
            maturity,
        },
        ProtocolFamily::BoseBmap => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Rfcomm,
            service_uuid: uuid,
            payload: tier2::bose_bmap::encode_anc(mode),
            description: format!("Bose BMAP ANC -> {}", mode.label()),
            supported: true,
            maturity,
        },
        ProtocolFamily::SoundcoreA39xx => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Rfcomm,
            service_uuid: uuid,
            payload: tier2::soundcore::encode_anc(mode),
            description: format!("Soundcore A39xx SoundMode -> {}", mode.label()),
            supported: true,
            maturity,
        },
        ProtocolFamily::NothingRfcomm => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Rfcomm,
            service_uuid: uuid,
            payload: tier2::nothing_rfcomm::encode_anc(mode, seq),
            description: format!("[EXPERIMENTAL] Nothing RFCOMM ANC -> {}", mode.label()),
            supported: true,
            maturity,
        },
        ProtocolFamily::OplusHeyMelody => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Gatt,
            service_uuid: uuid,
            payload: tier2::experimental::encode_oplus_anc(mode),
            description: format!("[EXPERIMENTAL] Oplus HeyMelody ANC -> {}", mode.label()),
            supported: true,
            maturity,
        },
        ProtocolFamily::HuaweiHiLink => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Rfcomm,
            service_uuid: uuid,
            payload: tier2::experimental::encode_huawei_anc(mode),
            description: format!("[EXPERIMENTAL] Huawei HiLink ANC -> {}", mode.label()),
            supported: true,
            maturity,
        },
        ProtocolFamily::XiaomiMma => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Gatt,
            service_uuid: uuid,
            payload: tier2::experimental::encode_xiaomi_anc(mode),
            description: format!("[EXPERIMENTAL] Xiaomi MMA ANC -> {}", mode.label()),
            supported: true,
            maturity,
        },
        ProtocolFamily::UsbHidGaming => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::UsbHid,
            service_uuid: None,
            payload: usb_hid::encode_steelseries_sidetone(match mode {
                AncMode::Transparency => 2,
                _ => 0,
            }),
            description: format!("USB-C HID Sidetone/Mode -> {}", mode.label()),
            supported: true,
            maturity,
        },
        ProtocolFamily::StandardBleHfp | ProtocolFamily::PassiveWired => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::SystemAudioFx,
            service_uuid: uuid,
            payload: Vec::new(),
            description: format!("Use onboard hardware gesture for {} (see Control Cheat-Sheet)", mode.label()),
            supported: false,
            maturity,
        },
    }
}

/// Canonical Hardware EQ preset builder.
pub fn dispatch_eq_preset(family: ProtocolFamily, preset_index: u8, seq: u8) -> EncodedCommand {
    let uuid = family.service_uuid().map(str::to_string);
    let name = family.display_name().to_string();
    let maturity = family.maturity();
    match family {
        ProtocolFamily::SonyMdrV2 | ProtocolFamily::SonyMdrV1 => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Rfcomm,
            service_uuid: uuid,
            payload: sony_mdr::encode_eq_preset(preset_index, seq),
            description: format!("MDR EQ Preset #{preset_index}"),
            supported: true,
            maturity,
        },
        ProtocolFamily::SamsungSppBuds => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Rfcomm,
            service_uuid: uuid,
            payload: samsung_buds::encode_eq_preset(preset_index),
            description: format!("Buds EQUALIZER -> Preset #{preset_index}"),
            supported: true,
            maturity,
        },
        ProtocolFamily::HarmanJblGatt => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Gatt,
            service_uuid: uuid,
            payload: harman_jbl::encode_eq_preset(preset_index),
            description: format!("Harman EQ Band Preset #{preset_index}"),
            supported: true,
            maturity,
        },
        ProtocolFamily::QualcommGaiaV3 => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Gatt,
            service_uuid: uuid,
            payload: qualcomm_gaia::encode_eq_preset(preset_index, qualcomm_gaia::VENDOR_QUALCOMM),
            description: format!("GAIA v3 EQ_SET_PRESET #{preset_index}"),
            supported: true,
            maturity,
        },
        ProtocolFamily::SennheiserGaia => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Gatt,
            service_uuid: uuid,
            payload: qualcomm_gaia::encode_eq_preset(preset_index, qualcomm_gaia::VENDOR_SENNHEISER),
            description: format!("Sennheiser GAIA v3 EQ_SET_PRESET #{preset_index}"),
            supported: true,
            maturity,
        },
        ProtocolFamily::SoundcoreA39xx => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Rfcomm,
            service_uuid: uuid,
            payload: tier2::soundcore::encode_eq_preset(preset_index),
            description: format!("Soundcore A39xx EQ Preset #{preset_index}"),
            supported: true,
            maturity,
        },
        ProtocolFamily::NothingRfcomm => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Rfcomm,
            service_uuid: uuid,
            payload: tier2::nothing_rfcomm::encode_eq_preset(preset_index, seq),
            description: format!("[EXPERIMENTAL] Nothing EQ Preset #{preset_index}"),
            supported: true,
            maturity,
        },
        _ => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::SystemAudioFx,
            service_uuid: None,
            payload: Vec::new(),
            description: format!("Applied via Android DynamicsProcessing 10-Band Parametric EQ (#{preset_index})"),
            supported: true,
            maturity: CommandMaturity::Verified,
        },
    }
}

/// Canonical Battery telemetry query builder.
pub fn dispatch_battery_query(family: ProtocolFamily, dual_bud: bool, seq: u8) -> EncodedCommand {
    let uuid = family.service_uuid().map(str::to_string);
    let name = family.display_name().to_string();
    let maturity = family.maturity();
    match family {
        ProtocolFamily::SonyMdrV2 | ProtocolFamily::SonyMdrV1 => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Rfcomm,
            service_uuid: uuid,
            payload: sony_mdr::encode_battery_query(dual_bud, seq),
            description: if dual_bud {
                "MDR GetBatteryInfo (L/R/Case)".to_string()
            } else {
                "MDR GetBatteryInfo (Headset)".to_string()
            },
            supported: true,
            maturity,
        },
        ProtocolFamily::SamsungSppBuds => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Rfcomm,
            service_uuid: uuid,
            payload: samsung_buds::encode_extended_status_query(),
            description: "Buds GET_EXTENDED_STATUS (L/R/Case)".to_string(),
            supported: true,
            maturity,
        },
        ProtocolFamily::HarmanJblGatt => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Gatt,
            service_uuid: uuid,
            payload: harman_jbl::encode_battery_query(),
            description: "Harman Battery / Smart Case Telemetry Query".to_string(),
            supported: true,
            maturity,
        },
        ProtocolFamily::QualcommGaiaV3 => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Gatt,
            service_uuid: uuid,
            payload: qualcomm_gaia::encode_battery_query(qualcomm_gaia::VENDOR_QUALCOMM),
            description: "GAIA v3 CORE_GET_BATTERY".to_string(),
            supported: true,
            maturity,
        },
        ProtocolFamily::SennheiserGaia => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Gatt,
            service_uuid: uuid,
            payload: qualcomm_gaia::encode_battery_query(qualcomm_gaia::VENDOR_SENNHEISER),
            description: "Sennheiser GAIA v3 CORE_GET_BATTERY".to_string(),
            supported: true,
            maturity,
        },
        ProtocolFamily::BoseBmap => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Rfcomm,
            service_uuid: uuid,
            payload: tier2::bose_bmap::encode_battery_query(),
            description: "Bose BMAP Get Battery Level".to_string(),
            supported: true,
            maturity,
        },
        ProtocolFamily::SoundcoreA39xx => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Rfcomm,
            service_uuid: uuid,
            payload: tier2::soundcore::encode_battery_query(),
            description: "Soundcore A39xx State & Battery Query".to_string(),
            supported: true,
            maturity,
        },
        ProtocolFamily::NothingRfcomm => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Rfcomm,
            service_uuid: uuid,
            payload: tier2::nothing_rfcomm::encode_battery_query(seq),
            description: "[EXPERIMENTAL] Nothing RFCOMM Battery Query".to_string(),
            supported: true,
            maturity,
        },
        ProtocolFamily::OplusHeyMelody => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Gatt,
            service_uuid: uuid,
            payload: tier2::experimental::encode_oplus_battery_query(),
            description: "[EXPERIMENTAL] Oplus Battery Query".to_string(),
            supported: true,
            maturity,
        },
        ProtocolFamily::HuaweiHiLink => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Rfcomm,
            service_uuid: uuid,
            payload: tier2::experimental::encode_huawei_battery_query(),
            description: "[EXPERIMENTAL] Huawei HiLink Battery Query".to_string(),
            supported: true,
            maturity,
        },
        ProtocolFamily::XiaomiMma => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Gatt,
            service_uuid: uuid,
            payload: tier2::experimental::encode_xiaomi_battery_query(),
            description: "[EXPERIMENTAL] Xiaomi MMA Battery Query".to_string(),
            supported: true,
            maturity,
        },
        ProtocolFamily::UsbHidGaming => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::UsbHid,
            service_uuid: None,
            payload: usb_hid::encode_usb_hid_battery_query(usb_hid::UsbHidVendor::SteelSeries),
            description: "USB-C HID Gaming Dongle Battery Query".to_string(),
            supported: true,
            maturity,
        },
        ProtocolFamily::StandardBleHfp => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::Gatt,
            service_uuid: uuid,
            payload: Vec::new(),
            description: "Standard BLE Battery Service Read (0x180F / 0x2A19)".to_string(),
            supported: true,
            maturity,
        },
        ProtocolFamily::PassiveWired => EncodedCommand {
            protocol_name: name,
            transport: TransportKind::SystemAudioFx,
            service_uuid: None,
            payload: Vec::new(),
            description: "Passive wired device (no battery telemetry)".to_string(),
            supported: false,
            maturity,
        },
    }
}

/// Canonical RX wire-frame decoder across all protocol families. Zero panics guaranteed.
pub fn decode_rx_frame(family: ProtocolFamily, raw: &[u8]) -> Result<DecodedEvent, ProtocolError> {
    match family {
        ProtocolFamily::SonyMdrV2 | ProtocolFamily::SonyMdrV1 => sony_mdr::decode_event(raw),
        ProtocolFamily::SamsungSppBuds => samsung_buds::decode_event(raw),
        ProtocolFamily::HarmanJblGatt => harman_jbl::decode_event(raw),
        ProtocolFamily::QualcommGaiaV3 | ProtocolFamily::SennheiserGaia => {
            qualcomm_gaia::decode_event(raw)
        }
        ProtocolFamily::BoseBmap => tier2::bose_bmap::decode_event(raw),
        ProtocolFamily::SoundcoreA39xx => tier2::soundcore::decode_event(raw),
        ProtocolFamily::NothingRfcomm => tier2::nothing_rfcomm::decode_event(raw),
        ProtocolFamily::UsbHidGaming => {
            usb_hid::decode_usb_hid_report(usb_hid::UsbHidVendor::SteelSeries, raw)
        }
        ProtocolFamily::StandardBleHfp => usb_hid::decode_ble_battery_characteristic(raw),
        ProtocolFamily::OplusHeyMelody
        | ProtocolFamily::HuaweiHiLink
        | ProtocolFamily::XiaomiMma => Ok(DecodedEvent::UnknownFrame {
            summary: format!("Experimental {:?} RX ({} bytes)", family, raw.len()),
        }),
        ProtocolFamily::PassiveWired => Err(ProtocolError::UnsupportedProtocol),
    }
}

/// Backwards-compatible helper exports
pub use samsung_buds::crc16_ccitt;

pub fn encode_sony_mdr_anc(mode: AncMode, seq: u8) -> Vec<u8> {
    sony_mdr::encode_anc(mode, sony_mdr::MdrVersion::V2, 20, seq)
}

pub fn encode_samsung_buds_anc(mode: AncMode) -> Vec<u8> {
    samsung_buds::encode_anc(mode)
}

pub fn encode_harman_jbl_anc(mode: AncMode) -> [u8; 4] {
    let v = harman_jbl::encode_anc(mode);
    [v[0], v[1], v[2], v[3]]
}

pub fn encode_qualcomm_gaia_v3_anc(mode: AncMode) -> [u8; 9] {
    let v = qualcomm_gaia::encode_anc(mode, qualcomm_gaia::VENDOR_QUALCOMM);
    [v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7], v[8]]
}
