#!/usr/bin/env python3
"""
CONNECTO — Windows PC Wireless Connector Server (Protocol CONNECTO/1.0)

Features:
- HTTPS + WSS (TLS 1.2+ self-signed X.509 certificate with SANs & SHA-256 fingerprint)
- Explicit interactive laptop-side pairing approval + QR code & 6-digit PIN
- UDP Discovery Beacon (port 8766) + mDNS (_connecto._tcp.local.)
- Optional Bluetooth Classic RFCOMM SPP control listener (Windows 11 when supported)
- Two-way chunked file transfer with HTTP Range resume & SHA-256 verification
- Authorized workspace file browser (confined to workspace/ and configured folders)
- Real-time PC monitoring via psutil (CPU, RAM, Disk, Battery, Network, Processes)
- Clipboard sync, text messaging, and PC -> Phone notifications
- Allowlisted Command Center + approved workspace Python script runner with audit logs
"""

from __future__ import annotations

import argparse
import asyncio
import base64
import datetime
import hashlib
import hmac
import ipaddress
import json
import logging
import mimetypes
import os
import platform
import queue
import re
import secrets
import shutil
import socket
import ssl
import struct
import subprocess
import sys
import time
import uuid
from collections import defaultdict, deque
from pathlib import Path
from typing import Any, Optional

import httpx
import psutil
import qrcode
import uvicorn
from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from cryptography.x509.oid import NameOID
from fastapi import (
    Depends,
    FastAPI,
    Header,
    HTTPException,
    Query,
    Request,
    WebSocket,
    WebSocketDisconnect,
)
from fastapi.responses import JSONResponse, StreamingResponse
from pydantic import BaseModel, Field

from connecto_desktop import (
    AdaptiveStreamController,
    capture_screen_frame,
    detect_encoder_capabilities,
    perform_desktop_input,
    prompt_native_windows_credential_check,
)
from connecto_fs import (
    SUPPORTED_NEW_FILE_EXTENSIONS,
    copy_or_move_entry,
    detect_available_drives,
    list_directory_entries,
    move_to_recycle_bin,
    resolve_authorized_fs_path,
    search_filesystem,
    validate_entry_name,
)
from connecto_activity import ChromeTabsStore, collect_pc_activity
from connecto_security import (
    ALL_VIP_SCOPES,
    DEFAULT_SCOPES_FOR_NEW_DEVICE,
    PBKDF2_ITERATIONS as SEC_PBKDF2_ITERATIONS,
    benchmark_kdf_once,
    compute_spki_fingerprint,
    create_salted_password_record,
    extract_verifier_hex_from_record,
    format_fingerprint_short,
    harden_windows_file_acl,
    hash_token_sha256,
    issue_session_tokens,
    normalize_permissions_map,
    normalize_scope,
    redact_secrets,
    verify_challenge_proof_hmac,
    verify_password_record,
)
from connecto_startup import (
    SingleInstanceLock,
    apply_windows_startup_tasks,
    load_startup_settings,
    query_windows_startup_status,
)

PROTOCOL_VERSION = "1.0"
APP_VERSION = "4.0.0"
CHUNK_SIZE_DEFAULT = 512 * 1024  # 512 KB
DOWNLOAD_CHUNK_SIZE = 256 * 1024  # 256 KB
PAIR_TTL_SECONDS = 60
VIP_TTL_SECONDS = 90
PAIR_RATE_LIMIT_MAX = 5
PAIR_RATE_LIMIT_WINDOW = 60.0
COMMAND_TIMEOUT_SECONDS = 30
PBKDF2_ITERATIONS = SEC_PBKDF2_ITERATIONS
AUTH_LOCKOUT_MAX_ATTEMPTS = 5
AUTH_LOCKOUT_SECONDS = 300
DEFAULT_TOKEN_TTL_HOURS = 24
VIP_SCOPES = tuple(ALL_VIP_SCOPES)
DEFAULT_INITIAL_SCOPES = dict(DEFAULT_SCOPES_FOR_NEW_DEVICE)

BASE_DIR = Path(__file__).resolve().parent
CONFIG_DIR = BASE_DIR / "config"
LOGS_DIR = BASE_DIR / "logs"
WORKSPACE_DIR = BASE_DIR / "workspace"
TMP_TRANSFER_DIR = WORKSPACE_DIR / ".connecto_tmp"

CERT_PATH = CONFIG_DIR / "cert.pem"
KEY_PATH = CONFIG_DIR / "key.pem"
PAIRED_DEVICES_PATH = CONFIG_DIR / "paired_devices.json"
SETTINGS_PATH = CONFIG_DIR / "settings.json"
SECURITY_PATH = CONFIG_DIR / "security.json"
PID_PATH = CONFIG_DIR / "connecto.pid"
QR_IMAGE_PATH = CONFIG_DIR / "pairing_qr.png"
AUDIT_LOG_PATH = LOGS_DIR / "audit.log"
SERVER_LOG_PATH = LOGS_DIR / "connecto.log"

DEFAULT_WORKSPACE_SUBFOLDERS = ("Downloads", "APKs", "Photos", "Videos", "Documents")
BLUETOOTH_SPP_UUID = "00001101-0000-1000-8000-00805F9B34FB"

PROTECTED_PROCESS_NAMES = {
    "system", "system idle process", "registry", "smss.exe", "csrss.exe",
    "wininit.exe", "services.exe", "lsass.exe", "lsm.exe", "svchost.exe",
    "winlogon.exe", "dwm.exe", "explorer.exe", "fontdrvhost.exe", "sihost.exe",
    "taskhostw.exe", "runtimebroker.exe", "searchindexer.exe", "spoolsv.exe",
    "msmpeng.exe", "nissrv.exe", "securityhealthservice.exe", "securityhealthsystray.exe",
    "smartscreen.exe", "defender", "windefend", "antimalware", "connecto.exe",
    "connecto.py", "audiodg.exe", "conhost.exe", "dllhost.exe", "ctfmon.exe",
    "init", "systemd", "kthreadd",
}

FRIENDLY_APP_NAMES = {
    "chrome.exe": "Google Chrome",
    "msedge.exe": "Microsoft Edge",
    "firefox.exe": "Mozilla Firefox",
    "code.exe": "Visual Studio Code",
    "notepad.exe": "Notepad",
    "notepad++.exe": "Notepad++",
    "winword.exe": "Microsoft Word",
    "excel.exe": "Microsoft Excel",
    "powerpnt.exe": "PowerPoint",
    "vlc.exe": "VLC Media Player",
    "spotify.exe": "Spotify",
    "discord.exe": "Discord",
    "slack.exe": "Slack",
    "teams.exe": "Microsoft Teams",
    "calc.exe": "Calculator",
    "mspaint.exe": "Paint",
    "windowsterminal.exe": "Windows Terminal",
}


def ensure_directories() -> None:
    for d in (CONFIG_DIR, LOGS_DIR, WORKSPACE_DIR, TMP_TRANSFER_DIR):
        d.mkdir(parents=True, exist_ok=True)


def setup_logging() -> logging.Logger:
    ensure_directories()
    logger = logging.getLogger("connecto")
    logger.setLevel(logging.INFO)
    logger.handlers.clear()

    fmt = logging.Formatter("%(asctime)s [%(levelname)s] %(message)s", "%Y-%m-%d %H:%M:%S")
    fh = logging.FileHandler(SERVER_LOG_PATH, encoding="utf-8")
    fh.setFormatter(fmt)
    logger.addHandler(fh)

    sh = logging.StreamHandler(sys.stdout)
    sh.setFormatter(fmt)
    logger.addHandler(sh)
    return logger


def log_audit(action: str, device_id: str, details: str) -> None:
    ensure_directories()
    ts = datetime.datetime.now().strftime("%Y-%m-%d %H:%M:%S")
    safe_details = redact_secrets(details)
    entry = f"{ts} | device={device_id} | action={action} | {safe_details}\n"
    with AUDIT_LOG_PATH.open("a", encoding="utf-8") as f:
        f.write(entry)


def load_settings() -> dict[str, Any]:
    defaults: dict[str, Any] = {
        "port": 8765,
        "discovery_port": 8766,
        "wake_port": 8767,
        "chrome_bridge_port": 8768,
        "emergency_port": 8769,
        "chrome_bridge_token": "",
        "chrome_tabs_enabled": False,
        "chrome_include_incognito": False,
        "mdns_enabled": True,
        "bluetooth_spp_enabled": True,
        "require_pairing_approval": True,
        "require_sensitive_command_approval": True,
        "require_local_windows_auth_for_power": False,
        "auto_clipboard_accept": False,
        "max_upload_size_mb": 4096,
        "chunk_size_bytes": CHUNK_SIZE_DEFAULT,
        "telemetry_interval_ms": 2000,
        "token_ttl_hours": DEFAULT_TOKEN_TTL_HOURS,
        "desktop_default_quality": "medium",
        "authorized_folders": [],
        "authorized_drives": [],
        "relay_enabled": False,
        "relay_url": "",
        "relay_id": "",
        "relay_secret": "",
        "stun_url": "",
        "turn_url": "",
        "turn_username": "",
        "turn_credential": "",
    }
    if SETTINGS_PATH.exists():
        try:
            loaded = json.loads(SETTINGS_PATH.read_text(encoding="utf-8"))
            if isinstance(loaded, dict):
                defaults.update(loaded)
        except Exception:
            pass
    if not defaults.get("chrome_bridge_token"):
        defaults["chrome_bridge_token"] = secrets.token_urlsafe(24)
        try:
            ensure_directories()
            SETTINGS_PATH.write_text(json.dumps(defaults, indent=2), encoding="utf-8")
        except Exception:
            pass
    return defaults


def detect_network_interfaces() -> list[dict[str, str]]:
    interfaces: list[dict[str, str]] = []
    try:
        addrs = psutil.net_if_addrs()
        stats = psutil.net_if_stats()
        for iface_name, addr_list in addrs.items():
            is_up = stats.get(iface_name).isup if iface_name in stats else True
            if not is_up:
                continue
            for addr in addr_list:
                if addr.family == socket.AF_INET:
                    ip = addr.address
                    if ip.startswith("127.") or ip.startswith("169.254."):
                        continue
                    priority = 3
                    lower = iface_name.lower()
                    if ip.startswith("192.168.137.") or "hotspot" in lower or "local area connection*" in lower:
                        priority = 0
                    elif "wi-fi" in lower or "wifi" in lower or "wlan" in lower:
                        priority = 1
                    elif "eth" in lower or "en" in lower:
                        priority = 2
                    interfaces.append(
                        {
                            "name": iface_name,
                            "ip": ip,
                            "netmask": addr.netmask or "255.255.255.0",
                            "priority": str(priority),
                        }
                    )
    except Exception:
        pass

    interfaces.sort(key=lambda x: int(x["priority"]))
    if not interfaces:
        try:
            s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            s.connect(("8.8.8.8", 80))
            ip = s.getsockname()[0]
            s.close()
            if ip and not ip.startswith("127."):
                interfaces.append({"name": "Default", "ip": ip, "netmask": "255.255.255.0", "priority": "1"})
        except Exception:
            pass
    if not interfaces:
        interfaces.append({"name": "Loopback", "ip": "127.0.0.1", "netmask": "255.0.0.0", "priority": "9"})
    return interfaces


def is_private_client_ip(host: Optional[str]) -> bool:
    if not host:
        return False
    clean = host.strip()
    if clean.startswith("::ffff:"):
        clean = clean[7:]
    try:
        ip = ipaddress.ip_address(clean)
        return ip.is_loopback or ip.is_private or ip.is_link_local
    except ValueError:
        return False


def compute_cert_sha256(cert_pem_bytes: bytes) -> str:
    cert = x509.load_pem_x509_certificate(cert_pem_bytes)
    return cert.fingerprint(hashes.SHA256()).hex()


def ensure_tls_certificate(local_ips: list[str]) -> str:
    ensure_directories()
    want_ips = sorted({ip for ip in local_ips if ip} | {"127.0.0.1"})

    if CERT_PATH.exists() and KEY_PATH.exists():
        try:
            cert_bytes = CERT_PATH.read_bytes()
            cert = x509.load_pem_x509_certificate(cert_bytes)
            now = datetime.datetime.now(datetime.timezone.utc)
            if cert.not_valid_after_utc > now + datetime.timedelta(days=7):
                san_ext = cert.extensions.get_extension_for_class(x509.SubjectAlternativeName)
                existing_ips = sorted(str(ip) for ip in san_ext.value.get_values_for_type(x509.IPAddress))
                if all(ip in existing_ips for ip in want_ips):
                    return cert.fingerprint(hashes.SHA256()).hex()
        except Exception:
            pass

    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    hostname = platform.node() or "connecto-pc"
    subject = issuer = x509.Name(
        [
            x509.NameAttribute(NameOID.COMMON_NAME, f"CONNECTO-{hostname}"),
            x509.NameAttribute(NameOID.ORGANIZATION_NAME, "CONNECTO Local Wireless"),
        ]
    )
    san_entries: list[x509.GeneralName] = [
        x509.DNSName("localhost"),
        x509.DNSName(hostname),
    ]
    for ip_str in want_ips:
        try:
            san_entries.append(x509.IPAddress(ipaddress.ip_address(ip_str)))
        except ValueError:
            pass

    now = datetime.datetime.now(datetime.timezone.utc)
    cert = (
        x509.CertificateBuilder()
        .subject_name(subject)
        .issuer_name(issuer)
        .public_key(key.public_key())
        .serial_number(x509.random_serial_number())
        .not_valid_before(now - datetime.timedelta(minutes=5))
        .not_valid_after(now + datetime.timedelta(days=365))
        .add_extension(x509.SubjectAlternativeName(san_entries), critical=False)
        .add_extension(x509.BasicConstraints(ca=False, path_length=None), critical=True)
        .sign(key, hashes.SHA256())
    )

    CERT_PATH.write_bytes(cert.public_bytes(serialization.Encoding.PEM))
    KEY_PATH.write_bytes(
        key.private_bytes(
            encoding=serialization.Encoding.PEM,
            format=serialization.PrivateFormat.TraditionalOpenSSL,
            encryption_algorithm=serialization.NoEncryption(),
        )
    )
    return cert.fingerprint(hashes.SHA256()).hex()


