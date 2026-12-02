r"""
CONNECTO V4 — Independent Minimal-Privilege Emergency Control Agent (connecto_emergency_agent.py)

Strictly single-purpose daemon for emergency remote PC power management that:
- Runs independently of Main CONNECTO Server (connecto.py), GUI (connecto_gui.py), and Wake Agent (connecto_wake_agent.py)
- Listens on LAN HTTPS (:8769) AND maintains an independent outbound Relay tunnel (role=emergency_agent)
- Verifies persistent ECDSA P-256 device identity + key_fingerprint + non-revoked status +
  explicit separate permission ('emergency_power_control' & 'emergency_control_allowed') +
  timestamp freshness + single-use nonce replay protection + cryptographic signature
- Executes ONLY fixed power actions: {lock, sleep, hibernate, shutdown, restart, cancel}
  (ZERO arbitrary shell/CMD/PowerShell commands, ZERO file/desktop/browser access)
- Logs all authorized & denied requests to logs/emergency_agent.log and config/emergency_logs.json
"""

from __future__ import annotations

import argparse
import asyncio
import datetime
import ipaddress
import json
import logging
import os
import platform
import socket
import ssl
import subprocess
import sys
import threading
import time
from collections import defaultdict, deque
from logging.handlers import RotatingFileHandler
from pathlib import Path
from typing import Any, Callable, Optional

import httpx
import uvicorn
import websockets
from fastapi import FastAPI, HTTPException, Request
from fastapi.responses import JSONResponse
from pydantic import BaseModel, Field

from connecto_security import (
    build_emergency_canonical_message,
    check_and_consume_nonce,
    format_fingerprint_short,
    normalize_permissions_map,
    redact_secrets,
    verify_device_signature,
)
from connecto_startup import SingleInstanceLock

ROOT_DIR = Path(__file__).resolve().parent
CONFIG_DIR = ROOT_DIR / "config"
LOGS_DIR = ROOT_DIR / "logs"
SETTINGS_PATH = CONFIG_DIR / "settings.json"
PAIRED_PATH = CONFIG_DIR / "paired_devices.json"
EMERGENCY_LOGS_PATH = CONFIG_DIR / "emergency_logs.json"
EMERGENCY_PID_PATH = CONFIG_DIR / "emergency_agent.pid"
EMERGENCY_LOG_FILE = LOGS_DIR / "emergency_agent.log"
CERT_PATH = CONFIG_DIR / "cert.pem"
KEY_PATH = CONFIG_DIR / "key.pem"
LEGACY_CERT_PATH = CONFIG_DIR / "server.crt"
LEGACY_KEY_PATH = CONFIG_DIR / "server.key"

DEFAULT_EMERGENCY_PORT = 8769
EMERGENCY_CANONICAL_PREFIX = "CONNECTO_EMERGENCY_V1"
ALLOWED_EMERGENCY_ACTIONS = ("lock", "sleep", "hibernate", "shutdown", "restart", "cancel")

_RATE_LOCK = threading.Lock()
_RATE_BUCKETS: dict[str, deque[float]] = defaultdict(deque)
EMERGENCY_RATE_MAX = 10
EMERGENCY_RATE_WINDOW_SEC = 60.0


class EmergencyActionState:
    """Tracks live pending shutdown/restart countdown and last execution state."""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self.pending_action: Optional[str] = None
        self.execute_at_mono: float = 0.0
        self.delay_seconds: int = 0
        self.action_state: str = "idle"  # idle | pending | completed | failed | cancelled
        self.last_action: str = ""
        self.last_action_ts: int = 0
        self.last_result_message: str = ""

    def set_pending(self, action: str, delay_seconds: int, message: str) -> None:
        with self._lock:
            self.pending_action = action
            self.delay_seconds = max(0, int(delay_seconds))
            self.execute_at_mono = time.monotonic() + max(0, int(delay_seconds))
            self.action_state = "pending" if delay_seconds > 0 else "completed"
            self.last_action = action
            self.last_action_ts = int(time.time() * 1000)
            self.last_result_message = message

    def set_completed(self, action: str, message: str) -> None:
        with self._lock:
            if action == "cancel":
                self.pending_action = None
                self.delay_seconds = 0
                self.execute_at_mono = 0.0
                self.action_state = "cancelled"
            elif action in ("lock", "sleep", "hibernate"):
                self.action_state = "completed"
            self.last_action = action
            self.last_action_ts = int(time.time() * 1000)
            self.last_result_message = message

    def set_failed(self, action: str, message: str) -> None:
        with self._lock:
            self.action_state = "failed"
            self.last_action = action
            self.last_action_ts = int(time.time() * 1000)
            self.last_result_message = message

    def snapshot(self) -> dict[str, Any]:
        with self._lock:
            remaining = 0
            if self.pending_action:
                remaining = max(0, int(round(self.execute_at_mono - time.monotonic())))
                if remaining <= 0 and self.action_state == "pending":
                    self.pending_action = None
                    self.delay_seconds = 0
                    self.action_state = "completed"
            return {
                "pending_action": self.pending_action,
                "remaining_seconds": remaining,
                "action_state": self.action_state,
                "last_action": self.last_action,
                "last_action_ts": self.last_action_ts,
                "last_result_message": self.last_result_message,
            }


