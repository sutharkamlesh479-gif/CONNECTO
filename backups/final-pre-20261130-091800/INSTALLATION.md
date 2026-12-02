# CONNECTO V3 Installation & Setup Guide

## 1. Windows 11 / Windows 10 Server Setup

### Prerequisites
- Windows 10 or Windows 11
- Python **3.11 or newer** installed with **"Add Python to PATH"** checked ([python.org](https://www.python.org/downloads/))

### One-Click Launcher (`CONNECTO START.bat`)
1. Extract `CONNECTO-Windows.zip` or open the `windows/` folder.
2. Double-click **`CONNECTO START.bat`**:
   - **Smart Import-First Startup**: Checks whether `fastapi`, `uvicorn`, `websockets`, `psutil`, `cryptography`, `qrcode`, `PIL`, and `httpx` are already importable in `.venv` (or system Python). If all dependencies are available, it starts immediately without recreating `.venv` or running `pip install`.
   - **First Launch (when dependencies are missing)**: Creates `.venv`, installs dependencies from `requirements.txt`, initializes `config/`, `logs/`, and `workspace/` (`Downloads`, `APKs`, `Photos`, `Videos`, `Documents`), and optionally adds Desktop shortcuts.
   - **Duplicate Instance Guard**: Checks whether CONNECTO is already running or port `8765` is busy before starting.
   - **GUI + Server Mode**: Launches `connecto_gui.py` (Tkinter window with QR pairing code, VIP & pairing approval prompts, connected devices list, and live logs) alongside `connecto.py` (`--no-gui` supported for headless console mode).
3. Use **`CONNECTO STATUS.bat`** anytime to inspect PID, PC name, local IP, relay status, and connected devices.
4. Use **`CONNECTO STOP.bat`** to shut down the server cleanly via loopback control.

### Optional: Console Commands & Security Passphrase
In headless console mode (`python connecto.py --no-gui`) or via the Windows GUI:
- `setpass <your_password>` — Sets a salted PBKDF2-HMAC-SHA256 PC security password (min 6 chars) for challenge-response login, remote relay authentication, and optional power re-verification.
- `devices` / `revoke <device_id>` — View or revoke paired Android phones.
- `qr` — Refresh pairing PIN and reprint QR code.

### Windows Firewall Setup (Mobile Hotspot / Local Wi-Fi)
Allow Python through Windows Defender Firewall on Private/Public local networks, or run in elevated PowerShell:
```powershell
New-NetFirewallRule -DisplayName "CONNECTO HTTPS/WSS (TCP 8765)" -Direction Inbound -Protocol TCP -LocalPort 8765 -Action Allow -Profile Any
New-NetFirewallRule -DisplayName "CONNECTO Discovery (UDP 8766)" -Direction Inbound -Protocol UDP -LocalPort 8766 -Action Allow -Profile Any
```
> Note: `connecto.py` enforces a private-network guard that blocks direct connections from public WAN IP addresses. For access from outside your Wi-Fi, use the optional outbound Cloud Relay (`REMOTE_RELAY_SETUP.md`).

---

## 2. Android App Installation

1. Transfer `CONNECTO.apk` to your Android 8.0+ (API 26+) smartphone and install it (enable **Install unknown apps** if prompted).
2. Or build from source in Android Studio / Gradle:
   ```bash
   gradle assembleDebug
   ```
3. On first launch, create your **CONNECTO Master App Password** (stored strictly as a salted PBKDF2-HMAC-SHA256 hash inside Android Keystore AES-256-GCM; optionally enable **Biometric Unlock** on Android 9+ in **Settings**).
4. Grant runtime permissions when prompted (Camera for QR pairing, Notifications for active connection & transfer status, Bluetooth if using Bluetooth Classic discovery).

---

## 3. Connection & VIP Authorization Workflows

### A. Mobile Hotspot / Local Wi-Fi
1. Enable your phone's **Mobile Hotspot** (or connect both devices to the same Wi-Fi).
2. Launch **`CONNECTO START.bat`** on Windows; confirm the GUI/banner shows the server is listening.
3. Unlock CONNECTO on Android -> **Connect** -> **Scan QR** (or **Discover PC** / Manual IP), confirm the TLS fingerprint, and approve on Windows.
4. Both sides confirm: **`CONNECTED — LOCAL`** (`CONNECTO: Connected to <PC> successfully!`).

### B. Requesting VIP Elevated Scopes
1. Open **VIP Request** from the Android navigation drawer or Home tile.
2. Select needed scopes (`file_view`, `file_modify`, `file_delete`, `desktop_view`, `remote_input`, `app_manage`, `power_control`).
3. Confirm with your fresh **CONNECTO App Password** (and optional PC passphrase if configured) and approve the request on Windows.
4. You can revoke any active VIP scope at any time from either Android or Windows.

### C. Remote Access (Different Networks via Relay)
See **`REMOTE_RELAY_SETUP.md`** to host `relay_server.py`, configure Relay settings in Android **Settings** (or `windows/config/settings.json`), and connect via **Connect -> Remote (Relay)** (`CONNECTED — REMOTE`).
