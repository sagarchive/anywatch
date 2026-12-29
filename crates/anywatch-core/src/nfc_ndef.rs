//! Pure-Rust NFC Forum Type 4 Tag (`ISO-DEP` / `ISO 7816-4`) NDEF Emulator (`#![forbid(unsafe_code)]`).
//!
//! Backs Android's unprivileged `HostApduService` (AID `D2760000850101`, `category="other"`)
//! so tapping any stock iPhone XS+ to the Android phone natively pops an iOS NFC banner
//! opening the local Wi-Fi AirDrop / NameDrop web session in Safari — with ZERO app on iPhone!

/// Official NFC Forum Type 4 Tag NDEF Application ID (AID).
pub const NDEF_TAG_TYPE4_AID: [u8; 7] = [0xD2, 0x76, 0x00, 0x00, 0x85, 0x01, 0x01];

pub const FILE_ID_CC: u16 = 0xE103;
pub const FILE_ID_NDEF: u16 = 0xE104;

pub const SW_OK: [u8; 2] = [0x90, 0x00];
pub const SW_FILE_NOT_FOUND: [u8; 2] = [0x6A, 0x82];
pub const SW_WRONG_LENGTH: [u8; 2] = [0x67, 0x00];
pub const SW_INS_NOT_SUPPORTED: [u8; 2] = [0x6D, 0x00];
pub const SW_CONDITIONS_NOT_SATISFIED: [u8; 2] = [0x69, 0x85];

/// Standard 15-byte NFC Forum Type 4 Tag v2.0 Capability Container (read-only NDEF file `E104`).
pub const CAPABILITY_CONTAINER: [u8; 15] = [
    0x00, 0x0F, // CCLEN = 15 bytes
    0x20, // Mapping version 2.0
    0x00, 0xF6, // MLe = 246 bytes max R-APDU data
    0x00, 0xF6, // MLc = 246 bytes max C-APDU data
    0x04, // T = NDEF File Control TLV
    0x06, // L = 6 bytes
    0xE1, 0x04, // NDEF File Identifier = E104
    0x04, 0x00, // Max NDEF File Size = 1024 bytes
    0x00, // Read access = unrestricted
    0xFF, // Write access = denied (read-only tag)
];

/// Encodes a URI into a complete Type 4 Tag NDEF File (`[NLEN_HI, NLEN_LO, NDEF_RECORD...]`).
/// Uses NFC Forum RTD-URI prefix compression (`0x03` = `http://`, `0x04` = `https://`).
pub fn build_ndef_uri_file(uri: &str) -> Vec<u8> {
    let (prefix_code, suffix) = if let Some(rest) = uri.strip_prefix("https://") {
        (0x04u8, rest)
    } else if let Some(rest) = uri.strip_prefix("http://") {
        (0x03u8, rest)
    } else {
        (0x00u8, uri)
    };

    let suffix_bytes = suffix.as_bytes();
    let payload_len = 1 + suffix_bytes.len();

    let mut ndef = Vec::with_capacity(payload_len + 10);
    if payload_len <= 255 {
        // MB=1, ME=1, CF=0, SR=1, IL=0, TNF=0x01 (Well-Known) -> 0xD1
        ndef.push(0xD1);
        ndef.push(0x01); // Type Length = 1 ("U")
        ndef.push(payload_len as u8);
        ndef.push(b'U');
    } else {
        // Non-short record: MB=1, ME=1, TNF=0x01 -> 0xC1
        ndef.push(0xC1);
        ndef.push(0x01);
        ndef.extend_from_slice(&(payload_len as u32).to_be_bytes());
        ndef.push(b'U');
    }
    ndef.push(prefix_code);
    ndef.extend_from_slice(suffix_bytes);

    let nlen = (ndef.len().min(0xFFFF)) as u16;
    let mut file = Vec::with_capacity(2 + ndef.len());
    file.extend_from_slice(&nlen.to_be_bytes());
    file.extend_from_slice(&ndef);
    file
}

