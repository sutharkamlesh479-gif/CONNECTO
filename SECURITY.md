# CONNECTO V4 — Security Architecture & Threat Controls

CONNECTO FINAL (V4) enforces defense-in-depth across discovery, transport, password storage, persistent cryptographic device identity, token rotation, independent wake/emergency agents, file operations, and PC activity monitoring.

---

## 1. Network Boundary & Transport Security

- **Private-LAN Isolation Guard**: `connecto.py` (`:8765`), `connecto_wake_agent.py` (`:8767`), and `connecto_emergency_agent.py` (`:8769`) reject direct HTTP/WSS requests originating from non-private / non-link-local WAN IPs (`403`).
- **Outbound-Only Cloud Relay (`relay_server.py`)**: Enables cross-network remote access without opening inbound Windows firewall ports. Shared Relay secret is transmitted via the `X-Relay-Secret` header (never in query URLs or logs), and relayed requests execute internally via ASGI with loopback-only flags preventing external spoofing.
- **TLS Encryption & TOFU Certificate Pinning**: Windows auto-generates an RSA-2048 X.509 certificate with local IP SANs (`windows/config/cert.pem`). Android pins the `SHA-256` certificate fingerprint via `PinningTlsFactory.kt` on QR scan or explicit confirmation.

---

## 2. Cryptographic Device Identity (`DeviceKeyManager.kt` + `connecto_security.py`)

- Every Android installation generates a persistent **ECDSA P-256 (`secp256r1`)** keypair (`connecto_device_ecdsa_v4`) inside `AndroidKeyStore` (with app-private software fallback on JVM environments without Keystore EC support).
- During QR pairing (`POST /api/v1/pair/request`) and passphrase login (`POST /api/v1/auth/verify`), Android sends `public_key_spki_b64` and `key_fingerprint` (`sha256(spki_der)`).
- Windows stores and binds each device's SPKI key and short fingerprint (`key_fp_short`) in `windows/config/paired_devices.json`, displaying it in `connecto_gui.py` and Android **Device Manager**.
- Both **VIP Wake** (`CONNECTO_WAKE_V1|...`) and **Emergency Control** (`CONNECTO_EMERGENCY_V1|...`) require valid `SHA256withECDSA` signatures, timestamp freshness (`±120s`), and single-use cryptographic nonces to block replay or parameter tampering.

---

## 3. Adaptive Password Hashing & Challenge-Response

- **Android Master App Lock**: Salted `PBKDF2-HMAC-SHA256` (`210,000` iterations) record encrypted via `AndroidKeyStore` AES-256-GCM in `SecureCredentialStore.kt`, optionally gated by native `BiometricPrompt`.
- **Windows PC Security Passphrase**: Stored in `windows/config/security.json` using adaptive memory-hard hashing via `connecto_security.create_salted_password_record()`:
  1. **Argon2id** (`t=2, m=32768 KiB, p=2`) when `argon2-cffi` is installed,
  2. **scrypt** (`N=16384, r=8, p=1`) via Python stdlib fallback, or
  3. **PBKDF2-HMAC-SHA256** (`120,000` iterations) verifier for mobile challenge-response compatibility.
- **Remote Login (`auth/challenge` -> `auth/verify`)**: Verifies `HMAC-SHA256(verifier_bytes, "{nonce}:{device_id}")` in constant time with lockout protection (`5` failed attempts -> `300s` HTTP `429`).

---

## 4. Rotating Session Tokens & Secret Redaction

- Successful pairing or passphrase login issues:
  - Short-lived **`auth_token`** (`30 min` TTL)
  - Long-lived rotating **`refresh_token`** (`14 days` TTL) exchanged via `POST /api/v1/auth/refresh` whenever HTTP `401` occurs.
- Windows stores **only SHA-256 hashes** (`access_token_hash`, `refresh_token_hash`) on disk and best-effort hardens config/PEM ACLs on Windows via `icacls` (`harden_windows_file_acl`).
- `connecto_security.redact_secrets()` strips Bearer tokens, `auth_token`, `refresh_token`, `relay_secret`, and `proof_hmac` values before writing diagnostic or agent logs.

---

## 5. Least-Privilege Scopes & Privacy Guarantees

- **11 Granular VIP Scopes**: `pc_status`, `file_view`, `file_modify`, `file_delete`, `desktop_view`, `remote_input`, `activity_monitor` (normalizing legacy `app_manage`), `chrome_tabs`, `power_control`, `vip_wake`, and `emergency_power_control`.
- **Process & System File Protection**: `connecto_fs.py` blocks traversal (`..`), null bytes, internal `.connecto_*` staging dirs, and Windows OS root folders (`Windows`, `Program Files`, `$Recycle.Bin`, `System Volume Information`), deleting user files to **Windows Recycle Bin** (`SHFileOperationW`). Critical OS/AV/CONNECTO processes cannot be closed remotely.
- **Activity & Chrome Tab Privacy**: `connecto_activity.py` inspects only visible desktop windows (`EnumWindows`) and process stats—never keystrokes or shell history. Chrome tab reporting (`windows/chrome_extension`) is strictly **disabled by default** (`chrome_tabs_enabled=false`), uses a token-protected loopback bridge (`127.0.0.1:8768`), never scrapes Chrome SQLite history databases, and excludes incognito tabs unless `chrome_include_incognito=true`.
- **Two-Way Screen Sharing Disclosure**: Phone-to-PC sharing (`ScreenShareService.kt`) requires explicit Android system `MediaProjection` OS consent each session with persistent Pause/Resume/Stop controls.
