# CONNECTO V3 — Complete Android ↔ Windows PC Management System

CONNECTO V3 is a secure wireless communication and personal PC management system connecting an Android smartphone (`Kotlin + Jetpack Compose + Material 3`) to a Windows 10/11 PC (`Python 3.11+ + FastAPI + Uvicorn + WebSockets + psutil + Tkinter GUI`) over Mobile Hotspot, Local Wi-Fi, or an optional outbound Cloud Relay.

## Repository Structure

```text
.
├── app/                         # Android Studio Kotlin/Compose app module (V1 + V2 + V3)
├── backups/v2/                  # Preserved V2 snapshot
├── build.gradle.kts             # Root Android Gradle build configuration
├── settings.gradle.kts          # Android project settings
├── gradle/                      # Version catalog (libs.versions.toml) & wrapper
├── windows/                     # Windows 10/11 Python server, GUI & launchers
│   ├── connecto.py              # HTTPS/WSS server (V3.0.0), pairing, auth, VIP, files, apps, power & relay client
│   ├── connecto_fs.py           # Multi-drive Windows FS manager, Recycle Bin delete, search, OS protection
│   ├── connecto_desktop.py      # Desktop screen capture (blake2b dedup, quality profiles) & SendInput control
│   ├── connecto_gui.py          # Tkinter + Pillow Windows GUI (QR, VIP/pairing approvals, devices, live log)
│   ├── relay_server.py          # Optional lightweight WSS relay for off-LAN / cellular access
│   ├── CONNECTO START.bat       # Import-first launcher (venv cache, port/PID check, launches GUI/server)
│   ├── CONNECTO STOP.bat        # Clean shutdown launcher
│   ├── CONNECTO STATUS.bat      # Status inspector launcher
│   ├── start_connecto.bat       # Compatibility wrapper calling CONNECTO START.bat
│   ├── requirements.txt         # Pinned Python dependencies
│   ├── test_connecto_v2.py      # V2 stdlib/crypto/policy unit tests
│   ├── test_connecto_v3.py      # V3 stdlib/FS/desktop/route/launcher unit tests
│   ├── config/                  # settings.json, generated TLS certs, paired_devices.json, security.json
│   ├── logs/                    # Server logs & security audit.log
│   └── workspace/               # Default workspace (Downloads, APKs, Photos, Videos, Documents)
├── protocol/
│   └── PROTOCOL.md              # Shared REST, WSS, Relay, Auth, VIP, Multi-Drive & Desktop specification
├── README.md
├── INSTALLATION.md
├── TESTING.md
└── REMOTE_RELAY_SETUP.md        # Cloud relay architecture, hosting & setup guide
```

## Key Features (V1 + V2 + V3)

- **Secure Android App Lock & Auto-Reconnect**: First-time master password setup (`PBKDF2-HMAC-SHA256`, 210,000 iterations) encrypted inside Android Keystore AES-256-GCM, optional device `BiometricPrompt` unlock (API 28+), manual lock button, and automatic reconnection to the last trusted PC on unlock (displaying explicit status states: `CONNECTED — LOCAL`, `CONNECTED — REMOTE`, `CONNECTING`, `RECONNECTING`, `DISCONNECTED`, `AUTH FAILED`, `PC OFFLINE`, `RELAY UNAVAILABLE`).
- **VIP REQUEST Permission System**: Granular Windows-approved permissions across 7 scopes (`file_view`, `file_modify`, `file_delete`, `desktop_view`, `remote_input`, `app_manage`, `power_control`) requiring fresh Android password confirmation before requesting and Windows GUI/console `[y/N]` approval.
- **Complete Multi-Drive Windows File Manager + Smart Destination Picker**: Dynamic Windows drive detection with capacity bars, directory browsing, single/multi-select upload & download, create folder & supported text/code files, copy/move/paste/rename, delete to Windows **Recycle Bin** (`SHFileOperationW`), search, file properties, OS system directory guard, and preserved V2 Workspace Smart Destination Picker with conflict prompts (`Replace` / `Keep Both` / `Cancel`).
- **Remote Desktop View & Optional Input Control**: Live JPEG streaming over WebSocket with `low`/`medium`/`high` quality modes, `blake2b` frame deduplication, latency badge, fullscreen landscape mode, pause/stop controls, and an explicit **Enable Remote Control** switch (`remote_input` VIP scope) supporting mouse tap/drag/scroll and keyboard input without UAC bypass.
- **PC Health Dashboard, Running Apps & Strong-Auth Power Control**: Live CPU model & usage, RAM, all disks/drives breakdown, battery %/charging/health, network throughput, uptime, graceful-only `WM_CLOSE` app closing (blocking OS/AV/CONNECTO processes), and Shutdown/Restart requiring fresh CONNECTO password (+ optional PC passphrase) + countdown + cancel.
- **Windows Control GUI & Smart Launcher**: `connecto_gui.py` provides QR display, interactive Pairing & VIP approval dialogs, trusted device revocation, and live server logs; `CONNECTO START.bat` checks installed Python dependencies first to skip unnecessary reinstalls.
