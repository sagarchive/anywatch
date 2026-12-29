//! Zero-App Apple Device Remote, Clipboard-to-Keystroke Injector & Trackpad (`BluetoothHidDevice`).
//!
//! Works natively with iPhone, iPad, Mac, Apple TV, and Apple Watch (AssistiveTouch/Keyboard)
//! with ZERO app installed on the Apple device, ZERO root, ZERO ADB, and ZERO cables.
//!
//! Composite HID Report Descriptor (frozen for bond-time caching stability on iOS/macOS):
//! - Report ID `1`: Standard 6KRO Boot Keyboard (8 bytes: `[mod, 0x00, k1..k6]`)
//! - Report ID `2`: 5-Button Mouse + Wheel + AC Pan (5 bytes: `[buttons, dx, dy, wheel, hwheel]`)
//! - Report ID `3`: Consumer Control Page `0x0C` (2 bytes LE usage: VolUp=iOS Camera Shutter,
//!                  VolDown, Mute, Play/Pause, Next, Prev, Home, Search/Spotlight, Brightness)

pub const REPORT_ID_KEYBOARD: u8 = 1;
pub const REPORT_ID_MOUSE: u8 = 2;
pub const REPORT_ID_CONSUMER: u8 = 3;

pub const MOD_LEFT_CTRL: u8 = 0x01;
pub const MOD_LEFT_SHIFT: u8 = 0x02;
pub const MOD_LEFT_ALT: u8 = 0x04;
pub const MOD_LEFT_GUI: u8 = 0x08; // Command (⌘) on macOS / iPadOS / iOS

// USB HID Consumer Page (0x0C) 16-bit usages
pub const CONSUMER_PLAY_PAUSE: u16 = 0x00CD;
pub const CONSUMER_NEXT_TRACK: u16 = 0x00B5;
pub const CONSUMER_PREV_TRACK: u16 = 0x00B6;
pub const CONSUMER_MUTE: u16 = 0x00E2;
pub const CONSUMER_VOLUME_UP: u16 = 0x00E9; // Also triggers native iOS/watchOS Camera Shutter!
pub const CONSUMER_VOLUME_DOWN: u16 = 0x00EA;
pub const CONSUMER_BRIGHTNESS_UP: u16 = 0x006F;
pub const CONSUMER_BRIGHTNESS_DOWN: u16 = 0x0070;
pub const CONSUMER_AC_HOME: u16 = 0x0223;
pub const CONSUMER_AC_SEARCH: u16 = 0x0221;
pub const CONSUMER_VOICE_COMMAND: u16 = 0x00CF; // Siri on iOS / macOS