def setup_emergency_logger() -> logging.Logger:
    LOGS_DIR.mkdir(parents=True, exist_ok=True)
    logger = logging.getLogger("connecto_emergency_agent")
    logger.setLevel(logging.INFO)
    if not logger.handlers:
        fmt = logging.Formatter("%(asctime)s [%(levelname)s] %(message)s")
        fh = RotatingFileHandler(EMERGENCY_LOG_FILE, maxBytes=2 * 1024 * 1024, backupCount=3, encoding="utf-8")
        fh.setFormatter(fmt)
        sh = logging.StreamHandler(sys.stdout)
        sh.setFormatter(fmt)
        logger.addHandler(fh)
        logger.addHandler(sh)
    return logger


def load_json_safe(path: Path, default: Any) -> Any:
    if not path.exists():
        return default
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except Exception:
        return default


def append_emergency_log(entry: dict[str, Any]) -> None:
    CONFIG_DIR.mkdir(parents=True, exist_ok=True)
    logs = load_json_safe(EMERGENCY_LOGS_PATH, [])
    if not isinstance(logs, list):
        logs = []
    sanitized = {
        "ts": int(entry.get("ts") or time.time() * 1000),
        "time_str": datetime.datetime.now().strftime("%Y-%m-%d %H:%M:%S"),
        "device_id": str(entry.get("device_id", "")),
        "device_name": str(entry.get("device_name", "")),
        "key_fp_short": str(entry.get("key_fp_short", "")),
        "action": str(entry.get("action", "")),
        "delay_seconds": int(entry.get("delay_seconds", 0) or 0),
        "source": str(entry.get("source", "lan")),
        "status": str(entry.get("status", "unknown")),
        "reason": redact_secrets(str(entry.get("reason", ""))),
    }
    logs.insert(0, sanitized)
    EMERGENCY_LOGS_PATH.write_text(json.dumps(logs[:120], indent=2), encoding="utf-8")


def is_private_client_ip(host: Optional[str]) -> bool:
    if not host or host in ("testclient", "localhost"):
        return True
    try:
        cleaned = host.split("%")[0].removeprefix("::ffff:")
        ip = ipaddress.ip_address(cleaned)
        return ip.is_private or ip.is_loopback or ip.is_link_local
    except ValueError:
        return False


def _check_rate_limit(bucket_key: str) -> bool:
    now = time.monotonic()
    with _RATE_LOCK:
        dq = _RATE_BUCKETS[bucket_key]
        while dq and (now - dq[0]) > EMERGENCY_RATE_WINDOW_SEC:
            dq.popleft()
        if len(dq) >= EMERGENCY_RATE_MAX:
            return False
        dq.append(now)
        return True


