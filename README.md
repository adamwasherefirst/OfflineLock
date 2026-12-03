# Offline Phone Lock

Lock your Android phone remotely and **100% offline** from your Windows PC using a global hotkey (`Ctrl + Alt + L`) or system tray menu.

Built for speed, privacy, and zero internet dependency, Offline Phone Lock connects seamlessly across three local transport layers:
1. **Local Wi-Fi** (via UDP subnet discovery + authenticated TCP socket)
2. **Phone Mobile Hotspot** (via Windows Default Gateway UDP probing—even with mobile data disabled)
3. **Bluetooth RFCOMM** (offline fallback targeting actively connected Bluetooth devices)

---

## Features

- **100% Offline Operation:** Works without internet access, cloud servers, accounts, or push services.
- **Triple-Transport Fallback:** Automatically tries **Wi-Fi**, then **Mobile Hotspot**, and falls back to **Bluetooth RFCOMM** if Wi-Fi is unavailable.
- **Cryptographic Challenge–Response Security:** Authenticates every lock request using a random per-session nonce and **HMAC-SHA256** verification backed by a locally generated 256-bit shared secret.
- **Instant QR Code Pairing:** Pair your Windows PC with your Android device in seconds via webcam scan or QR screenshot import.
- **Smart Auto-Discovery & Caching:** Automatically discovers your phone's local IP/port and caches its actively connected Bluetooth MAC address (`DEVPKEY_Aep_IsConnected`) and RFCOMM channel for fast subsequent locks.
- **Complete Android Lifecycle Controls:**
  - Persistent foreground notification with a one-tap **Stop Listener** action button.
  - Separate **Stop Listener Only (Keep Admin)** and **Stop Listener & Deactivate Admin** buttons.
  - One-tap **Regenerate Secret Key** option to revoke previous pairings.

---

## How It Works

```text
┌─────────────────────────────┐         1. Wi-Fi / Hotspot (UDP 45678 + TCP)         ┌─────────────────────────────┐
│        Windows PC           │ ───────────────────────────────────────────────────► │       Android Phone         │
│       (tray_lock.py)        │                                                      │     (LockListenerService)   │
│                             │         2. Bluetooth RFCOMM (Ch 1–30)                │                             │
│  • Global Hotkey Ctrl+Alt+L │ ───────────────────────────────────────────────────► │  • DevicePolicyManager      │
│  • System Tray App          │ ◄────────── CHALLENGE:<nonce> ────────────────────── │    .lockNow()               │
│  • HMAC-SHA256 Signer       │ ─────────── LOCK:<hmac_sha256> ────────────────────► │  • Foreground Listener      │
└─────────────────────────────┘ ◄────────── LOCKED ───────────────────────────────── └─────────────────────────────┘
```

---

## Project Structure

```text
OfflinePhoneLock/
├── app/
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── res/xml/device_admin_policies.xml
│       └── java/com/example/offlinelock/
│           ├── MainActivity.kt             # QR pairing UI, permissions & admin/service controls
│           ├── LockListenerService.kt      # Foreground service for Wi-Fi, Hotspot & Bluetooth
│           ├── LockDeviceAdminReceiver.kt  # Android Device Admin receiver
│           └── SecretManager.kt            # 256-bit secret generation & QR bitmap generator
├── tray_lock.py                            # Windows system tray client & global hotkey listener
└── README.md
```

---

## Prerequisites

### Android
- **Android 8.0 (API 26)** or higher
- **Android Studio** (to compile and install the app)
- Required permissions granted on first launch:
  - **Device Administrator** (required by Android OS to lock the screen programmatically)
  - **Nearby Devices / Bluetooth Connect** (Android 12+)
  - **Notifications** (Android 13+, for the foreground service status notification)

### Windows
- **Windows 10 / 11**
- **Python 3.10+** (with native `socket.AF_BLUETOOTH` support)
- Python packages:
  ```bash
  pip install pystray pillow keyboard opencv-python pyinstaller
  ```

---

## Installation & Setup

### 1. Android Setup
1. Open the project in **Android Studio** and install the app onto your Android phone.
2. Launch **OfflineLock** and allow the **Bluetooth** and **Notification** permissions.
3. Tap **Activate Admin & Start Listener** and approve the Android **Device Administrator** prompt.
4. Confirm the status displays **`Status: Admin Active & Listener Running`** and the persistent **"Offline Lock Active"** notification appears in your status bar.

### 2. Windows Setup
1. Install the required Python dependencies:
   ```bash
   pip install pystray pillow keyboard opencv-python
   ```
2. Pair your Android phone with your Windows PC via **Windows Settings > Bluetooth & devices** (required if you want Bluetooth fallback).
3. Start the Windows tray client:
   ```bash
   python tray_lock.py
   ```
4. On initial launch, scan the QR code displayed on your Android app using your PC's webcam (or press `Q` to select a screenshot of the QR code).

### 3. Build a Standalone Windows Executable (Optional)
Compile `tray_lock.py` into a single background `.exe` with no terminal window:
```bash
pyinstaller --noconsole --onefile --name "PhoneRemoteLock" tray_lock.py
```
The executable is created at `dist/PhoneRemoteLock.exe`. To launch it automatically at login, press `Win + R`, type `shell:startup`, and place a shortcut to `PhoneRemoteLock.exe` inside that folder.

---

## Usage

| Action | How to Trigger |
| :--- | :--- |
| **Lock Phone Immediately** | Press **`Ctrl + Alt + L`** anywhere on Windows, or click **Lock Phone Now** in the system tray menu |
| **Re-Pair Phone** | Right-click the tray icon → **Pair Phone (Scan QR)** |
| **Clear Cached Bluetooth Target** | Right-click the tray icon → **Reset Bluetooth Cache** |
| **Pause Listener on Phone** | Tap **Stop Listener** on the Android notification, or tap **Stop Listener Only** in the app |
| **Uninstall Android App** | Tap **Stop Listener & Deactivate Admin** in the Android app first, then uninstall normally |

---

## Configuration File

The Windows client stores its pairing secret and cached Bluetooth parameters locally at:
```text
%APPDATA%\OfflinePhoneLock\config.json
```

Example `config.json`:
```json
{
  "secret": "your-generated-256-bit-hex-secret",
  "uuid": "8ce255c0-200a-11e0-ac64-0800200c9a66",
  "bt_mac": "AA:BB:CC:DD:EE:FF",
  "bt_channel": 4
}
```

---

## Troubleshooting

- **Wi-Fi / Hotspot lock fails:** Confirm both devices are connected to the same Wi-Fi network (with AP/Client Isolation disabled on the router) or that your PC is connected to your phone's Mobile Hotspot.
- **Bluetooth lock reports no connected devices:** The Windows client intentionally scans only actively connected Bluetooth devices (`DEVPKEY_Aep_IsConnected = True`). Open **Windows Quick Settings (`Win + A`) > Bluetooth** and click your phone to connect the Bluetooth link, or enable Wi-Fi/Hotspot.
- **Unable to uninstall the Android app:** Android blocks uninstalling active Device Admin apps. Open **OfflineLock** and tap **Stop Listener & Deactivate Admin** before uninstalling.