/// Processes a single ISO 7816-4 Command APDU against a Type 4 Tag state (`selected_file`:
/// `0` = none, `1` = CC `E103`, `2` = NDEF `E104`).
/// Returns `(next_selected_file, response_apdu_bytes)`.
pub fn process_type4_apdu(
    selected_file: u8,
    ndef_file: &[u8],
    apdu: &[u8],
) -> (u8, Vec<u8>) {
    if apdu.len() < 4 {
        return (selected_file, SW_WRONG_LENGTH.to_vec());
    }
    let cla = apdu[0];
    let ins = apdu[1];
    let p1 = apdu[2];
    let p2 = apdu[3];

    if cla != 0x00 {
        return (selected_file, SW_INS_NOT_SUPPORTED.to_vec());
    }

    match ins {
        // SELECT (0xA4)
        0xA4 => {
            if apdu.len() < 5 {
                return (selected_file, SW_WRONG_LENGTH.to_vec());
            }
            let lc = apdu[4] as usize;
            if apdu.len() < 5 + lc {
                return (selected_file, SW_WRONG_LENGTH.to_vec());
            }
            let data = &apdu[5..5 + lc];
            if p1 == 0x04 && p2 == 0x00 {
                // Select NDEF Application by AID
                if data == NDEF_TAG_TYPE4_AID {
                    (0, SW_OK.to_vec())
                } else {
                    (0, SW_FILE_NOT_FOUND.to_vec())
                }
            } else if p1 == 0x00 && p2 == 0x0C && lc == 2 {
                // Select Elementary File by 2-byte File ID
                let fid = u16::from_be_bytes([data[0], data[1]]);
                match fid {
                    FILE_ID_CC => (1, SW_OK.to_vec()),
                    FILE_ID_NDEF => (2, SW_OK.to_vec()),
                    _ => (selected_file, SW_FILE_NOT_FOUND.to_vec()),
                }
            } else {
                (selected_file, SW_FILE_NOT_FOUND.to_vec())
            }
        }
        // READ BINARY (0xB0)
        0xB0 => {
            let file_bytes: &[u8] = match selected_file {
                1 => &CAPABILITY_CONTAINER,
                2 => ndef_file,
                _ => return (selected_file, SW_CONDITIONS_NOT_SATISFIED.to_vec()),
            };
            let offset = u16::from_be_bytes([p1, p2]) as usize;
            let le = if apdu.len() >= 5 {
                let raw_le = apdu[4] as usize;
                if raw_le == 0 {
                    256
                } else {
                    raw_le
                }
            } else {
                file_bytes.len().saturating_sub(offset)
            };
            if offset > file_bytes.len() {
                return (selected_file, SW_WRONG_LENGTH.to_vec());
            }
            let end = (offset + le).min(file_bytes.len());
            let mut resp = Vec::with_capacity((end - offset) + 2);
            resp.extend_from_slice(&file_bytes[offset..end]);
            resp.extend_from_slice(&SW_OK);
            (selected_file, resp)
        }
        _ => (selected_file, SW_INS_NOT_SUPPORTED.to_vec()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn iphone_type4_ndef_read_sequence() {
        let ndef_file = build_ndef_uri_file("http://192.168.1.42:8765/drop/a1b2c3");
        // 1. Select NDEF AID
        let sel_aid = [0x00, 0xA4, 0x04, 0x00, 0x07, 0xD2, 0x76, 0x00, 0x00, 0x85, 0x01, 0x01, 0x00];
        let (st, resp) = process_type4_apdu(0, &ndef_file, &sel_aid);
        assert_eq!(st, 0);
        assert_eq!(resp, SW_OK);

        // 2. Select CC E103 & Read Binary 15 bytes
        let sel_cc = [0x00, 0xA4, 0x00, 0x0C, 0x02, 0xE1, 0x03];
        let (st, resp) = process_type4_apdu(st, &ndef_file, &sel_cc);
        assert_eq!(st, 1);
        assert_eq!(resp, SW_OK);
        let read_cc = [0x00, 0xB0, 0x00, 0x00, 0x0F];
        let (st, resp) = process_type4_apdu(st, &ndef_file, &read_cc);
        assert_eq!(&resp[..15], &CAPABILITY_CONTAINER);
        assert_eq!(&resp[15..], &SW_OK);

        // 3. Select NDEF E104 & Read NLEN (2 bytes) + full record
        let sel_ndef = [0x00, 0xA4, 0x00, 0x0C, 0x02, 0xE1, 0x04];
        let (st, resp) = process_type4_apdu(st, &ndef_file, &sel_ndef);
        assert_eq!(st, 2);
        assert_eq!(resp, SW_OK);
        let read_len = [0x00, 0xB0, 0x00, 0x00, 0x02];
        let (st, resp) = process_type4_apdu(st, &ndef_file, &read_len);
        let nlen = u16::from_be_bytes([resp[0], resp[1]]) as usize;
        assert_eq!(nlen + 2, ndef_file.len());
        let read_body = [0x00, 0xB0, 0x00, 0x02, nlen as u8];
        let (_, resp) = process_type4_apdu(st, &ndef_file, &read_body);
        assert_eq!(resp[0], 0xD1); // NDEF Well-Known URI
        assert_eq!(resp[4], 0x03); // http:// prefix
        assert!(resp.ends_with(&SW_OK));
    }

    #[test]
    fn nfc_type4_fuzz_zero_panics() {
        let ndef_file = build_ndef_uri_file("http://10.0.0.5:8765/drop/test");
        let mut seed: u64 = 0xD1B5_4A32_D192_ED03;
        let mut buf = [0u8; 32];
        let mut st = 0u8;
        for i in 0..20_000 {
            let len = (i % 32) as usize;
            for b in buf[..len].iter_mut() {
                seed = seed.wrapping_mul(6364136223846793005).wrapping_add(1);
                *b = (seed >> 32) as u8;
            }
            let (next_st, resp) = process_type4_apdu(st, &ndef_file, &buf[..len]);
            assert!(resp.len() >= 2);
            st = next_st;
        }
    }
}