def execute_windows_power_action(action: str, delay_seconds: int = 0) -> tuple[bool, str, bool]:
    """
    Execute ONLY fixed Windows OS power actions without any shell invocation.
    Returns (ok, message, simulated_non_windows).
    """
    norm = action.strip().lower()
    delay = max(0, min(300, int(delay_seconds)))

    if norm not in ALLOWED_EMERGENCY_ACTIONS:
        return False, f"Disallowed action: {action}", False

    if sys.platform != "win32":
        # Non-Windows CI/build/container environment: never shut down host Linux kernel
        return True, f"Simulated non-Windows dry-run for '{norm}' (delay={delay}s); Win32 API runs on Windows PC.", True

    creation_flags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
    try:
        import ctypes

        if norm == "lock":
            ok = bool(ctypes.windll.user32.LockWorkStation())
            return ok, "Windows workstation locked immediately." if ok else "LockWorkStation() returned false.", False

        if norm == "sleep":
            ok = bool(ctypes.windll.powrprof.SetSuspendState(False, False, False))
            if not ok:
                res = subprocess.run(
                    ["rundll32.exe", "powrprof.dll,SetSuspendState", "0,1,0"],
                    capture_output=True,
                    text=True,
                    timeout=8,
                    shell=False,
                    creationflags=creation_flags,
                )
                ok = res.returncode == 0
            return ok, "Windows PC entering Sleep state." if ok else "Sleep failed (hibernation/power policy may restrict SetSuspendState).", False

        if norm == "hibernate":
            ok = bool(ctypes.windll.powrprof.SetSuspendState(True, False, False))
            return ok, "Windows PC entering Hibernate state." if ok else "Hibernate failed (ensure hibernate is enabled via powercfg /h on).", False

        if norm == "shutdown":
            eff_delay = max(5, delay) if delay > 0 else 5
            res = subprocess.run(
                ["shutdown", "/s", "/t", str(eff_delay), "/c", "CONNECTO Emergency Control Shutdown"],
                capture_output=True,
                text=True,
                timeout=8,
                shell=False,
                creationflags=creation_flags,
            )
            msg = (res.stdout or res.stderr or "").strip()
            if res.returncode == 0:
                return True, f"Windows shutdown scheduled in {eff_delay}s.", False
            return False, msg or f"shutdown /s failed (exit {res.returncode})", False

        if norm == "restart":
            eff_delay = max(5, delay) if delay > 0 else 5
            res = subprocess.run(
                ["shutdown", "/r", "/t", str(eff_delay), "/c", "CONNECTO Emergency Control Restart"],
                capture_output=True,
                text=True,
                timeout=8,
                shell=False,
                creationflags=creation_flags,
            )
            msg = (res.stdout or res.stderr or "").strip()
            if res.returncode == 0:
                return True, f"Windows restart scheduled in {eff_delay}s.", False
            return False, msg or f"shutdown /r failed (exit {res.returncode})", False

        if norm == "cancel":
            res = subprocess.run(
                ["shutdown", "/a"],
                capture_output=True,
                text=True,
                timeout=8,
                shell=False,
                creationflags=creation_flags,
            )
            msg = (res.stdout or res.stderr or "").strip()
            if res.returncode == 0:
                return True, "Pending Windows shutdown/restart cancelled.", False
            return False, msg or "No pending Windows shutdown to cancel.", False

    except Exception as exc:
        return False, f"Windows power execution error: {exc}", False

    return False, f"Unhandled action: {norm}", False


class EmergencyActionBody(BaseModel):
    device_id: str = Field(min_length=4, max_length=128)
    action: str = Field(min_length=1, max_length=32)
    delay_seconds: int = Field(default=0, ge=0, le=300)
    timestamp_ms: int
    nonce: str = Field(min_length=12, max_length=128)
    signature_b64: str = Field(min_length=16, max_length=512)
    key_fingerprint: str = Field(default="", max_length=128)


