# CONNECTO V3 Testing & Verification Guide

## 1. Automated Verification Executed in Build Container

The following automated checks ran cleanly inside the build container:

- **Android Compilation & APK Packaging**:
  - `compile_applet` and `gradle :app:assembleDebug` -> packaged `CONNECTO.apk`.
- **Android Pure JVM Unit Tests** (`gradle :app:testDebugUnitTest --tests com.example.ConnectoProtocolTest --tests com.example.ExampleUnitTest`):
  - Verifies V1, V2, and V3 Moshi DTO serialization/deserialization (`DrivesListResponse`, `FsListResponse`, `VipPermissionsResponse`, `DesktopFrameDto`, `DesktopInputRequest`, `UploadInitRequest`, `AuthChallengeResponse`, `AuthVerifyRequest`, `RunningAppsResponse`, `PowerStatusResponse`, `TrustedDevicesResponse`, `TelemetrySnapshot`, `WsEnvelope`).
  - Verifies `PassphraseCrypto.createSaltedPasswordRecord` / `verifySaltedPasswordRecord` (`pbkdf2_sha256$210000$...` format and wrong-password rejection) and `PBKDF2-HMAC-SHA256` challenge proof against exact Python `hashlib.pbkdf2_hmac` test vectors.
  - Verifies `PinningTlsFactory` empty-chain rejection and `FormatUtils` formatting (`formatBytes`, `formatSpeed`, `shortFingerprint`, `formatUptime`).
- **Python Compilation & Stdlib Unit Tests**:
  - `python3 windows/test_connecto_v2.py` (4/4 tests passed: `py_compile`, PBKDF2 vector compatibility, protected-process policy & launchers, V2 `settings.json` schema).
  - `python3 windows/test_connecto_v3.py` (6/6 tests passed: V3 module compilation for `connecto.py`, `connecto_fs.py`, `connecto_desktop.py`, `connecto_gui.py`, `relay_server.py`; V3 `settings.json` keys; V3 routes & 7 VIP scopes AST verification; `connecto_fs` path guard, OS-protected paths, safe trash fallback & `409` copy conflict; `connecto_desktop` quality profiles & virtual keys; `CONNECTO START.bat` import-first dependency check).

---

## 2. Explicit `NOT TESTED` Scope (Requires Physical Windows 11 + Android Hardware)

Because the cloud build container runs headless Linux without PyPI/Maven WAN downloads, Windows Win32 APIs, or a live Android emulator/ADB connection, the following runtime capabilities are **NOT TESTED** in the container and must be verified on real devices:

- **NOT TESTED**: Live `connecto.py` FastAPI HTTPS/WSS server startup with `fastapi`, `uvicorn`, `psutil`, `cryptography`, and `Pillow` installed.
- **NOT TESTED**: Windows GUI (`windows/connecto_gui.py`) Tkinter rendering, QR display, interactive Pairing/VIP approval modals, and log streaming.
- **NOT TESTED**: Windows Win32 Recycle Bin (`SHFileOperationW`), live multi-drive NTFS/FAT browsing, and Windows CredUI `LogonUserW` verification.
- **NOT TESTED**: Live Remote Desktop screen capture (`PIL.ImageGrab` / `ScreenCapturer`) and Windows `SendInput` mouse/keyboard injection (`windows/connecto_desktop.py`).
- **NOT TESTED**: Android `BiometricPrompt` hardware unlock, CameraX QR scanning, ForegroundService persistence, and end-to-end Android ↔ Windows Wi-Fi/Hotspot/Cloud Relay runtime communication.
- **NOT TESTED**: Robolectric UI tests (`ExampleRobolectricTest`) — blocked offline because Gradle cannot download Robolectric runtime SDK artifacts without internet access.

---

## 3. Windows 11 + Android Hardware Verification Checklist

Run these live checks on your physical Windows 11 laptop and Android smartphone:

1. **Master App Lock, Biometrics & Auto-Reconnect**:
   - Launch Android app -> set strong CONNECTO password -> lock app (`Settings -> Lock App Now`) -> verify unlock succeeds (and `BiometricPrompt` if enabled).
   - Enable **Auto-Reconnect** -> verify app connects to last trusted PC automatically after unlocking, or shows `PC OFFLINE` when the PC is unreachable.
2. **Import-First Windows Launcher & GUI**:
   - Double-click `windows/CONNECTO START.bat`: confirm `.venv` installs on first run, skips `pip install` on second run, and opens `connecto_gui.py`.
   - Test `CONNECTO STATUS.bat` and `CONNECTO STOP.bat`.
3. **VIP REQUEST Scopes & Revocation**:
   - Open **VIP Request** on Android -> enter fresh app password -> request `desktop_view` + `file_view` -> verify `Pending` transitions to `Approved` only after clicking Approve in Windows GUI -> revoke one scope and verify immediate enforcement.
4. **Multi-Drive File Manager & Recycle Bin**:
   - Browse `C:\` (and external/secondary drives if present), upload/download multi-selected files, create folder & `.txt` file, copy/paste/rename, search, inspect properties, and delete a test file -> confirm it moves to **Windows Recycle Bin** rather than permanent deletion. Confirm protected `C:\Windows` edits are blocked.
5. **Remote Desktop & Input Control**:
   - Open **Remote Desktop** -> start stream -> switch `low`/`medium`/`high` quality and fullscreen landscape -> enable **Remote Control** switch (`remote_input` scope) -> test mouse tap, drag, scroll, and typing text.
6. **Dashboard, Running Apps & Strong-Auth Power Control**:
   - Verify CPU model, uptime, all drives, battery health, and graceful close (`WM_CLOSE`) of Notepad.
   - Trigger **Restart (30s)** -> verify fresh app password (+ PC passphrase if configured) prompt, live countdown, and **Cancel** aborting shutdown cleanly.
7. **Cross-Network Cloud Relay**:
   - Host `windows/relay_server.py`, connect Android via cellular/different Wi-Fi (`CONNECTED — REMOTE`), then stop `connecto.py` and verify Android shows `PC OFFLINE` (or `RELAY UNAVAILABLE` when relay is down).