/// Frozen USB HID 1.11 Composite Report Descriptor (Keyboard + Mouse + Consumer Control).
/// Note: iOS/macOS cache HID descriptors at bond time; keep this descriptor stable across releases.
pub const COMPOSITE_HID_DESCRIPTOR: &[u8] = &[
    // --- Report ID 1: Keyboard (8 bytes) ---
    0x05, 0x01, // Usage Page (Generic Desktop)
    0x09, 0x06, // Usage (Keyboard)
    0xA1, 0x01, // Collection (Application)
    0x85, REPORT_ID_KEYBOARD, // Report ID (1)
    0x05, 0x07, //   Usage Page (Keyboard/Keypad)
    0x19, 0xE0, //   Usage Minimum (Left Control)
    0x29, 0xE7, //   Usage Maximum (Right GUI)
    0x15, 0x00, //   Logical Minimum (0)
    0x25, 0x01, //   Logical Maximum (1)
    0x75, 0x01, //   Report Size (1)
    0x95, 0x08, //   Report Count (8)
    0x81, 0x02, //   Input (Data, Variable, Absolute) -> Modifier byte
    0x95, 0x01, //   Report Count (1)
    0x75, 0x08, //   Report Size (8)
    0x81, 0x01, //   Input (Constant) -> Reserved byte
    0x95, 0x06, //   Report Count (6)
    0x75, 0x08, //   Report Size (8)
    0x15, 0x00, //   Logical Minimum (0)
    0x25, 0x65, //   Logical Maximum (101)
    0x05, 0x07, //   Usage Page (Keyboard/Keypad)
    0x19, 0x00, //   Usage Minimum (0)
    0x29, 0x65, //   Usage Maximum (101)
    0x81, 0x00, //   Input (Data, Array) -> 6-key rollover
    0xC0, // End Collection

    // --- Report ID 2: 5-Button Mouse + Wheel + AC Pan (5 bytes) ---
    0x05, 0x01, // Usage Page (Generic Desktop)
    0x09, 0x02, // Usage (Mouse)
    0xA1, 0x01, // Collection (Application)
    0x85, REPORT_ID_MOUSE, // Report ID (2)
    0x09, 0x01, //   Usage (Pointer)
    0xA1, 0x00, //   Collection (Physical)
    0x05, 0x09, //     Usage Page (Button)
    0x19, 0x01, //     Usage Minimum (Button 1)
    0x29, 0x05, //     Usage Maximum (Button 5)
    0x15, 0x00, //     Logical Minimum (0)
    0x25, 0x01, //     Logical Maximum (1)
    0x95, 0x05, //     Report Count (5)
    0x75, 0x01, //     Report Size (1)
    0x81, 0x02, //     Input (Data, Variable, Absolute)
    0x95, 0x01, //     Report Count (1)
    0x75, 0x03, //     Report Size (3)
    0x81, 0x01, //     Input (Constant) -> Padding
    0x05, 0x01, //     Usage Page (Generic Desktop)
    0x09, 0x30, //     Usage (X)
    0x09, 0x31, //     Usage (Y)
    0x09, 0x38, //     Usage (Wheel)
    0x15, 0x81, //     Logical Minimum (-127)
    0x25, 0x7F, //     Logical Maximum (127)
    0x75, 0x08, //     Report Size (8)
    0x95, 0x03, //     Report Count (3)
    0x81, 0x06, //     Input (Data, Variable, Relative)
    0x05, 0x0C, //     Usage Page (Consumer)
    0x0A, 0x38, 0x02, // Usage (AC Pan - Horizontal Scroll)
    0x15, 0x81, //     Logical Minimum (-127)
    0x25, 0x7F, //     Logical Maximum (127)
    0x75, 0x08, //     Report Size (8)
    0x95, 0x01, //     Report Count (1)
    0x81, 0x06, //     Input (Data, Variable, Relative)
    0xC0, //   End Collection
    0xC0, // End Collection

    // --- Report ID 3: Consumer Control (2 bytes LE usage) ---
    0x05, 0x0C, // Usage Page (Consumer)
    0x09, 0x01, // Usage (Consumer Control)
    0xA1, 0x01, // Collection (Application)
    0x85, REPORT_ID_CONSUMER, // Report ID (3)
    0x15, 0x00, //   Logical Minimum (0)
    0x26, 0xFF, 0x03, // Logical Maximum (0x03FF)
    0x19, 0x00, //   Usage Minimum (0)
    0x2A, 0xFF, 0x03, // Usage Maximum (0x03FF)
    0x75, 0x10, //   Report Size (16)
    0x95, 0x01, //   Report Count (1)
    0x81, 0x00, //   Input (Data, Array)
    0xC0, // End Collection
];

