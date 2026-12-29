//! Bluetooth Core Vol. 4 Part B H4 / USB HCI Framing, L2CAP-over-ACL (`CID 0x003A` & ERTM),
//! and Realtek `RTL8761BU` (`0xFC20`) Firmware Patch Chunker.
//!
//! Zero external dependencies, `#![forbid(unsafe_code)]`, zero proprietary firmware blobs.
//! Designed to sit directly behind:
//!  - Android `UsbManager` USB-OTG HCI (`AndroidUsbHciPacketIo` pattern)
//!  - Wireless Pocket HCI Bridge (H4-over-TCP to Raspberry Pi / `google/bumble` / `google/rootcanal`)

use crate::ProtocolError;

/// Standard UART H4 packet indicator bytes.
pub const H4_CMD: u8 = 0x01;
pub const H4_ACL: u8 = 0x02;
pub const H4_SCO: u8 = 0x03;
pub const H4_EVT: u8 = 0x04;
pub const H4_ISO: u8 = 0x05;

/// Common Bluetooth SIG & Realtek HCI Command Opcodes.
pub const HCI_OP_RESET: u16 = 0x0C03;
pub const HCI_OP_READ_LOCAL_VERSION: u16 = 0x1001;
pub const HCI_OP_READ_BD_ADDR: u16 = 0x1009;
pub const HCI_OP_LE_SET_SCAN_PARAMS: u16 = 0x200B;
pub const HCI_OP_LE_SET_SCAN_ENABLE: u16 = 0x200C;
pub const HCI_OP_RTL_DOWNLOAD_PATCH: u16 = 0xFC20;
pub const HCI_OP_RTL_READ_ROM_VERSION: u16 = 0xFC6D;

pub const RTL_PATCH_CHUNK_MAX: usize = 252;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum DecodedH4Packet {
    CommandComplete {
        num_hci_packets: u8,
        opcode: u16,
        status: u8,
        return_params: Vec<u8>,
    },
    CommandStatus {
        status: u8,
        num_hci_packets: u8,
        opcode: u16,
    },
    LeAdvertisingReport {
        subevent: u8,
        payload_len: usize,
    },
    AclL2cap {
        conn_handle: u16,
        pb_flag: u8,
        bc_flag: u8,
        l2cap_cid: u16,
        l2cap_payload: Vec<u8>,
    },
    OtherEvent {
        event_code: u8,
        params: Vec<u8>,
    },
}

/// Build a raw HCI Command payload (without the H4 `0x01` prefix, ready for USB Control EP0).
pub fn encode_hci_command(opcode: u16, params: &[u8]) -> Vec<u8> {
    let plen = params.len().min(255) as u8;
    let mut out = Vec::with_capacity(3 + plen as usize);
    out.extend_from_slice(&opcode.to_le_bytes());
    out.push(plen);
    out.extend_from_slice(&params[..plen as usize]);
    out
}

/// Build a full H4-framed HCI Command (`[0x01, op_lo, op_hi, len, params...]`, ready for H4-over-TCP).
pub fn encode_h4_command(opcode: u16, params: &[u8]) -> Vec<u8> {
    let cmd = encode_hci_command(opcode, params);
    let mut out = Vec::with_capacity(1 + cmd.len());
    out.push(H4_CMD);
    out.extend_from_slice(&cmd);
    out
}

pub fn encode_hci_reset_h4() -> Vec<u8> {
    encode_h4_command(HCI_OP_RESET, &[])
}

pub fn encode_read_local_version_h4() -> Vec<u8> {
    encode_h4_command(HCI_OP_READ_LOCAL_VERSION, &[])
}

pub fn encode_read_bd_addr_h4() -> Vec<u8> {
    encode_h4_command(HCI_OP_READ_BD_ADDR, &[])
}

/// Build a Realtek `RTL8761B` / `RTL8761BU` vendor HCI `0xFC20` firmware download chunk
/// (max 252 data bytes per chunk; final chunk sets bit `0x80` on index byte).
pub fn encode_rtl8761_patch_chunk(chunk_index: u8, is_last: bool, chunk_data: &[u8]) -> Vec<u8> {
    let n = chunk_data.len().min(RTL_PATCH_CHUNK_MAX);
    let idx_byte = if is_last {
        (chunk_index & 0x7F) | 0x80
    } else {
        chunk_index & 0x7F
    };
    let mut params = Vec::with_capacity(1 + n);
    params.push(idx_byte);
    params.extend_from_slice(&chunk_data[..n]);
    encode_hci_command(HCI_OP_RTL_DOWNLOAD_PATCH, &params)
}

