# CONNECTO Shared Communication Protocol (`CONNECTO/1.0` + V2/V3 Extensions)

Protocol Version: `1.0` (Server App Version `3.0.0`)  
Transport: HTTPS (`REST` + Binary Streaming) & WSS (`WebSocket`) over TLS 1.2+ (Local), or optional outbound-only WSS Cloud Relay Tunnel (`Remote`)  
Discovery: UDP Broadcast/Unicast (`8766`) + mDNS (`_connecto._tcp.local.` on `5353`) + QR Code + Manual IP  
Secondary Control Channel: Bluetooth Classic RFCOMM SPP (`00001101-0000-1000-8000-00805F9B34FB`) when supported by hardware

---

## 1. Security & Trust Model

1. **Local Network Guard + Safe Relay Scope**:
   - Direct LAN/Hotspot requests from non-private / non-link-local IPv4/IPv6 addresses are rejected with HTTP `403`.
   - When optional Remote Relay is enabled in `windows/config/settings.json`, `connecto.py` initiates an **outbound** WSS connection to `relay_server.py`. Relayed HTTP requests execute through loopback ASGI transport marked with `X-Connecto-Relay: 1` (accepted strictly from loopback transport, never spoofable externally). Loopback-only batch endpoints (`/api/v1/local/*`) reject relayed requests.
2. **TLS Encryption & Certificate Pinning (TOFU)**:
   - Windows generates a 2048-bit RSA X.509 certificate with SANs for active local IPs and computes its `SHA-256` fingerprint (`fp`).
   - Android pins `cert_sha256` upon QR scan, discovery, or explicit manual confirmation.
3. **Android App Lock & Explicit PC Pairing / Passphrase Auth**:
   - **Android Master Lock**: Salted `PBKDF2-HMAC-SHA256` (210,000 iterations) hash stored inside Android Keystore (`AES/GCM/NoPadding`) with optional native `BiometricPrompt` unlock.
   - **Standard Pairing**: `POST /api/v1/pair/request` requires interactive Windows GUI/console approval (`5 req/min`, 60s expiry).
   - **PC Security Password (`PBKDF2-HMAC-SHA256`)**: Stored in `windows/config/security.json` with a 16-byte random salt and `210,000` iterations. Authenticated via challenge-response (`POST /api/v1/auth/challenge` -> `POST /api/v1/auth/verify`, `POST /api/v1/auth/reverify`), enforcing **5 failed attempts -> 300s temporary lockout** (`HTTP 429`).
   - Issued `auth_token`s carry expiration timestamps (`expires_at`) and are stored as `sha256(auth_token)` on Windows and Keystore AES-GCM on Android.
4. **Authenticated Headers**:
   Every protected HTTP/WSS request MUST include `Authorization: Bearer <auth_token>` and `X-Device-Id: <device_id>`.
5. **VIP Granular Scope Authorization**:
   - 7 protected scopes: `file_view`, `file_modify`, `file_delete`, `desktop_view`, `remote_input`, `app_manage`, `power_control`.
   - Requests via `POST /api/v1/vip/request` stay `pending` until explicitly approved on Windows (`GET /api/v1/vip/status/{request_id}`), and can be inspected (`GET /api/v1/vip/permissions`) or revoked (`POST /api/v1/vip/revoke`).
6. **Revocation**:
   Revoking a device (`POST /api/v1/devices/revoke` or Windows GUI/console) removes it from `paired_devices.json`, emits `device_revoked`, and closes active Local/Relay sockets with code `4401`.

---

## 2. Discovery, Pairing, Security & VIP Endpoints

