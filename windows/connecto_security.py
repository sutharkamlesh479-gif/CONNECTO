r"""
CONNECTO FINAL — Security, Cryptography, Auth Benchmarking & Scope Enforcement (connecto_security.py)

Provides:
- Adaptive password hashing & verification: Argon2id (when argon2-cffi is installed) ->
  stdlib memory-hard scrypt fallback -> backward-compatible PBKDF2-HMAC-SHA256
- Tuned authentication timing instrumentation (kdf_ms, verify_ms, config_ms, total_ms)
- Cryptographic Device Identity verification (ECDSA P-256 SHA-256 + SHA-256 SPKI fingerprint)
- Short-lived access tokens + rotating refresh tokens
- Replay protection nonce cache & brute-force rate limiter
- Complete 10 granular VIP permission scopes + secret-safe log redaction
"""

from __future__ import annotations

import base64
import hashlib
import hmac
import os
import re
import secrets
import subprocess
import sys
import threading
import time
from pathlib import Path
from typing import Any, Optional

try:
    from argon2 import PasswordHasher  # type: ignore
    from argon2.low_level import Type as Argon2Type, hash_secret_raw  # type: ignore

    HAS_ARGON2 = True
except Exception:
    PasswordHasher = None  # type: ignore
    Argon2Type = None  # type: ignore
    hash_secret_raw = None  # type: ignore
    HAS_ARGON2 = False

try:
    from cryptography.exceptions import InvalidSignature
    from cryptography.hazmat.primitives import hashes, serialization
    from cryptography.hazmat.primitives.asymmetric import ec

    HAS_CRYPTO_EC = True
except Exception:
    InvalidSignature = Exception  # type: ignore
    HAS_CRYPTO_EC = False


# 11 mandatory granular scopes across CONNECTO V4 (vip_wake and emergency_power_control strictly separated)
ALL_VIP_SCOPES: list[str] = [
    "pc_status",
    "file_view",
    "file_modify",
    "file_delete",
    "desktop_view",
    "remote_input",
    "activity_monitor",
    "chrome_tabs",
    "power_control",
    "vip_wake",
    "emergency_power_control",
]

# Legacy scope normalization for seamless upgrade from V3 paired devices
LEGACY_SCOPE_ALIASES: dict[str, str] = {
    "app_manage": "activity_monitor",
}

SCOPE_DESCRIPTIONS: dict[str, str] = {
    "pc_status": "View PC health, telemetry, and server status",
    "file_view": "Browse authorized Windows drives, folders, and download files",
    "file_modify": "Upload files, create folders/files, rename, copy, and move items",
    "file_delete": "Delete files and folders (Recycle Bin by default)",
    "desktop_view": "View live Windows desktop screen stream",
    "remote_input": "Control Windows mouse and keyboard remotely",
    "activity_monitor": "View open desktop windows, running apps, and close user apps gracefully",
    "chrome_tabs": "View open Chrome tab titles & URLs (requires opt-in & extension)",
    "power_control": "Schedule authenticated remote shutdown or restart via main server",
    "vip_wake": "Cryptographically trigger VIP Wake Agent to start CONNECTO server only",
    "emergency_power_control": "Trigger independent Emergency Control Agent for signed Lock/Sleep/Hibernate/Shutdown/Restart/Cancel",
}

DEFAULT_SCOPES_FOR_NEW_DEVICE: dict[str, bool] = {
    "pc_status": True,
    "file_view": False,
    "file_modify": False,
    "file_delete": False,
    "desktop_view": False,
    "remote_input": False,
    "activity_monitor": False,
    "chrome_tabs": False,
    "power_control": False,
    "vip_wake": False,
    "emergency_power_control": False,
}

# Tuned fast memory-hard parameters (~15-35ms on modern laptops)
PBKDF2_ITERATIONS = 120_000
SCRYPT_N = 16384
SCRYPT_R = 8
SCRYPT_P = 1
ARGON2_TIME_COST = 2
ARGON2_MEMORY_KIB = 32768  # 32 MiB
ARGON2_PARALLELISM = 2

ACCESS_TOKEN_TTL_SECONDS = 30 * 60          # 30 min short-lived access token
REFRESH_TOKEN_TTL_SECONDS = 14 * 24 * 3600  # 14 day rotating refresh token

_NONCE_LOCK = threading.Lock()
_USED_NONCES: dict[str, float] = {}