def verify_and_handle_emergency_request(
    req: EmergencyActionBody | dict[str, Any],
    source: str = "lan",
    paired_devices_override: Optional[dict[str, Any]] = None,
    executor_fn: Optional[Callable[[str, int], tuple[bool, str, bool]]] = None,
    action_state: Optional[EmergencyActionState] = None,
    logger: Optional[logging.Logger] = None,
    bypass_rate_limit: bool = False,
) -> tuple[int, dict[str, Any]]:
    """
    Core cryptographic & separate-permission gatekeeper for the Emergency Control Agent.
    Returns (http_status_code, response_dict).
    """
    log = logger or setup_emergency_logger()
    try:
        body = req if isinstance(req, EmergencyActionBody) else EmergencyActionBody(**req)
    except Exception as exc:
        return 400, {"ok": False, "status": "rejected", "detail": f"Invalid emergency request payload: {exc}"}

    action = body.action.strip().lower()
    if action not in ALLOWED_EMERGENCY_ACTIONS:
        append_emergency_log(
            {
                "device_id": body.device_id,
                "action": action,
                "source": source,
                "status": "rejected",
                "reason": f"disallowed_action:{action}",
            }
        )
        return 403, {
            "ok": False,
            "status": "rejected",
            "detail": f"Emergency Control Agent rejects unsupported action '{action}'.",
        }

    if not bypass_rate_limit and not _check_rate_limit(f"{source}:{body.device_id}"):
        append_emergency_log(
            {
                "device_id": body.device_id,
                "action": action,
                "source": source,
                "status": "rejected",
                "reason": "rate_limited",
            }
        )
        return 429, {
            "ok": False,
            "status": "rate_limited",
            "detail": "Too many emergency control requests. Wait 60 seconds and try again.",
        }

    paired = paired_devices_override if paired_devices_override is not None else load_json_safe(PAIRED_PATH, {})
    record = paired.get(body.device_id) if isinstance(paired, dict) else None
    if not isinstance(record, dict):
        append_emergency_log(
            {
                "device_id": body.device_id,
                "action": action,
                "source": source,
                "status": "rejected",
                "reason": "unknown_device",
            }
        )
        return 401, {"ok": False, "status": "rejected", "detail": "Unknown or unpaired device."}

    dev_name = str(record.get("device_name", body.device_id))
    fp_short = format_fingerprint_short(str(record.get("key_fingerprint", "")))

    if record.get("revoked", False):
        append_emergency_log(
            {
                "device_id": body.device_id,
                "device_name": dev_name,
                "key_fp_short": fp_short,
                "action": action,
                "source": source,
                "status": "rejected",
                "reason": "device_revoked",
            }
        )
        return 403, {"ok": False, "status": "rejected", "detail": "Device trust has been revoked on Windows PC."}

    perms = normalize_permissions_map(record.get("permissions"))
    # Strict separation: NEVER accept vip_wake or power_control alone; require explicit emergency grant
    emergency_allowed = (
        bool(record.get("emergency_control_allowed", False))
        and bool(perms.get("emergency_power_control", False))
    )
    if not emergency_allowed:
        append_emergency_log(
            {
                "device_id": body.device_id,
                "device_name": dev_name,
                "key_fp_short": fp_short,
                "action": action,
                "source": source,
                "status": "rejected",
                "reason": "emergency_permission_not_granted",
            }
        )
        return 403, {
            "ok": False,
            "status": "rejected",
            "detail": "Emergency power control permission is not enabled for this device on Windows PC.",
        }

    stored_spki = str(record.get("public_key_spki_b64", "")).strip()
    stored_fp = str(record.get("key_fingerprint", "")).strip().lower()
    req_fp = body.key_fingerprint.strip().lower()
    if not stored_spki or not stored_fp:
        append_emergency_log(
            {
                "device_id": body.device_id,
                "device_name": dev_name,
                "action": action,
                "source": source,
                "status": "rejected",
                "reason": "no_registered_public_key",
            }
        )
        return 403, {"ok": False, "status": "rejected", "detail": "Device has no registered ECDSA public key."}

    if req_fp and req_fp != stored_fp:
        append_emergency_log(
            {
                "device_id": body.device_id,
                "device_name": dev_name,
                "key_fp_short": fp_short,
                "action": action,
                "source": source,
                "status": "rejected",
                "reason": "fingerprint_mismatch",
            }
        )
        return 403, {"ok": False, "status": "rejected", "detail": "Device key fingerprint mismatch."}

    ok_nonce, nonce_msg = check_and_consume_nonce(f"emergency:{body.device_id}:{body.nonce}", body.timestamp_ms)
    if not ok_nonce:
        append_emergency_log(
            {
                "device_id": body.device_id,
                "device_name": dev_name,
                "key_fp_short": fp_short,
                "action": action,
                "source": source,
                "status": "rejected",
                "reason": nonce_msg,
            }
        )
        return 403, {"ok": False, "status": "rejected", "detail": nonce_msg}

    eff_delay = max(0, min(300, int(body.delay_seconds)))
    canonical = build_emergency_canonical_message(
        device_id=body.device_id,
        key_fingerprint=stored_fp,
        action=action,
        delay_seconds=eff_delay,
        timestamp_ms=body.timestamp_ms,
        nonce=body.nonce,
    )
    if not verify_device_signature(stored_spki, canonical, body.signature_b64):
        append_emergency_log(
            {
                "device_id": body.device_id,
                "device_name": dev_name,
                "key_fp_short": fp_short,
                "action": action,
                "source": source,
                "status": "rejected",
                "reason": "invalid_signature",
            }
        )
        return 401, {"ok": False, "status": "rejected", "detail": "Cryptographic emergency signature verification failed."}

    exec_fn = executor_fn or execute_windows_power_action
    ok, exec_msg, simulated = exec_fn(action, eff_delay)
    state_obj = action_state or _GLOBAL_ACTION_STATE

    if ok:
        if action in ("shutdown", "restart"):
            applied_delay = max(5, eff_delay) if sys.platform == "win32" else eff_delay
            state_obj.set_pending(action, applied_delay, exec_msg)
            resp_status = "pending" if applied_delay > 0 else "completed"
        else:
            state_obj.set_completed(action, exec_msg)
            resp_status = "cancelled" if action == "cancel" else "completed"

        append_emergency_log(
            {
                "device_id": body.device_id,
                "device_name": dev_name,
                "key_fp_short": fp_short,
                "action": action,
                "delay_seconds": eff_delay,
                "source": source,
                "status": resp_status,
                "reason": exec_msg,
            }
        )
        log.info(f"EMERGENCY CONTROL executed: device={dev_name} action={action} delay={eff_delay}s status={resp_status} source={source}")
        snap = state_obj.snapshot()
        return 200, {
            "ok": True,
            "status": resp_status,
            "action": action,
            "pending_action": snap["pending_action"],
            "remaining_seconds": snap["remaining_seconds"],
            "action_state": snap["action_state"],
            "message": exec_msg,
            "simulated_non_windows": simulated,
        }

    state_obj.set_failed(action, exec_msg)
    append_emergency_log(
        {
            "device_id": body.device_id,
            "device_name": dev_name,
            "key_fp_short": fp_short,
            "action": action,
            "delay_seconds": eff_delay,
            "source": source,
            "status": "failed",
            "reason": exec_msg,
        }
    )
    return 500, {
        "ok": False,
        "status": "failed",
        "action": action,
        "detail": exec_msg,
        "simulated_non_windows": simulated,
    }