def sha256_hex(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def set_windows_clipboard(text: str) -> bool:
    if sys.platform != "win32":
        return False
    try:
        import ctypes
        from ctypes import wintypes

        CF_UNICODETEXT = 13
        GMEM_MOVEABLE = 0x0002
        user32 = ctypes.windll.user32
        kernel32 = ctypes.windll.kernel32
        kernel32.GlobalAlloc.argtypes = [wintypes.UINT, ctypes.c_size_t]
        kernel32.GlobalAlloc.restype = wintypes.HGLOBAL
        kernel32.GlobalLock.argtypes = [wintypes.HGLOBAL]
        kernel32.GlobalLock.restype = wintypes.LPVOID
        kernel32.GlobalUnlock.argtypes = [wintypes.HGLOBAL]
        user32.SetClipboardData.argtypes = [wintypes.UINT, wintypes.HANDLE]

        data = text.encode("utf-16-le") + b"\x00\x00"
        if not user32.OpenClipboard(None):
            return False
        try:
            user32.EmptyClipboard()
            h_mem = kernel32.GlobalAlloc(GMEM_MOVEABLE, len(data))
            if not h_mem:
                return False
            ptr = kernel32.GlobalLock(h_mem)
            ctypes.memmove(ptr, data, len(data))
            kernel32.GlobalUnlock(h_mem)
            user32.SetClipboardData(CF_UNICODETEXT, h_mem)
            return True
        finally:
            user32.CloseClipboard()
    except Exception:
        return False


def get_windows_clipboard() -> Optional[str]:
    if sys.platform != "win32":
        return None
    try:
        import ctypes
        from ctypes import wintypes

        CF_UNICODETEXT = 13
        user32 = ctypes.windll.user32
        kernel32 = ctypes.windll.kernel32
        user32.GetClipboardData.restype = wintypes.HANDLE
        kernel32.GlobalLock.argtypes = [wintypes.HGLOBAL]
        kernel32.GlobalLock.restype = wintypes.LPVOID
        kernel32.GlobalUnlock.argtypes = [wintypes.HGLOBAL]

        if not user32.OpenClipboard(None):
            return None
        try:
            h_mem = user32.GetClipboardData(CF_UNICODETEXT)
            if not h_mem:
                return None
            ptr = kernel32.GlobalLock(h_mem)
            if not ptr:
                return None
            try:
                return ctypes.wstring_at(ptr)
            finally:
                kernel32.GlobalUnlock(h_mem)
        finally:
            user32.CloseClipboard()
    except Exception:
        return None


# ---------- Pydantic Request Models ----------

class PairRequestBody(BaseModel):
    protocol_version: str = PROTOCOL_VERSION
    device_id: str = Field(min_length=4, max_length=128)
    device_name: str = Field(min_length=1, max_length=128)
    device_model: str = Field(default="Android", max_length=128)
    pairing_code: Optional[str] = Field(default=None, max_length=16)
    public_key_spki_b64: Optional[str] = Field(default=None, max_length=1024)
    key_fingerprint: Optional[str] = Field(default=None, max_length=128)


class MkdirBody(BaseModel):
    path: str = Field(min_length=1, max_length=512)


class RenameBody(BaseModel):
    old_path: str = Field(min_length=1, max_length=512)
    new_name: str = Field(min_length=1, max_length=255)


class UploadInitBody(BaseModel):
    transfer_id: Optional[str] = None
    filename: str = Field(min_length=1, max_length=255)
    target_dir: str = Field(default="", max_length=512)
    total_bytes: int = Field(ge=0)
    sha256: str = Field(min_length=64, max_length=64)
    chunk_size: int = Field(default=CHUNK_SIZE_DEFAULT, ge=4096, le=4 * 1024 * 1024)
    conflict_policy: str = Field(default="ask", pattern="^(ask|rename|replace)$")


class ClipboardBody(BaseModel):
    text: str = Field(max_length=100_000)


class TextMessageBody(BaseModel):
    text: str = Field(min_length=1, max_length=32_000)


class CommandExecBody(BaseModel):
    command_id: str = Field(min_length=1, max_length=128)
    script_name: Optional[str] = Field(default=None, max_length=255)
    args: list[str] = Field(default_factory=list, max_length=10)


class PassphraseSetBody(BaseModel):
    new_passphrase: str = Field(min_length=6, max_length=128)
    current_passphrase: Optional[str] = Field(default=None, max_length=128)


class AuthChallengeBody(BaseModel):
    device_id: str = Field(min_length=4, max_length=128)


class AuthVerifyBody(BaseModel):
    device_id: str = Field(min_length=4, max_length=128)
    device_name: str = Field(min_length=1, max_length=128)
    device_model: str = Field(default="Android", max_length=128)
    nonce: str = Field(min_length=16, max_length=128)
    proof_hmac: str = Field(min_length=64, max_length=64)
    public_key_spki_b64: Optional[str] = Field(default=None, max_length=1024)
    key_fingerprint: Optional[str] = Field(default=None, max_length=128)


class RefreshTokenBody(BaseModel):
    device_id: str = Field(min_length=4, max_length=128)
    refresh_token: str = Field(min_length=16, max_length=256)


class DeviceRevokeBody(BaseModel):
    device_id: str = Field(min_length=4, max_length=128)


class WakeAllowBody(BaseModel):
    device_id: str = Field(min_length=4, max_length=128)
    allowed: bool = False


class EmergencyAllowBody(BaseModel):
    device_id: str = Field(min_length=4, max_length=128)
    allowed: bool = False


class AppCloseBody(BaseModel):
    pid: int = Field(ge=1)
    process_name: str = Field(min_length=1, max_length=255)


class PowerActionBody(BaseModel):
    action: str = Field(pattern="^(shutdown|restart|cancel)$")
    delay_seconds: int = Field(default=30, ge=10, le=120)
    confirmed: bool = False
    nonce: Optional[str] = Field(default=None, max_length=128)
    proof_hmac: Optional[str] = Field(default=None, max_length=64)


class AuthReverifyBody(BaseModel):
    nonce: str = Field(min_length=16, max_length=128)
    proof_hmac: str = Field(min_length=64, max_length=64)


class RelayConfigBody(BaseModel):
    relay_enabled: bool = False
    relay_url: str = Field(default="", max_length=512)
    relay_id: str = Field(default="", max_length=128)
    relay_secret: str = Field(default="", max_length=256)
    stun_url: str = Field(default="", max_length=256)
    turn_url: str = Field(default="", max_length=256)
    turn_username: str = Field(default="", max_length=128)
    turn_credential: str = Field(default="", max_length=256)


class ActivityChromeToggleBody(BaseModel):
    enabled: bool = False
    include_incognito: Optional[bool] = None


class FsCreateFileBody(BaseModel):
    path: str = Field(min_length=1, max_length=1024)
    content: str = Field(default="", max_length=256_000)
    conflict_policy: str = Field(default="ask", pattern="^(ask|replace)$")


class FsRenameBody(BaseModel):
    old_path: str = Field(min_length=1, max_length=1024)
    new_name: str = Field(min_length=1, max_length=255)


class FsMoveCopyBody(BaseModel):
    src_path: str = Field(min_length=1, max_length=1024)
    dest_dir: str = Field(min_length=1, max_length=1024)
    conflict_policy: str = Field(default="ask", pattern="^(ask|rename|replace)$")


class VipRequestBody(BaseModel):
    scopes: list[str] = Field(min_length=1, max_length=12)
    reason: str = Field(default="", max_length=300)
    nonce: Optional[str] = Field(default=None, max_length=128)
    proof_hmac: Optional[str] = Field(default=None, max_length=64)


class VipRevokeBody(BaseModel):
    scopes: list[str] = Field(min_length=1, max_length=12)


class DesktopInputBody(BaseModel):
    action: str = Field(min_length=1, max_length=32)
    x: float = Field(default=0.5, ge=0.0, le=1.0)
    y: float = Field(default=0.5, ge=0.0, le=1.0)
    delta_y: int = Field(default=0, ge=-1000, le=1000)
    key: str = Field(default="", max_length=32)
    text: str = Field(default="", max_length=300)


class DesktopControlToggleBody(BaseModel):
    enabled: bool = False


class DrivesAuthBody(BaseModel):
    authorized_drives: list[str] = Field(default_factory=list, max_length=32)


# ---------- Allowlisted Commands ----------

PREDEFINED_COMMANDS: dict[str, dict[str, Any]] = {
    "sys_info": {
        "name": "System Summary",
        "description": "Report OS version, CPU architecture, boot time, and Python runtime",
        "sensitive": False,
    },
    "net_ipconfig": {
        "name": "Network Interfaces",
        "description": "List local network adapters, IPv4 addresses, and link speeds",
        "sensitive": False,
    },
    "net_ping_gateway": {
        "name": "Ping Localhost / Gateway",
        "description": "Verify local TCP/IP stack reachability (2 packets)",
        "sensitive": False,
    },
    "disk_health": {
        "name": "Storage Volumes",
        "description": "Inspect mounted drive capacities and free space",
        "sensitive": False,
    },
    "uptime": {
        "name": "System Uptime",
        "description": "Display laptop boot timestamp and uptime duration",
        "sensitive": False,
    },
    "process_snapshot": {
        "name": "Top Processes",
        "description": "Snapshot top 15 active processes by memory usage",
        "sensitive": False,
    },
    "flush_dns": {
        "name": "Flush Windows DNS Cache",
        "description": "Runs ipconfig /flushdns (requires laptop approval)",
        "sensitive": True,
    },
    "lock_screen": {
        "name": "Lock Windows Workstation",
        "description": "Locks the laptop screen immediately (requires laptop approval)",
        "sensitive": True,
    },
}


# ---------- Core State Manager ----------

class ConnectoServerState:
    def __init__(
        self,
        logger: logging.Logger,
        settings: dict[str, Any],
        workspace_dir: Path,
        auto_approve: bool = False,
    ) -> None:
        self.logger = logger
        self.settings = settings
        self.workspace_dir = workspace_dir.resolve()
        self.tmp_dir = self.workspace_dir / ".connecto_tmp"
        self.tmp_dir.mkdir(parents=True, exist_ok=True)
        for sub in DEFAULT_WORKSPACE_SUBFOLDERS:
            (self.workspace_dir / sub).mkdir(parents=True, exist_ok=True)
        self.auto_approve = auto_approve

        self.server_name = platform.node() or "Windows-PC"
        self.port = int(settings.get("port", 8765))
        self.discovery_port = int(settings.get("discovery_port", 8766))
        self.interfaces = detect_network_interfaces()
        self.primary_ip = self.interfaces[0]["ip"]
        self.cert_sha256 = ensure_tls_certificate([i["ip"] for i in self.interfaces])
        self.pairing_pin = f"{secrets.randbelow(900000) + 100000}"

        self.paired_devices: dict[str, dict[str, Any]] = self._load_paired_devices()
        self.security_config: dict[str, Any] = self._load_security_config()
        self.pending_pairings: dict[str, dict[str, Any]] = {}
        self.vip_requests: dict[str, dict[str, Any]] = {}
        self.pending_approvals: dict[str, dict[str, Any]] = {}
        self.pending_challenges: dict[str, dict[str, Any]] = {}
        self.auth_failures: dict[str, list[float]] = defaultdict(list)
        self.auth_lockouts: dict[str, float] = {}
        self.active_websockets: dict[str, WebSocket] = {}
        self.relay_sessions: dict[str, tuple[str, Any]] = {}  # device_id -> (relay_client_id, relay_ws)
        self.telemetry_subscribers: set[str] = set()
        self.desktop_streams: dict[str, dict[str, Any]] = {}  # device_id -> {quality, control_enabled, paused, last_hash}
        self.desktop_adaptive: dict[str, AdaptiveStreamController] = {}
        self.desktop_metrics: dict[str, dict[str, Any]] = {}
        self.phone_mirror_sessions: dict[str, dict[str, Any]] = {}
        self.chrome_tabs_store = ChromeTabsStore()
        self.last_auth_metrics: dict[str, Any] = {}
        self.active_uploads: dict[str, dict[str, Any]] = {}
        self.recent_transfers: deque[dict[str, Any]] = deque(maxlen=50)
        self.recent_logs: deque[str] = deque(maxlen=300)
        self.gui_events: Optional[queue.Queue] = None
        self.rate_buckets: dict[str, deque[float]] = defaultdict(deque)
        self.last_clipboard_text: str = ""
        self.command_history: deque[dict[str, Any]] = deque(maxlen=100)

        self.relay_connected: bool = False
        self.relay_ws: Any = None
        self.power_task: Optional[asyncio.Task] = None
        self.power_pending_action: Optional[str] = None
        self.power_execute_at: float = 0.0

        self.prompt_lock = asyncio.Lock()
        self.pending_console_prompt: Optional[tuple[str, asyncio.Future[bool]]] = None
        self.shutdown_event = asyncio.Event()
        self.loop: Optional[asyncio.AbstractEventLoop] = None
        self._last_net_io = psutil.net_io_counters()
        self._last_net_ts = time.monotonic()
        self._boot_time = psutil.boot_time()
        self._cached_cpu_name = self._detect_cpu_name()
        self._cached_drives: list[dict[str, Any]] = []
        self._cached_drives_ts: float = 0.0

    def _detect_cpu_name(self) -> str:
        proc = platform.processor().strip()
        if sys.platform == "win32":
            try:
                import winreg
                key = winreg.OpenKey(
                    winreg.HKEY_LOCAL_MACHINE,
                    r"HARDWARE\DESCRIPTION\System\CentralProcessor\0",
                )
                val, _ = winreg.QueryValueEx(key, "ProcessorNameString")
                winreg.CloseKey(key)
                if val:
                    return str(val).strip()
            except Exception:
                pass
        return proc or f"{platform.machine()} ({psutil.cpu_count(logical=True)} threads)"

    def emit_gui_event(self, kind: str, data: Optional[dict[str, Any]] = None) -> None:
        if self.gui_events is not None:
            try:
                self.gui_events.put_nowait({"kind": kind, "data": data or {}, "ts": int(time.time() * 1000)})
            except Exception:
                pass

    def attach_gui_log_handler(self) -> None:
        state_ref = self

        class _GuiLogHandler(logging.Handler):
            def emit(self, record: logging.LogRecord) -> None:
                try:
                    line = redact_secrets(self.format(record))
                    state_ref.recent_logs.append(line)
                    state_ref.emit_gui_event("log", {"line": line})
                except Exception:
                    pass

        for h in list(self.logger.handlers):
            if getattr(h, "_is_connecto_gui", False):
                return
        handler = _GuiLogHandler()
        handler._is_connecto_gui = True  # type: ignore[attr-defined]
        handler.setFormatter(logging.Formatter("%(asctime)s [%(levelname)s] %(message)s", "%H:%M:%S"))
        self.logger.addHandler(handler)

    def get_drives_cached(self, force: bool = False) -> list[dict[str, Any]]:
        now = time.monotonic()
        if force or not self._cached_drives or (now - self._cached_drives_ts) > 10.0:
            auth_drives = list(self.settings.get("authorized_drives") or [])
            self._cached_drives = detect_available_drives(auth_drives, force_refresh=force)
            self._cached_drives_ts = now
        return self._cached_drives

    def _load_security_config(self) -> dict[str, Any]:
        if SECURITY_PATH.exists():
            try:
                data = json.loads(SECURITY_PATH.read_text(encoding="utf-8"))
                if isinstance(data, dict):
                    return data
            except Exception as exc:
                self.logger.warning(f"Could not load security.json: {exc}")
        return {}

    def _save_security_config(self) -> None:
        SECURITY_PATH.write_text(json.dumps(self.security_config, indent=2), encoding="utf-8")

    def has_passphrase(self) -> bool:
        return bool(
            (self.security_config.get("verifier_hex") and self.security_config.get("salt_hex"))
            or self.security_config.get("password_record")
        )

    def set_passphrase(self, passphrase: str) -> dict[str, Any]:
        t0 = time.perf_counter()
        record, meta = create_salted_password_record(passphrase)
        kdf_ms = round((time.perf_counter() - t0) * 1000.0, 2)
        self.security_config = {
            "kdf": meta["kdf"],
            "iterations": int(meta["iterations"]),
            "salt_hex": meta["salt_hex"],
            "verifier_hex": meta["pbkdf2_verifier_hex"],
            "password_record": record,
            "kdf_create_ms": kdf_ms,
            "updated_at": int(time.time() * 1000),
        }
        self._save_security_config()
        return {"kdf": meta["kdf"], "kdf_ms": kdf_ms}

    def verify_raw_passphrase(self, passphrase: str) -> bool:
        if not self.has_passphrase():
            return False
        rec = self.security_config.get("password_record")
        if rec:
            ok, kdf_ms = verify_password_record(passphrase, str(rec))
            self.last_auth_metrics = {"mode": "raw_kdf", "kdf_ms": kdf_ms, "kdf": self.security_config.get("kdf", "scrypt")}
            return ok
        salt = bytes.fromhex(self.security_config["salt_hex"])
        expected = bytes.fromhex(self.security_config["verifier_hex"])
        t0 = time.perf_counter()
        actual = hashlib.pbkdf2_hmac(
            "sha256",
            passphrase.encode("utf-8"),
            salt,
            int(self.security_config.get("iterations", PBKDF2_ITERATIONS)),
        )
        self.last_auth_metrics = {"mode": "raw_pbkdf2", "kdf_ms": round((time.perf_counter() - t0) * 1000.0, 2)}
        return hmac.compare_digest(expected, actual)

    def check_auth_lockout(self, key: str) -> None:
        until = self.auth_lockouts.get(key, 0.0)
        now = time.monotonic()
        if until > now:
            remaining = int(until - now) + 1
            raise HTTPException(
                status_code=429,
                detail=f"Too many failed authentication attempts. Locked out for {remaining}s.",
            )

    def record_auth_failure(self, key: str) -> None:
        now = time.monotonic()
        attempts = [t for t in self.auth_failures[key] if now - t < AUTH_LOCKOUT_SECONDS]
        attempts.append(now)
        self.auth_failures[key] = attempts
        if len(attempts) >= AUTH_LOCKOUT_MAX_ATTEMPTS:
            self.auth_lockouts[key] = now + AUTH_LOCKOUT_SECONDS
            self.auth_failures[key] = []
            log_audit("auth_lockout", key, f"locked_seconds={AUTH_LOCKOUT_SECONDS}")

    def create_auth_challenge(self, client_key: str, device_id: str) -> dict[str, Any]:
        t_start = time.perf_counter()
        self.check_auth_lockout(client_key)
        if not self.has_passphrase():
            raise HTTPException(
                status_code=400,
                detail="Remote access passphrase has not been configured on this Windows PC yet.",
            )
        nonce = secrets.token_hex(24)
        self.pending_challenges[nonce] = {
            "device_id": device_id,
            "client_key": client_key,
            "expires_at": time.monotonic() + 120.0,
        }
        return {
            "nonce": nonce,
            "kdf": "pbkdf2_hmac_sha256",
            "stored_kdf": self.security_config.get("kdf", "pbkdf2_hmac_sha256"),
            "iterations": int(self.security_config.get("iterations", PBKDF2_ITERATIONS)),
            "salt_hex": self.security_config["salt_hex"],
            "challenge_gen_ms": round((time.perf_counter() - t_start) * 1000.0, 2),
        }

    def verify_auth_challenge(
        self,
        client_key: str,
        device_id: str,
        device_name: str,
        device_model: str,
        nonce: str,
        proof_hmac: str,
        public_key_spki_b64: Optional[str] = None,
    ) -> dict[str, Any]:
        t_start = time.perf_counter()
        self.check_auth_lockout(client_key)
        chal = self.pending_challenges.pop(nonce, None)
        if not chal or chal["device_id"] != device_id or time.monotonic() > chal["expires_at"]:
            self.record_auth_failure(client_key)
            raise HTTPException(status_code=401, detail="Authentication challenge expired or invalid.")

        verifier_hex = self.security_config.get("verifier_hex", "")
        if not verifier_hex and self.security_config.get("password_record"):
            _, _, verifier_hex = extract_verifier_hex_from_record(str(self.security_config["password_record"]))
        ok_hmac, verify_ms = verify_challenge_proof_hmac(verifier_hex, nonce, device_id, proof_hmac)
        if not ok_hmac:
            self.record_auth_failure(client_key)
            log_audit("passphrase_failed", device_id, f"client={client_key}")
            raise HTTPException(status_code=401, detail="Wrong security passphrase.")

        self.auth_failures.pop(client_key, None)
        self.auth_lockouts.pop(client_key, None)

        t_cfg0 = time.perf_counter()
        issued = issue_session_tokens()
        now_ms = int(time.time() * 1000)
        existing_rec = self.paired_devices.get(device_id, {})
        if existing_rec.get("revoked", False):
            raise HTTPException(
                status_code=403,
                detail="This device was revoked on Windows PC. Pair again and approve on the PC to re-authorize.",
            )
        existing_perms = normalize_permissions_map(existing_rec.get("permissions"))

        spki_norm = existing_rec.get("public_key_spki_b64", "")
        fp_hex = existing_rec.get("key_fingerprint", "")
        if public_key_spki_b64:
            try:
                spki_norm, fp_hex = compute_spki_fingerprint(public_key_spki_b64)
            except Exception:
                pass

        self.paired_devices[device_id] = {
            "device_id": device_id,
            "device_name": device_name,
            "device_model": device_model,
            "token_hash": issued["access_token_hash"],
            "token_expires_at": issued["access_expires_at"],
            "refresh_token_hash": issued["refresh_token_hash"],
            "refresh_expires_at": issued["refresh_expires_at"],
            "public_key_spki_b64": spki_norm,
            "key_fingerprint": fp_hex,
            "revoked": False,
            "vip_wake_allowed": bool(existing_rec.get("vip_wake_allowed", False)),
            "emergency_control_allowed": bool(existing_rec.get("emergency_control_allowed", False)),
            "last_wake_request": int(existing_rec.get("last_wake_request", 0) or 0),
            "paired_at": existing_rec.get("paired_at") or now_ms,
            "last_seen": now_ms,
            "last_ip": client_key,
            "connection_type": "Remote" if client_key.startswith("relay:") else "Local",
            "permissions": existing_perms,
        }
        self._save_paired_devices()
        config_ms = round((time.perf_counter() - t_cfg0) * 1000.0, 2)
        total_server_ms = round((time.perf_counter() - t_start) * 1000.0, 2)
        self.last_auth_metrics = {
            "mode": "challenge_hmac",
            "stored_kdf": self.security_config.get("kdf", "pbkdf2_hmac_sha256"),
            "server_verify_ms": verify_ms,
            "config_ms": config_ms,
            "total_server_ms": total_server_ms,
            "ts": now_ms,
        }
        self.emit_gui_event("devices_changed", {"device_id": device_id})
        log_audit("passphrase_verified", device_id, f"name={device_name} client={client_key} ms={total_server_ms}")
        return {
            "authorized": True,
            "auth_token": issued["access_token"],
            "refresh_token": issued["refresh_token"],
            "expires_at": issued["access_expires_at"],
            "refresh_expires_at": issued["refresh_expires_at"],
            "server_name": self.server_name,
            "cert_sha256": self.cert_sha256,
            "auth_timing": self.last_auth_metrics,
        }

    def refresh_session_token(self, device_id: str, refresh_token: str) -> dict[str, Any]:
        t_start = time.perf_counter()
        rec = self.paired_devices.get(device_id)
        if not rec or rec.get("revoked", False):
            raise HTTPException(status_code=401, detail="Device is not paired or has been revoked.")
        expected_hash = str(rec.get("refresh_token_hash", ""))
        if not expected_hash or not hmac.compare_digest(expected_hash, hash_token_sha256(refresh_token)):
            raise HTTPException(status_code=401, detail="Invalid refresh token.")
        now_ms = int(time.time() * 1000)
        ref_exp = int(rec.get("refresh_expires_at", 0) or 0)
        if ref_exp > 0 and now_ms > ref_exp:
            raise HTTPException(status_code=401, detail="Refresh token expired. Please authenticate again.")
        issued = issue_session_tokens()
        rec["token_hash"] = issued["access_token_hash"]
        rec["token_expires_at"] = issued["access_expires_at"]
        rec["refresh_token_hash"] = issued["refresh_token_hash"]
        rec["refresh_expires_at"] = issued["refresh_expires_at"]
        rec["last_seen"] = now_ms
        self._save_paired_devices()
        total_ms = round((time.perf_counter() - t_start) * 1000.0, 2)
        self.last_auth_metrics = {"mode": "refresh_token", "total_server_ms": total_ms, "ts": now_ms}
        return {
            "authorized": True,
            "auth_token": issued["access_token"],
            "refresh_token": issued["refresh_token"],
            "expires_at": issued["access_expires_at"],
            "refresh_expires_at": issued["refresh_expires_at"],
            "auth_timing": self.last_auth_metrics,
        }

    def _load_paired_devices(self) -> dict[str, dict[str, Any]]:
        if PAIRED_DEVICES_PATH.exists():
            try:
                data = json.loads(PAIRED_DEVICES_PATH.read_text(encoding="utf-8"))
                if isinstance(data, dict):
                    return data
            except Exception as exc:
                self.logger.warning(f"Could not load paired_devices.json: {exc}")
        return {}

    def _save_paired_devices(self) -> None:
        PAIRED_DEVICES_PATH.write_text(
            json.dumps(self.paired_devices, indent=2), encoding="utf-8"
        )
        harden_windows_file_acl(PAIRED_DEVICES_PATH)

    def refresh_pairing_pin(self) -> str:
        self.pairing_pin = f"{secrets.randbelow(900000) + 100000}"
        return self.pairing_pin

    def qr_payload_json(self) -> str:
        return json.dumps(
            {
                "v": PROTOCOL_VERSION,
                "host": self.primary_ip,
                "port": self.port,
                "tls": True,
                "fp": self.cert_sha256,
                "code": self.pairing_pin,
                "name": self.server_name,
            },
            separators=(",", ":"),
        )

    def check_rate_limit(self, client_ip: str) -> None:
        now = time.monotonic()
        bucket = self.rate_buckets[client_ip]
        while bucket and now - bucket[0] > PAIR_RATE_LIMIT_WINDOW:
            bucket.popleft()
        if len(bucket) >= PAIR_RATE_LIMIT_MAX:
            raise HTTPException(
                status_code=429,
                detail="Too many pairing attempts. Wait 60 seconds and try again.",
            )
        bucket.append(now)

    def verify_device_token(self, device_id: Optional[str], token: Optional[str]) -> dict[str, Any]:
        if not device_id or not token:
            raise HTTPException(status_code=401, detail="Missing authentication credentials")
        record = self.paired_devices.get(device_id)
        if not record or record.get("revoked", False):
            raise HTTPException(status_code=401, detail="Device is not paired or has been revoked")
        expected_hash = record.get("token_hash", "")
        actual_hash = sha256_hex(token)
        if not expected_hash or not hmac.compare_digest(expected_hash, actual_hash):
            raise HTTPException(status_code=401, detail="Invalid authentication token")
        expires_at = int(record.get("token_expires_at", 0) or 0)
        now_ms = int(time.time() * 1000)
        if expires_at > 0 and now_ms > expires_at:
            raise HTTPException(status_code=401, detail="Session token expired. Refresh or re-authenticate with CONNECTO.")
        record["last_seen"] = now_ms
        return record

    def get_device_permissions(self, device_id: str) -> dict[str, bool]:
        rec = self.paired_devices.get(device_id) or {}
        return normalize_permissions_map(rec.get("permissions"))

    def require_vip_scope(self, device_id: str, scope: str) -> None:
        if self.auto_approve:
            return
        norm = normalize_scope(scope)
        perms = self.get_device_permissions(device_id)
        if not perms.get(norm, False):
            log_audit("permission_denied", device_id, f"scope={norm}")
            raise HTTPException(
                status_code=403,
                detail=f"Permission '{norm}' is not granted. Open VIP REQUEST on Android and approve it on Windows PC.",
            )

    def grant_vip_scopes(self, device_id: str, scopes: list[str]) -> dict[str, bool]:
        rec = self.paired_devices.get(device_id)
        if not rec or rec.get("revoked", False):
            return dict(DEFAULT_INITIAL_SCOPES)
        perms = self.get_device_permissions(device_id)
        for s in scopes:
            norm = normalize_scope(s)
            if norm in VIP_SCOPES:
                perms[norm] = True
                if norm == "vip_wake":
                    rec["vip_wake_allowed"] = True
                elif norm == "emergency_power_control":
                    rec["emergency_control_allowed"] = True
        rec["permissions"] = perms
        self._save_paired_devices()
        self.emit_gui_event("devices_changed", {"device_id": device_id})
        return perms

    def revoke_vip_scopes(self, device_id: str, scopes: list[str]) -> dict[str, bool]:
        rec = self.paired_devices.get(device_id)
        if not rec:
            return dict(DEFAULT_INITIAL_SCOPES)
        perms = self.get_device_permissions(device_id)
        for s in scopes:
            norm = normalize_scope(s)
            if norm in VIP_SCOPES:
                perms[norm] = False
                if norm == "vip_wake":
                    rec["vip_wake_allowed"] = False
                elif norm == "emergency_power_control":
                    rec["emergency_control_allowed"] = False
        if not perms.get("desktop_view", False) or not perms.get("remote_input", False):
            if device_id in self.desktop_streams:
                if not perms.get("desktop_view", False):
                    self.desktop_streams.pop(device_id, None)
                elif not perms.get("remote_input", False):
                    self.desktop_streams[device_id]["control_enabled"] = False
        rec["permissions"] = perms
        self._save_paired_devices()
        self.emit_gui_event("devices_changed", {"device_id": device_id})
        self.emit_gui_event("desktop_status_changed", {})
        return perms

    def set_vip_wake_allowed(self, device_id: str, allowed: bool) -> bool:
        rec = self.paired_devices.get(device_id)
        if not rec or rec.get("revoked", False):
            return False
        perms = self.get_device_permissions(device_id)
        perms["vip_wake"] = bool(allowed)
        rec["permissions"] = perms
        rec["vip_wake_allowed"] = bool(allowed)
        self._save_paired_devices()
        log_audit("vip_wake_policy", device_id, f"allowed={bool(allowed)}")
        self.emit_gui_event("devices_changed", {"device_id": device_id})
        return True

    def set_emergency_control_allowed(self, device_id: str, allowed: bool) -> bool:
        rec = self.paired_devices.get(device_id)
        if not rec or rec.get("revoked", False):
            return False
        perms = self.get_device_permissions(device_id)
        perms["emergency_power_control"] = bool(allowed)
        rec["permissions"] = perms
        rec["emergency_control_allowed"] = bool(allowed)
        self._save_paired_devices()
        log_audit("emergency_control_policy", device_id, f"allowed={bool(allowed)}")
        self.emit_gui_event("devices_changed", {"device_id": device_id})
        return True

    def collect_diagnostics_bundle(self) -> dict[str, Any]:
        wake_logs_path = CONFIG_DIR / "wake_logs.json"
        wake_logs = []
        if wake_logs_path.exists():
            try:
                wake_logs = json.loads(wake_logs_path.read_text(encoding="utf-8"))[:20]
            except Exception:
                wake_logs = []
        emergency_logs_path = CONFIG_DIR / "emergency_logs.json"
        emergency_logs = []
        if emergency_logs_path.exists():
            try:
                emergency_logs = json.loads(emergency_logs_path.read_text(encoding="utf-8"))[:20]
            except Exception:
                emergency_logs = []
        active_paired = sum(1 for r in self.paired_devices.values() if not r.get("revoked", False))
        return {
            "app_version": APP_VERSION,
            "protocol_version": PROTOCOL_VERSION,
            "server_name": self.server_name,
            "primary_ip": self.primary_ip,
            "port": self.port,
            "wake_port": int(self.settings.get("wake_port", 8767)),
            "emergency_port": int(self.settings.get("emergency_port", 8769)),
            "relay_enabled": bool(self.settings.get("relay_enabled", False)),
            "relay_connected": self.relay_connected,
            "startup": query_windows_startup_status(),
            "encoder": detect_encoder_capabilities(),
            "desktop_metrics": dict(self.desktop_metrics),
            "last_auth_metrics": dict(self.last_auth_metrics),
            "kdf_configured": self.security_config.get("kdf", "none"),
            "paired_count": active_paired,
            "active_ws_count": len(self.active_websockets) + len(self.relay_sessions),
            "wake_logs": wake_logs,
            "emergency_logs": emergency_logs,
            "recent_logs": [redact_secrets(line) for line in list(self.recent_logs)[-60:]],
            "generated_at_ms": int(time.time() * 1000),
        }

    def resolve_approval(self, approval_id: str, approved: bool) -> bool:
        item = self.pending_approvals.get(approval_id)
        if not item:
            return False
        fut: asyncio.Future[bool] = item["future"]
        loop: asyncio.AbstractEventLoop = item["loop"]
        if not fut.done():
            loop.call_soon_threadsafe(fut.set_result, approved)
        return True

    async def ask_laptop_approval(
        self,
        prompt_text: str,
        timeout: float = 55.0,
        approval_kind: str = "general",
        meta: Optional[dict[str, Any]] = None,
    ) -> bool:
        if self.auto_approve:
            self.logger.info(f"[AUTO-APPROVE TEST MODE] Approved: {prompt_text}")
            return True

        async with self.prompt_lock:
            loop = asyncio.get_running_loop()
            fut: asyncio.Future[bool] = loop.create_future()
            approval_id = str(uuid.uuid4())
            self.pending_approvals[approval_id] = {
                "id": approval_id,
                "kind": approval_kind,
                "prompt": prompt_text,
                "meta": meta or {},
                "created_at": int(time.time() * 1000),
                "future": fut,
                "loop": loop,
            }
            self.pending_console_prompt = (prompt_text, fut)
            self.emit_gui_event(
                "approval_added",
                {"id": approval_id, "kind": approval_kind, "prompt": prompt_text, "meta": meta or {}},
            )
            print(f"\n{'=' * 60}\n{prompt_text}\nEnter 'y' to APPROVE or 'n' to REJECT (timeout {int(timeout)}s): ", end="", flush=True)
            try:
                return await asyncio.wait_for(fut, timeout=timeout)
            except asyncio.TimeoutError:
                print("\n[TIMEOUT] Request automatically rejected.")
                return False
            finally:
                self.pending_console_prompt = None
                self.pending_approvals.pop(approval_id, None)
                self.emit_gui_event("approval_removed", {"id": approval_id})

    def is_device_online(self, device_id: str) -> bool:
        return device_id in self.active_websockets or device_id in self.relay_sessions

    def active_client_ids(self) -> list[str]:
        return list(set(self.active_websockets.keys()) | set(self.relay_sessions.keys()))

    async def send_to_client(self, did: str, envelope: dict[str, Any]) -> bool:
        ws = self.active_websockets.get(did)
        if ws is not None:
            try:
                await ws.send_json(envelope)
                return True
            except Exception:
                self.active_websockets.pop(did, None)
                self.telemetry_subscribers.discard(did)
        relay_entry = self.relay_sessions.get(did)
        if relay_entry is not None:
            client_id, rws = relay_entry
            try:
                await rws.send(json.dumps({"type": "relay_ws_out", "client_id": client_id, "envelope": envelope}))
                return True
            except Exception:
                self.relay_sessions.pop(did, None)
                self.telemetry_subscribers.discard(did)
        return False

    async def revoke_device(self, device_id_or_prefix: str) -> list[str]:
        matches = [
            did for did, rec in list(self.paired_devices.items())
            if not rec.get("revoked", False) and (did == device_id_or_prefix or did.startswith(device_id_or_prefix))
        ]
        revoked: list[str] = []
        for did in matches:
            info = self.paired_devices.get(did) or {}
            # Preserve explicit revocation marker so standalone Wake & Emergency agents reject immediately
            info["revoked"] = True
            info["revoked_at"] = int(time.time() * 1000)
            info["token_hash"] = ""
            info["token_expires_at"] = 0
            info["refresh_token_hash"] = ""
            info["refresh_expires_at"] = 0
            info["vip_wake_allowed"] = False
            info["emergency_control_allowed"] = False
            info["permissions"] = {k: False for k in VIP_SCOPES}
            self.paired_devices[did] = info
            self._save_paired_devices()
            self.telemetry_subscribers.discard(did)
            self.desktop_streams.pop(did, None)
            ws = self.active_websockets.pop(did, None)
            if ws is not None:
                try:
                    await ws.send_json(
                        make_envelope("device_revoked", {"reason": "Revoked by Windows user"})
                    )
                    await ws.close(code=4401, reason="Revoked")
                except Exception:
                    pass
            relay_entry = self.relay_sessions.pop(did, None)
            if relay_entry is not None:
                client_id, rws = relay_entry
                try:
                    await rws.send(
                        json.dumps(
                            {
                                "type": "relay_ws_out",
                                "client_id": client_id,
                                "envelope": make_envelope("device_revoked", {"reason": "Revoked by Windows user"}),
                            }
                        )
                    )
                except Exception:
                    pass
            log_audit("device_revoked", did, f"name={info.get('device_name', 'unknown')}")
            self.emit_gui_event("devices_changed", {"device_id": did})
            revoked.append(did)
        return revoked

    async def broadcast_ws(self, msg_type: str, payload: dict[str, Any]) -> None:
        envelope = make_envelope(msg_type, payload)
        for did in self.active_client_ids():
            await self.send_to_client(did, envelope)

    def resolve_safe_path(self, rel_path: str) -> Path:
        clean = (rel_path or "").strip().replace("\\", "/").lstrip("/")
        if clean.startswith(".connecto_tmp"):
            raise HTTPException(status_code=403, detail="Access to internal transfer staging is forbidden")
        target = (self.workspace_dir / clean).resolve()
        if not (target == self.workspace_dir or target.is_relative_to(self.workspace_dir)):
            raise HTTPException(status_code=403, detail="Path escapes authorized workspace")
        return target

    def rel_from_workspace(self, path: Path) -> str:
        rel = path.resolve().relative_to(self.workspace_dir)
        s = str(rel).replace("\\", "/")
        return "" if s == "." else s

    def collect_telemetry_snapshot(self, force_drives: bool = False) -> dict[str, Any]:
        cpu_pct = psutil.cpu_percent(interval=None)
        cpu_cores = psutil.cpu_percent(interval=None, percpu=True)
        vm = psutil.virtual_memory()
        disks = self.get_drives_cached(force=force_drives)

        bat = psutil.sensors_battery()
        battery_info = (
            {
                "percent": round(float(bat.percent), 1),
                "plugged": bool(bat.power_plugged),
                "secs_left": int(bat.secsleft) if bat.secsleft not in (psutil.POWER_TIME_UNLIMITED, psutil.POWER_TIME_UNKNOWN) else -1,
                "health": "Good" if bat is not None else "Unknown",
            }
            if bat is not None
            else None
        )

        now_mono = time.monotonic()
        now_net = psutil.net_io_counters()
        dt = max(0.2, now_mono - self._last_net_ts)
        up_bps = max(0, int((now_net.bytes_sent - self._last_net_io.bytes_sent) / dt))
        down_bps = max(0, int((now_net.bytes_recv - self._last_net_io.bytes_recv) / dt))
        self._last_net_io = now_net
        self._last_net_ts = now_mono

        processes = []
        for proc in psutil.process_iter(["pid", "name", "cpu_percent", "memory_info", "status"]):
            try:
                info = proc.info
                mem_mb = round((info["memory_info"].rss if info["memory_info"] else 0) / (1024 * 1024), 1)
                processes.append(
                    {
                        "pid": info["pid"],
                        "name": info["name"] or "unknown",
                        "cpu_percent": round(float(info["cpu_percent"] or 0.0), 1),
                        "memory_mb": mem_mb,
                        "status": info["status"] or "",
                    }
                )
            except (psutil.NoSuchProcess, psutil.AccessDenied):
                continue
        processes.sort(key=lambda p: (p["memory_mb"], p["cpu_percent"]), reverse=True)

        return {
            "cpu_name": self._cached_cpu_name,
            "cpu_percent": round(float(cpu_pct), 1),
            "cpu_cores": [round(float(c), 1) for c in cpu_cores],
            "ram_used_bytes": vm.used,
            "ram_total_bytes": vm.total,
            "ram_percent": round(float(vm.percent), 1),
            "disks": disks,
            "battery": battery_info,
            "network": {
                "up_bytes_per_sec": up_bps,
                "down_bytes_per_sec": down_bps,
                "total_sent_bytes": now_net.bytes_sent,
                "total_recv_bytes": now_net.bytes_recv,
            },
            "os_version": f"{platform.system()} {platform.release()} ({platform.version()})",
            "hostname": self.server_name,
            "local_ip": self.primary_ip,
            "uptime_seconds": max(0, int(time.time() - self._boot_time)),
            "relay_connected": self.relay_connected,
            "processes": processes[:25],
        }


def make_envelope(msg_type: str, payload: dict[str, Any]) -> dict[str, Any]:
    return {
        "v": PROTOCOL_VERSION,
        "type": msg_type,
        "id": str(uuid.uuid4()),
        "ts": int(time.time() * 1000),
        "payload": payload,
    }


def compute_file_sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        while True:
            chunk = f.read(256 * 1024)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


# ---------- Running Application Policy & Graceful Close ----------

def is_protected_process(pid: int, name: str, exe_path: Optional[str]) -> bool:
    if pid <= 4 or pid == os.getpid() or pid == os.getppid():
        return True
    low = (name or "").strip().lower()
    if low in PROTECTED_PROCESS_NAMES:
        return True
    if any(tok in low for tok in ("defender", "antivirus", "security", "kaspersky", "norton", "mcafee", "avast", "avg", "bitdefender", "crowdstrike", "sentinel", "connecto")):
        return True
    if exe_path:
        low_exe = exe_path.replace("/", "\\").lower()
        allow_utils = {"notepad.exe", "calc.exe", "mspaint.exe", "wordpad.exe"}
        if ("\\windows\\system32\\" in low_exe or "\\windows\\syswow64\\" in low_exe) and low not in allow_utils:
            return True
    return False


def list_running_applications() -> list[dict[str, Any]]:
    apps: list[dict[str, Any]] = []
    for proc in psutil.process_iter(["pid", "name", "exe", "cpu_percent", "memory_info", "status"]):
        try:
            info = proc.info
            pid = int(info["pid"])
            proc_name = info["name"] or "unknown"
            exe_path = info.get("exe")
            if is_protected_process(pid, proc_name, exe_path):
                continue
            mem_mb = round((info["memory_info"].rss if info["memory_info"] else 0) / (1024 * 1024), 1)
            if mem_mb < 1.0 and sys.platform == "win32":
                continue
            low = proc_name.lower()
            friendly = FRIENDLY_APP_NAMES.get(low, proc_name.removesuffix(".exe"))
            apps.append(
                {
                    "pid": pid,
                    "app_name": friendly,
                    "process_name": proc_name,
                    "cpu_percent": round(float(info.get("cpu_percent") or 0.0), 1),
                    "memory_mb": mem_mb,
                    "status": info.get("status") or "running",
                    "can_close": True,
                }
            )
        except (psutil.NoSuchProcess, psutil.AccessDenied):
            continue
    apps.sort(key=lambda a: (a["memory_mb"], a["cpu_percent"]), reverse=True)
    return apps[:60]


def graceful_close_process(pid: int, expected_name: str) -> tuple[bool, str]:
    try:
        proc = psutil.Process(pid)
        actual_name = proc.name()
        exe_path = None
        try:
            exe_path = proc.exe()
        except (psutil.AccessDenied, psutil.NoSuchProcess):
            pass
    except psutil.NoSuchProcess:
        return False, "Application is no longer running."
    except psutil.AccessDenied:
        return False, "Permission denied inspecting process."

    if actual_name.lower() != expected_name.lower():
        return False, "Process name mismatch for PID; close aborted for safety."
    if is_protected_process(pid, actual_name, exe_path):
        return False, "Blocked: Windows system, security, and CONNECTO processes cannot be closed remotely."

    if sys.platform == "win32":
        try:
            import ctypes
            from ctypes import wintypes

            WM_CLOSE = 0x0010
            user32 = ctypes.windll.user32
            closed_windows = 0

            @ctypes.WINFUNCTYPE(wintypes.BOOL, wintypes.HWND, wintypes.LPARAM)
            def _enum_cb(hwnd, _lparam):
                nonlocal closed_windows
                win_pid = wintypes.DWORD()
                user32.GetWindowThreadProcessId(hwnd, ctypes.byref(win_pid))
                if win_pid.value == pid and user32.IsWindowVisible(hwnd):
                    user32.PostMessageW(hwnd, WM_CLOSE, 0, 0)
                    closed_windows += 1
                return True

            user32.EnumWindows(_enum_cb, 0)
            if closed_windows > 0:
                return True, f"Sent graceful close (WM_CLOSE) to {closed_windows} window(s) of {actual_name}."
            return False, f"No visible window found for {actual_name}. Force termination is disabled."
        except Exception as exc:
            return False, f"Graceful close failed: {exc}"
    else:
        proc.terminate()
        return True, f"Sent graceful terminate signal (SIGTERM) to {actual_name} (PID {pid})."


# ---------- Command Execution Helper ----------

async def execute_allowlisted_command(
    state: ConnectoServerState,
    device_id: str,
    command_id: str,
    script_name: Optional[str] = None,
    args: Optional[list[str]] = None,
) -> dict[str, Any]:
    exec_id = str(uuid.uuid4())
    start = time.monotonic()

    if command_id == "run_workspace_script":
        if not script_name or not re.fullmatch(r"[A-Za-z0-9_\-\.]+\.py", script_name):
            raise HTTPException(status_code=400, detail="Invalid workspace Python script name")
        script_path = state.resolve_safe_path(script_name)
        if not script_path.is_file():
            raise HTTPException(status_code=404, detail=f"Workspace script '{script_name}' not found")

        approved = await state.ask_laptop_approval(
            f"[SCRIPT EXECUTION REQUEST]\nDevice: {device_id}\nScript: {script_name}\nArgs: {args or []}"
        )
        if not approved:
            log_audit("script_rejected", device_id, f"script={script_name}")
            return {
                "exec_id": exec_id,
                "command_id": command_id,
                "status": "rejected",
                "exit_code": -1,
                "stdout": "",
                "stderr": "Rejected by Windows user.",
                "duration_ms": int((time.monotonic() - start) * 1000),
            }

        safe_args = [a for a in (args or []) if len(a) <= 128][:5]
        cmd = [sys.executable, str(script_path), *safe_args]
        res = await run_subprocess_safe(cmd, cwd=state.workspace_dir)
        log_audit("script_executed", device_id, f"script={script_name} exit={res['exit_code']}")
        record = {"exec_id": exec_id, "command_id": f"script:{script_name}", **res}
        state.command_history.appendleft({"ts": int(time.time() * 1000), **record})
        return record

    spec = PREDEFINED_COMMANDS.get(command_id)
    if spec is None:
        raise HTTPException(status_code=400, detail=f"Unsupported or disallowed command: {command_id}")

    if spec["sensitive"] and state.settings.get("require_sensitive_command_approval", True):
        approved = await state.ask_laptop_approval(
            f"[SENSITIVE COMMAND REQUEST]\nDevice: {device_id}\nCommand: {spec['name']} ({command_id})"
        )
        if not approved:
            log_audit("command_rejected", device_id, f"command={command_id}")
            return {
                "exec_id": exec_id,
                "command_id": command_id,
                "status": "rejected",
                "exit_code": -1,
                "stdout": "",
                "stderr": "Rejected by Windows user.",
                "duration_ms": int((time.monotonic() - start) * 1000),
            }

    if command_id == "sys_info":
        boot = datetime.datetime.fromtimestamp(psutil.boot_time()).strftime("%Y-%m-%d %H:%M:%S")
        out = {
            "hostname": state.server_name,
            "os": f"{platform.system()} {platform.release()} ({platform.version()})",
            "machine": platform.machine(),
            "python": platform.python_version(),
            "boot_time": boot,
            "cpu_count_logical": psutil.cpu_count(logical=True),
            "ram_gb": round(psutil.virtual_memory().total / (1024 ** 3), 2),
        }
        res = {"status": "completed", "exit_code": 0, "stdout": json.dumps(out, indent=2), "stderr": "", "duration_ms": int((time.monotonic() - start) * 1000)}
    elif command_id == "net_ipconfig":
        if sys.platform == "win32":
            res = await run_subprocess_safe(["ipconfig", "/all"])
        else:
            res = {"status": "completed", "exit_code": 0, "stdout": json.dumps(detect_network_interfaces(), indent=2), "stderr": "", "duration_ms": int((time.monotonic() - start) * 1000)}
    elif command_id == "net_ping_gateway":
        flag = "-n" if sys.platform == "win32" else "-c"
        res = await run_subprocess_safe(["ping", flag, "2", "127.0.0.1"])
    elif command_id == "disk_health":
        snap = state.collect_telemetry_snapshot()["disks"]
        res = {"status": "completed", "exit_code": 0, "stdout": json.dumps(snap, indent=2), "stderr": "", "duration_ms": int((time.monotonic() - start) * 1000)}
    elif command_id == "uptime":
        uptime_secs = int(time.time() - psutil.boot_time())
        hrs, rem = divmod(uptime_secs, 3600)
        mins, secs = divmod(rem, 60)
        res = {"status": "completed", "exit_code": 0, "stdout": f"Uptime: {hrs}h {mins}m {secs}s", "stderr": "", "duration_ms": int((time.monotonic() - start) * 1000)}
    elif command_id == "process_snapshot":
        procs = state.collect_telemetry_snapshot()["processes"][:15]
        lines = [f"{p['pid']:>6}  {p['memory_mb']:>7.1f} MB  {p['cpu_percent']:>5.1f}%  {p['name']}" for p in procs]
        res = {"status": "completed", "exit_code": 0, "stdout": "\n".join(lines), "stderr": "", "duration_ms": int((time.monotonic() - start) * 1000)}
    elif command_id == "flush_dns":
        if sys.platform == "win32":
            res = await run_subprocess_safe(["ipconfig", "/flushdns"])
        else:
            res = {"status": "completed", "exit_code": 0, "stdout": "DNS cache flush is Windows-specific (simulated no-op on non-Windows host).", "stderr": "", "duration_ms": 1}
    elif command_id == "lock_screen":
        if sys.platform == "win32":
            res = await run_subprocess_safe(["rundll32.exe", "user32.dll,LockWorkStation"])
        else:
            res = {"status": "completed", "exit_code": 0, "stdout": "Workstation lock is Windows-specific.", "stderr": "", "duration_ms": 1}
    else:
        raise HTTPException(status_code=400, detail="Unknown command")

    log_audit("command_executed", device_id, f"command={command_id} exit={res['exit_code']}")
    record = {"exec_id": exec_id, "command_id": command_id, **res}
    state.command_history.appendleft({"ts": int(time.time() * 1000), **record})
    return record


async def run_subprocess_safe(argv: list[str], cwd: Optional[Path] = None) -> dict[str, Any]:
    start = time.monotonic()
    try:
        proc = await asyncio.create_subprocess_exec(
            *argv,
            cwd=str(cwd) if cwd else None,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.PIPE,
        )
        try:
            stdout_b, stderr_b = await asyncio.wait_for(proc.communicate(), timeout=COMMAND_TIMEOUT_SECONDS)
            return {
                "status": "completed",
                "exit_code": proc.returncode or 0,
                "stdout": stdout_b.decode("utf-8", errors="replace")[:32_000],
                "stderr": stderr_b.decode("utf-8", errors="replace")[:16_000],
                "duration_ms": int((time.monotonic() - start) * 1000),
            }
        except asyncio.TimeoutError:
            proc.kill()
            return {
                "status": "error",
                "exit_code": -1,
                "stdout": "",
                "stderr": f"Command timed out after {COMMAND_TIMEOUT_SECONDS}s",
                "duration_ms": int((time.monotonic() - start) * 1000),
            }
    except Exception as exc:
        return {
            "status": "error",
            "exit_code": -1,
            "stdout": "",
            "stderr": str(exc),
            "duration_ms": int((time.monotonic() - start) * 1000),
        }


# ---------- FastAPI Application Factory ----------

def create_app(state: ConnectoServerState) -> FastAPI:
    app = FastAPI(title="CONNECTO Server", version=APP_VERSION, docs_url=None, redoc_url=None)

    @app.middleware("http")
    async def local_network_guard(request: Request, call_next):
        client_ip = request.client.host if request.client else None
        is_loopback = client_ip in ("127.0.0.1", "::1", "::ffff:127.0.0.1", "testclient", None)
        if is_loopback and request.headers.get("x-connecto-relay") == "1":
            request.scope["connecto_via_relay"] = True
            return await call_next(request)
        if not is_private_client_ip(client_ip):
            state.logger.warning(f"Blocked non-LAN HTTP request from {client_ip}")
            return JSONResponse(
                status_code=403,
                content={"error": "forbidden_network", "message": "CONNECTO accepts local network connections only."},
            )
        return await call_next(request)

    async def require_auth(
        authorization: Optional[str] = Header(default=None),
        x_device_id: Optional[str] = Header(default=None),
    ) -> tuple[str, dict[str, Any]]:
        token = None
        if authorization and authorization.lower().startswith("bearer "):
            token = authorization[7:].strip()
        record = state.verify_device_token(x_device_id, token)
        return x_device_id or "", record

    @app.get("/api/v1/health")
    async def health():
        return {
            "service": "connecto",
            "protocol_version": PROTOCOL_VERSION,
            "app_version": APP_VERSION,
            "server_name": state.server_name,
            "ip": state.primary_ip,
            "port": state.port,
            "tls": True,
            "cert_sha256": state.cert_sha256,
        }

    @app.post("/api/v1/pair/request")
    async def pair_request(request: Request, body: PairRequestBody):
        client_ip = request.client.host if request.client else "unknown"
        state.check_rate_limit(client_ip)
        if body.protocol_version != PROTOCOL_VERSION:
            raise HTTPException(status_code=400, detail=f"Protocol mismatch. Server expects {PROTOCOL_VERSION}")

        request_id = str(uuid.uuid4())
        qr_match = bool(body.pairing_code and hmac.compare_digest(body.pairing_code.strip(), state.pairing_pin))
        verification_code = body.pairing_code.strip() if qr_match else state.pairing_pin

        entry = {
            "request_id": request_id,
            "device_id": body.device_id,
            "device_name": body.device_name,
            "device_model": body.device_model,
            "public_key_spki_b64": body.public_key_spki_b64 or "",
            "key_fingerprint": body.key_fingerprint or "",
            "client_ip": client_ip,
            "qr_verified": qr_match,
            "verification_code": verification_code,
            "status": "pending",
            "created_at": time.monotonic(),
            "auth_token": None,
            "refresh_token": None,
        }
        state.pending_pairings[request_id] = entry
        state.logger.info(
            f"Pairing request {request_id[:8]} from '{body.device_name}' ({body.device_model}) @ {client_ip} (QR matched={qr_match})"
        )

        async def _prompt_worker():
            tag = "QR-VERIFIED PAIRING REQUEST" if qr_match else "NEW PAIRING REQUEST"
            fp_disp = format_fingerprint_short(entry.get("key_fingerprint", ""))
            msg = (
                f"[{tag}]\n"
                f"Android Device: {body.device_name} ({body.device_model})\n"
                f"Device ID: {body.device_id}\n"
                f"Public Key FP: {fp_disp}\n"
                f"IP Address: {client_ip}\n"
                f"Pairing Code: {verification_code}"
            )
            approved = await state.ask_laptop_approval(
                msg,
                timeout=PAIR_TTL_SECONDS - 2,
                approval_kind="pairing",
                meta={
                    "request_id": request_id,
                    "device_id": body.device_id,
                    "device_name": body.device_name,
                    "device_model": body.device_model,
                    "key_fingerprint": fp_disp,
                    "client_ip": client_ip,
                    "verification_code": verification_code,
                    "qr_verified": qr_match,
                },
            )
            if entry["status"] != "pending":
                return
            if approved:
                issued = issue_session_tokens()
                now_ms = int(time.time() * 1000)
                spki_norm, fp_hex = "", ""
                if entry.get("public_key_spki_b64"):
                    try:
                        spki_norm, fp_hex = compute_spki_fingerprint(entry["public_key_spki_b64"])
                    except Exception:
                        pass
                state.paired_devices[body.device_id] = {
                    "device_id": body.device_id,
                    "device_name": body.device_name,
                    "device_model": body.device_model,
                    "token_hash": issued["access_token_hash"],
                    "token_expires_at": issued["access_expires_at"],
                    "refresh_token_hash": issued["refresh_token_hash"],
                    "refresh_expires_at": issued["refresh_expires_at"],
                    "public_key_spki_b64": spki_norm,
                    "key_fingerprint": fp_hex,
                    "revoked": False,
                    "vip_wake_allowed": False,
                    "emergency_control_allowed": False,
                    "last_wake_request": 0,
                    "paired_at": now_ms,
                    "last_seen": now_ms,
                    "last_ip": client_ip,
                    "connection_type": "Remote" if request.scope.get("connecto_via_relay") else "Local",
                    "permissions": dict(DEFAULT_INITIAL_SCOPES),
                }
                state._save_paired_devices()
                state.emit_gui_event("devices_changed", {"device_id": body.device_id})
                entry["auth_token"] = issued["access_token"]
                entry["refresh_token"] = issued["refresh_token"]
                entry["status"] = "approved"
                state.refresh_pairing_pin()
                log_audit("pair_approved", body.device_id, f"name={body.device_name} ip={client_ip} fp={fp_hex[:12]}")
                state.logger.info(f"Approved device '{body.device_name}' ({body.device_id})")
            else:
                entry["status"] = "rejected"
                log_audit("pair_rejected", body.device_id, f"name={body.device_name} ip={client_ip}")
                state.logger.info(f"Rejected pairing from '{body.device_name}'")

        asyncio.create_task(_prompt_worker())
        return {
            "request_id": request_id,
            "verification_code": verification_code,
            "qr_verified": qr_match,
            "status": "pending",
            "expires_in": PAIR_TTL_SECONDS,
        }

    @app.get("/api/v1/pair/status/{request_id}")
    async def pair_status(request_id: str):
        entry = state.pending_pairings.get(request_id)
        if not entry:
            raise HTTPException(status_code=404, detail="Pairing request not found")
        if entry["status"] == "pending" and (time.monotonic() - entry["created_at"]) > PAIR_TTL_SECONDS:
            entry["status"] = "expired"
        resp: dict[str, Any] = {
            "request_id": request_id,
            "status": entry["status"],
            "server_name": state.server_name,
            "cert_sha256": state.cert_sha256,
        }
        if entry["status"] == "approved" and entry.get("auth_token"):
            resp["auth_token"] = entry["auth_token"]
            resp["refresh_token"] = entry.get("refresh_token")
            entry["auth_token"] = None  # deliver once
            entry["refresh_token"] = None
        return resp

    @app.get("/api/v1/pair/verify")
    async def pair_verify(auth: tuple[str, dict[str, Any]] = Depends(require_auth)):
        device_id, record = auth
        return {
            "authorized": True,
            "device_id": device_id,
            "server_name": state.server_name,
            "windows_version": f"{platform.system()} {platform.release()}",
            "workspace_dir": str(state.workspace_dir),
            "paired_at": record.get("paired_at"),
        }

    # ----- File Browser & Two-Way Chunked Transfer -----

    @app.get("/api/v1/files/list")
    async def files_list(
        path: str = Query(default=""),
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        target = state.resolve_safe_path(path)
        if not target.exists() or not target.is_dir():
            raise HTTPException(status_code=404, detail="Directory not found")
        entries = []
        for item in sorted(target.iterdir(), key=lambda p: (not p.is_dir(), p.name.lower())):
            if item.name.startswith(".connecto_tmp"):
                continue
            try:
                st = item.stat()
                entries.append(
                    {
                        "name": item.name,
                        "path": state.rel_from_workspace(item),
                        "is_dir": item.is_dir(),
                        "size": 0 if item.is_dir() else st.st_size,
                        "modified_ts": int(st.st_mtime * 1000),
                    }
                )
            except OSError:
                continue
        rel = state.rel_from_workspace(target)
        parent = "" if not rel else str(Path(rel).parent).replace("\\", "/")
        if parent == ".":
            parent = ""
        return {
            "current_path": rel,
            "parent_path": parent,
            "workspace_root": str(state.workspace_dir),
            "entries": entries,
        }

    @app.post("/api/v1/files/mkdir")
    async def files_mkdir(
        body: MkdirBody,
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        target = state.resolve_safe_path(body.path)
        target.mkdir(parents=True, exist_ok=True)
        rel = state.rel_from_workspace(target)
        log_audit("mkdir", device_id, f"path={rel}")
        return {"created": True, "path": rel}

    @app.post("/api/v1/files/rename")
    async def files_rename(
        body: RenameBody,
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        if "/" in body.new_name or "\\" in body.new_name or body.new_name in (".", ".."):
            raise HTTPException(status_code=400, detail="Invalid target filename")
        src = state.resolve_safe_path(body.old_path)
        if not src.exists():
            raise HTTPException(status_code=404, detail="Source item not found")
        if src == state.workspace_dir:
            raise HTTPException(status_code=403, detail="Cannot rename workspace root")
        dst = (src.parent / body.new_name).resolve()
        if not dst.is_relative_to(state.workspace_dir):
            raise HTTPException(status_code=403, detail="Target escapes workspace")
        if dst.exists():
            raise HTTPException(status_code=409, detail="Destination name already exists")
        src.rename(dst)
        new_rel = state.rel_from_workspace(dst)
        log_audit("rename", device_id, f"from={body.old_path} to={new_rel}")
        return {"renamed": True, "path": new_rel}

    @app.delete("/api/v1/files/delete")
    async def files_delete(
        path: str = Query(..., min_length=1),
        permanent: bool = Query(default=False),
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        state.require_vip_scope(device_id, "file_delete")
        target = state.resolve_safe_path(path)
        if target == state.workspace_dir:
            raise HTTPException(status_code=403, detail="Cannot delete workspace root")
        if not target.exists():
            raise HTTPException(status_code=404, detail="Target not found")
        if not permanent:
            ok, msg = await asyncio.to_thread(move_to_recycle_bin, target, state.workspace_dir)
            if not ok:
                raise HTTPException(status_code=500, detail=msg)
            log_audit("delete_recycle", device_id, f"path={path} info={msg}")
            return {"deleted": True, "recycled": True, "path": path, "message": msg}
        if target.is_dir():
            shutil.rmtree(target)
        else:
            target.unlink()
        log_audit("delete_permanent", device_id, f"path={path}")
        return {"deleted": True, "recycled": False, "path": path}

    @app.post("/api/v1/files/upload/init")
    async def upload_init(
        body: UploadInitBody,
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        max_bytes = int(state.settings.get("max_upload_size_mb", 4096)) * 1024 * 1024
        if body.total_bytes > max_bytes:
            raise HTTPException(status_code=413, detail="File exceeds configured maximum upload size")

        clean_name = Path(body.filename).name
        if not clean_name or clean_name in (".", ".."):
            raise HTTPException(status_code=400, detail="Invalid filename")
        target_dir = state.resolve_safe_path(body.target_dir)
        target_dir.mkdir(parents=True, exist_ok=True)

        # Disk space safeguard
        free_bytes = shutil.disk_usage(target_dir).free
        if body.total_bytes + 1024 * 1024 > free_bytes:
            raise HTTPException(
                status_code=507,
                detail=f"Insufficient disk space on Windows PC (free: {free_bytes // (1024 * 1024)} MB).",
            )

        # Never overwrite silently when conflict_policy == "ask"
        existing_dest = target_dir / clean_name
        if existing_dest.exists() and body.conflict_policy == "ask":
            raise HTTPException(
                status_code=409,
                detail=f"File '{clean_name}' already exists in '{state.rel_from_workspace(target_dir) or 'workspace'}'.",
            )

        tid = body.transfer_id or str(uuid.uuid4())
        stage_dir = state.tmp_dir / tid
        stage_dir.mkdir(parents=True, exist_ok=True)
        part_path = stage_dir / "payload.part"
        meta_path = stage_dir / "meta.json"

        received_bytes = 0
        if part_path.exists() and meta_path.exists():
            try:
                old_meta = json.loads(meta_path.read_text(encoding="utf-8"))
                if old_meta.get("sha256") == body.sha256 and old_meta.get("total_bytes") == body.total_bytes:
                    received_bytes = part_path.stat().st_size
            except Exception:
                received_bytes = 0
        if received_bytes == 0:
            part_path.write_bytes(b"")

        meta = {
            "transfer_id": tid,
            "device_id": device_id,
            "filename": clean_name,
            "target_dir": state.rel_from_workspace(target_dir),
            "total_bytes": body.total_bytes,
            "sha256": body.sha256.lower(),
            "chunk_size": body.chunk_size,
            "conflict_policy": body.conflict_policy,
            "part_path": str(part_path),
        }
        meta_path.write_text(json.dumps(meta), encoding="utf-8")
        state.active_uploads[tid] = meta
        return {
            "transfer_id": tid,
            "received_bytes": received_bytes,
            "chunk_size": body.chunk_size,
        }

    @app.put("/api/v1/files/upload/chunk")
    @app.put("/api/v1/fs/upload/chunk")
    async def upload_chunk(
        request: Request,
        transfer_id: str = Query(...),
        offset: int = Query(..., ge=0),
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        meta = state.active_uploads.get(transfer_id)
        if not meta:
            meta_file = state.tmp_dir / transfer_id / "meta.json"
            if meta_file.exists():
                meta = json.loads(meta_file.read_text(encoding="utf-8"))
                state.active_uploads[transfer_id] = meta
            else:
                raise HTTPException(status_code=404, detail="Upload session not found")

        part_path = Path(meta["part_path"])
        body_bytes = await request.body()

        def _write_chunk() -> int:
            with part_path.open("r+b") as f:
                f.seek(offset)
                f.write(body_bytes)
            return part_path.stat().st_size

        new_size = await asyncio.to_thread(_write_chunk)
        await state.broadcast_ws(
            "transfer_progress",
            {
                "transfer_id": transfer_id,
                "filename": meta["filename"],
                "direction": "phone_to_pc",
                "bytes_transferred": new_size,
                "total_bytes": meta["total_bytes"],
                "status": "in_progress",
            },
        )
        return {"received_bytes": new_size, "total_bytes": meta["total_bytes"]}

    @app.post("/api/v1/files/upload/complete")
    async def upload_complete(
        transfer_id: str = Query(...),
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        meta = state.active_uploads.get(transfer_id)
        if not meta:
            meta_file = state.tmp_dir / transfer_id / "meta.json"
            if meta_file.exists():
                meta = json.loads(meta_file.read_text(encoding="utf-8"))
            else:
                raise HTTPException(status_code=404, detail="Upload session not found")

        part_path = Path(meta["part_path"])
        if not part_path.exists():
            raise HTTPException(status_code=404, detail="Partial upload missing")

        actual_size = part_path.stat().st_size
        if actual_size != meta["total_bytes"]:
            raise HTTPException(
                status_code=400,
                detail=f"Size mismatch: received {actual_size}, expected {meta['total_bytes']}",
            )

        actual_sha = await asyncio.to_thread(compute_file_sha256, part_path)
        if not hmac.compare_digest(actual_sha.lower(), meta["sha256"].lower()):
            raise HTTPException(
                status_code=400,
                detail=f"SHA-256 verification failed (expected {meta['sha256']}, got {actual_sha})",
            )

        dest_dir = state.resolve_safe_path(meta["target_dir"])
        dest_dir.mkdir(parents=True, exist_ok=True)
        candidate = dest_dir / meta["filename"]
        policy = meta.get("conflict_policy", "rename")
        if candidate.exists():
            if policy == "replace":
                candidate.unlink()
            else:
                stem = candidate.stem
                suffix = candidate.suffix
                idx = 1
                while candidate.exists():
                    candidate = dest_dir / f"{stem}_{idx}{suffix}"
                    idx += 1

        shutil.move(str(part_path), str(candidate))
        shutil.rmtree(state.tmp_dir / transfer_id, ignore_errors=True)
        state.active_uploads.pop(transfer_id, None)

        rel_saved = state.rel_from_workspace(candidate)
        log_audit("file_uploaded", device_id, f"path={rel_saved} bytes={actual_size} sha256={actual_sha}")
        await state.broadcast_ws(
            "transfer_progress",
            {
                "transfer_id": transfer_id,
                "filename": candidate.name,
                "direction": "phone_to_pc",
                "bytes_transferred": actual_size,
                "total_bytes": actual_size,
                "status": "completed",
                "sha256": actual_sha,
            },
        )
        return {"saved_path": rel_saved, "size": actual_size, "sha256": actual_sha}

    @app.post("/api/v1/files/upload/cancel")
    @app.post("/api/v1/fs/upload/cancel")
    async def upload_cancel(
        transfer_id: str = Query(...),
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        state.active_uploads.pop(transfer_id, None)
        shutil.rmtree(state.tmp_dir / transfer_id, ignore_errors=True)
        return {"cancelled": True, "transfer_id": transfer_id}

    @app.get("/api/v1/files/info")
    async def file_info(
        path: str = Query(..., min_length=1),
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        target = state.resolve_safe_path(path)
        if not target.is_file():
            raise HTTPException(status_code=404, detail="File not found")
        sha = await asyncio.to_thread(compute_file_sha256, target)
        mime, _ = mimetypes.guess_type(target.name)
        return {
            "name": target.name,
            "path": state.rel_from_workspace(target),
            "size": target.stat().st_size,
            "sha256": sha,
            "mime_type": mime or "application/octet-stream",
        }

    @app.get("/api/v1/files/download")
    async def file_download(
        request: Request,
        path: str = Query(..., min_length=1),
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        target = state.resolve_safe_path(path)
        if not target.is_file():
            raise HTTPException(status_code=404, detail="File not found")

        file_size = target.stat().st_size
        range_header = request.headers.get("range")
        start = 0
        end = file_size - 1
        status_code = 200

        if range_header and range_header.startswith("bytes="):
            spec = range_header[6:].strip()
            parts = spec.split("-", 1)
            if parts[0]:
                start = int(parts[0])
            if len(parts) > 1 and parts[1]:
                end = min(file_size - 1, int(parts[1]))
            if start >= file_size or start > end:
                raise HTTPException(status_code=416, detail="Requested range not satisfiable")
            status_code = 206

        content_length = max(0, end - start + 1)

        def _stream():
            remaining = content_length
            with target.open("rb") as f:
                f.seek(start)
                while remaining > 0:
                    chunk = f.read(min(DOWNLOAD_CHUNK_SIZE, remaining))
                    if not chunk:
                        break
                    remaining -= len(chunk)
                    yield chunk

        headers = {
            "Accept-Ranges": "bytes",
            "Content-Length": str(content_length),
            "Content-Disposition": f'attachment; filename="{target.name}"',
        }
        if status_code == 206:
            headers["Content-Range"] = f"bytes {start}-{end}/{file_size}"

        log_audit("file_download", device_id, f"path={path} start={start} len={content_length}")
        return StreamingResponse(_stream(), status_code=status_code, media_type="application/octet-stream", headers=headers)

    # ----- System Telemetry, Clipboard, Commands -----

    @app.get("/api/v1/system/snapshot")
    async def system_snapshot(auth: tuple[str, dict[str, Any]] = Depends(require_auth)):
        return state.collect_telemetry_snapshot()

    @app.post("/api/v1/clipboard")
    async def post_clipboard(
        body: ClipboardBody,
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        state.last_clipboard_text = body.text
        applied = set_windows_clipboard(body.text)
        state.logger.info(f"[CLIPBOARD FROM PHONE] ({len(body.text)} chars, os_clipboard={applied}): {body.text[:120]}")
        log_audit("clipboard_from_phone", device_id, f"chars={len(body.text)}")
        return {"received": True, "applied_to_os_clipboard": applied}

    @app.get("/api/v1/clipboard")
    async def get_clipboard(auth: tuple[str, dict[str, Any]] = Depends(require_auth)):
        os_text = get_windows_clipboard()
        text = os_text if os_text is not None else state.last_clipboard_text
        return {"text": text, "source": "windows"}

    @app.post("/api/v1/text")
    async def post_text(
        body: TextMessageBody,
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, record = auth
        print(f"\n[MESSAGE FROM {record.get('device_name', device_id)}]: {body.text}\n", flush=True)
        log_audit("text_from_phone", device_id, f"chars={len(body.text)}")
        return {"delivered": True}

    @app.get("/api/v1/commands/list")
    async def commands_list(auth: tuple[str, dict[str, Any]] = Depends(require_auth)):
        scripts = [
            {
                "name": p.name,
                "size": p.stat().st_size,
                "modified_ts": int(p.stat().st_mtime * 1000),
            }
            for p in sorted(state.workspace_dir.glob("*.py"))
            if p.is_file()
        ]
        commands = [
            {"id": cid, **spec} for cid, spec in PREDEFINED_COMMANDS.items()
        ]
        return {
            "commands": commands,
            "scripts": scripts,
            "history": list(state.command_history),
        }

    @app.post("/api/v1/commands/execute")
    async def commands_execute(
        body: CommandExecBody,
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        return await execute_allowlisted_command(
            state, device_id, body.command_id, body.script_name, body.args
        )

    # ----- V2 Security Passphrase, Challenge-Response, Trusted Devices -----

    @app.get("/api/v1/security/status")
    async def security_status(auth: tuple[str, dict[str, Any]] = Depends(require_auth)):
        active_paired = sum(1 for r in state.paired_devices.values() if not r.get("revoked", False))
        return {
            "passphrase_configured": state.has_passphrase(),
            "kdf": state.security_config.get("kdf", "none"),
            "trusted_device_count": active_paired,
            "relay_enabled": bool(state.settings.get("relay_enabled", False)),
            "relay_connected": state.relay_connected,
            "relay_url": state.settings.get("relay_url", ""),
            "relay_id": state.settings.get("relay_id", ""),
            "stun_url": state.settings.get("stun_url", ""),
            "turn_url": state.settings.get("turn_url", ""),
            "turn_username": state.settings.get("turn_username", ""),
            "wake_port": int(state.settings.get("wake_port", 8767)),
            "emergency_port": int(state.settings.get("emergency_port", 8769)),
            "chrome_tabs_enabled": bool(state.settings.get("chrome_tabs_enabled", False)),
            "chrome_include_incognito": bool(state.settings.get("chrome_include_incognito", False)),
            "last_auth_metrics": dict(state.last_auth_metrics),
        }

    @app.post("/api/v1/security/passphrase")
    async def set_security_passphrase(
        body: PassphraseSetBody,
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        if state.has_passphrase():
            if not body.current_passphrase or not state.verify_raw_passphrase(body.current_passphrase):
                raise HTTPException(status_code=401, detail="Current security passphrase is incorrect.")
        res = state.set_passphrase(body.new_passphrase)
        log_audit("passphrase_updated", device_id, f"kdf={res.get('kdf')} ms={res.get('kdf_ms')}")
        return {"updated": True, "passphrase_configured": True, **res}

    @app.post("/api/v1/auth/challenge")
    async def auth_challenge(request: Request, body: AuthChallengeBody):
        client_ip = request.client.host if request.client else "unknown"
        client_key = f"relay:{body.device_id}" if request.scope.get("connecto_via_relay") else client_ip
        return state.create_auth_challenge(client_key, body.device_id)

    @app.post("/api/v1/auth/verify")
    async def auth_verify(request: Request, body: AuthVerifyBody):
        client_ip = request.client.host if request.client else "unknown"
        client_key = f"relay:{body.device_id}" if request.scope.get("connecto_via_relay") else client_ip
        return state.verify_auth_challenge(
            client_key=client_key,
            device_id=body.device_id,
            device_name=body.device_name,
            device_model=body.device_model,
            nonce=body.nonce,
            proof_hmac=body.proof_hmac,
            public_key_spki_b64=body.public_key_spki_b64,
        )

    @app.post("/api/v1/auth/refresh")
    async def auth_refresh(body: RefreshTokenBody):
        return state.refresh_session_token(body.device_id, body.refresh_token)

    @app.post("/api/v1/auth/reverify")
    async def auth_reverify(
        request: Request,
        body: AuthReverifyBody,
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, record = auth
        if not state.has_passphrase():
            return {"verified": True, "passphrase_configured": False}
        client_ip = request.client.host if request.client else "unknown"
        client_key = f"relay:{device_id}" if request.scope.get("connecto_via_relay") else client_ip
        state.check_auth_lockout(client_key)
        chal = state.pending_challenges.pop(body.nonce, None)
        if not chal or chal["device_id"] != device_id or time.monotonic() > chal["expires_at"]:
            state.record_auth_failure(client_key)
            raise HTTPException(status_code=401, detail="Re-authentication challenge expired.")
        verifier_bytes = bytes.fromhex(state.security_config["verifier_hex"])
        expected_hmac = hmac.new(verifier_bytes, f"{body.nonce}:{device_id}".encode("utf-8"), hashlib.sha256).hexdigest()
        if not hmac.compare_digest(expected_hmac, body.proof_hmac.lower()):
            state.record_auth_failure(client_key)
            raise HTTPException(status_code=401, detail="Wrong security passphrase.")
        ttl_hours = max(1, int(state.settings.get("token_ttl_hours", DEFAULT_TOKEN_TTL_HOURS)))
        record["token_expires_at"] = int(time.time() * 1000) + ttl_hours * 3600 * 1000
        state._save_paired_devices()
        log_audit("auth_reverify", device_id, "step-up verified")
        return {"verified": True, "passphrase_configured": True, "expires_at": record["token_expires_at"]}

    @app.get("/api/v1/devices/list")
    async def devices_list(auth: tuple[str, dict[str, Any]] = Depends(require_auth)):
        items = []
        for did, rec in state.paired_devices.items():
            if rec.get("revoked", False):
                continue
            items.append(
                {
                    "device_id": did,
                    "device_name": rec.get("device_name", "Android"),
                    "device_model": rec.get("device_model", ""),
                    "key_fingerprint": rec.get("key_fingerprint", ""),
                    "vip_wake_allowed": bool(rec.get("vip_wake_allowed", False)),
                    "emergency_control_allowed": bool(rec.get("emergency_control_allowed", False)),
                    "last_wake_request": int(rec.get("last_wake_request", 0) or 0),
                    "permissions": state.get_device_permissions(did),
                    "paired_at": rec.get("paired_at", 0),
                    "last_seen": rec.get("last_seen", 0),
                    "connection_type": rec.get("connection_type", "Local"),
                    "online": state.is_device_online(did),
                }
            )
        return {"devices": items}

    @app.post("/api/v1/devices/revoke")
    async def devices_revoke(
        body: DeviceRevokeBody,
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        caller_id, _ = auth
        revoked = await state.revoke_device(body.device_id)
        log_audit("remote_revoke", caller_id, f"target={body.device_id} revoked={revoked}")
        return {"revoked": revoked}

    @app.post("/api/v1/security/relay")
    async def configure_relay(
        body: RelayConfigBody,
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        state.settings["relay_enabled"] = body.relay_enabled
        state.settings["relay_url"] = body.relay_url.strip()
        state.settings["relay_id"] = body.relay_id.strip()
        if body.relay_secret:
            state.settings["relay_secret"] = body.relay_secret.strip()
        if body.stun_url:
            state.settings["stun_url"] = body.stun_url.strip()
        else:
            state.settings["stun_url"] = ""
        state.settings["turn_url"] = body.turn_url.strip()
        state.settings["turn_username"] = body.turn_username.strip()
        if body.turn_credential:
            state.settings["turn_credential"] = body.turn_credential.strip()
        SETTINGS_PATH.write_text(json.dumps(state.settings, indent=2), encoding="utf-8")
        log_audit("relay_config_updated", device_id, f"enabled={body.relay_enabled}")
        return {"saved": True, "relay_enabled": body.relay_enabled}

    # ----- V3 Complete Multi-Drive Windows File Manager -----

    @app.get("/api/v1/fs/drives")
    async def fs_drives(
        force: bool = Query(default=False),
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        state.require_vip_scope(device_id, "file_view")
        drives = await asyncio.to_thread(state.get_drives_cached, force)
        return {
            "drives": drives,
            "workspace_dir": str(state.workspace_dir),
            "authorized_drives": list(state.settings.get("authorized_drives") or []),
        }

    @app.post("/api/v1/fs/authorized_drives")
    async def fs_set_authorized_drives(
        body: DrivesAuthBody,
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        state.require_vip_scope(device_id, "file_modify")
        cleaned = [d.strip() for d in body.authorized_drives if d.strip()]
        state.settings["authorized_drives"] = cleaned
        SETTINGS_PATH.write_text(json.dumps(state.settings, indent=2), encoding="utf-8")
        drives = await asyncio.to_thread(state.get_drives_cached, True)
        log_audit("authorized_drives_updated", device_id, f"drives={cleaned}")
        return {"saved": True, "drives": drives}

    @app.get("/api/v1/fs/list")
    async def fs_list(
        path: str = Query(default=""),
        offset: int = Query(default=0, ge=0),
        limit: int = Query(default=200, ge=1, le=500),
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        state.require_vip_scope(device_id, "file_view")
        auth_drives = list(state.settings.get("authorized_drives") or [])
        target = resolve_authorized_fs_path(state.workspace_dir, auth_drives, path, write_intent=False)
        return await asyncio.to_thread(list_directory_entries, target, state.workspace_dir, offset, limit)

    @app.post("/api/v1/fs/mkdir")
    async def fs_mkdir(
        body: MkdirBody,
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        state.require_vip_scope(device_id, "file_modify")
        leaf = Path(body.path).name
        if leaf:
            validate_entry_name(leaf)
        auth_drives = list(state.settings.get("authorized_drives") or [])
        target = resolve_authorized_fs_path(state.workspace_dir, auth_drives, body.path, write_intent=True)
        if target.exists():
            raise HTTPException(status_code=409, detail="Folder already exists")
        target.mkdir(parents=True, exist_ok=True)
        log_audit("fs_mkdir", device_id, f"path={target}")
        return {"created": True, "path": str(target)}

    @app.post("/api/v1/fs/create_file")
    async def fs_create_file(
        body: FsCreateFileBody,
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        state.require_vip_scope(device_id, "file_modify")
        leaf = Path(body.path).name
        validate_entry_name(leaf)
        auth_drives = list(state.settings.get("authorized_drives") or [])
        target = resolve_authorized_fs_path(state.workspace_dir, auth_drives, body.path, write_intent=True)
        ext = target.suffix.lower()
        if ext and ext not in SUPPORTED_NEW_FILE_EXTENSIONS:
            raise HTTPException(
                status_code=400,
                detail=f"New empty/text file creation supports: {', '.join(sorted(SUPPORTED_NEW_FILE_EXTENSIONS))}",
            )
        if target.exists() and body.conflict_policy == "ask":
            raise HTTPException(status_code=409, detail=f"File '{target.name}' already exists.")
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(body.content, encoding="utf-8")
        log_audit("fs_create_file", device_id, f"path={target}")
        return {"created": True, "path": str(target)}

    @app.post("/api/v1/fs/rename")
    async def fs_rename(
        body: FsRenameBody,
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        state.require_vip_scope(device_id, "file_modify")
        validate_entry_name(body.new_name)
        auth_drives = list(state.settings.get("authorized_drives") or [])
        src = resolve_authorized_fs_path(state.workspace_dir, auth_drives, body.old_path, write_intent=True)
        if not src.exists():
            raise HTTPException(status_code=404, detail="Source item not found")
        if src == state.workspace_dir:
            raise HTTPException(status_code=403, detail="Cannot rename workspace root")
        dst = resolve_authorized_fs_path(state.workspace_dir, auth_drives, str(src.parent / body.new_name), write_intent=True)
        if dst.exists():
            raise HTTPException(status_code=409, detail="Destination name already exists")
        src.rename(dst)
        log_audit("fs_rename", device_id, f"from={src} to={dst}")
        return {"renamed": True, "path": str(dst)}

    @app.post("/api/v1/fs/move")
    async def fs_move(
        body: FsMoveCopyBody,
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        state.require_vip_scope(device_id, "file_modify")
        auth_drives = list(state.settings.get("authorized_drives") or [])
        src = resolve_authorized_fs_path(state.workspace_dir, auth_drives, body.src_path, write_intent=True)
        dest_dir = resolve_authorized_fs_path(state.workspace_dir, auth_drives, body.dest_dir, write_intent=True)
        moved = await asyncio.to_thread(copy_or_move_entry, src, dest_dir, body.conflict_policy, True)
        log_audit("fs_move", device_id, f"from={src} to={moved}")
        return {"moved": True, "path": str(moved)}

    @app.post("/api/v1/fs/copy")
    async def fs_copy(
        body: FsMoveCopyBody,
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        state.require_vip_scope(device_id, "file_modify")
        auth_drives = list(state.settings.get("authorized_drives") or [])
        src = resolve_authorized_fs_path(state.workspace_dir, auth_drives, body.src_path, write_intent=False)
        dest_dir = resolve_authorized_fs_path(state.workspace_dir, auth_drives, body.dest_dir, write_intent=True)
        copied = await asyncio.to_thread(copy_or_move_entry, src, dest_dir, body.conflict_policy, False)
        log_audit("fs_copy", device_id, f"from={src} to={copied}")
        return {"copied": True, "path": str(copied)}

    @app.delete("/api/v1/fs/delete")
    async def fs_delete(
        path: str = Query(..., min_length=1),
        permanent: bool = Query(default=False),
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        state.require_vip_scope(device_id, "file_delete")
        auth_drives = list(state.settings.get("authorized_drives") or [])
        target = resolve_authorized_fs_path(state.workspace_dir, auth_drives, path, write_intent=True)
        if target == state.workspace_dir:
            raise HTTPException(status_code=403, detail="Cannot delete workspace root")
        if not target.exists():
            raise HTTPException(status_code=404, detail="Target not found")
        if not permanent:
            ok, msg = await asyncio.to_thread(move_to_recycle_bin, target, state.workspace_dir)
            if not ok:
                raise HTTPException(status_code=500, detail=msg)
            log_audit("fs_delete_recycle", device_id, f"path={target} info={msg}")
            return {"deleted": True, "recycled": True, "path": str(target), "message": msg}
        if target.is_dir():
            shutil.rmtree(target)
        else:
            target.unlink()
        log_audit("fs_delete_permanent", device_id, f"path={target}")
        return {"deleted": True, "recycled": False, "path": str(target)}

    @app.get("/api/v1/fs/search")
    async def fs_search(
        root: str = Query(default=""),
        query: str = Query(..., min_length=1, max_length=120),
        limit: int = Query(default=100, ge=1, le=200),
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        state.require_vip_scope(device_id, "file_view")
        auth_drives = list(state.settings.get("authorized_drives") or [])
        target = resolve_authorized_fs_path(state.workspace_dir, auth_drives, root, write_intent=False)
        items = await asyncio.to_thread(search_filesystem, target, query, limit)
        return {"root": str(target), "query": query, "entries": items}

    @app.get("/api/v1/fs/properties")
    async def fs_properties(
        path: str = Query(..., min_length=1),
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        state.require_vip_scope(device_id, "file_view")
        auth_drives = list(state.settings.get("authorized_drives") or [])
        target = resolve_authorized_fs_path(state.workspace_dir, auth_drives, path, write_intent=False)
        if not target.exists():
            raise HTTPException(status_code=404, detail="Item not found")
        st = target.stat()
        is_dir = target.is_dir()
        sha = None if is_dir or st.st_size > 64 * 1024 * 1024 else await asyncio.to_thread(compute_file_sha256, target)
        mime, _ = (None, None) if is_dir else mimetypes.guess_type(target.name)
        return {
            "name": target.name,
            "path": str(target),
            "is_dir": is_dir,
            "size": 0 if is_dir else st.st_size,
            "extension": "" if is_dir else target.suffix.lower(),
            "mime_type": "inode/directory" if is_dir else (mime or "application/octet-stream"),
            "modified_ts": int(st.st_mtime * 1000),
            "created_ts": int(st.st_ctime * 1000),
            "readonly": not os.access(target, os.W_OK),
            "sha256": sha or "",
        }

    @app.post("/api/v1/fs/upload/init")
    async def fs_upload_init(
        body: UploadInitBody,
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        state.require_vip_scope(device_id, "file_modify")
        max_bytes = int(state.settings.get("max_upload_size_mb", 4096)) * 1024 * 1024
        if body.total_bytes > max_bytes:
            raise HTTPException(status_code=413, detail="File exceeds configured maximum upload size")

        clean_name = Path(body.filename).name
        if not clean_name or clean_name in (".", ".."):
            raise HTTPException(status_code=400, detail="Invalid filename")
        auth_drives = list(state.settings.get("authorized_drives") or [])
        target_dir = resolve_authorized_fs_path(state.workspace_dir, auth_drives, body.target_dir, write_intent=True)
        target_dir.mkdir(parents=True, exist_ok=True)

        free_bytes = shutil.disk_usage(target_dir).free
        if body.total_bytes + 1024 * 1024 > free_bytes:
            raise HTTPException(
                status_code=507,
                detail=f"Insufficient disk space on target drive (free: {free_bytes // (1024 * 1024)} MB).",
            )

        existing_dest = target_dir / clean_name
        if existing_dest.exists() and body.conflict_policy == "ask":
            raise HTTPException(
                status_code=409,
                detail=f"File '{clean_name}' already exists in '{target_dir}'.",
            )

        tid = body.transfer_id or str(uuid.uuid4())
        stage_dir = state.tmp_dir / tid
        stage_dir.mkdir(parents=True, exist_ok=True)
        part_path = stage_dir / "payload.part"
        meta_path = stage_dir / "meta.json"

        received_bytes = 0
        if part_path.exists() and meta_path.exists():
            try:
                old_meta = json.loads(meta_path.read_text(encoding="utf-8"))
                if old_meta.get("sha256") == body.sha256 and old_meta.get("total_bytes") == body.total_bytes:
                    received_bytes = part_path.stat().st_size
            except Exception:
                received_bytes = 0
        if received_bytes == 0:
            part_path.write_bytes(b"")

        meta = {
            "transfer_id": tid,
            "device_id": device_id,
            "filename": clean_name,
            "target_dir_abs": str(target_dir),
            "target_dir": str(target_dir),
            "total_bytes": body.total_bytes,
            "sha256": body.sha256.lower(),
            "chunk_size": body.chunk_size,
            "conflict_policy": body.conflict_policy,
            "part_path": str(part_path),
        }
        meta_path.write_text(json.dumps(meta), encoding="utf-8")
        state.active_uploads[tid] = meta
        state.emit_gui_event("transfer_update", {"transfer_id": tid, "filename": clean_name, "status": "started", "bytes": received_bytes, "total": body.total_bytes})
        return {"transfer_id": tid, "received_bytes": received_bytes, "chunk_size": body.chunk_size}

    @app.post("/api/v1/fs/upload/complete")
    async def fs_upload_complete(
        transfer_id: str = Query(...),
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        meta = state.active_uploads.get(transfer_id)
        if not meta:
            meta_file = state.tmp_dir / transfer_id / "meta.json"
            if meta_file.exists():
                meta = json.loads(meta_file.read_text(encoding="utf-8"))
            else:
                raise HTTPException(status_code=404, detail="Upload session not found")

        part_path = Path(meta["part_path"])
        if not part_path.exists():
            raise HTTPException(status_code=404, detail="Partial upload missing")

        actual_size = part_path.stat().st_size
        if actual_size != meta["total_bytes"]:
            raise HTTPException(status_code=400, detail=f"Size mismatch: received {actual_size}, expected {meta['total_bytes']}")

        actual_sha = await asyncio.to_thread(compute_file_sha256, part_path)
        if not hmac.compare_digest(actual_sha.lower(), meta["sha256"].lower()):
            raise HTTPException(status_code=400, detail=f"SHA-256 verification failed")

        auth_drives = list(state.settings.get("authorized_drives") or [])
        dest_raw = meta.get("target_dir_abs") or meta.get("target_dir", "")
        dest_dir = resolve_authorized_fs_path(state.workspace_dir, auth_drives, dest_raw, write_intent=True)
        dest_dir.mkdir(parents=True, exist_ok=True)
        candidate = dest_dir / meta["filename"]
        policy = meta.get("conflict_policy", "rename")
        if candidate.exists():
            if policy == "replace":
                candidate.unlink()
            else:
                stem = candidate.stem
                suffix = candidate.suffix
                idx = 1
                while candidate.exists():
                    candidate = dest_dir / f"{stem}_{idx}{suffix}"
                    idx += 1

        shutil.move(str(part_path), str(candidate))
        shutil.rmtree(state.tmp_dir / transfer_id, ignore_errors=True)
        state.active_uploads.pop(transfer_id, None)

        log_audit("fs_file_uploaded", device_id, f"path={candidate} bytes={actual_size} sha256={actual_sha}")
        tr_summary = {
            "transfer_id": transfer_id,
            "filename": candidate.name,
            "direction": "phone_to_pc",
            "bytes_transferred": actual_size,
            "total_bytes": actual_size,
            "status": "completed",
            "sha256": actual_sha,
            "ts": int(time.time() * 1000),
        }
        state.recent_transfers.appendleft(tr_summary)
        state.emit_gui_event("transfer_update", tr_summary)
        await state.broadcast_ws("transfer_progress", tr_summary)
        return {"saved_path": str(candidate), "size": actual_size, "sha256": actual_sha}

    @app.get("/api/v1/fs/info")
    async def fs_info(
        path: str = Query(..., min_length=1),
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        state.require_vip_scope(device_id, "file_view")
        auth_drives = list(state.settings.get("authorized_drives") or [])
        target = resolve_authorized_fs_path(state.workspace_dir, auth_drives, path, write_intent=False)
        if not target.is_file():
            raise HTTPException(status_code=404, detail="File not found")
        sha = await asyncio.to_thread(compute_file_sha256, target)
        mime, _ = mimetypes.guess_type(target.name)
        return {
            "name": target.name,
            "path": str(target),
            "size": target.stat().st_size,
            "sha256": sha,
            "mime_type": mime or "application/octet-stream",
        }

    @app.get("/api/v1/fs/download")
    async def fs_download(
        request: Request,
        path: str = Query(..., min_length=1),
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        state.require_vip_scope(device_id, "file_view")
        auth_drives = list(state.settings.get("authorized_drives") or [])
        target = resolve_authorized_fs_path(state.workspace_dir, auth_drives, path, write_intent=False)
        if not target.is_file():
            raise HTTPException(status_code=404, detail="File not found")

        file_size = target.stat().st_size
        range_header = request.headers.get("range")
        start = 0
        end = file_size - 1
        status_code = 200
        if range_header and range_header.startswith("bytes="):
            spec = range_header[6:].strip()
            parts = spec.split("-", 1)
            if parts[0]:
                start = int(parts[0])
            if len(parts) > 1 and parts[1]:
                end = min(file_size - 1, int(parts[1]))
            if start >= file_size or start > end:
                raise HTTPException(status_code=416, detail="Requested range not satisfiable")
            status_code = 206

        content_length = max(0, end - start + 1)

        def _stream():
            remaining = content_length
            with target.open("rb") as f:
                f.seek(start)
                while remaining > 0:
                    chunk = f.read(min(DOWNLOAD_CHUNK_SIZE, remaining))
                    if not chunk:
                        break
                    remaining -= len(chunk)
                    yield chunk

        headers = {
            "Accept-Ranges": "bytes",
            "Content-Length": str(content_length),
            "Content-Disposition": f'attachment; filename="{target.name}"',
        }
        if status_code == 206:
            headers["Content-Range"] = f"bytes {start}-{end}/{file_size}"

        log_audit("fs_file_download", device_id, f"path={target} start={start} len={content_length}")
        state.recent_transfers.appendleft({
            "transfer_id": str(uuid.uuid4()),
            "filename": target.name,
            "direction": "pc_to_phone",
            "bytes_transferred": content_length,
            "total_bytes": file_size,
            "status": "downloading",
            "ts": int(time.time() * 1000),
        })
        state.emit_gui_event("transfer_update", {"filename": target.name, "direction": "pc_to_phone", "status": "downloading"})
        return StreamingResponse(_stream(), status_code=status_code, media_type="application/octet-stream", headers=headers)

    # ----- V3 VIP REQUEST & Scoped Permission Management -----

    @app.get("/api/v1/vip/permissions")
    async def vip_permissions(auth: tuple[str, dict[str, Any]] = Depends(require_auth)):
        device_id, _ = auth
        return {
            "device_id": device_id,
            "permissions": state.get_device_permissions(device_id),
            "available_scopes": list(VIP_SCOPES),
        }

    @app.post("/api/v1/vip/request")
    async def vip_request(
        request: Request,
        body: VipRequestBody,
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, record = auth
        valid_scopes = [s for s in body.scopes if s in VIP_SCOPES]
        if not valid_scopes:
            raise HTTPException(status_code=400, detail="No valid permission scopes requested.")

        # If a security passphrase is configured on the PC, verify challenge proof when provided
        if state.has_passphrase() and body.nonce and body.proof_hmac:
            client_ip = request.client.host if request.client else "unknown"
            client_key = f"relay:{device_id}" if request.scope.get("connecto_via_relay") else client_ip
            chal = state.pending_challenges.pop(body.nonce, None)
            if not chal or chal["device_id"] != device_id or time.monotonic() > chal["expires_at"]:
                raise HTTPException(status_code=401, detail="Re-authentication challenge expired.")
            verifier_bytes = bytes.fromhex(state.security_config["verifier_hex"])
            expected_hmac = hmac.new(verifier_bytes, f"{body.nonce}:{device_id}".encode("utf-8"), hashlib.sha256).hexdigest()
            if not hmac.compare_digest(expected_hmac, body.proof_hmac.lower()):
                state.record_auth_failure(client_key)
                raise HTTPException(status_code=401, detail="Wrong security password for VIP request.")

        req_id = str(uuid.uuid4())
        entry = {
            "request_id": req_id,
            "device_id": device_id,
            "device_name": record.get("device_name", device_id),
            "scopes": valid_scopes,
            "reason": body.reason,
            "status": "pending",
            "created_at": time.monotonic(),
        }
        state.vip_requests[req_id] = entry
        log_audit("vip_requested", device_id, f"scopes={valid_scopes} reason={body.reason}")

        async def _vip_worker():
            msg = (
                f"[VIP PERMISSION REQUEST]\n"
                f"Device: {entry['device_name']} ({device_id})\n"
                f"Requested Scopes: {', '.join(valid_scopes)}\n"
                f"Reason: {body.reason or 'User requested elevated control'}"
            )
            approved = await state.ask_laptop_approval(
                msg,
                timeout=VIP_TTL_SECONDS - 2,
                approval_kind="vip_request",
                meta={
                    "request_id": req_id,
                    "device_id": device_id,
                    "device_name": entry["device_name"],
                    "scopes": valid_scopes,
                    "reason": body.reason,
                },
            )
            if entry["status"] != "pending":
                return
            if approved:
                perms = state.grant_vip_scopes(device_id, valid_scopes)
                entry["status"] = "approved"
                log_audit("vip_approved", device_id, f"scopes={valid_scopes}")
                await state.send_to_client(device_id, make_envelope("vip_status", {"request_id": req_id, "status": "approved", "permissions": perms}))
            else:
                entry["status"] = "rejected"
                log_audit("vip_rejected", device_id, f"scopes={valid_scopes}")
                await state.send_to_client(device_id, make_envelope("vip_status", {"request_id": req_id, "status": "rejected", "permissions": state.get_device_permissions(device_id)}))

        asyncio.create_task(_vip_worker())
        return {
            "request_id": req_id,
            "status": "pending",
            "scopes": valid_scopes,
            "expires_in": VIP_TTL_SECONDS,
        }

    @app.get("/api/v1/vip/status/{request_id}")
    async def vip_status(
        request_id: str,
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        entry = state.vip_requests.get(request_id)
        if not entry or entry["device_id"] != device_id:
            raise HTTPException(status_code=404, detail="VIP request not found")
        if entry["status"] == "pending" and (time.monotonic() - entry["created_at"]) > VIP_TTL_SECONDS:
            entry["status"] = "expired"
        return {
            "request_id": request_id,
            "status": entry["status"],
            "scopes": entry["scopes"],
            "permissions": state.get_device_permissions(device_id),
        }

    @app.post("/api/v1/vip/revoke")
    async def vip_revoke(
        body: VipRevokeBody,
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        perms = state.revoke_vip_scopes(device_id, body.scopes)
        log_audit("vip_revoked", device_id, f"scopes={body.scopes}")
        return {"revoked": body.scopes, "permissions": perms}

    @app.post("/api/v1/vip/wake_allow")
    async def vip_wake_allow(
        body: WakeAllowBody,
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        caller_id, _ = auth
        if not state.set_vip_wake_allowed(body.device_id, body.allowed):
            raise HTTPException(status_code=404, detail="Paired device not found")
        log_audit("vip_wake_allow", caller_id, f"target={body.device_id} allowed={body.allowed}")
        return {"device_id": body.device_id, "vip_wake_allowed": body.allowed}

    @app.get("/api/v1/vip/wake_logs")
    async def vip_wake_logs(auth: tuple[str, dict[str, Any]] = Depends(require_auth)):
        wake_logs_path = CONFIG_DIR / "wake_logs.json"
        logs = []
        if wake_logs_path.exists():
            try:
                logs = json.loads(wake_logs_path.read_text(encoding="utf-8"))[:50]
            except Exception:
                logs = []
        return {"logs": logs}

    @app.post("/api/v1/vip/emergency_allow")
    async def vip_emergency_allow(
        body: EmergencyAllowBody,
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        caller_id, _ = auth
        if not state.set_emergency_control_allowed(body.device_id, body.allowed):
            raise HTTPException(status_code=404, detail="Paired device not found or revoked")
        log_audit("vip_emergency_allow", caller_id, f"target={body.device_id} allowed={body.allowed}")
        return {"device_id": body.device_id, "emergency_control_allowed": body.allowed}

    @app.get("/api/v1/vip/emergency_logs")
    async def vip_emergency_logs(auth: tuple[str, dict[str, Any]] = Depends(require_auth)):
        emg_logs_path = CONFIG_DIR / "emergency_logs.json"
        logs = []
        if emg_logs_path.exists():
            try:
                logs = json.loads(emg_logs_path.read_text(encoding="utf-8"))[:50]
            except Exception:
                logs = []
        return {"logs": logs}

    # ----- V3/V4 Remote Desktop Viewing, Adaptive Stream & Optional Input Control -----

    @app.get("/api/v1/desktop/status")
    async def desktop_status(auth: tuple[str, dict[str, Any]] = Depends(require_auth)):
        device_id, _ = auth
        perms = state.get_device_permissions(device_id)
        sess = state.desktop_streams.get(device_id) or {}
        metrics = state.desktop_metrics.get(device_id) or {}
        return {
            "streaming": device_id in state.desktop_streams,
            "paused": bool(sess.get("paused", False)),
            "control_enabled": bool(sess.get("control_enabled", False)),
            "quality": sess.get("quality", state.settings.get("desktop_default_quality", "medium")),
            "desktop_view_granted": perms.get("desktop_view", False),
            "remote_input_granted": perms.get("remote_input", False),
            "measured_fps": metrics.get("measured_fps", 0.0),
            "bitrate_kbps": metrics.get("bitrate_kbps", 0),
            "congestion_factor": metrics.get("congestion_factor", 1.0),
            "encoder": detect_encoder_capabilities().get("active_encoder", "pillow_jpeg_adaptive"),
        }

    @app.get("/api/v1/desktop/frame")
    async def desktop_frame(
        quality: str = Query(default="medium"),
        prev_hash: str = Query(default=""),
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        state.require_vip_scope(device_id, "desktop_view")
        ctrl = state.desktop_adaptive.setdefault(device_id, AdaptiveStreamController())
        frame = await asyncio.to_thread(capture_screen_frame, quality, prev_hash, ctrl.congestion_factor)
        return frame

    @app.post("/api/v1/desktop/control")
    async def desktop_control_toggle(
        body: DesktopControlToggleBody,
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        if body.enabled:
            state.require_vip_scope(device_id, "remote_input")
        sess = state.desktop_streams.setdefault(device_id, {"quality": "medium", "control_enabled": False, "paused": False, "last_hash": ""})
        sess["control_enabled"] = bool(body.enabled)
        state.emit_gui_event("desktop_status_changed", {"device_id": device_id, "control_enabled": bool(body.enabled)})
        log_audit("desktop_control_toggle", device_id, f"enabled={body.enabled}")
        return {"control_enabled": bool(body.enabled)}

    @app.post("/api/v1/desktop/input")
    async def desktop_input(
        body: DesktopInputBody,
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        state.require_vip_scope(device_id, "remote_input")
        sess = state.desktop_streams.get(device_id)
        if not sess or not sess.get("control_enabled", False):
            raise HTTPException(status_code=403, detail="Remote Control switch is not enabled.")
        ok, message = await asyncio.to_thread(
            perform_desktop_input,
            body.action,
            {"x": body.x, "y": body.y, "delta_y": body.delta_y, "key": body.key, "text": body.text},
        )
        if not ok:
            raise HTTPException(status_code=400, detail=message)
        return {"ok": True, "message": message}

    # ----- V2/V3/V4 Running Application & Activity Monitor + Opt-In Chrome Tabs -----

    @app.get("/api/v1/apps/list")
    async def apps_list(auth: tuple[str, dict[str, Any]] = Depends(require_auth)):
        device_id, _ = auth
        state.require_vip_scope(device_id, "activity_monitor")
        apps = await asyncio.to_thread(list_running_applications)
        return {"apps": apps, "count": len(apps)}

    @app.post("/api/v1/apps/close")
    async def apps_close(
        body: AppCloseBody,
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        state.require_vip_scope(device_id, "activity_monitor")
        ok, message = await asyncio.to_thread(graceful_close_process, body.pid, body.process_name)
        log_audit("app_close", device_id, f"pid={body.pid} name={body.process_name} ok={ok} msg={message}")
        if not ok and "Blocked:" in message:
            raise HTTPException(status_code=403, detail=message)
        if not ok:
            raise HTTPException(status_code=400, detail=message)
        return {"closed": True, "message": message}

    @app.get("/api/v1/activity/overview")
    async def activity_overview(auth: tuple[str, dict[str, Any]] = Depends(require_auth)):
        device_id, _ = auth
        state.require_vip_scope(device_id, "activity_monitor")
        overview = await asyncio.to_thread(collect_pc_activity, is_protected_process, True)
        chrome_enabled = bool(state.settings.get("chrome_tabs_enabled", False))
        return {
            **overview,
            "chrome_tabs_enabled": chrome_enabled,
        }

    @app.get("/api/v1/activity/chrome_tabs")
    async def activity_chrome_tabs(auth: tuple[str, dict[str, Any]] = Depends(require_auth)):
        device_id, _ = auth
        state.require_vip_scope(device_id, "chrome_tabs")
        enabled = bool(state.settings.get("chrome_tabs_enabled", False))
        return state.chrome_tabs_store.snapshot(enabled=enabled)

    @app.post("/api/v1/activity/chrome_config")
    async def activity_chrome_config(
        body: ActivityChromeToggleBody,
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        state.require_vip_scope(device_id, "chrome_tabs")
        state.settings["chrome_tabs_enabled"] = bool(body.enabled)
        if body.include_incognito is not None:
            state.settings["chrome_include_incognito"] = bool(body.include_incognito)
        if not body.enabled:
            state.chrome_tabs_store.clear()
        SETTINGS_PATH.write_text(json.dumps(state.settings, indent=2), encoding="utf-8")
        log_audit("chrome_tabs_config", device_id, f"enabled={body.enabled}")
        return {
            "chrome_tabs_enabled": bool(state.settings["chrome_tabs_enabled"]),
            "chrome_include_incognito": bool(state.settings["chrome_include_incognito"]),
        }

    @app.post("/api/v1/local/chrome_tabs")
    async def local_chrome_tabs_ingest(
        request: Request,
        x_connecto_bridge_token: str = Header(default=""),
    ):
        host = request.client.host if request.client else ""
        if request.scope.get("connecto_via_relay") or host not in ("127.0.0.1", "::1", "::ffff:127.0.0.1", "testclient"):
            raise HTTPException(status_code=403, detail="Loopback Chrome extension access only.")
        expected = str(state.settings.get("chrome_bridge_token", "")).strip()
        if not expected or not hmac.compare_digest(expected, x_connecto_bridge_token.strip()):
            raise HTTPException(status_code=401, detail="Invalid CONNECTO Chrome bridge token.")
        if not bool(state.settings.get("chrome_tabs_enabled", False)):
            state.chrome_tabs_store.clear()
            return {"accepted": False, "reason": "disabled_by_user"}
        payload = await request.json()
        tabs = payload.get("tabs") if isinstance(payload, dict) else []
        ext_ver = str(payload.get("extension_version", "")) if isinstance(payload, dict) else ""
        include_incog = bool(state.settings.get("chrome_include_incognito", False))
        count = state.chrome_tabs_store.update_tabs(tabs or [], ext_ver, include_incognito=include_incog)
        return {"accepted": True, "count": count}

    # ----- Diagnostics, KDF Benchmarking & Startup Status -----

    @app.get("/api/v1/diagnostics/summary")
    async def diagnostics_summary(auth: tuple[str, dict[str, Any]] = Depends(require_auth)):
        return state.collect_diagnostics_bundle()

    @app.post("/api/v1/diagnostics/benchmark_auth")
    async def diagnostics_benchmark_auth(auth: tuple[str, dict[str, Any]] = Depends(require_auth)):
        return await asyncio.to_thread(benchmark_kdf_once)

    @app.get("/api/v1/startup/status")
    async def startup_status_get(auth: tuple[str, dict[str, Any]] = Depends(require_auth)):
        return await asyncio.to_thread(query_windows_startup_status)

    @app.post("/api/v1/startup/config")
    async def startup_config_post(
        request: Request,
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        payload = await request.json()
        if not isinstance(payload, dict):
            raise HTTPException(status_code=400, detail="Invalid startup payload")
        res = await asyncio.to_thread(apply_windows_startup_tasks, payload)
        log_audit("startup_config", device_id, str(res.get("message", "")))
        return res

    # ----- V2/V3 Remote Shutdown / Restart with Strong Auth, Countdown & Cancel -----

    @app.get("/api/v1/power/status")
    async def power_status(auth: tuple[str, dict[str, Any]] = Depends(require_auth)):
        remaining = 0
        if state.power_pending_action and state.power_execute_at > time.monotonic():
            remaining = int(state.power_execute_at - time.monotonic()) + 1
        return {
            "target_pc": state.server_name,
            "pending_action": state.power_pending_action,
            "remaining_seconds": remaining,
        }

    @app.post("/api/v1/power/action")
    async def power_action(
        request: Request,
        body: PowerActionBody,
        auth: tuple[str, dict[str, Any]] = Depends(require_auth),
    ):
        device_id, _ = auth
        if body.action == "cancel":
            if state.power_task and not state.power_task.done():
                state.power_task.cancel()
            prev = state.power_pending_action
            state.power_pending_action = None
            state.power_execute_at = 0.0
            if sys.platform == "win32":
                await run_subprocess_safe(["shutdown", "/a"])
            log_audit("power_cancelled", device_id, f"cancelled={prev}")
            await state.broadcast_ws("power_status", {"pending_action": None, "remaining_seconds": 0, "target_pc": state.server_name})
            return {"status": "cancelled", "target_pc": state.server_name, "pending_action": None, "remaining_seconds": 0}

        state.require_vip_scope(device_id, "power_control")
        if not body.confirmed:
            raise HTTPException(status_code=400, detail="Explicit user confirmation is required.")

        if state.has_passphrase() and body.nonce and body.proof_hmac:
            client_ip = request.client.host if request.client else "unknown"
            client_key = f"relay:{device_id}" if request.scope.get("connecto_via_relay") else client_ip
            chal = state.pending_challenges.pop(body.nonce, None)
            if not chal or chal["device_id"] != device_id or time.monotonic() > chal["expires_at"]:
                raise HTTPException(status_code=401, detail="Power confirmation challenge expired.")
            verifier_bytes = bytes.fromhex(state.security_config["verifier_hex"])
            expected_hmac = hmac.new(verifier_bytes, f"{body.nonce}:{device_id}".encode("utf-8"), hashlib.sha256).hexdigest()
            if not hmac.compare_digest(expected_hmac, body.proof_hmac.lower()):
                state.record_auth_failure(client_key)
                raise HTTPException(status_code=401, detail="Wrong security passphrase for power action.")

        if state.settings.get("require_local_windows_auth_for_power", False):
            ok_win, win_msg = await asyncio.to_thread(
                prompt_native_windows_credential_check,
                f"Device {device_id} requested to {body.action} {state.server_name}. Enter your Windows password to authorize.",
            )
            if not ok_win:
                log_audit("power_windows_auth_failed", device_id, win_msg)
                raise HTTPException(status_code=403, detail=win_msg)

        if state.power_task and not state.power_task.done():
            state.power_task.cancel()

        state.power_pending_action = body.action
        state.power_execute_at = time.monotonic() + body.delay_seconds
        log_audit("power_scheduled", device_id, f"action={body.action} delay={body.delay_seconds}s")
        print(f"\n[POWER ACTION SCHEDULED] {body.action.upper()} in {body.delay_seconds}s by {device_id}.", flush=True)

        async def _countdown_worker():
            try:
                while True:
                    rem = int(state.power_execute_at - time.monotonic())
                    if rem <= 0:
                        break
                    await state.broadcast_ws(
                        "power_status",
                        {"pending_action": body.action, "remaining_seconds": rem, "target_pc": state.server_name},
                    )
                    await asyncio.sleep(1.0)
                state.power_pending_action = None
                state.power_execute_at = 0.0
                log_audit("power_executing", device_id, f"action={body.action} platform={sys.platform}")
                if sys.platform == "win32":
                    flag = "/s" if body.action == "shutdown" else "/r"
                    await run_subprocess_safe(["shutdown", flag, "/t", "5", "/c", "CONNECTO authenticated remote power action"])
                else:
                    state.logger.info(f"[NON-WINDOWS DRY RUN] Power action '{body.action}' countdown finished.")
            except asyncio.CancelledError:
                pass

        state.power_task = asyncio.create_task(_countdown_worker())
        return {
            "status": "scheduled",
            "target_pc": state.server_name,
            "pending_action": body.action,
            "remaining_seconds": body.delay_seconds,
        }

    # ----- Localhost-Only Batch Launcher Endpoints (CONNECTO STATUS / STOP) -----

    @app.get("/api/v1/local/status")
    async def local_status(request: Request):
        host = request.client.host if request.client else ""
        if request.scope.get("connecto_via_relay") or host not in ("127.0.0.1", "::1", "::ffff:127.0.0.1"):
            raise HTTPException(status_code=403, detail="Loopback access only")
        active_ids = state.active_client_ids()
        return {
            "running": True,
            "pid": os.getpid(),
            "server_name": state.server_name,
            "primary_ip": state.primary_ip,
            "port": state.port,
            "relay_connected": state.relay_connected,
            "paired_count": len(state.paired_devices),
            "connected_devices": [
                {
                    "device_id": did,
                    "device_name": state.paired_devices.get(did, {}).get("device_name", did),
                    "connection_type": "Remote" if did in state.relay_sessions else "Local",
                }
                for did in active_ids
            ],
        }

    @app.post("/api/v1/local/shutdown")
    async def local_shutdown(request: Request):
        host = request.client.host if request.client else ""
        if request.scope.get("connecto_via_relay") or host not in ("127.0.0.1", "::1", "::ffff:127.0.0.1"):
            raise HTTPException(status_code=403, detail="Loopback access only")
        state.shutdown_event.set()
        return {"shutting_down": True}

    # ----- Real-Time Authenticated WebSocket -----

    @app.websocket("/ws")
    async def websocket_endpoint(
        websocket: WebSocket,
        device_id: Optional[str] = Query(default=None),
        token: Optional[str] = Query(default=None),
    ):
        client_ip = websocket.client.host if websocket.client else None
        if not is_private_client_ip(client_ip):
            await websocket.close(code=4403, reason="Local network only")
            return

        auth_header = websocket.headers.get("authorization", "")
        bearer_token = auth_header[7:].strip() if auth_header.lower().startswith("bearer ") else token
        header_device_id = websocket.headers.get("x-device-id") or device_id

        try:
            _, record = (
                header_device_id or "",
                state.verify_device_token(header_device_id, bearer_token),
            )
        except HTTPException:
            await websocket.close(code=4401, reason="Unauthorized")
            return

        await websocket.accept()
        did = header_device_id or ""
        state.active_websockets[did] = websocket
        record["last_seen"] = int(time.time() * 1000)
        record["last_ip"] = client_ip or "unknown"
        conn_type = "Remote" if websocket.scope.get("connecto_via_relay") else "Local"
        record["connection_type"] = conn_type
        state._save_paired_devices()
        state.emit_gui_event("devices_changed", {"device_id": did, "online": True})
        dev_name = record.get("device_name", did)
        state.logger.info(f"WebSocket connected: {dev_name} ({did}) @ {client_ip} [{conn_type}]")
        print(
            f"\n[CONNECTED SUCCESSFULLY]\n"
            f"Android Device: {dev_name}\n"
            f"Secure Connection: Active ({conn_type})\n",
            flush=True,
        )

        await websocket.send_json(
            make_envelope(
                "auth_ok",
                {
                    "server_name": state.server_name,
                    "windows_version": f"{platform.system()} {platform.release()}",
                    "workspace_dir": str(state.workspace_dir),
                    "connection_type": conn_type,
                    "welcome_message": f"CONNECTO: Connected to {state.server_name} successfully!",
                    "capabilities": [
                        "file_transfer",
                        "multi_drive_fs",
                        "vip_permissions",
                        "remote_desktop",
                        "remote_input",
                        "telemetry",
                        "clipboard",
                        "notifications",
                        "commands",
                        "workspace_scripts",
                        "running_apps",
                        "power_control",
                        "security_passphrase",
                    ],
                },
            )
        )

        try:
            while True:
                raw = await websocket.receive_text()
                try:
                    msg = json.loads(raw)
                except json.JSONDecodeError:
                    await websocket.send_json(
                        make_envelope("error", {"code": "invalid_json", "message": "Malformed JSON frame"})
                    )
                    continue
                await handle_ws_envelope(state, did, record, msg, websocket.send_json)
        except WebSocketDisconnect:
            pass
        finally:
            state.active_websockets.pop(did, None)
            state.telemetry_subscribers.discard(did)
            if state.desktop_streams.pop(did, None) is not None:
                state.emit_gui_event("desktop_status_changed", {"device_id": did, "streaming": False})
            state.emit_gui_event("devices_changed", {"device_id": did, "online": False})
            state.logger.info(f"WebSocket disconnected: {did}")

    return app


# ---------- Background Discovery, Telemetry & Console Loops ----------

class UdpDiscoveryProtocol(asyncio.DatagramProtocol):
    def __init__(self, state: ConnectoServerState) -> None:
        self.state = state
        self.transport: Optional[asyncio.DatagramTransport] = None

    def connection_made(self, transport: asyncio.BaseTransport) -> None:
        self.transport = transport  # type: ignore[assignment]

    def datagram_received(self, data: bytes, addr: tuple[str, int]) -> None:
        try:
            text = data.decode("utf-8", errors="ignore").strip()
            if text.startswith("CONNECTO_DISCOVER_V1"):
                if not is_private_client_ip(addr[0]):
                    return
                best_ip = self.state.primary_ip
                for iface in self.state.interfaces:
                    ip = iface["ip"]
                    if ip.rsplit(".", 1)[0] == addr[0].rsplit(".", 1)[0]:
                        best_ip = ip
                        break
                reply = json.dumps(
                    {
                        "service": "connecto",
                        "protocol_version": PROTOCOL_VERSION,
                        "server_name": self.state.server_name,
                        "ip": best_ip,
                        "port": self.state.port,
                        "tls": True,
                        "cert_sha256": self.state.cert_sha256,
                    }
                ).encode("utf-8")
                if self.transport:
                    self.transport.sendto(reply, addr)
        except Exception:
            pass


def build_mdns_response_packet(server_name: str, ip: str, port: int) -> bytes:
    """Build a minimal DNS-SD mDNS PTR+SRV+TXT+A response for _connecto._tcp.local."""
    def encode_name(name: str) -> bytes:
        out = bytearray()
        for label in name.strip(".").split("."):
            b = label.encode("utf-8")[:63]
            out.append(len(b))
            out.extend(b)
        out.append(0)
        return bytes(out)

    safe_host = re.sub(r"[^A-Za-z0-9\-]", "-", server_name).strip("-") or "connecto-pc"
    service_type = "_connecto._tcp.local"
    instance_name = f"{safe_host}.{service_type}"
    host_fqdn = f"{safe_host}.local"

    header = struct.pack("!HHHHHH", 0, 0x8400, 0, 4, 0, 0)
    ptr_rdata = encode_name(instance_name)
    ptr_rr = encode_name(service_type) + struct.pack("!HHIH", 12, 1, 120, len(ptr_rdata)) + ptr_rdata

    srv_rdata = struct.pack("!HHH", 0, 0, port) + encode_name(host_fqdn)
    srv_rr = encode_name(instance_name) + struct.pack("!HHIH", 33, 0x8001, 120, len(srv_rdata)) + srv_rdata

    txt_entry = f"v={PROTOCOL_VERSION}".encode("utf-8")
    txt_rdata = bytes([len(txt_entry)]) + txt_entry
    txt_rr = encode_name(instance_name) + struct.pack("!HHIH", 16, 0x8001, 120, len(txt_rdata)) + txt_rdata

    ip_bytes = socket.inet_aton(ip)
    a_rr = encode_name(host_fqdn) + struct.pack("!HHIH", 1, 0x8001, 120, 4) + ip_bytes
    return header + ptr_rr + srv_rr + txt_rr + a_rr


async def mdns_responder_loop(state: ConnectoServerState) -> None:
    if not state.settings.get("mdns_enabled", True):
        return
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
    try:
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        if hasattr(socket, "SO_REUSEPORT"):
            try:
                sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEPORT, 1)
            except OSError:
                pass
        sock.bind(("", 5353))
        mreq = struct.pack("4sl", socket.inet_aton("224.0.0.251"), socket.INADDR_ANY)
        sock.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, mreq)
        sock.setblocking(False)
    except OSError as exc:
        state.logger.info(f"mDNS multicast listener unavailable ({exc}); UDP discovery on :{state.discovery_port} remains active.")
        sock.close()
        return

    loop = asyncio.get_running_loop()
    packet = build_mdns_response_packet(state.server_name, state.primary_ip, state.port)
    try:
        while not state.shutdown_event.is_set():
            try:
                data, _ = await asyncio.wait_for(loop.sock_recvfrom(sock, 4096), timeout=1.0)
                if b"_connecto" in data and b"_tcp" in data:
                    await loop.sock_sendto(sock, packet, ("224.0.0.251", 5353))
            except asyncio.TimeoutError:
                continue
            except Exception:
                await asyncio.sleep(0.5)
    finally:
        sock.close()


async def telemetry_broadcaster_loop(state: ConnectoServerState) -> None:
    interval = max(0.75, float(state.settings.get("telemetry_interval_ms", 1500)) / 1000.0)
    high_cpu_streak = 0
    low_bat_notified = False
    while not state.shutdown_event.is_set():
        await asyncio.sleep(interval)
        if not state.active_client_ids():
            continue
        snap = state.collect_telemetry_snapshot()
        if state.telemetry_subscribers:
            envelope = make_envelope("telemetry_update", snap)
            for did in list(state.telemetry_subscribers):
                await state.send_to_client(did, envelope)

        # Real threshold alerts forwarded to connected phone
        if snap["cpu_percent"] >= 92.0:
            high_cpu_streak += 1
            if high_cpu_streak == 5:
                await state.broadcast_ws(
                    "pc_notification",
                    {
                        "title": f"{state.server_name}: High CPU Load",
                        "body": f"CPU usage sustained at {snap['cpu_percent']}%",
                        "category": "system",
                        "severity": "warn",
                    },
                )
        else:
            high_cpu_streak = 0

        bat = snap.get("battery")
        if bat and not bat["plugged"] and bat["percent"] <= 15.0 and not low_bat_notified:
            low_bat_notified = True
            await state.broadcast_ws(
                "pc_notification",
                {
                    "title": f"{state.server_name}: Low Battery",
                    "body": f"Laptop battery is at {bat['percent']}% (unplugged)",
                    "category": "system",
                    "severity": "warn",
                },
            )
        elif bat and (bat["plugged"] or bat["percent"] > 20.0):
            low_bat_notified = False


async def bluetooth_spp_listener_loop(state: ConnectoServerState) -> None:
    if not state.settings.get("bluetooth_spp_enabled", True):
        return
    if not hasattr(socket, "AF_BLUETOOTH") or not hasattr(socket, "BTPROTO_RFCOMM"):
        state.logger.info("Bluetooth RFCOMM socket API not exposed in this Python runtime; Wi-Fi HTTPS/WSS remains primary.")
        return

    def _run_bt_blocking():
        srv = socket.socket(socket.AF_BLUETOOTH, socket.SOCK_STREAM, socket.BTPROTO_RFCOMM)
        try:
            bdaddr_any = getattr(socket, "BDADDR_ANY", "00:00:00:00:00:00")
            srv.bind((bdaddr_any, 4))
            srv.listen(2)
            srv.settimeout(1.5)
            state.logger.info("Bluetooth Classic RFCOMM SPP control channel listening on channel 4.")
            while not state.shutdown_event.is_set():
                try:
                    client, addr = srv.accept()
                except TimeoutError:
                    continue
                with client:
                    data = client.recv(1024).decode("utf-8", errors="ignore").strip()
                    reply = json.dumps(
                        {
                            "service": "connecto",
                            "transport": "bluetooth_spp",
                            "server_name": state.server_name,
                            "wifi_ip": state.primary_ip,
                            "wifi_port": state.port,
                            "echo": data[:120],
                        }
                    ).encode("utf-8")
                    client.sendall(reply + b"\n")
        except OSError as exc:
            state.logger.info(f"Bluetooth RFCOMM adapter unavailable ({exc}).")
        finally:
            srv.close()

    await asyncio.to_thread(_run_bt_blocking)


async def handle_ws_envelope(
    state: ConnectoServerState,
    did: str,
    record: dict[str, Any],
    msg: dict[str, Any],
    send_fn,
) -> None:
    mtype = msg.get("type", "")
    payload = msg.get("payload") or {}
    msg_id = msg.get("id")

    if mtype == "ping":
        await send_fn(
            make_envelope(
                "pong",
                {
                    "client_ts": payload.get("client_ts", 0),
                    "server_ts": int(time.time() * 1000),
                },
            )
        )
    elif mtype == "telemetry_subscribe":
        if payload.get("enabled", True):
            state.telemetry_subscribers.add(did)
            await send_fn(make_envelope("telemetry_update", state.collect_telemetry_snapshot()))
        else:
            state.telemetry_subscribers.discard(did)
    elif mtype == "desktop_stream_start":
        try:
            state.require_vip_scope(did, "desktop_view")
        except HTTPException as exc:
            await send_fn(make_envelope("error", {"code": "permission_denied", "message": exc.detail, "ref_id": msg_id}))
            return
        quality = str(payload.get("quality", state.settings.get("desktop_default_quality", "medium")))
        control_req = bool(payload.get("control_enabled", False))
        if control_req:
            try:
                state.require_vip_scope(did, "remote_input")
            except HTTPException:
                control_req = False
        state.desktop_streams[did] = {
            "quality": quality,
            "control_enabled": control_req,
            "paused": False,
            "last_hash": "",
        }
        state.desktop_adaptive.setdefault(did, AdaptiveStreamController())
        state.emit_gui_event("desktop_status_changed", {"device_id": did, "streaming": True, "control_enabled": control_req})
        log_audit("desktop_stream_start", did, f"quality={quality} control={control_req}")
    elif mtype == "desktop_pause":
        if did in state.desktop_streams:
            state.desktop_streams[did]["paused"] = True
            state.emit_gui_event("desktop_status_changed", {"device_id": did, "streaming": True, "paused": True})
    elif mtype == "desktop_resume":
        if did in state.desktop_streams:
            state.desktop_streams[did]["paused"] = False
            state.desktop_streams[did]["last_hash"] = ""
            state.emit_gui_event("desktop_status_changed", {"device_id": did, "streaming": True, "paused": False})
    elif mtype == "desktop_quality":
        if did in state.desktop_streams:
            q = str(payload.get("quality", "medium")).lower()
            if q in ("low", "medium", "high"):
                state.desktop_streams[did]["quality"] = q
    elif mtype == "desktop_stream_stop":
        state.desktop_streams.pop(did, None)
        state.emit_gui_event("desktop_status_changed", {"device_id": did, "streaming": False, "control_enabled": False})
        log_audit("desktop_stream_stop", did, "stopped")
    elif mtype == "phone_screen_start":
        state.phone_mirror_sessions[did] = {
            "device_id": did,
            "device_name": record.get("device_name", did),
            "started_at": int(time.time() * 1000),
            "width": int(payload.get("width", 0) or 0),
            "height": int(payload.get("height", 0) or 0),
        }
        state.emit_gui_event("phone_screen_start", state.phone_mirror_sessions[did])
        log_audit("phone_screen_start", did, "Android screen sharing started")
    elif mtype == "phone_screen_frame":
        state.emit_gui_event(
            "phone_screen_frame",
            {
                "device_id": did,
                "device_name": record.get("device_name", did),
                "image_b64": str(payload.get("image_b64", "")),
                "width": int(payload.get("width", 0) or 0),
                "height": int(payload.get("height", 0) or 0),
                "ts": int(payload.get("ts", int(time.time() * 1000)) or 0),
            },
        )
    elif mtype == "phone_screen_stop":
        state.phone_mirror_sessions.pop(did, None)
        state.emit_gui_event("phone_screen_stop", {"device_id": did})
        log_audit("phone_screen_stop", did, "Android screen sharing stopped")
    elif mtype in ("rtc_offer", "rtc_answer", "rtc_ice"):
        state.emit_gui_event(mtype, {"device_id": did, "payload": payload})
        await send_fn(
            make_envelope(
                "rtc_signal_ack",
                {"signal": mtype, "stun_url": state.settings.get("stun_url", ""), "turn_url": state.settings.get("turn_url", "")},
            )
        )
    elif mtype == "desktop_input":
        try:
            state.require_vip_scope(did, "remote_input")
        except HTTPException as exc:
            await send_fn(make_envelope("error", {"code": "permission_denied", "message": exc.detail, "ref_id": msg_id}))
            return
        sess = state.desktop_streams.get(did)
        if not sess or not sess.get("control_enabled", False):
            await send_fn(make_envelope("error", {"code": "control_disabled", "message": "Enable Remote Control switch first.", "ref_id": msg_id}))
            return
        action = str(payload.get("action", ""))
        ok, info_msg = await asyncio.to_thread(perform_desktop_input, action, payload)
        if not ok:
            await send_fn(make_envelope("error", {"code": "input_error", "message": info_msg, "ref_id": msg_id}))
    elif mtype == "clipboard_sync":
        text = str(payload.get("text", ""))
        state.last_clipboard_text = text
        applied = set_windows_clipboard(text)
        state.logger.info(f"[WS CLIPBOARD] {len(text)} chars from {did} (applied={applied})")
        log_audit("ws_clipboard", did, f"chars={len(text)}")
    elif mtype == "text_message":
        text = str(payload.get("text", ""))
        print(f"\n[TEXT FROM {record.get('device_name', did)}]: {text}\n", flush=True)
        log_audit("ws_text", did, f"chars={len(text)}")
    elif mtype == "command_list_req":
        scripts = [
            {"name": p.name, "size": p.stat().st_size, "modified_ts": int(p.stat().st_mtime * 1000)}
            for p in sorted(state.workspace_dir.glob("*.py"))
            if p.is_file()
        ]
        commands = [{"id": cid, **spec} for cid, spec in PREDEFINED_COMMANDS.items()]
        await send_fn(make_envelope("command_list_res", {"commands": commands, "scripts": scripts}))
    elif mtype == "command_exec_req":
        cid = str(payload.get("command_id", ""))
        sname = payload.get("script_name")
        cargs = payload.get("args") or []
        await send_fn(
            make_envelope("command_exec_status", {"command_id": cid, "status": "pending_approval", "message": "Processing request..."})
        )
        try:
            result = await execute_allowlisted_command(state, did, cid, sname, cargs)
            await send_fn(make_envelope("command_exec_result", result))
        except HTTPException as exc:
            await send_fn(make_envelope("error", {"code": "command_error", "message": exc.detail, "ref_id": msg_id}))
    else:
        await send_fn(
            make_envelope("error", {"code": "unknown_type", "message": f"Unsupported message type: {mtype}", "ref_id": msg_id})
        )


async def desktop_streamer_loop(state: ConnectoServerState) -> None:
    """Stream desktop frames only while viewers are attached, adapting FPS/resolution to congestion."""
    while not state.shutdown_event.is_set():
        active_unpaused = [
            did for did, s in list(state.desktop_streams.items())
            if not s.get("paused", False)
        ]
        if not active_unpaused:
            await asyncio.sleep(0.35)
            continue

        for did in active_unpaused:
            if not state.is_device_online(did):
                state.desktop_streams.pop(did, None)
                state.desktop_adaptive.pop(did, None)
                state.desktop_metrics.pop(did, None)
                state.emit_gui_event("desktop_status_changed", {"device_id": did, "streaming": False})
                continue
            sess = state.desktop_streams.get(did)
            if not sess or sess.get("paused", False):
                continue
            ctrl = state.desktop_adaptive.setdefault(did, AdaptiveStreamController())
            quality = sess.get("quality", "medium")
            prev_hash = sess.get("last_hash", "")
            frame = await asyncio.to_thread(capture_screen_frame, quality, prev_hash, ctrl.congestion_factor)
            if frame.get("frame_hash"):
                sess["last_hash"] = frame["frame_hash"]

            t_send0 = time.perf_counter()
            await state.send_to_client(did, make_envelope("desktop_frame", frame))
            send_ms = (time.perf_counter() - t_send0) * 1000.0
            if not frame.get("unchanged", False) and frame.get("byte_size"):
                metrics = ctrl.record_frame_sent(int(frame["byte_size"]), send_ms)
                state.desktop_metrics[did] = metrics
                frame["measured_fps"] = metrics["measured_fps"]
                frame["bitrate_kbps"] = metrics["bitrate_kbps"]

        fps = 8
        for did in active_unpaused:
            sess = state.desktop_streams.get(did) or {}
            ctrl = state.desktop_adaptive.get(did)
            q = sess.get("quality", "medium")
            base_fps = 6 if q == "low" else (18 if q == "high" else 12)
            factor = ctrl.congestion_factor if ctrl else 1.0
            fps = max(fps, max(4, int(base_fps * factor)))
        await asyncio.sleep(1.0 / fps)


async def relay_tunnel_loop(state: ConnectoServerState, app: FastAPI) -> None:
    """Optional outbound WSS tunnel to cloud relay with header-based X-Relay-Secret auth."""
    import websockets as ws_lib

    backoff = 2
    while not state.shutdown_event.is_set():
        if not state.settings.get("relay_enabled") or not state.settings.get("relay_url") or not state.settings.get("relay_id"):
            state.relay_connected = False
            await asyncio.sleep(2.0)
            continue

        relay_base = state.settings["relay_url"].rstrip("/")
        relay_id = state.settings["relay_id"]
        relay_secret = state.settings.get("relay_secret", "")
        ws_url = f"{relay_base}/relay/pc?relay_id={relay_id}&pc_name={state.server_name}&role=main"
        extra_headers = {"X-Relay-Secret": relay_secret} if relay_secret else {}
        try:
            async with ws_lib.connect(
                ws_url,
                additional_headers=extra_headers,
                ping_interval=20,
                ping_timeout=15,
                max_size=12 * 1024 * 1024,
            ) as rws:
                state.relay_connected = True
                state.relay_ws = rws
                backoff = 2
                state.logger.info(f"Connected to Remote Relay ({relay_base}, relay_id={relay_id})")
                transport = httpx.ASGITransport(app=app)
                async with httpx.AsyncClient(transport=transport, base_url="http://127.0.0.1") as asgi_client:
                    async for raw in rws:
                        if state.shutdown_event.is_set():
                            break
                        msg = json.loads(raw)
                        mtype = msg.get("type")
                        client_id = msg.get("client_id", "")

                        if mtype == "relay_http_req":
                            req_id = msg.get("req_id", "")
                            method = msg.get("method", "GET")
                            path = msg.get("path", "/api/v1/health")
                            headers = dict(msg.get("headers") or {})
                            headers["X-Connecto-Relay"] = "1"
                            body_b64 = msg.get("body_b64")
                            body_str = msg.get("body")
                            content_bytes = None
                            if isinstance(body_b64, str) and body_b64:
                                content_bytes = base64.b64decode(body_b64)
                            elif isinstance(body_str, str):
                                content_bytes = body_str.encode("utf-8")

                            try:
                                resp = await asgi_client.request(
                                    method=method,
                                    url=path,
                                    headers=headers,
                                    content=content_bytes,
                                )
                                ctype = resp.headers.get("content-type", "")
                                is_binary = "application/octet-stream" in ctype or "image/" in ctype
                                res_msg: dict[str, Any] = {
                                    "type": "relay_http_res",
                                    "req_id": req_id,
                                    "client_id": client_id,
                                    "status": resp.status_code,
                                }
                                if is_binary:
                                    res_msg["body_b64"] = base64.b64encode(resp.content).decode("ascii")
                                    res_msg["body"] = ""
                                else:
                                    res_msg["body"] = resp.text
                                await rws.send(json.dumps(res_msg))
                            except Exception as exc:
                                await rws.send(
                                    json.dumps(
                                        {
                                            "type": "relay_http_res",
                                            "req_id": req_id,
                                            "client_id": client_id,
                                            "status": 500,
                                            "body": json.dumps({"detail": str(exc)}),
                                        }
                                    )
                                )

                        elif mtype == "relay_ws_auth":
                            did = str(msg.get("device_id", ""))
                            tok = str(msg.get("token", ""))
                            try:
                                record = state.verify_device_token(did, tok)
                            except HTTPException as exc:
                                await rws.send(
                                    json.dumps(
                                        {
                                            "type": "relay_ws_out",
                                            "client_id": client_id,
                                            "envelope": make_envelope("device_revoked", {"reason": exc.detail}),
                                        }
                                    )
                                )
                                continue

                            state.relay_sessions[did] = (client_id, rws)
                            record["last_seen"] = int(time.time() * 1000)
                            record["connection_type"] = "Remote"
                            state._save_paired_devices()
                            state.emit_gui_event("devices_changed", {"device_id": did, "online": True})
                            dev_name = record.get("device_name", did)
                            print(
                                f"\n[CONNECTED SUCCESSFULLY]\n"
                                f"Android Device: {dev_name}\n"
                                f"Secure Connection: Active (Remote Relay)\n",
                                flush=True,
                            )
                            await state.send_to_client(
                                did,
                                make_envelope(
                                    "auth_ok",
                                    {
                                        "server_name": state.server_name,
                                        "windows_version": f"{platform.system()} {platform.release()}",
                                        "workspace_dir": str(state.workspace_dir),
                                        "connection_type": "Remote",
                                        "welcome_message": f"CONNECTO: Connected to {state.server_name} successfully!",
                                        "capabilities": [
                                            "file_transfer", "multi_drive_fs", "vip_permissions",
                                            "remote_desktop", "remote_input", "telemetry", "clipboard",
                                            "notifications", "commands", "workspace_scripts",
                                            "running_apps", "power_control", "security_passphrase",
                                        ],
                                    },
                                ),
                            )

                        elif mtype == "relay_ws_in":
                            did = str(msg.get("device_id", ""))
                            env = msg.get("envelope") or {}
                            record = state.paired_devices.get(did)
                            if did in state.relay_sessions and record is not None:
                                async def _send_relay(out_env, _did=did):
                                    await state.send_to_client(_did, out_env)
                                await handle_ws_envelope(state, did, record, env, _send_relay)

                        elif mtype == "relay_ws_close":
                            did = str(msg.get("device_id", ""))
                            state.relay_sessions.pop(did, None)
                            state.telemetry_subscribers.discard(did)
                            if state.desktop_streams.pop(did, None) is not None:
                                state.emit_gui_event("desktop_status_changed", {"device_id": did, "streaming": False})
                            state.emit_gui_event("devices_changed", {"device_id": did, "online": False})
        except Exception as exc:
            state.relay_connected = False
            state.relay_ws = None
            state.relay_sessions.clear()
            state.desktop_streams.clear()
            state.emit_gui_event("devices_changed", {})
            state.emit_gui_event("desktop_status_changed", {})
            state.logger.info(f"Remote Relay disconnected ({exc}); retrying in {backoff}s")
            await asyncio.sleep(backoff)
            backoff = min(backoff * 2, 30)


def print_banner_and_qr(state: ConnectoServerState, show_qr: bool = True) -> None:
    qr_data = state.qr_payload_json()
    qr = qrcode.QRCode(border=1)
    qr.add_data(qr_data)
    qr.make(fit=True)
    img = qr.make_image(fill_color="black", back_color="white")
    img.save(QR_IMAGE_PATH)

    relay_status = (
        f"ENABLED ({state.settings.get('relay_url')})"
        if state.settings.get("relay_enabled")
        else "Local Only (Disabled)"
    )

    print("\n" + "=" * 66)
    print("   CONNECTO STARTED SUCCESSFULLY")
    print("=" * 66)
    print(f"  PC Name           : {state.server_name}")
    print(f"  PC IP / Type      : {state.primary_ip} (Local Wi-Fi / Hotspot)")
    print(f"  Server Status     : LISTENING (TLS/WSS :{state.port}, UDP :{state.discovery_port})")
    print(f"  Remote Relay      : {relay_status}")
    print(f"  Pairing Status    : Ready (PIN: {state.pairing_pin})")
    print(f"  Paired Devices    : {len(state.paired_devices)}")
    print(f"  Connected Now     : {len(state.active_websockets)}")
    print(f"  Workspace Root    : {state.workspace_dir}")
    print(f"  TLS SHA-256 FP    : {state.cert_sha256[:24]}...")
    print("  Detected IPv4 Interfaces:")
    for iface in state.interfaces:
        print(f"    - {iface['name']}: {iface['ip']}")
    print("-" * 66)
    if show_qr:
        print("  Scan this QR code in CONNECTO Android -> Connect -> Scan QR:")
        qr.print_ascii(invert=True)
        print(f"  (High-res QR saved to: {QR_IMAGE_PATH})")
    print("-" * 66)
    print("  Commands: [qr] [devices] [revoke <id>] [setpass <pw>] [notify <t>|<b>] [clip <t>] [status] [quit]")
    print("=" * 66 + "\n", flush=True)


async def console_input_loop(state: ConnectoServerState, show_qr: bool) -> None:
    if not sys.stdin or not sys.stdin.isatty():
        return
    loop = asyncio.get_running_loop()
    while not state.shutdown_event.is_set():
        try:
            line = await loop.run_in_executor(None, sys.stdin.readline)
        except Exception:
            break
        if not line:
            await asyncio.sleep(0.2)
            continue
        cmd = line.strip()
        if state.pending_console_prompt is not None:
            _, fut = state.pending_console_prompt
            if not fut.done():
                fut.set_result(cmd.lower() in ("y", "yes"))
            continue

        low = cmd.lower()
        if low in ("quit", "exit", "q"):
            state.shutdown_event.set()
            break
        elif low == "qr":
            state.refresh_pairing_pin()
            print_banner_and_qr(state, show_qr=show_qr)
        elif low == "devices":
            if not state.paired_devices:
                print("[INFO] No paired devices yet.")
            else:
                for did, info in state.paired_devices.items():
                    online = "ONLINE" if did in state.active_websockets else "OFFLINE"
                    print(f"  - {info.get('device_name')} ({info.get('device_model')}) | ID={did} | {online}")
        elif low.startswith("revoke "):
            target = cmd.split(" ", 1)[1].strip()
            revoked = await state.revoke_device(target)
            print(f"[INFO] Revoked: {revoked}" if revoked else "[WARN] No matching device ID.")
        elif low.startswith("setpass "):
            pw = cmd.split(" ", 1)[1].strip()
            if len(pw) < 6:
                print("[WARN] Passphrase must be at least 6 characters.")
            else:
                state.set_passphrase(pw)
                print("[INFO] Security passphrase saved (salted PBKDF2-HMAC-SHA256 hash).")
        elif low.startswith("notify "):
            rest = cmd[7:].strip()
            title, body = rest.split("|", 1) if "|" in rest else ("PC Alert", rest)
            await state.broadcast_ws(
                "pc_notification",
                {"title": title.strip(), "body": body.strip(), "category": "system", "severity": "info"},
            )
            print("[INFO] Notification sent to connected devices.")
        elif low.startswith("clip "):
            text = cmd[5:]
            state.last_clipboard_text = text
            await state.broadcast_ws("clipboard_sync", {"text": text, "source": "windows"})
            print("[INFO] Clipboard pushed to connected devices.")
        elif low == "status":
            snap = state.collect_telemetry_snapshot()
            print(
                f"[STATUS] CPU={snap['cpu_percent']}% | RAM={snap['ram_percent']}% | "
                f"Connected WS={len(state.active_websockets)} | Paired={len(state.paired_devices)} | "
                f"Relay={'Connected' if state.relay_connected else 'Off'}"
            )


def check_port_available(host: str, port: int) -> bool:
    s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    try:
        s.bind((host, port))
        return True
    except OSError:
        return False
    finally:
        s.close()


def cli_query_status(port: int) -> int:
    try:
        resp = httpx.get(f"https://127.0.0.1:{port}/api/v1/local/status", verify=False, timeout=2.5)
        if resp.status_code == 200:
            d = resp.json()
            print(f"Status           : RUNNING (PID {d['pid']})")
            print(f"PC Name          : {d['server_name']}")
            print(f"Local IP / Port  : {d['primary_ip']}:{d['port']}")
            print(f"Relay Tunnel     : {'Connected' if d['relay_connected'] else 'Local Only'}")
            print(f"Paired Devices   : {d['paired_count']}")
            conns = d.get("connected_devices") or []
            print(f"Connected Now    : {len(conns)}")
            for c in conns:
                print(f"  - {c['device_name']} ({c['device_id']})")
            return 0
    except Exception:
        pass
    print("Status           : STOPPED (CONNECTO server is not running)")
    return 1


def cli_request_stop(port: int) -> int:
    try:
        resp = httpx.post(f"https://127.0.0.1:{port}/api/v1/local/shutdown", verify=False, timeout=3.0)
        if resp.status_code == 200:
            print("Shutdown signal delivered to running CONNECTO server.")
            return 0
    except Exception:
        pass
    print("Could not reach running CONNECTO server over loopback.")
    return 1


async def chrome_loopback_bridge_loop(state: ConnectoServerState) -> None:
    """
    Lightweight plain-HTTP loopback server on 127.0.0.1:<chrome_bridge_port>
    so the MV3 Chrome Extension can push active tabs reliably without self-signed cert warnings.
    Protected by constant-time X-Connecto-Bridge-Token validation and explicit chrome_tabs_enabled gate.
    """
    bridge_port = int(state.settings.get("chrome_bridge_port", 8768))
    if not check_port_available("127.0.0.1", bridge_port):
        state.logger.info(f"Chrome bridge port 127.0.0.1:{bridge_port} busy; skipping loopback bridge.")
        return

    bridge_app = FastAPI(title="CONNECTO Local Chrome Bridge", docs_url=None, redoc_url=None)

    @bridge_app.post("/local/chrome_tabs")
    async def bridge_ingest(
        request: Request,
        x_connecto_bridge_token: str = Header(default=""),
    ):
        host = request.client.host if request.client else ""
        if host not in ("127.0.0.1", "::1", "::ffff:127.0.0.1"):
            raise HTTPException(status_code=403, detail="Loopback only")
        expected = str(state.settings.get("chrome_bridge_token", "")).strip()
        if not expected or not hmac.compare_digest(expected, x_connecto_bridge_token.strip()):
            raise HTTPException(status_code=401, detail="Invalid bridge token")
        if not bool(state.settings.get("chrome_tabs_enabled", False)):
            state.chrome_tabs_store.clear()
            return {"accepted": False, "reason": "disabled_by_user"}
        payload = await request.json()
        tabs = payload.get("tabs") if isinstance(payload, dict) else []
        ext_ver = str(payload.get("extension_version", "")) if isinstance(payload, dict) else ""
        include_incog = bool(state.settings.get("chrome_include_incognito", False))
        count = state.chrome_tabs_store.update_tabs(tabs or [], ext_ver, include_incognito=include_incog)
        return {"accepted": True, "count": count}

    cfg = uvicorn.Config(
        app=bridge_app,
        host="127.0.0.1",
        port=bridge_port,
        log_level="warning",
        access_log=False,
    )
    bridge_server = uvicorn.Server(cfg)

    async def _watch_stop():
        await state.shutdown_event.wait()
        bridge_server.should_exit = True

    watcher = asyncio.create_task(_watch_stop())
    try:
        state.logger.info(f"Local Chrome Tab Bridge listening on http://127.0.0.1:{bridge_port}")
        await bridge_server.serve()
    finally:
        watcher.cancel()


async def run_server(args: argparse.Namespace) -> None:
    logger = setup_logging()
    lock = SingleInstanceLock("main_server", PID_PATH)
    acquired, existing_pid = lock.acquire()
    if not acquired:
        print(f"[ERROR] CONNECTO server is already running (PID {existing_pid}). Use CONNECTO STOP.bat first.")
        return

    settings = load_settings()
    if args.port:
        settings["port"] = args.port
    port = int(settings.get("port", 8765))

    if not check_port_available(args.host, port):
        lock.release()
        print(f"[ERROR] Port {port} is already in use by another application. Change 'port' in config/settings.json or stop the conflicting process.")
        return

    workspace = Path(args.workspace).resolve() if args.workspace else WORKSPACE_DIR

    state = ConnectoServerState(
        logger=logger,
        settings=settings,
        workspace_dir=workspace,
        auto_approve=args.auto_approve_for_tests,
    )
    app = create_app(state)
    print_banner_and_qr(state, show_qr=not args.no_qr)

    loop = asyncio.get_running_loop()
    state.loop = loop
    udp_transport = None
    try:
        udp_transport, _ = await loop.create_datagram_endpoint(
            lambda: UdpDiscoveryProtocol(state),
            local_addr=("0.0.0.0", state.discovery_port),
            allow_broadcast=True,
        )
    except OSError as exc:
        logger.warning(f"UDP discovery port {state.discovery_port} failed to bind: {exc}")

    config = uvicorn.Config(
        app=app,
        host=args.host,
        port=state.port,
        ssl_keyfile=str(KEY_PATH),
        ssl_certfile=str(CERT_PATH),
        ssl_version=ssl.PROTOCOL_TLS_SERVER,
        log_level="warning",
        access_log=False,
    )
    server = uvicorn.Server(config)

    tasks = [
        asyncio.create_task(server.serve()),
        asyncio.create_task(telemetry_broadcaster_loop(state)),
        asyncio.create_task(desktop_streamer_loop(state)),
        asyncio.create_task(mdns_responder_loop(state)),
        asyncio.create_task(bluetooth_spp_listener_loop(state)),
        asyncio.create_task(relay_tunnel_loop(state, app)),
        asyncio.create_task(chrome_loopback_bridge_loop(state)),
        asyncio.create_task(console_input_loop(state, show_qr=not args.no_qr)),
    ]

    async def _watch_shutdown():
        await state.shutdown_event.wait()
        server.should_exit = True

    tasks.append(asyncio.create_task(_watch_shutdown()))

    try:
        await tasks[0]
    except (KeyboardInterrupt, asyncio.CancelledError):
        pass
    finally:
        state.shutdown_event.set()
        if udp_transport is not None:
            udp_transport.close()
        for t in tasks[1:]:
            t.cancel()
        await asyncio.gather(*tasks[1:], return_exceptions=True)
        lock.release()
        logger.info("CONNECTO server shut down cleanly.")


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="CONNECTO Windows PC Connector Server")
    parser.add_argument("--host", default="0.0.0.0", help="Bind interface (LAN guarded)")
    parser.add_argument("--port", type=int, default=0, help="HTTPS/WSS server port (default 8765)")
    parser.add_argument("--workspace", default="", help="Authorized workspace directory override")
    parser.add_argument("--no-qr", action="store_true", help="Skip printing ASCII QR code")
    parser.add_argument("--status", action="store_true", help="Query running server status")
    parser.add_argument("--stop", action="store_true", help="Gracefully stop running server")
    parser.add_argument(
        "--auto-approve-for-tests",
        action="store_true",
        help="Auto-approve pairing/commands for automated test harnesses only",
    )
    return parser.parse_args()


if __name__ == "__main__":
    parsed = parse_args()
    settings = load_settings()
    target_port = parsed.port or int(settings.get("port", 8765))
    if parsed.status:
        sys.exit(cli_query_status(target_port))
    if parsed.stop:
        sys.exit(cli_request_stop(target_port))
    try:
        asyncio.run(run_server(parsed))
    except KeyboardInterrupt:
        print("\nCONNECTO stopped.")