def redact_secrets(text: str) -> str:
    """Scrub tokens, passphrases, HMAC proofs, and relay secrets before writing diagnostic logs."""
    if not text:
        return ""
    out = re.sub(r"(?i)(bearer\s+)[A-Za-z0-9\-_\.=]+", r"\1[REDACTED]", text)
    out = re.sub(
        r"(?i)(auth_token|refresh_token|relay_secret|proof_hmac|passphrase|password|secret|token)\s*[:=]\s*['\"]?[^\s,'\"}\]]+",
        r"\1=[REDACTED]",
        out,
    )
    return out


def normalize_scope(scope: str) -> str:
    clean = (scope or "").strip()
    return LEGACY_SCOPE_ALIASES.get(clean, clean)


def normalize_permissions_map(raw: Optional[dict[str, Any]]) -> dict[str, bool]:
    perms = dict(DEFAULT_SCOPES_FOR_NEW_DEVICE)
    if not raw:
        return perms
    for k, v in raw.items():
        norm = normalize_scope(k)
        if norm in perms:
            perms[norm] = bool(v)
    return perms


def check_and_consume_nonce(nonce: str, timestamp_ms: Optional[int] = None, max_skew_ms: int = 120_000) -> tuple[bool, str]:
    """Enforce replay protection and optional timestamp freshness window."""
    clean = (nonce or "").strip()
    if len(clean) < 12:
        return False, "Invalid or too-short cryptographic nonce."
    now_ms = int(time.time() * 1000)
    if timestamp_ms is not None:
        if abs(now_ms - int(timestamp_ms)) > max_skew_ms:
            return False, "Request timestamp outside allowed freshness window (possible replay or clock skew)."
    now_mono = time.monotonic()
    with _NONCE_LOCK:
        expired = [k for k, exp in _USED_NONCES.items() if exp < now_mono]
        for k in expired:
            _USED_NONCES.pop(k, None)
        if clean in _USED_NONCES:
            return False, "Nonce already consumed (replay detected)."
        _USED_NONCES[clean] = now_mono + 300.0
    return True, "ok"


def hash_token_sha256(token: str) -> str:
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def compute_spki_fingerprint(public_key_spki_b64: str) -> tuple[str, str]:
    """
    Validate base64 DER SubjectPublicKeyInfo ECDSA P-256 public key and return
    (normalized_spki_b64, sha256_hex_fingerprint).
    """
    raw_b64 = (public_key_spki_b64 or "").strip()
    if not raw_b64:
        return "", ""
    der = base64.b64decode(raw_b64, validate=True)
    if HAS_CRYPTO_EC:
        pub = serialization.load_der_public_key(der)
        if not isinstance(pub, ec.EllipticCurvePublicKey):
            raise ValueError("Device key must be ECDSA (Elliptic Curve)")
        canonical_der = pub.public_bytes(
            serialization.Encoding.DER,
            serialization.PublicFormat.SubjectPublicKeyInfo,
        )
    else:
        canonical_der = der
    fp = hashlib.sha256(canonical_der).hexdigest()
    return base64.b64encode(canonical_der).decode("ascii"), fp


def format_fingerprint_short(fp_hex: str) -> str:
    clean = (fp_hex or "").strip().upper()
    if len(clean) < 12:
        return clean or "Unregistered"
    return ":".join(clean[i : i + 4] for i in range(0, min(len(clean), 24), 4)) + "..."


def verify_device_signature(
    public_key_spki_b64: str,
    payload_text: str,
    signature_b64: str,
) -> bool:
    """Verify Android Keystore SHA256withECDSA DER signature against registered device SPKI."""
    if not HAS_CRYPTO_EC or not public_key_spki_b64 or not signature_b64:
        return False
    try:
        der_pub = base64.b64decode(public_key_spki_b64.strip(), validate=True)
        der_sig = base64.b64decode(signature_b64.strip(), validate=True)
        pub = serialization.load_der_public_key(der_pub)
        if not isinstance(pub, ec.EllipticCurvePublicKey):
            return False
        pub.verify(der_sig, payload_text.encode("utf-8"), ec.ECDSA(hashes.SHA256()))
        return True
    except (InvalidSignature, Exception):
        return False


def build_wake_canonical_message(
    device_id: str,
    key_fingerprint: str,
    timestamp_ms: int,
    nonce: str,
) -> str:
    return f"CONNECTO_WAKE_V1|{device_id}|{key_fingerprint.lower()}|{timestamp_ms}|{nonce}"