/// Maps ASCII characters to `(hid_modifier, hid_usage_id)` on US-QWERTY layout.
pub fn ascii_to_hid_key(ch: char) -> Option<(u8, u8)> {
    match ch {
        'a'..='z' => Some((0x00, 0x04 + (ch as u8 - b'a'))),
        'A'..='Z' => Some((MOD_LEFT_SHIFT, 0x04 + (ch as u8 - b'A'))),
        '1'..='9' => Some((0x00, 0x1E + (ch as u8 - b'1'))),
        '0' => Some((0x00, 0x27)),
        '\n' | '\r' => Some((0x00, 0x28)), // Enter
        '\t' => Some((0x00, 0x2B)),        // Tab
        ' ' => Some((0x00, 0x2C)),         // Space
        '-' => Some((0x00, 0x2D)),
        '=' => Some((0x00, 0x2E)),
        '[' => Some((0x00, 0x2F)),
        ']' => Some((0x00, 0x30)),
        '\\' => Some((0x00, 0x31)),
        ';' => Some((0x00, 0x33)),
        '\'' => Some((0x00, 0x34)),
        '`' => Some((0x00, 0x35)),
        ',' => Some((0x00, 0x36)),
        '.' => Some((0x00, 0x37)),
        '/' => Some((0x00, 0x38)),
        // Shifted symbols
        '!' => Some((MOD_LEFT_SHIFT, 0x1E)),
        '@' => Some((MOD_LEFT_SHIFT, 0x1F)),
        '#' => Some((MOD_LEFT_SHIFT, 0x20)),
        '$' => Some((MOD_LEFT_SHIFT, 0x21)),
        '%' => Some((MOD_LEFT_SHIFT, 0x22)),
        '^' => Some((MOD_LEFT_SHIFT, 0x23)),
        '&' => Some((MOD_LEFT_SHIFT, 0x24)),
        '*' => Some((MOD_LEFT_SHIFT, 0x25)),
        '(' => Some((MOD_LEFT_SHIFT, 0x26)),
        ')' => Some((MOD_LEFT_SHIFT, 0x27)),
        '_' => Some((MOD_LEFT_SHIFT, 0x2D)),
        '+' => Some((MOD_LEFT_SHIFT, 0x2E)),
        '{' => Some((MOD_LEFT_SHIFT, 0x2F)),
        '}' => Some((MOD_LEFT_SHIFT, 0x30)),
        '|' => Some((MOD_LEFT_SHIFT, 0x31)),
        ':' => Some((MOD_LEFT_SHIFT, 0x33)),
        '"' => Some((MOD_LEFT_SHIFT, 0x34)),
        '~' => Some((MOD_LEFT_SHIFT, 0x35)),
        '<' => Some((MOD_LEFT_SHIFT, 0x36)),
        '>' => Some((MOD_LEFT_SHIFT, 0x37)),
        '?' => Some((MOD_LEFT_SHIFT, 0x38)),
        _ => None,
    }
}

/// Encodes a text string into a flat sequence of 8-byte Keyboard HID input reports
/// (explicit press + release pairs per character so iOS/macOS never drop rapid duplicates).
pub fn encode_text_to_hid_reports(text: &str) -> Vec<[u8; 8]> {
    let mut reports = Vec::with_capacity(text.len().min(512) * 2);
    for ch in text.chars().take(512) {
        if let Some((modifier, usage)) = ascii_to_hid_key(ch) {
            reports.push([modifier, 0x00, usage, 0, 0, 0, 0, 0]);
            reports.push([0u8; 8]); // Key release
        }
    }
    reports
}

