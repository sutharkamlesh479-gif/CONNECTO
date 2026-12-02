# CONNECTO FINAL (V4) — Installation & Setup Guide

## 1. Windows 10 / 11 Setup

### Prerequisites
- Windows 10 or Windows 11
- Python **3.11 or newer** with **"Add Python to PATH"** checked

### One-Click Launcher (`CONNECTO START.bat`)
1. Open the `windows/` directory and double-click **`CONNECTO START.bat`**.
2. On first run, it creates `.venv`, installs dependencies from `windows/requirements.txt`, initializes `config/`, `logs/`, and `workspace/` (`Downloads`, `APKs`, `Photos`, `Videos`, `Documents`), and launches `connecto_gui.py`. On subsequent runs, an import-first check skips unnecessary `pip install` steps.
3. Optional flags / scripts:
   - **`CONNECTO STATUS.bat`**: Shows PID, IP, port (`8765`), relay status, and connected devices.
   - **`CONNECTO STOP.bat`**: Gracefully stops the running main server via loopback control.
   - **Independent Agents**: Can be started from `connecto_gui.py` **Startup & Agents** tab or directly via:
     - `python connecto_wake_agent.py` (port `8767`)
     - `python connecto_emergency_agent.py` (port `8769`)

### Windows Firewall Rules (Hotspot / Local Wi-Fi)
```powershell
New-NetFirewallRule -DisplayName "CONNECTO Main Server (TCP 8765)" -Direction Inbound -Protocol TCP -LocalPort 8765 -Action Allow -Profile Any
New-NetFirewallRule -DisplayName "CONNECTO Discovery (UDP 8766)" -Direction Inbound -Protocol UDP -LocalPort 8766 -Action Allow -Profile Any
New-NetFirewallRule -DisplayName "CONNECTO VIP Wake Agent (TCP 8767)" -Direction Inbound -Protocol TCP -LocalPort 8767 -Action Allow -Profile Any
New-NetFirewallRule -DisplayName "CONNECTO Emergency Agent (TCP 8769)" -Direction Inbound -Protocol TCP -LocalPort 8769 -Action Allow -Profile Any
```
> All three services also reject non-private WAN IPs directly. Use `REMOTE_RELAY_SETUP.md` for cellular / off-LAN connections.

---

## 2. Optional Chrome Tabs Extension (`windows/chrome_extension`)

Chrome tab sharing is **disabled by default** (`chrome_tabs_enabled: false`). To enable it:
1. Open Google Chrome on Windows -> `chrome://extensions/` -> enable **Developer mode**.
2. Click **Load unpacked** and select `windows/chrome_extension/`.
3. Open the CONNECTO GUI -> **Settings / Diagnostics** to copy `chrome_bridge_token` (or check `windows/config/settings.json`), paste it in the extension popup alongside port `8768`, and turn on **Enable Chrome Tab Sharing** from Windows GUI or Android **Activity** tab.

---

## 3. Android App Setup

1. Build from source in Android Studio or CLI (`gradle assembleDebug`) or install `CONNECTO.apk` (Android 8.0+ / API 26+).
2. Set your **CONNECTO Master App Password** on first launch (and optionally enable **Biometric Unlock** in Settings).
3. Grant runtime permissions as prompted (Camera for QR pairing, Notifications for active connection/sharing foreground service, Microphone/Bluetooth only if used, Screen Capture system dialog when starting **Share Phone Screen**).

---

## 4. Pairing, VIP Scopes & Agents

1. Start **`CONNECTO START.bat`** on Windows and connect Android via **QR Scan**, **Discover PC**, **Manual IP**, or **Remote (Relay)**.
2. Approve pairing on Windows. Android automatically registers its persistent ECDSA P-256 public key & fingerprint.
3. Open **VIP Request** on Android to request needed scopes (`file_view`, `file_modify`, `file_delete`, `desktop_view`, `remote_input`, `activity_monitor`, `chrome_tabs`, `power_control`, `vip_wake`, `emergency_power_control`).
4. In Windows GUI **Trusted Devices**, explicitly toggle **Allow VIP Wake** or **Allow Emergency Control** per device as desired.
5. Configure Windows **Startup** (`ONLOGON` Task Scheduler for GUI / Wake Agent / Emergency Agent, or copy NSSM service commands if pre-login operation is required) from `connecto_gui.py`.