def build_emergency_canonical_message(
    device_id: str,
    key_fingerprint: str,
    action: str,
    delay_seconds: int,
    timestamp_ms: int,
    nonce: str,
) -> str:
    return f"CONNECTO_EMERGENCY_V1|{device_id}|{key_fingerprint.lower()}|{action}|{int(delay_seconds)}|{timestamp_ms}|{nonce}"


def harden_windows_file_acl(path: Path) -> bool:
    """Restrict sensitive JSON/PEM files to the current Windows user via icacls (best-effort)."""
    if sys.platform != "win32" or not path.exists():
        return False
    username = os.environ.get("USERNAME", "").strip()
    if not username:
        return False
    try:
        res = subprocess.run(
            ["icacls", str(path), "/inheritance:r", "/grant:r", f"{username}:F"],
            capture_output=True,
            text=True,
            timeout=5,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        return res.returncode == 0
    except Exception:
        return False


def create_salted_password_record(password: str, prefer_kdf: str = "auto") -> tuple[str, dict[str, Any]]:
    """
    Create a fast, memory-hard password record and return (record_str, metadata_for_challenge).
    Supports:
    - argon2id (when argon2-cffi is installed)
    - scrypt (Python stdlib memory-hard fallback)
    - pbkdf2_sha256 (universal fallback)
    """
    salt = os.urandom(16)
    salt_hex = salt.hex()
    pw_bytes = password.encode("utf-8")

    chosen = prefer_kdf
    if chosen == "auto":
        chosen = "argon2id" if HAS_ARGON2 else "scrypt"

    if chosen == "argon2id" and HAS_ARGON2 and hash_secret_raw is not None:
        raw_hash = hash_secret_raw(
            secret=pw_bytes,
            salt=salt,
            time_cost=ARGON2_TIME_COST,
            memory_cost=ARGON2_MEMORY_KIB,
            parallelism=ARGON2_PARALLELISM,
            hash_len=32,
            type=Argon2Type.ID,
        )
        # Keep dual verifier for challenge-response compatibility with stdlib mobile/clients
        pb_dk = hashlib.pbkdf2_hmac("sha256", pw_bytes, salt, PBKDF2_ITERATIONS, dklen=32)
        record = (
            f"argon2id${ARGON2_TIME_COST}${ARGON2_MEMORY_KIB}${ARGON2_PARALLELISM}"
            f"${salt_hex}${raw_hash.hex()}${pb_dk.hex()}"
        )
        return record, {
            "kdf": "argon2id",
            "salt_hex": salt_hex,
            "iterations": PBKDF2_ITERATIONS,
            "pbkdf2_verifier_hex": pb_dk.hex(),
            "argon2_hash_hex": raw_hash.hex(),
        }

    if chosen == "scrypt" and hasattr(hashlib, "scrypt"):
        sc_dk = hashlib.scrypt(pw_bytes, salt=salt, n=SCRYPT_N, r=SCRYPT_R, p=SCRYPT_P, dklen=32)
        pb_dk = hashlib.pbkdf2_hmac("sha256", pw_bytes, salt, PBKDF2_ITERATIONS, dklen=32)
        record = f"scrypt${SCRYPT_N}${SCRYPT_R}${SCRYPT_P}${salt_hex}${sc_dk.hex()}${pb_dk.hex()}"
        return record, {
            "kdf": "scrypt",
            "salt_hex": salt_hex,
            "iterations": PBKDF2_ITERATIONS,
            "pbkdf2_verifier_hex": pb_dk.hex(),
            "scrypt_hash_hex": sc_dk.hex(),
        }

    dk = hashlib.pbkdf2_hmac("sha256", pw_bytes, salt, PBKDF2_ITERATIONS, dklen=32)
    record = f"pbkdf2_sha256${PBKDF2_ITERATIONS}${salt_hex}${dk.hex()}"
    return record, {
        "kdf": "pbkdf2_hmac_sha256",
        "salt_hex": salt_hex,
        "iterations": PBKDF2_ITERATIONS,
        "pbkdf2_verifier_hex": dk.hex(),
    }


def verify_password_record(password: str, stored_record: str) -> tuple[bool, float]:
    """Verify plaintext password against stored Argon2id / scrypt / PBKDF2 record and return (ok, kdf_ms)."""
    t0 = time.perf_counter()
    try:
        parts = stored_record.split("$")
        algo = parts[0]
        pw_bytes = password.encode("utf-8")
        if algo == "argon2id" and len(parts) >= 6 and HAS_ARGON2 and hash_secret_raw is not None:
            t_cost, m_cost, par = int(parts[1]), int(parts[2]), int(parts[3])
            salt = bytes.fromhex(parts[4])
            expected = bytes.fromhex(parts[5])
            actual = hash_secret_raw(
                secret=pw_bytes,
                salt=salt,
                time_cost=t_cost,
                memory_cost=m_cost,
                parallelism=par,
                hash_len=len(expected),
                type=Argon2Type.ID,
            )
            ok = hmac.compare_digest(actual, expected)
            return ok, round((time.perf_counter() - t0) * 1000.0, 2)
        elif algo == "scrypt" and len(parts) >= 6 and hasattr(hashlib, "scrypt"):
            n_val, r_val, p_val = int(parts[1]), int(parts[2]), int(parts[3])
            salt = bytes.fromhex(parts[4])
            expected = bytes.fromhex(parts[5])
            actual = hashlib.scrypt(pw_bytes, salt=salt, n=n_val, r=r_val, p=p_val, dklen=len(expected))
            ok = hmac.compare_digest(actual, expected)
            return ok, round((time.perf_counter() - t0) * 1000.0, 2)
        elif algo == "pbkdf2_sha256" and len(parts) == 4:
            iterations = int(parts[1])
            salt = bytes.fromhex(parts[2])
            expected = bytes.fromhex(parts[3])
            actual = hashlib.pbkdf2_hmac("sha256", pw_bytes, salt, iterations, dklen=len(expected))
            ok = hmac.compare_digest(actual, expected)
            return ok, round((time.perf_counter() - t0) * 1000.0, 2)
    except Exception:
        pass
    return False, round((time.perf_counter() - t0) * 1000.0, 2)


def benchmark_kdf_once() -> dict[str, Any]:
    """Measure local KDF timing on current CPU so diagnostics & auth telemetry show real numbers."""
    probe = "ConnectoBenchmark!2026"
    t0 = time.perf_counter()
    rec, meta = create_salted_password_record(probe)
    create_ms = round((time.perf_counter() - t0) * 1000.0, 2)
    ok, verify_ms = verify_password_record(probe, rec)
    return {
        "kdf": meta["kdf"],
        "argon2_available": HAS_ARGON2,
        "ecdsa_available": HAS_CRYPTO_EC,
        "create_ms": create_ms,
        "verify_ms": verify_ms,
        "verified": ok,
    }


def extract_verifier_hex_from_record(stored_record: str) -> tuple[str, int, str]:
    """Extract (salt_hex, pbkdf2_iterations, challenge_verifier_hex) from any stored record."""
    parts = (stored_record or "").split("$")
    if parts[0] in ("argon2id", "scrypt") and len(parts) >= 7:
        return parts[4], PBKDF2_ITERATIONS, parts[6]
    if parts[0] == "pbkdf2_sha256" and len(parts) == 4:
        return parts[2], int(parts[1]), parts[3]
    raise ValueError("Unsupported password record format")


def verify_challenge_proof_hmac(verifier_hex: str, nonce: str, device_id: str, proof_hmac: str) -> tuple[bool, float]:
    """Verify HMAC-SHA256(verifier_bytes, f'{nonce}:{device_id}') in constant time + measure server verify ms."""
    t0 = time.perf_counter()
    try:
        key_bytes = bytes.fromhex(verifier_hex)
        expected = hmac.new(key_bytes, f"{nonce}:{device_id}".encode("utf-8"), hashlib.sha256).hexdigest()
        ok = hmac.compare_digest(expected.lower(), (proof_hmac or "").strip().lower())
    except Exception:
        ok = False
    return ok, round((time.perf_counter() - t0) * 1000.0, 3)


def issue_session_tokens() -> dict[str, Any]:
    """Issue a short-lived access token + rotating long-lived refresh token."""
    now_ms = int(time.time() * 1000)
    access_token = secrets.token_urlsafe(32)
    refresh_token = secrets.token_urlsafe(40)
    return {
        "access_token": access_token,
        "access_token_hash": hash_token_sha256(access_token),
        "access_expires_at": now_ms + ACCESS_TOKEN_TTL_SECONDS * 1000,
        "refresh_token": refresh_token,
        "refresh_token_hash": hash_token_sha256(refresh_token),
        "refresh_expires_at": now_ms + REFRESH_TOKEN_TTL_SECONDS * 1000,
    }