/// Wrap an L2CAP payload (such as Apple Watch `Magnet` on fixed `CID = 0x003A` or dynamic ERTM)
/// inside an H4 HCI ACL Data packet:
/// `[0x02, handle_lo, handle_flags_hi, acl_len_lo, acl_len_hi, l2cap_len_lo, l2cap_len_hi, cid_lo, cid_hi, payload...]`
pub fn encode_l2cap_over_h4_acl(conn_handle: u16, l2cap_cid: u16, payload: &[u8]) -> Vec<u8> {
    let l2cap_len = payload.len().min(65_500) as u16;
    let acl_len = l2cap_len.saturating_add(4);
    // PB=0b00 (First Non-Automatically-Flushable / Start), BC=0b00 (Point-to-Point)
    let handle_flags = conn_handle & 0x0FFF;

    let mut out = Vec::with_capacity(9 + l2cap_len as usize);
    out.push(H4_ACL);
    out.extend_from_slice(&handle_flags.to_le_bytes());
    out.extend_from_slice(&acl_len.to_le_bytes());
    out.extend_from_slice(&l2cap_len.to_le_bytes());
    out.extend_from_slice(&l2cap_cid.to_le_bytes());
    out.extend_from_slice(&payload[..l2cap_len as usize]);
    out
}

/// Decode an incoming H4 packet (`0x04` Event or `0x02` ACL Data carrying L2CAP).
pub fn decode_h4_packet(raw: &[u8]) -> Result<DecodedH4Packet, ProtocolError> {
    if raw.len() < 3 {
        return Err(ProtocolError::FrameTooShort {
            expected_min: 3,
            actual: raw.len(),
        });
    }
    match raw[0] {
        H4_EVT => {
            let evt_code = raw[1];
            let param_len = raw[2] as usize;
            if raw.len() < 3 + param_len {
                return Err(ProtocolError::LengthMismatch {
                    declared: param_len,
                    actual: raw.len() - 3,
                });
            }
            let params = &raw[3..3 + param_len];
            match evt_code {
                // Command Complete Event (0x0E)
                0x0E if params.len() >= 4 => {
                    let num_pkts = params[0];
                    let opcode = u16::from_le_bytes([params[1], params[2]]);
                    let status = params[3];
                    Ok(DecodedH4Packet::CommandComplete {
                        num_hci_packets: num_pkts,
                        opcode,
                        status,
                        return_params: params[4..].to_vec(),
                    })
                }
                // Command Status Event (0x0F)
                0x0F if params.len() >= 4 => Ok(DecodedH4Packet::CommandStatus {
                    status: params[0],
                    num_hci_packets: params[1],
                    opcode: u16::from_le_bytes([params[2], params[3]]),
                }),
                // LE Meta Event (0x3E)
                0x3E if !params.is_empty() => Ok(DecodedH4Packet::LeAdvertisingReport {
                    subevent: params[0],
                    payload_len: params.len() - 1,
                }),
                _ => Ok(DecodedH4Packet::OtherEvent {
                    event_code: evt_code,
                    params: params.to_vec(),
                }),
            }
        }
        H4_ACL => {
            if raw.len() < 9 {
                return Err(ProtocolError::FrameTooShort {
                    expected_min: 9,
                    actual: raw.len(),
                });
            }
            let handle_word = u16::from_le_bytes([raw[1], raw[2]]);
            let conn_handle = handle_word & 0x0FFF;
            let pb_flag = ((handle_word >> 12) & 0x03) as u8;
            let bc_flag = ((handle_word >> 14) & 0x03) as u8;
            let acl_len = u16::from_le_bytes([raw[3], raw[4]]) as usize;
            if raw.len() < 5 + acl_len || acl_len < 4 {
                return Err(ProtocolError::LengthMismatch {
                    declared: acl_len,
                    actual: raw.len().saturating_sub(5),
                });
            }
            let l2cap_len = u16::from_le_bytes([raw[5], raw[6]]) as usize;
            let l2cap_cid = u16::from_le_bytes([raw[7], raw[8]]);
            let avail = acl_len - 4;
            let payload_end = 9 + l2cap_len.min(avail);
            Ok(DecodedH4Packet::AclL2cap {
                conn_handle,
                pb_flag,
                bc_flag,
                l2cap_cid,
                l2cap_payload: raw[9..payload_end].to_vec(),
            })
        }
        _ => Err(ProtocolError::InvalidSyncBytes),
    }
}

/// Format a 6-byte little-endian HCI BD_ADDR return parameter into `AA:BB:CC:DD:EE:FF`.
pub fn format_bd_addr_le(bytes: &[u8]) -> Option<String> {
    if bytes.len() < 6 {
        return None;
    }
    Some(format!(
        "{:02X}:{:02X}:{:02X}:{:02X}:{:02X}:{:02X}",
        bytes[5], bytes[4], bytes[3], bytes[2], bytes[1], bytes[0]
    ))
}
