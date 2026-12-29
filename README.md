# AnyWatch

**Connect and use your Android phone with Apple Watch and Apple devices — powered by a `#![forbid(unsafe_code)]`, zero-dependency Rust protocol core.**

No cloud account, no telemetry, and built around stock unrooted Android APIs wherever the OS permits (plus optional raw-HCI transports for Apple Watch's restricted L2CAP CID `0x003A`).

---

## Core Tabs & Capabilities

### 1. Apple Watch Native Connection (`Watch` Tab)
* **BLE `0x004C` Continuity Radar:** Detects nearby Apple Watch setup/advertising beacons (`NearbyAction`, `NearbyInfo`, battery hints).
* **Dual Zero-Root Raw HCI Transports (CID `0x003A`):**
  * **USB-OTG Raw HCI:** Unprivileged Android `UsbManager` transport targeting RTL8761BU (TP-Link UB500) / CSR8510 dongles with Realtek `0xFC20` firmware patch chunking.
  * **Wireless Pocket H4-TCP Bridge:** Cable-free raw HCI over Wi-Fi/Hotspot compatible with `google/bumble` Android Remote HCI & `google/rootcanal`.
  * **Root HAL Probe:** Automatic environment probe for rooted Magisk/KernelSU / custom `HciBackendMux` HALs.
* **Clean-Room Optical Cloud Analyzer:** Android Camera2 capture locking `CONTROL_AE_LOCK`, `CONTROL_AWB_LOCK`, and fast shutter ($\le 1/240\text{s}$) feeding opponent chrominance (`ΔCb`/`ΔCr`) frames into a pure-Rust 11–36 frame demodulator with a live 16×16 SNR heatmap.
* **WatchWitch Wire Dissectors:** Rust encoders/decoders for **Magnet (`0x003A`)**, **NRLP**, **NetworkRelay/ESP**, **Alloy (`61314`/`61315`)**, **Shoes (`62742`)**, and **H4 HCI**, plus local pairing record JSON export.

### 2. Zero-Root AirPods & Beats (`AirPods` Tab — Zero App on Apple Side)
* **Universal BLE `0x004C` Type `0x07` Proximity Pairing (All Android 8–17):** Live L/R/Case battery, charging state, lid status, and in-ear detection with proper `isFlipped` bit swap and in-case XOR masking.
* **Runtime `/apex/com.android.bt` Mainline Probe:** Deterministically checks whether your phone's Bluetooth Mainline APEX includes Google Issue `371713238` (`l2c_fcr_chk_chan_modes`) for unrooted **AAP L2CAP `PSM 0x1001`** ANC / Transparency / Adaptive Audio / Conversation Awareness (Android 16 QPR3+, OxygenOS/ColorOS 16, Android 17).

### 3. Zero-App Apple HID Remote (`HID` Tab — Zero Root, Zero Cable, Zero App on Apple Side)
* Stock Android API 28+ `BluetoothHidDevice` registering a frozen composite HID descriptor (6KRO Keyboard + 5-Button Mouse/Trackpad + Consumer Control `0x0C`).
* Works natively with **iPhone, iPad, Mac, Apple TV, and Apple Watch** for **Clipboard-to-Keystroke push**, **iPhone/Watch Camera Shutter (`Vol+`)**, Media/Siri deck, and Trackpad cursor control.

### 4. Zero-App Local "AirDrop / NameDrop" (`Tap Drop` Tab — Zero Root, Zero Cable, Zero App on Apple Side)
* **NFC Forum Type 4 NDEF Tag (`HostApduService`, AID `D2760000850101`, `category="other"`):** Backed by our Rust ISO-DEP APDU state machine so tapping an iPhone XS+ to the back of your Android phone pops Safari directly to your local session.
* **Embedded Local Wi-Fi / Hotspot HTTP Server:** Ephemeral 64-bit session token serving a mobile Safari drop page for bidirectional Android ↔ iPhone file transfer, live clipboard sync, and NameDrop vCard sharing.

### 5. AirTag 1/2 + IETF DULT + Auracast Radar & Packet Console (`Radar` Tab)
* Unified zero-root BLE decoder covering **Apple Find My (`0x004C/0x12`)**, **IETF DULT (`0xFCB2`)** (catching AirTag 2), **Google Find Hub (`0xFEAA`)**, **Samsung SmartTag (`0xFD5A`)**, **Tile**, **Apple Continuity**, and **LE Audio Auracast (`0x1856`)**.
* Correlates tracker persistence with Android's `Sensor.TYPE_SIGNIFICANT_MOTION` + Kalman-smoothed Hot/Cold RSSI + active non-owner GATT ringing (`0xAF` AirTag / `0x0300` DULT) gated on separated (`SEP`) state.
* Live TX/RX packet console with **Wireshark `.pcapng` export**.

---

## Repository Layout

```text
crates/
  anywatch-core/   # #![forbid(unsafe_code)] Rust protocol core (0 external deps)
  anywatch-jni/    # Zero-dependency JNI C-ABI bridge -> libanywatch_jni.so
app/
  src/main/java/com/anywatch/app/
    watch/         # BLE 0x004C, USB-OTG HCI, H4-TCP, Camera2 Optical Cloud, HAL probe
    apple/         # AirPods BLE+AAP, Apple HID Remote, Local Drop + NFC HCE, Tracker/Auracast Radar
    nativebridge/  # AnyWatchNativeBridge JNI bindings
    capture/       # PacketLogEntry & Wireshark PcapNgExporter
    service/       # AnyWatchService connectedDevice foreground service
    ui/            # Jetpack Compose Material 3 screens & MainViewModel
tools/
  build_rust_android.sh  # Cross-compiles arm64-v8a & armeabi-v7a .so libs
```

## Build & Test Locally

```bash
# 1. Run pure-Rust unit & 100k-frame fuzz tests
cd crates && cargo test --workspace --release && cargo build --workspace --release && cd ..

# 2. Cross-compile Android NDK .so libraries (arm64-v8a & armeabi-v7a)
./tools/build_rust_android.sh

# 3. Run JVM + live Rust JNI unit tests & assemble APKs
gradle testDebugUnitTest assembleDebug assembleRelease --no-daemon
```