_GLOBAL_ACTION_STATE = EmergencyActionState()


class EmergencyAgentRuntime:
    def __init__(self, port: int, logger: logging.Logger) -> None:
        self.port = port
        self.logger = logger
        self.server_name = platform.node() or "Windows-PC"
        self.relay_connected = False
        self.action_state = _GLOBAL_ACTION_STATE
        self.shutdown_event = asyncio.Event()


def create_emergency_app(runtime: EmergencyAgentRuntime) -> FastAPI:
    app = FastAPI(title="CONNECTO Emergency Control Agent", docs_url=None, redoc_url=None)

    @app.middleware("http")
    async def lan_guard(request: Request, call_next):
        host = request.client.host if request.client else None
        if not is_private_client_ip(host):
            return JSONResponse({"detail": "Private LAN only"}, status_code=403)
        return await call_next(request)

    @app.get("/health")
    async def health():
        return {
            "service": "connecto-emergency-agent",
            "protocol_version": "4.0",
            "server_name": runtime.server_name,
            "port": runtime.port,
            "tls": CERT_PATH.exists() and KEY_PATH.exists(),
            "relay_connected": runtime.relay_connected,
            "supported_actions": list(ALLOWED_EMERGENCY_ACTIONS),
            "os_platform": sys.platform,
            "ts": int(time.time() * 1000),
        }

    @app.get("/api/v1/emergency/status")
    async def emergency_status():
        snap = runtime.action_state.snapshot()
        return {
            "service": "connecto-emergency-agent",
            "online": True,
            "server_name": runtime.server_name,
            "relay_connected": runtime.relay_connected,
            "supported_actions": list(ALLOWED_EMERGENCY_ACTIONS),
            "os_platform": sys.platform,
            "simulated_non_windows": sys.platform != "win32",
            **snap,
        }

    @app.post("/api/v1/emergency/action")
    async def emergency_action(body: EmergencyActionBody):
        code, payload = await asyncio.to_thread(
            verify_and_handle_emergency_request,
            body,
            source="lan",
            action_state=runtime.action_state,
            logger=runtime.logger,
        )
        return JSONResponse(payload, status_code=code)

    @app.get("/api/v1/local/status")
    async def local_status(request: Request):
        host = request.client.host if request.client else ""
        if host not in ("127.0.0.1", "::1", "::ffff:127.0.0.1", "testclient"):
            raise HTTPException(status_code=403, detail="Loopback only")
        snap = runtime.action_state.snapshot()
        return {
            "running": True,
            "pid": os.getpid(),
            "port": runtime.port,
            "server_name": runtime.server_name,
            "relay_connected": runtime.relay_connected,
            **snap,
        }

    @app.post("/api/v1/local/shutdown")
    async def local_shutdown(request: Request):
        host = request.client.host if request.client else ""
        if host not in ("127.0.0.1", "::1", "::ffff:127.0.0.1", "testclient"):
            raise HTTPException(status_code=403, detail="Loopback only")
        runtime.shutdown_event.set()
        return {"stopping": True}

    return app