| Endpoint | Method | Auth | Purpose |
|---|---|---|---|
| `/api/v1/health` | `GET` | Public | Server metadata, `app_version` (`3.0.0`), TLS cert SHA-256 fingerprint |
| `/api/v1/pair/request` | `POST` | Rate-Limited | Initiates interactive Windows pairing request |
| `/api/v1/pair/status/{request_id}` | `GET` | Rate-Limited | Polls approval status (`pending` / `approved` / `rejected` / `expired`) |
| `/api/v1/pair/verify` | `GET` | Bearer | Validates token & returns server identity |
| `/api/v1/auth/challenge` | `POST` | Lockout-Guarded | Issues challenge `{nonce, kdf, iterations, salt_hex}` |
| `/api/v1/auth/verify` | `POST` | Lockout-Guarded | Verifies `proof_hmac`, returns `auth_token` + `expires_at` |
| `/api/v1/auth/reverify` | `POST` | Bearer | Fresh passphrase verification for sensitive operations (e.g. Power) |
| `/api/v1/security/status` | `GET` | Bearer | Reports passphrase & relay tunnel status |
| `/api/v1/security/passphrase` | `POST` | Bearer | Sets or updates salted PBKDF2 security password |
| `/api/v1/security/relay` | `POST` | Bearer | Configures optional outbound relay settings |
| `/api/v1/devices/list` | `GET` | Bearer | Lists trusted paired devices & online/Local/Remote state |
| `/api/v1/devices/revoke` | `POST` | Bearer | Revokes a paired device by `device_id` |
| `/api/v1/vip/permissions` | `GET` | Bearer | Returns active VIP scope flags and `available_scopes` |
| `/api/v1/vip/request` | `POST` | Bearer | Requests selected VIP scopes for Windows approval |
| `/api/v1/vip/status/{request_id}` | `GET` | Bearer | Polls VIP approval (`pending` / `approved` / `rejected` / `expired`) |
| `/api/v1/vip/revoke` | `POST` | Bearer | Revokes specified VIP scopes |

---

## 3. V2 Workspace & V3 Multi-Drive File System APIs

### V2 Workspace Smart Destination API (`/api/v1/files/*`)
Default workspace subfolders: `Downloads`, `APKs`, `Photos`, `Videos`, `Documents`.
- `GET /api/v1/files/list?path=<rel>`, `POST /api/v1/files/mkdir`, `POST /api/v1/files/rename`, `DELETE /api/v1/files/delete?path=<rel>`
- `POST /api/v1/files/upload/init` -> `PUT /api/v1/files/upload/chunk` -> `POST /api/v1/files/upload/complete` / `cancel` (`409` conflict ask, `507` insufficient storage, SHA-256 verification)
- `GET /api/v1/files/info?path=<rel>`, `GET /api/v1/files/download?path=<rel>` (resumable HTTP `Range`)

### V3 Multi-Drive Windows File Manager (`/api/v1/fs/*`)
Guarded by `file_view` / `file_modify` / `file_delete` VIP scopes plus OS system directory protection (`C:\Windows`, `Program Files`, `System Volume Information`, etc.):
- `GET /api/v1/fs/drives` & `POST /api/v1/fs/authorized_drives`
- `GET /api/v1/fs/list?path=<abs>`, `GET /api/v1/fs/search?root=<abs>&query=<q>`, `GET /api/v1/fs/properties?path=<abs>`
- `POST /api/v1/fs/mkdir`, `POST /api/v1/fs/create_file`, `POST /api/v1/fs/rename`, `POST /api/v1/fs/move`, `POST /api/v1/fs/copy`
- `DELETE /api/v1/fs/delete?path=<abs>` — Sends files/folders to **Windows Recycle Bin** via `SHFileOperationW` (never permanent unlink by default)
- `POST /api/v1/fs/upload/init` -> `PUT /api/v1/fs/upload/chunk` -> `POST /api/v1/fs/upload/complete` / `cancel`
- `GET /api/v1/fs/info?path=<abs>`, `GET /api/v1/fs/download?path=<abs>`

---

## 4. V3 Remote Desktop, Running Apps & Power Endpoints

| Endpoint | Method | Auth / Scope | Purpose |
|---|---|---|---|
| `/api/v1/desktop/status` | `GET` | Bearer (`desktop_view`) | Current stream state, active quality, screen resolution |
| `/api/v1/desktop/frame` | `GET` | Bearer (`desktop_view`) | On-demand JPEG frame (`unchanged`, `frame_hash`, `image_b64`) |
| `/api/v1/desktop/control` | `POST` | Bearer (`desktop_view`) | Start/stop stream & switch `quality` (`low`/`medium`/`high`) |
| `/api/v1/desktop/input` | `POST` | Bearer (`remote_input`) | Injects mouse (`move`, `click`, `right_click`, `double_click`, `down`, `up`, `scroll` with `delta_y`) or keyboard (`text`, `key_tap`) via Windows `SendInput` (no UAC bypass) |
| `/api/v1/apps/list` | `GET` | Bearer | Lists user-level running applications (excludes protected OS/AV/CONNECTO) |
| `/api/v1/apps/close` | `POST` | Bearer (`app_manage`) | Graceful close (`WM_CLOSE` / `SIGTERM`) for `{pid, process_name}` (`403` if protected) |
| `/api/v1/power/status` | `GET` | Bearer | Returns `{target_pc, pending_action, remaining_seconds}` |
| `/api/v1/power/action` | `POST` | Bearer (`power_control`) | Schedules `{action: "shutdown"|"restart"|"cancel", delay_seconds: 10..120, confirmed: true}` |
| `/api/v1/local/status` | `GET` | Loopback Only | Status summary for `CONNECTO STATUS.bat` / `--status` |
| `/api/v1/local/shutdown` | `POST` | Loopback Only | Clean shutdown for `CONNECTO STOP.bat` / `--stop` |

