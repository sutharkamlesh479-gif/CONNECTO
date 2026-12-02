# CONNECTO FINAL (V4) — Verification & Testing Report

All verification statuses below distinguish strictly between automated checks actually executed and passed inside the build environment versus runtime hardware/OS behaviors blocked by container constraints.

---

## 1. Automated Verification Matrix

| Suite / Check | Command Executed | Status | Coverage & Findings |
|---|---|---|---|
| **Android Build Compilation** | `compile_applet` | **PASS** | Compiles full V4 Android app (`DeviceKeyManager`, `ScreenShareService`, `EmergencyControlScreen`, `SharePhoneScreen`, `ConnectoViewModel`, `ConnectoNetworkClient`, paginated file browser, Activity/Chrome UI, Diagnostics). |
| **Android Pure-JVM Unit Tests** | `gradle :app:testDebugUnitTest --tests com.example.ConnectoV4ProtocolTest --tests com.example.ConnectoProtocolTest --tests com.example.ExampleUnitTest` | **PASS** | Tests V1–V4 Moshi DTOs, refresh tokens, `FsListResponse` pagination + `distinctBy` path deduplication, ECDSA P-256 canonical signing/tamper detection (`CONNECTO_WAKE_V1` / `CONNECTO_EMERGENCY_V1`), `PBKDF2` challenge vector matching Python, `PinningTlsFactory`, `WakeUiState`, and `EmergencyAgentState`. |
| **Windows V4 Verification Suite** | `python3 windows/test_connecto_v4.py` | **PASS (7/7)** | Uses system `/usr/bin/openssl` for real ECDSA P-256 (`prime256v1`) SHA-256 signatures and async `relay_server.py` handlers (with stdlib shims where optional PyPI packages aren't preinstalled in the Linux container). Verifies module compilation, V4 settings & MV3 manifest, FS pagination/traversal blocking, KDF/token hashing/redaction, Wake & Emergency replay/tamper/rate-limit/cross-privilege isolation, multi-role Relay routing with zero fallback to `main`, and Chrome incognito/opt-in filtering. |
| **Windows V3 Verification Suite** | `python3 windows/test_connecto_v3.py` | **PASS (6/6)** | Module compilation, V3 settings, V3 route & VIP scope checks, `connecto_fs` guards & `409` conflict handling, desktop profiles & virtual keys, import-first `CONNECTO START.bat`. |
| **Windows V2 Verification Suite** | `python3 windows/test_connecto_v2.py` | **PASS (4/4)** | Python compilation, exact PBKDF2 challenge vector compatibility, protected-process policy & batch launchers. |
| **Android Robolectric UI Tests** | `gradle :app:testDebugUnitTest --tests com.example.ConnectoV4Test --tests com.example.ExampleRobolectricTest` | **BLOCKED (Offline Container)** | `ConnectoV4Test.kt` compiles cleanly, but Robolectric runtime execution fails in offline container at `MavenArtifactFetcher` attempting to download Android SDK runtime artifacts without WAN Maven access. |
| **Windows Win32 Hardware & GUI Runtime** | N/A | **BLOCKED (No Windows OS)** | Container runs Linux (`x86_64`) without Windows Desktop session: `LockWorkStation`, `SetSuspendState`, `shutdown /s /r /a`, `SHFileOperationW` Recycle Bin, `EnumWindows`, `SendInput`, Tkinter GUI, physical NIC Wake-on-LAN, and Task Scheduler/NSSM cannot execute here. |
| **Android Physical Device / MediaProjection / Hotspot** | N/A | **BLOCKED (No Emulator / ADB)** | Container has no Android Emulator or ADB: real `AndroidKeyStore` hardware key storage, `BiometricPrompt`, CameraX QR scan, `MediaProjection` screen capture, and physical Wi-Fi hotspot transfers must be run on physical devices. |

---

## 2. Physical Windows 11 + Android Verification Checklist

Run these live checks on real hardware after installing dependencies (`CONNECTO START.bat`) and `CONNECTO.apk`:

1. **Paginated File Manager Stress Test**: Open a folder containing 500+ files/subfolders (including shortcuts/symlinks) -> navigate rapidly across folders -> verify zero crashes, zero duplicate-key errors, clean loading/retry states, and smooth "Load More" pagination.
2. **Independent VIP Wake Agent (`:8767`)**: Launch `connecto_wake_agent.py`, keep `connecto.py` stopped -> confirm Android shows `Wake Agent Available` -> toggle **Allow VIP Wake** OFF in GUI and verify Android Wake returns `403` -> toggle ON and verify Wake starts `connecto.py`.
3. **Independent Emergency Control Agent (`:8769`)**: Stop `connecto.py`, verify `connecto_emergency_agent.py` stays reachable over LAN & Relay -> grant only `vip_wake` and confirm Emergency returns `403` -> grant `emergency_power_control` -> test Lock, Restart (`30s` delay) + immediate Cancel (`shutdown /a`), Sleep, and Hibernate.
4. **Two-Way Screen Sharing**:
   - Windows -> Android: Stream desktop, test `Pause`/`Resume`, verify live measured FPS & kbps badge.
   - Android -> Windows: Open **Share Phone Screen**, approve OS `MediaProjection` prompt, confirm live phone preview renders in `connecto_gui.py`, test `Pause`/`Stop`.
5. **PC Activity Monitor & Chrome Tabs**: Verify open desktop windows appear separately from background processes; install `windows/chrome_extension`, configure `chrome_bridge_token`, enable Chrome tab sharing, and confirm active tabs appear (and incognito tabs stay hidden unless enabled).
6. **Refresh Token & Diagnostics**: Inspect **Settings -> Diagnostics** and run **Run Auth Benchmark**; verify KDF timings and device ECDSA fingerprint match Windows **Device Manager**.
