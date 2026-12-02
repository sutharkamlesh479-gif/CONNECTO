# CONNECTO V4 — Independent Emergency Control Agent (`:8769`)

The **CONNECTO Emergency Control Agent** (`windows/connecto_emergency_agent.py`) is an independent, minimal-privilege daemon designed so you can safely lock, sleep, hibernate, restart, or shut down your Windows 10/11 PC from Android **even if the main CONNECTO server (`connecto.py`) or GUI (`connecto_gui.py`) has stopped or crashed**.

---

## 1. Strict Process & Privilege Isolation

| Property | Main Server (`connecto.py`) | VIP Wake Agent (`connecto_wake_agent.py`) | Emergency Agent (`connecto_emergency_agent.py`) |
|---|---|---|---|
| **LAN HTTPS Port** | `8765` | `8767` | `8769` |
| **Relay Role** | `role=main` | `role=wake_agent` | `role=emergency_agent` |
| **Permitted Actions** | Files, Telemetry, Desktop, Activity, Power | Start `connecto.py` ONLY | `{lock, sleep, hibernate, shutdown, restart, cancel}` ONLY |
| **Permission Flags Required** | Per-scope VIP (`file_view`, `power_control`, etc.) | `vip_wake_allowed && permissions.vip_wake` | `emergency_control_allowed && permissions.emergency_power_control` |
| **Arbitrary Shell / File Access** | Guarded FS / Fixed commands | **None** | **None (rejected `403`)** |

> **Zero Fallback Rule**: Both `relay_server.py` and the Android client route emergency requests **exclusively** to `emergency_tunnels` (or LAN `:8769`). If the Emergency Control Agent is offline while the main server is running, Relay returns `503 offline` rather than silently downgrading or routing to `main`. Granting `vip_wake` or `power_control` alone never grants access to the Emergency Control Agent.

---

## 2. Cryptographic Verification Pipeline

Every request (`POST /api/v1/emergency/action` or Relay `emergency_request`) must pass all checks in `verify_and_handle_emergency_request()`:

1. **Allowlisted Action Validation**: Only `lock`, `sleep`, `hibernate`, `shutdown`, `restart`, or `cancel`. Any other action or shell string is immediately rejected (`403`).
2. **Rate Limiting**: Maximum `10` requests per `60` seconds per `(source, device_id)` bucket (`429 rate_limited`).
3. **Device Trust & Revocation Check**: Device must exist in `windows/config/paired_devices.json` with `revoked == false`.
4. **Separate Explicit Authorization**: Requires **both** `record["emergency_control_allowed"] == true` **and** `permissions["emergency_power_control"] == true` (managed in `connecto_gui.py` Device Manager or via `POST /api/v1/vip/emergency_allow`).
5. **ECDSA P-256 Identity & Replay Protection**:
   - Registered `public_key_spki_b64` and `key_fingerprint` match the request (`403` on mismatch).
   - `timestamp_ms` falls within `±120s` clock skew window.
   - `nonce` (>= 12 chars) is single-use and consumed immediately in the replay cache.
   - SHA-256withECDSA signature is verified against the exact canonical message:
     ```text
     CONNECTO_EMERGENCY_V1|<device_id>|<key_fingerprint_lower>|<action>|<delay_seconds>|<timestamp_ms>|<nonce>
     ```
     Tampering with `action` or `delay_seconds` invalidates the signature (`401`).

---

## 3. Windows Execution & Power State Realities

- `lock` -> `ctypes.windll.user32.LockWorkStation()`
- `sleep` -> `ctypes.windll.powrprof.SetSuspendState(False, False, False)` (or `rundll32.exe`)
- `hibernate` -> `ctypes.windll.powrprof.SetSuspendState(True, False, False)`
- `shutdown` -> `shutdown /s /t <delay>` (no shell invocation; min 5s delay on Windows)
- `restart` -> `shutdown /r /t <delay>`
- `cancel` -> `shutdown /a`

### Physical Power Limitations (Important)
- **Supported**: PC powered on and unlocked, PC locked (`Win+L`), or Main CONNECTO Server stopped/crashed.
- **OS Limitation**: If the laptop is completely shut down (S5), hibernated (S4), or suspended without network wake, the Windows agent process is not executing and Relay reports `EMERGENCY_AGENT_OFFLINE`.
- **Reboot Before Sign-In**: Standard Task Scheduler `ONLOGON` tasks start after user sign-in. For pre-login availability across reboots without hidden escalation, run `nssm install` manually from an elevated Administrator prompt as shown by `connecto_startup.get_prelogin_service_guidance()`.

---

## 4. Android Emergency Control Workflow

1. Open **Emergency Control** from the Android navigation drawer or Home quick action.
2. Verify status pills (`Agent State`, `Main Server`, `Relay Agent`, `Permission`). Optionally enter a custom PC LAN IP and tap **Probe**.
3. Tap **Lock PC**, **Sleep**, **Hibernate**, or **Cancel Pending** for immediate signed execution.
4. For **Shut Down** or **Restart**, select a countdown delay (`0s`, `15s`, `30s`, `60s`), tap the action button, and confirm explicitly inside the warning dialog (`AlertDialog`). While a countdown is active, tap **Cancel** to abort (`shutdown /a`).