async def emergency_relay_loop(runtime: EmergencyAgentRuntime) -> None:
    backoff = 2
    while not runtime.shutdown_event.is_set():
        settings = load_json_safe(SETTINGS_PATH, {})
        if not isinstance(settings, dict) or not settings.get("relay_enabled") or not settings.get("relay_url") or not settings.get("relay_id"):
            runtime.relay_connected = False
            await asyncio.sleep(4)
            continue

        base = str(settings["relay_url"]).strip().rstrip("/")
        if base.startswith("https://"):
            base = "wss://" + base[8:]
        elif base.startswith("http://"):
            base = "ws://" + base[7:]
        relay_id = str(settings["relay_id"]).strip()
        relay_secret = str(settings.get("relay_secret", "")).strip()
        ws_url = f"{base}/relay/pc?relay_id={relay_id}&pc_name={runtime.server_name}&role=emergency_agent"
        headers = {"X-Relay-Secret": relay_secret} if relay_secret else {}

        try:
            async with websockets.connect(
                ws_url,
                additional_headers=headers,
                ping_interval=20,
                ping_timeout=15,
            ) as rws:
                runtime.relay_connected = True
                backoff = 2
                runtime.logger.info("Emergency Control Agent connected to Remote Relay (role=emergency_agent).")
                while not runtime.shutdown_event.is_set():
                    try:
                        raw = await asyncio.wait_for(rws.recv(), timeout=25.0)
                    except asyncio.TimeoutError:
                        await rws.send(json.dumps({"type": "relay_ping", "ts": int(time.time() * 1000)}))
                        continue
                    msg = json.loads(raw)
                    mtype = msg.get("type")
                    if mtype == "emergency_request":
                        req_payload = msg.get("payload") or {}
                        client_id = msg.get("client_id", "")
                        request_id = msg.get("request_id", "")
                        code, resp_payload = await asyncio.to_thread(
                            verify_and_handle_emergency_request,
                            req_payload,
                            source="relay",
                            action_state=runtime.action_state,
                            logger=runtime.logger,
                        )
                        await rws.send(
                            json.dumps(
                                {
                                    "type": "emergency_response",
                                    "client_id": client_id,
                                    "request_id": request_id,
                                    "status_code": code,
                                    "payload": resp_payload,
                                }
                            )
                        )
                    elif mtype == "emergency_status_query":
                        client_id = msg.get("client_id", "")
                        request_id = msg.get("request_id", "")
                        snap = runtime.action_state.snapshot()
                        await rws.send(
                            json.dumps(
                                {
                                    "type": "emergency_status_response",
                                    "client_id": client_id,
                                    "request_id": request_id,
                                    "payload": {
                                        "online": True,
                                        "server_name": runtime.server_name,
                                        "simulated_non_windows": sys.platform != "win32",
                                        **snap,
                                    },
                                }
                            )
                        )
        except Exception as exc:
            runtime.relay_connected = False
            runtime.logger.info(f"Emergency relay disconnected ({redact_secrets(str(exc))}); retry in {backoff}s")
            await asyncio.sleep(backoff)
            backoff = min(backoff * 2, 30)


def _start_tray_if_available(runtime: EmergencyAgentRuntime, loop: asyncio.AbstractEventLoop) -> None:
    try:
        import pystray
        from PIL import Image, ImageDraw
    except Exception:
        return

    def _run():
        img = Image.new("RGB", (64, 64), (185, 28, 28))
        d = ImageDraw.Draw(img)
        d.ellipse((12, 12, 52, 52), fill=(254, 226, 226))
        d.rectangle((29, 8, 35, 32), fill=(185, 28, 28))

        def _quit(_icon, _item):
            loop.call_soon_threadsafe(runtime.shutdown_event.set)
            _icon.stop()

        icon = pystray.Icon(
            "CONNECTO Emergency Agent",
            img,
            f"CONNECTO Emergency Agent (:{runtime.port})",
            menu=pystray.Menu(pystray.MenuItem("Stop Emergency Agent", _quit)),
        )
        icon.run()

    threading.Thread(target=_run, daemon=True).start()