---

## 5. WebSocket & Cloud Relay Framing (`/ws`, `/relay/pc`, `/relay/client`)

Every `/ws` frame uses:
```json
{"v":"1.0","type":"<msg_type>","id":"<uuid>","ts":1732973040000,"payload":{}}
```
- V3 includes `auth_ok` (`connection_type`: `"Local"` | `"Remote"`), `telemetry` (CPU model, uptime, all drives, battery health, network, processes), `desktop_control`, `desktop_frame` (JPEG base64 + `blake2b` dedup + optional `error`), `desktop_input`, `power_status`, `vip_updated`, and `device_revoked`.
- When connected via `relay_server.py`, the relay forwards `relay_http_req` / `relay_http_res` (with `body` or `body_b64` for binary transfers), `relay_ws_auth` / `relay_ws_in` / `relay_ws_out` / `relay_ws_close`, and `pc_online` / `pc_offline` events keyed by `relay_id` + `client_id`.

---

## 6. V4 Extensions (CONNECTO FINAL — Server `4.0.0`)

- **Persistent Device Identity & Refresh Tokens**:
  - `POST /api/v1/pair/request` & `POST /api/v1/auth/verify` accept `public_key_spki_b64` (X.509 DER ECDSA P-256) and `key_fingerprint` (`sha256` hex).
  - `POST /api/v1/auth/refresh` exchanges `{device_id, refresh_token}` for a rotated `{auth_token, refresh_token, expires_at}`.
- **Paginated Multi-Drive FS (`GET /api/v1/fs/list`)**: Accepts `offset` & `limit`, returning `total_count`, `has_more`, `skipped_count`, and non-collapsed logical paths.
- **Independent VIP Wake Agent (`:8767` + Relay `role=wake_agent`)**:
  - `GET /api/v1/wake/health`, `POST /api/v1/wake/server`, `POST /api/v1/vip/wake_allow`, Relay `wake_request`/`wake_response`.
  - Canonical message: `CONNECTO_WAKE_V1|<device_id>|<key_fingerprint>|<timestamp_ms>|<nonce>`.
- **Independent Emergency Control Agent (`:8769` + Relay `role=emergency_agent`)**:
  - `GET /api/v1/emergency/status`, `POST /api/v1/emergency/action` (`lock`, `sleep`, `hibernate`, `shutdown`, `restart`, `cancel`), `POST /api/v1/vip/emergency_allow`, Relay `emergency_status_query`/`emergency_request` (zero fallback to `main`).
  - Canonical message: `CONNECTO_EMERGENCY_V1|<device_id>|<key_fingerprint>|<action>|<delay_seconds>|<timestamp_ms>|<nonce>`.
- **Two-Way Screen Sharing & Adaptive Telemetry**:
  - WebSocket adds `desktop_pause`, `desktop_resume`, live `measured_fps` / `bitrate_kbps` / `congestion_factor`, plus `phone_screen_start`, `phone_screen_frame`, and `phone_screen_stop` for Android -> Windows sharing.
- **Activity Monitor, Opt-In Chrome Tabs & Diagnostics**:
  - `GET /api/v1/activity/overview`, `GET /api/v1/activity/chrome_tabs`, `POST /api/v1/activity/chrome_config`, loopback `POST /local/chrome_tabs` (`127.0.0.1:8768`), `GET /api/v1/diagnostics/summary`, and `POST /api/v1/diagnostics/benchmark_auth`.

