# OpenAudioHub — Universal Cross-Brand Headphone Companion (Android + Rust)

Offline-first, open-source Android + Rust companion app that replaces 65+ vendor-locked headphone companion apps on **stock, unrooted Android (API 26–35+)** with zero accounts and zero telemetry.

## Architecture & Highlights
- **Master Database v2 (`app/src/main/assets/headphones_db.json`)**: 65 brands, 501 verified models, 1,224 expanded searchable aliases (e.g., `DT 770 / 880 / 990 PRO` -> individual searchable aliases), strict 0-false-positive capability flags, and offline AutoEQ 10-band parametric EQ presets (`app/src/main/assets/autoeq_profiles.json`).
- **Pre-Indexed Multi-Transport Discovery (`HeadphoneMatcher.kt`, `UsbAudioHidManager.kt`)**: `< 0.5 ms/lookup` digit-aware fuzzy matcher (`LE_` prefixes, MAC suffixes, `QC`↔`QuietComfort`, `MOMENTUM 4` vs `MOMENTUM 5`), USB-C 2.4 GHz gaming dongle HID detection (claims `USB_CLASS_HID` only, leaving UAC audio intact), and persistent MAC/VID:PID → Model ID pinning (`DevicePreferencesStore.kt`).
- **Zero-Panic Rust Protocol Core + JNI Bridge (`crates/audio-driver-core`, `crates/audio-driver-jni`)**:
  - `#![forbid(unsafe_code)]`, zero external runtime dependencies, 150,000-frame fuzz-tested with 0 panics.
  - **Tier 1 (Full RX/TX)**: Sony MDR v1/v2 (with `0x3D` byte-stuffing & `seqNo` 0/1 `DATA_ACK`), Samsung Galaxy Buds SPP (CRC16-CCITT + `0`/`255` battery masking), Harman/JBL/AKG GATT + Smart Case, Qualcomm GAIA v3 (custom OEM Vendor ID + `CORE_GET_SUPPORTED_FEATURES`).
  - **Tier 2**: Bose BMAP, Soundcore A39xx, Nothing RFCOMM, plus explicitly gated `EXPERIMENTAL` Oplus/HeyMelody, Huawei HiLink, and Xiaomi MMA.
  - **Tier 3**: USB-C gaming dongle HID (SteelSeries, Logitech LIGHTSPEED, HyperX, Razer, Audeze) & Standard BLE Battery (`0x180F`/`0x2A19`).
- **Live Transport, Foreground Service & Quick Settings Tile**: Secure→insecure RFCOMM fallback with coroutine timeouts, exponential backoff reconnect, sequential `Channel`-backed BLE GATT queue with `requestMtu(517)` + CCCD (`0x2902`), `OpenAudioHubService` (`connectedDevice`), and `AncQuickSettingsTile`.
- **10-Band Parametric EQ & DSP (`AudioDspEngine.kt`)**: Android API 28+ `DynamicsProcessing` (10-band Pre-EQ + `-1.0 dB` brickwall Limiter + automatic headroom compensation + Session 0 vs App-Attached toggle + API 26–27 fallback).
- **Material 3 Companion UI & Packet Lab**: L/R/Case battery rings, live Parametric EQ curve, multi-facet Database Explorer + Side-by-Side Comparison, Raw Hex Frame Injector, GATT Service/Characteristic Walker, and Wireshark-compatible `.pcapng` export.

## Build & Verify Locally
```bash
# 1. Audit database schema v2 & AutoEQ assets
python3 tools/parse_db.py --audit

# 2. Run Rust 150,000-frame fuzz & unit tests + build host JNI .so
(cd crates && cargo test --workspace --release && cargo build --workspace --release)

# 3. Cross-compile Android arm64-v8a & armeabi-v7a .so libs (requires Android NDK)
./tools/build_rust_android.sh

# 4. Run Kotlin unit tests, 2000-lookup matcher benchmark & live Rust JNI tests
./gradlew testDebugUnitTest

# 5. Build Debug & Release APKs (arm64-v8a, armeabi-v7a, universal)
./gradlew assembleDebug assembleRelease
```