def _resolve_cert_paths() -> tuple[Optional[Path], Optional[Path]]:
    if CERT_PATH.exists() and KEY_PATH.exists():
        return CERT_PATH, KEY_PATH
    if LEGACY_CERT_PATH.exists() and LEGACY_KEY_PATH.exists():
        return LEGACY_CERT_PATH, LEGACY_KEY_PATH
    # Bootstrap minimal self-signed cert if emergency agent starts before main server ever ran
    try:
        from connecto import ensure_tls_certificate
        ensure_tls_certificate(["127.0.0.1"])
        if CERT_PATH.exists() and KEY_PATH.exists():
            return CERT_PATH, KEY_PATH
    except Exception:
        pass
    return None, None


async def run_emergency_agent(host: str, port: int, no_tray: bool) -> None:
    logger = setup_emergency_logger()
    lock = SingleInstanceLock("emergency_agent", EMERGENCY_PID_PATH)
    acquired, existing_pid = lock.acquire()
    if not acquired:
        logger.info(f"Emergency Control Agent is already running (PID {existing_pid}).")
        return

    sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    try:
        sock.bind((host, port))
        sock.close()
    except OSError:
        sock.close()
        lock.release()
        logger.error(f"Emergency Control Agent port {port} is already in use.")
        return

    runtime = EmergencyAgentRuntime(port=port, logger=logger)
    app = create_emergency_app(runtime)
    cert_file, key_file = _resolve_cert_paths()

    cfg_kwargs: dict[str, Any] = {
        "app": app,
        "host": host,
        "port": port,
        "log_level": "warning",
        "access_log": False,
    }
    if cert_file and key_file:
        cfg_kwargs["ssl_certfile"] = str(cert_file)
        cfg_kwargs["ssl_keyfile"] = str(key_file)
        cfg_kwargs["ssl_version"] = ssl.PROTOCOL_TLS_SERVER

    server = uvicorn.Server(uvicorn.Config(**cfg_kwargs))
    loop = asyncio.get_running_loop()
    if not no_tray and sys.platform == "win32":
        _start_tray_if_available(runtime, loop)

    relay_task = asyncio.create_task(emergency_relay_loop(runtime))

    async def _watch_stop():
        await runtime.shutdown_event.wait()
        server.should_exit = True

    stop_task = asyncio.create_task(_watch_stop())
    logger.info(f"CONNECTO Emergency Control Agent listening on :{port} (actions={','.join(ALLOWED_EMERGENCY_ACTIONS)})")
    try:
        await server.serve()
    finally:
        runtime.shutdown_event.set()
        relay_task.cancel()
        stop_task.cancel()
        await asyncio.gather(relay_task, stop_task, return_exceptions=True)
        lock.release()
        logger.info("Emergency Control Agent stopped cleanly.")


def query_emergency_agent_status(port: int) -> dict[str, Any]:
    for scheme in ("https", "http"):
        try:
            r = httpx.get(f"{scheme}://127.0.0.1:{port}/api/v1/local/status", verify=False, timeout=1.5)
            if r.status_code == 200:
                return r.json()
        except Exception:
            continue
    return {"running": False, "port": port}


def main() -> None:
    parser = argparse.ArgumentParser(description="CONNECTO V4 Independent Emergency Control Agent")
    parser.add_argument("--host", default="0.0.0.0")
    parser.add_argument("--port", type=int, default=0)
    parser.add_argument("--no-tray", action="store_true")
    parser.add_argument("--status", action="store_true")
    args = parser.parse_args()

    settings = load_json_safe(SETTINGS_PATH, {})
    port = args.port or int((settings or {}).get("emergency_port", DEFAULT_EMERGENCY_PORT))
    if args.status:
        st = query_emergency_agent_status(port)
        print(json.dumps(st, indent=2))
        sys.exit(0 if st.get("running") else 1)

    try:
        asyncio.run(run_emergency_agent(args.host, port, args.no_tray))
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
