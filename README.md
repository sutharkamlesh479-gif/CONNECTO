# CONNECTO FINAL (V4) — Universal Android ↔ Windows PC Ecosystem

CONNECTO FINAL (V4) is a secure wireless communication, file management, two-way screen sharing, PC activity monitoring, and independent wake/emergency control ecosystem connecting Android (`Kotlin + Jetpack Compose + Material 3`) to Windows 10/11 (`Python 3.11+ + FastAPI + Uvicorn + WebSockets + psutil + Tkinter GUI`).

## Repository Structure

```text
.
├── app/                              # Android Kotlin + Compose module (V1–V4)
├── backups/v2/                       # Preserved V2 snapshot
├── build.gradle.kts / settings.gradle.kts / gradle/
├── windows/                          # Windows 10/11 Python server, agents, GUI & launchers
│   ├── connecto.py                   # Main HTTPS/WSS server (:8765, app_version 4.0.0)
│   ├── connecto_wake_agent.py        # Independent VIP Wake Agent daemon (:8767 + Relay wake_agent)
│   ├── connecto_emergency_agent.py   # Independent Emergency Control Agent (:8769 + Relay emergency_agent)
│   ├── connecto_security.py          # Argon2id/scrypt/PBKDF2, ECDSA P-256, tokens, nonces, redaction
│   ├── connecto_fs.py                # Paginated multi-drive FS manager, Recycle Bin, traversal/OS guards
│   ├── connecto_desktop.py           # Desktop capture (blake2b dedup, congestion scaling) & SendInput
│   ├── connecto_activity.py          # Visible desktop windows + background apps + opt-in Chrome Tabs store
│   ├── connecto_startup.py           # Startup manager, SingleInstanceLock, Task Scheduler / service guide
│   ├── connecto_gui.py               # Tkinter GUI (QR, VIP/pairing approvals, agent controls, logs)
│   ├── relay_server.py               # Outbound WSS Relay supporting main + wake_agent + emergency_agent
│   ├── chrome_extension/             # Optional MV3 Chrome extension for opt-in tab visibility
│   ├── CONNECTO START.bat / STOP.bat / STATUS.bat
│   ├── requirements.txt
│   ├── test_connecto_v2.py           # V2 verification tests
│   ├── test_connecto_v3.py           # V3 verification tests
│   └── test_connecto_v4.py           # V4 verification tests (FS pagination, ECDSA agents, Relay, Chrome privacy)
├── protocol/PROTOCOL.md              # Shared REST, WSS, Relay & Security specification
├── README.md
├── INSTALLATION.md                   # Windows + Android + Chrome extension + Startup setup guide
├── REMOTE_RELAY_SETUP.md             # Multi-role Cloud Relay setup guide
├── EMERGENCY_CONTROL.md              # Independent Emergency Control Agent architecture & workflow
├── SECURITY.md                       # Threat model, ECDSA identity, KDF, token rotation & privacy rules
└── TESTING.md                        # Honest container PASS / BLOCKED verification matrix & device checklist
```

## Key Capabilities (V1–V4)

- **Crash-Free Paginated Multi-Drive File Manager & Smart Destination Picker**: Dynamic Windows drive detection (`C:\`, `D:\`, etc.), paginated directory browsing (`offset`/`limit`/`has_more`/`skipped_count`), coroutine cancellation on fast navigation, deduplicated `LazyColumn` keys, Windows Recycle Bin (`SHFileOperationW`) delete, conflict policies, and resumable SHA-256 verified uploads/downloads.
- **Independent VIP Wake Agent (`:8767`) & Emergency Control Agent (`:8769`)**: Run separately from `connecto.py` on both LAN TLS and outbound Cloud Relay channels (`role=wake_agent`, `role=emergency_agent`), enforcing ECDSA P-256 signatures, single-use nonces, and strict per-device allowlists (`vip_wake` vs `emergency_power_control`). See `EMERGENCY_CONTROL.md`.
- **Two-Way Screen Sharing**:
  - **Windows -> Android**: JPEG streaming with `blake2b` frame deduplication, `low`/`medium`/`high` profiles, server-side `desktop_pause`/`desktop_resume`, live FPS/bitrate/congestion readout, and `remote_input` control.
  - **Android -> Windows**: Opt-in `MediaProjection` foreground sharing (`SharePhoneScreen.kt` + `ScreenShareService.kt`) streamed via `phone_screen_*` to the Windows GUI viewer.
- **PC Activity Monitor & Opt-In Chrome Tabs**: Separates **Open Desktop Windows** (`EnumWindows` title + active/minimized state) from **Background Processes**, with optional user-enabled Chrome tab visibility pushed via the local loopback bridge (`127.0.0.1:8768`) + `windows/chrome_extension`.
- **Persistent Device Trust, Rotating Tokens & Diagnostics**: Hardware-backed Android Keystore ECDSA P-256 identity, Argon2id/scrypt/PBKDF2 challenge-response auth, rotating 14-day refresh tokens (`POST /api/v1/auth/refresh`), and live KDF benchmark + server diagnostics (`Settings -> Diagnostics`).