/// Encodes a named Apple keyboard shortcut (e.g. `CMD_C`, `CMD_V`, `CMD_SPACE`, `CMD_H`, `ESC`, `BACKSPACE`).
pub fn encode_apple_shortcut(name: &str) -> Option<[u8; 8]> {
    match name.trim().to_ascii_uppercase().as_str() {
        "CMD_SPACE" | "SPOTLIGHT" => Some([MOD_LEFT_GUI, 0, 0x2C, 0, 0, 0, 0, 0]),
        "CMD_H" | "HOME" => Some([MOD_LEFT_GUI, 0, 0x0B, 0, 0, 0, 0, 0]),
        "CMD_C" => Some([MOD_LEFT_GUI, 0, 0x06, 0, 0, 0, 0, 0]),
        "CMD_V" => Some([MOD_LEFT_GUI, 0, 0x19, 0, 0, 0, 0, 0]),
        "CMD_Z" => Some([MOD_LEFT_GUI, 0, 0x1D, 0, 0, 0, 0, 0]),
        "CMD_TAB" => Some([MOD_LEFT_GUI, 0, 0x2B, 0, 0, 0, 0, 0]),
        "CMD_Q" => Some([MOD_LEFT_GUI, 0, 0x14, 0, 0, 0, 0, 0]),
        "CMD_L" => Some([MOD_LEFT_GUI, 0, 0x0F, 0, 0, 0, 0, 0]),
        "ESC" => Some([0, 0, 0x29, 0, 0, 0, 0, 0]),
        "ENTER" => Some([0, 0, 0x28, 0, 0, 0, 0, 0]),
        "BACKSPACE" => Some([0, 0, 0x2A, 0, 0, 0, 0, 0]),
        "LEFT" => Some([0, 0, 0x50, 0, 0, 0, 0, 0]),
        "RIGHT" => Some([0, 0, 0x4F, 0, 0, 0, 0, 0]),
        "UP" => Some([0, 0, 0x52, 0, 0, 0, 0, 0]),
        "DOWN" => Some([0, 0, 0x51, 0, 0, 0, 0, 0]),
        _ => None,
    }
}

/// Encodes a 2-byte Consumer Control report (`Report ID 3`).
pub fn encode_consumer_usage(usage_name: &str) -> Option<[u8; 2]> {
    let code = match usage_name.trim().to_ascii_uppercase().as_str() {
        "SHUTTER" | "VOL_UP" | "VOLUME_UP" => CONSUMER_VOLUME_UP,
        "VOL_DOWN" | "VOLUME_DOWN" => CONSUMER_VOLUME_DOWN,
        "MUTE" => CONSUMER_MUTE,
        "PLAY_PAUSE" | "PLAY" => CONSUMER_PLAY_PAUSE,
        "NEXT" => CONSUMER_NEXT_TRACK,
        "PREV" => CONSUMER_PREV_TRACK,
        "BRIGHT_UP" => CONSUMER_BRIGHTNESS_UP,
        "BRIGHT_DOWN" => CONSUMER_BRIGHTNESS_DOWN,
        "HOME" => CONSUMER_AC_HOME,
        "SEARCH" => CONSUMER_AC_SEARCH,
        "SIRI" | "VOICE" => CONSUMER_VOICE_COMMAND,
        "RELEASE" => 0x0000,
        _ => return None,
    };
    Some(code.to_le_bytes())
}

/// Encodes a 5-byte relative Mouse / Trackpad report (`Report ID 2`).
pub fn encode_mouse_report(buttons: u8, dx: i8, dy: i8, wheel: i8, hwheel: i8) -> [u8; 5] {
    [
        buttons & 0x1F,
        dx.clamp(-127, 127) as u8,
        dy.clamp(-127, 127) as u8,
        wheel.clamp(-127, 127) as u8,
        hwheel.clamp(-127, 127) as u8,
    ]
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hid_descriptor_and_text_encoding() {
        assert!(COMPOSITE_HID_DESCRIPTOR.len() > 100);
        let reports = encode_text_to_hid_reports("Hi! 42\n");
        assert_eq!(reports.len(), 14); // 7 chars * (press + release)
        assert_eq!(reports[0], [MOD_LEFT_SHIFT, 0, 0x0B, 0, 0, 0, 0, 0]); // 'H'
        assert_eq!(reports[1], [0u8; 8]); // release
        assert_eq!(reports[2], [0, 0, 0x0C, 0, 0, 0, 0, 0]); // 'i'
        assert_eq!(encode_consumer_usage("SHUTTER"), Some([0xE9, 0x00]));
        assert_eq!(encode_mouse_report(0x01, 10, -5, 0, 0), [0x01, 10, 251, 0, 0]);
    }
}
