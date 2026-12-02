r"""
CONNECTO FINAL — Independent Minimal-Privilege VIP Wake Agent (connecto_wake_agent.py)

Strictly single-purpose daemon that:
- Runs independently of the main CONNECTO server (tray/background process)
- Listens on a private-LAN TLS HTTPS endpoint (:8767) and optional outbound Relay wake channel
- Verifies cryptographic ECDSA P-256 device signature + key_fingerprint + timestamp freshness +
  single-use nonce replay protection + explicit vip_wake_allowed allowlist
- Strictly allowed ONLY to check main server health and start the fixed configured CONNECTO server command
  (NEVER executes arbitrary shell/CMD/PowerShell commands, files, screen, power, or browser operations)
- Logs every wake attempt to logs/wake_agent.log and config/wake_logs.json
"""

from __future__ import annotations

import argparse
import asyncio
import datetime
import ipaddress
import json
import logging
import os
import socket
import ssl
import subprocess
import sys
import threading
import time
import uuid
from logging.handlers import RotatingFileHandler
from pathlib import Path
from typing import Any, Callable, Optional

import httpx
import psutil
import uvicorn
import websockets
from fastapi import FastAPI, HTTPException, Request
from fastapi.responses import JSONResponse
from pydantic import BaseModel

from connecto_security import (
    check_and_consume_nonce,
    normalize_permissions_map,
    redact_secrets,
    verify_device_signature,
)
from connecto_startup import SingleInstanceLock, resolve_python_executable

ROOT_DIR = Path(__file__).resolve().parent
CONFIG_DIR = ROOT_DIR / "config"
LOGS_DIR = ROOT_DIR / "logs"
SETTINGS_PATH = CONFIG_DIR / "settings.json"
PAIRED_PATH = CONFIG_DIR / "paired_devices.json"
WAKE_LOGS_PATH = CONFIG_DIR / "wake_logs.json"
WAKE_PID_PATH = CONFIG_DIR / "wake_agent.pid"
WAKE_LOG_FILE = LOGS_DIR / "wake_agent.log"
CERT_PATH = CONFIG_DIR / "cert.pem"
KEY_PATH = CONFIG_DIR / "key.pem"
LEGACY_CERT_PATH = CONFIG_DIR / "server.crt"
LEGACY_KEY_PATH = CONFIG_DIR / "server.key"

DEFAULT_WAKE_PORT = 8767
WAKE_CANONICAL_PREFIX = "CONNECTO_WAKE_V1"


def setup_wake_logger() -> logging.Logger:
    LOGS_DIR.mkdir(parents=True, exist_ok=True)
    logger = logging.getLogger("connecto_wake_agent")
    logger.setLevel(logging.INFO)
    if not logger.handlers:
        fmt = logging.Formatter("%(asctime)s [%(levelname)s] %(message)s")
        fh = RotatingFileHandler(WAKE_LOG_FILE, maxBytes=2 * 1024 * 1024, backupCount=3, encoding="utf-8")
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


def append_wake_log(entry: dict[str, Any]) -> None:
    CONFIG_DIR.mkdir(parents=True, exist_ok=True)
    logs = load_json_safe(WAKE_LOGS_PATH, [])
    if not isinstance(logs, list):
        logs = []
    sanitized = {
        "ts": int(entry.get("ts") or time.time() * 1000),
        "time_str": datetime.datetime.now().strftime("%Y-%m-%d %H:%M:%S"),
        "device_id": str(entry.get("device_id", "")),
        "device_name": str(entry.get("device_name", "")),
        "source": str(entry.get("source", "lan")),
        "status": str(entry.get("status", "unknown")),
        "reason": redact_secrets(str(entry.get("reason", ""))),
    }
    logs.insert(0, sanitized)
    WAKE_LOGS_PATH.write_text(json.dumps(logs[:100], indent=2), encoding="utf-8")


def build_wake_canonical_message(device_id: str, key_fingerprint: str, timestamp_ms: int, nonce: str) -> str:
    return f"{WAKE_CANONICAL_PREFIX}|{device_id}|{key_fingerprint.lower()}|{timestamp_ms}|{nonce}"


def is_private_client_ip(host: Optional[str]) -> bool:
    if not host or host in ("testclient", "localhost"):
        return True
    try:
        cleaned = host.split("%")[0].removeprefix("::ffff:")
        ip = ipaddress.ip_address(cleaned)
        return ip.is_private or ip.is_loopback or ip.is_link_local
    except ValueError:
        return False


def get_local_wol_macs() -> list[dict[str, str]]:
    """Return non-loopback local NIC MAC addresses for Wake-on-LAN configuration."""
    out: list[dict[str, str]] = []
    try:
        stats = psutil.net_if_stats()
        addrs = psutil.net_if_addrs()
        for iface, addr_list in addrs.items():
            st = stats.get(iface)
            if st is not None and not st.isup:
                continue
            mac = ""
            ipv4 = ""
            for a in addr_list:
                fam = getattr(a.family, "name", str(a.family))
                if fam in ("AF_LINK", "AF_PACKET") or getattr(a, "family", None) == getattr(psutil, "AF_LINK", -1):
                    if a.address and ":" in a.address or "-" in a.address:
                        cand = a.address.replace("-", ":").upper()
                        if cand != "00:00:00:00:00:00":
                            mac = cand
                elif a.family == socket.AF_INET and not a.address.startswith("127."):
                    ipv4 = a.address
            if mac and ipv4:
                out.append({"interface": iface, "mac": mac, "ip": ipv4})
    except Exception:
        pass
    return out


def is_main_server_healthy(main_port: int) -> bool:
    try:
        resp = httpx.get(f"https://127.0.0.1:{main_port}/api/v1/health", verify=False, timeout=1.5)
        return resp.status_code == 200 and resp.json().get("service") == "connecto"
    except Exception:
        return False


def launch_fixed_main_server(main_port: int, logger: logging.Logger) -> tuple[bool, str]:
    """
    Start ONLY the fixed configured CONNECTO server command without shell execution.
    Waits up to 12 seconds for local health verification.
    """
    if is_main_server_healthy(main_port):
        return True, "already_running"

    py_exe = resolve_python_executable(prefer_windowless=True)
    server_script = ROOT_DIR / "connecto.py"
    if not server_script.is_file():
        return False, "connecto.py executable not found"

    # Fixed, non-customizable command — zero user-controlled CLI args allowed
    fixed_cmd = [py_exe, str(server_script), "--no-qr"]
    creation_flags = 0
    if sys.platform == "win32":
        creation_flags = getattr(subprocess, "CREATE_NEW_PROCESS_GROUP", 0) | getattr(subprocess, "DETACHED_PROCESS", 0) | getattr(subprocess, "CREATE_NO_WINDOW", 0)

    try:
        subprocess.Popen(
            fixed_cmd,
            cwd=str(ROOT_DIR),
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            stdin=subprocess.DEVNULL,
            shell=False,
            creationflags=creation_flags,
        )
    except Exception as exc:
        logger.error(f"Failed launching main server: {exc}")
        return False, f"spawn_failed: {exc}"

    deadline = time.monotonic() + 12.0
    while time.monotonic() < deadline:
        time.sleep(0.45)
        if is_main_server_healthy(main_port):
            return True, "started"
    return False, "server_start_timeout"


class WakeRequestBody(BaseModel):
    device_id: str
    key_fingerprint: str
    timestamp_ms: int
    nonce: str
    signature_b64: str
    action: str = "wake_server"


def verify_and_handle_wake_request(
    req: WakeRequestBody | dict[str, Any],
    source: str = "lan",
    paired_devices_override: Optional[dict[str, Any]] = None,
    starter_fn: Optional[Callable[[int, logging.Logger], tuple[bool, str]]] = None,
    main_port: int = 8765,
    logger: Optional[logging.Logger] = None,
) -> tuple[int, dict[str, Any]]:
    """
    Core cryptographic & allowlist gatekeeper for VIP Wake Agent.
    Returns (http_status_code, response_dict).
    """
    log = logger or setup_wake_logger()
    body = req if isinstance(req, WakeRequestBody) else WakeRequestBody(**req)

    # Strictly enforce single action scope
    if body.action != "wake_server":
        append_wake_log(
            {"device_id": body.device_id, "source": source, "status": "rejected", "reason": f"disallowed_action:{body.action}"}
        )
        return 403, {"ok": False, "status": "rejected", "detail": "Wake Agent only permits 'wake_server'."}

    paired = paired_devices_override if paired_devices_override is not None else load_json_safe(PAIRED_PATH, {})
    record = paired.get(body.device_id) if isinstance(paired, dict) else None
    if not isinstance(record, dict):
        append_wake_log(
            {"device_id": body.device_id, "source": source, "status": "rejected", "reason": "unknown_device"}
        )
        return 401, {"ok": False, "status": "rejected", "detail": "Unknown or unpaired device."}

    dev_name = str(record.get("device_name", body.device_id))
    if record.get("revoked", False):
        append_wake_log(
            {"device_id": body.device_id, "device_name": dev_name, "source": source, "status": "rejected", "reason": "device_revoked"}
        )
        return 403, {"ok": False, "status": "rejected", "detail": "Device has been revoked."}

    perms = normalize_permissions_map(record.get("permissions"))
    vip_wake_allowed = bool(record.get("vip_wake_allowed", False)) and bool(perms.get("vip_wake", False))
    if not vip_wake_allowed:
        append_wake_log(
            {"device_id": body.device_id, "device_name": dev_name, "source": source, "status": "rejected", "reason": "vip_wake_not_authorized"}
        )
        return 403, {
            "ok": False,
            "status": "rejected",
            "detail": "VIP Wake is not enabled for this device. Enable 'Allow VIP Wake' in CONNECTO Windows GUI.",
        }

    stored_spki = str(record.get("public_key_spki_b64", "")).strip()
    stored_fp = str(record.get("key_fingerprint", "")).strip().lower()
    if not stored_spki or not stored_fp:
        append_wake_log(
            {"device_id": body.device_id, "device_name": dev_name, "source": source, "status": "rejected", "reason": "missing_device_public_key"}
        )
        return 403, {"ok": False, "status": "rejected", "detail": "Device has no registered ECDSA public key."}

    if body.key_fingerprint.strip().lower() != stored_fp:
        append_wake_log(
            {"device_id": body.device_id, "device_name": dev_name, "source": source, "status": "rejected", "reason": "fingerprint_mismatch"}
        )
        return 403, {"ok": False, "status": "rejected", "detail": "Device key fingerprint mismatch."}

    nonce_ok, nonce_reason = check_and_consume_nonce(body.nonce, timestamp_ms=body.timestamp_ms, max_skew_ms=120_000)
    if not nonce_ok:
        append_wake_log(
            {"device_id": body.device_id, "device_name": dev_name, "source": source, "status": "rejected", "reason": nonce_reason}
        )
        return 401, {"ok": False, "status": "rejected", "detail": nonce_reason}

    canonical_msg = build_wake_canonical_message(body.device_id, stored_fp, body.timestamp_ms, body.nonce)
    if not verify_device_signature(stored_spki, canonical_msg, body.signature_b64):
        append_wake_log(
            {"device_id": body.device_id, "device_name": dev_name, "source": source, "status": "rejected", "reason": "invalid_signature"}
        )
        return 401, {"ok": False, "status": "rejected", "detail": "Invalid cryptographic device signature."}

    # Update last_wake_request metadata in paired_devices.json if file-backed
    if paired_devices_override is None and isinstance(paired, dict):
        try:
            record["last_wake_request"] = int(time.time() * 1000)
            PAIRED_PATH.write_text(json.dumps(paired, indent=2), encoding="utf-8")
        except Exception:
            pass

    starter = starter_fn or launch_fixed_main_server
    ok, status_msg = starter(main_port, log)
    if not ok:
        append_wake_log(
            {"device_id": body.device_id, "device_name": dev_name, "source": source, "status": "error", "reason": status_msg}
        )
        return 500, {"ok": False, "status": "error", "detail": f"Wake start failed: {status_msg}"}

    append_wake_log(
        {"device_id": body.device_id, "device_name": dev_name, "source": source, "status": status_msg, "reason": "authorized_vip_wake"}
    )
    log.info(f"VIP Wake approved ({status_msg}) for device '{dev_name}' ({body.device_id}) via {source}")
    return 200, {
        "ok": True,
        "status": status_msg,
        "server_port": main_port,
        "power_state": "windows_on_server_ready",
        "message": "CONNECTO main server is running and ready for secure connection.",
    }


def create_wake_app(logger: logging.Logger) -> FastAPI:
    app = FastAPI(title="CONNECTO VIP Wake Agent", version="1.0", docs_url=None, redoc_url=None)

    @app.middleware("http")
    async def lan_only_guard(request: Request, call_next):
        host = request.client.host if request.client else None
        if not is_private_client_ip(host):
            return JSONResponse(status_code=403, content={"detail": "Local network only."})
        return await call_next(request)

    @app.get("/api/v1/wake/health")
    async def wake_health():
        settings = load_json_safe(SETTINGS_PATH, {})
        main_port = int(settings.get("port", 8765))
        return {
            "service": "connecto_wake_agent",
            "version": "1.0",
            "main_server_running": is_main_server_healthy(main_port),
            "main_port": main_port,
            "wake_port": int(settings.get("wake_port", DEFAULT_WAKE_PORT)),
            "wol_nics": get_local_wol_macs(),
            "power_states_info": {
                "windows_on_server_stopped": "Wake Agent can verify VIP signature and start CONNECTO server immediately.",
                "windows_sleeping": "Requires hardware/OS Wake-on-LAN (NIC + BIOS + router/hotspot subnet) before Wake Agent can run.",
                "windows_shutdown": "Requires hardware Wake-on-LAN (BIOS/UEFI + AC power + compatible NIC); software cannot wake powered-off PC.",
            },
        }

    @app.post("/api/v1/wake/server")
    async def wake_server(body: WakeRequestBody):
        settings = load_json_safe(SETTINGS_PATH, {})
        main_port = int(settings.get("port", 8765))
        code, payload = verify_and_handle_wake_request(body, source="lan", main_port=main_port, logger=logger)
        if code >= 400:
            raise HTTPException(status_code=code, detail=payload.get("detail", "Wake rejected"))
        return payload

    return app


async def relay_wake_listener_loop(logger: logging.Logger, stop_evt: asyncio.Event) -> None:
    """Outbound WSS listener connecting to relay_server.py as role='wake_agent' when configured."""
    backoff = 2
    while not stop_evt.is_set():
        settings = load_json_safe(SETTINGS_PATH, {})
        relay_enabled = bool(settings.get("relay_enabled", False))
        relay_url = str(settings.get("relay_url", "")).strip().rstrip("/")
        relay_id = str(settings.get("relay_id", "")).strip()
        relay_secret = str(settings.get("relay_secret", "")).strip()
        main_port = int(settings.get("port", 8765))

        if not relay_enabled or not relay_url or not relay_id:
            await asyncio.sleep(5)
            continue

        ws_url = relay_url
        if ws_url.startswith("https://"):
            ws_url = "wss://" + ws_url[8:]
        elif ws_url.startswith("http://"):
            ws_url = "ws://" + ws_url[7:]
        ws_url = f"{ws_url}/relay/pc?relay_id={relay_id}&pc_name={socket.gethostname()}&role=wake_agent"
        headers = {"X-Relay-Secret": relay_secret} if relay_secret else {}

        try:
            async with websockets.connect(ws_url, additional_headers=headers, ping_interval=25, ping_timeout=15) as ws:
                backoff = 2
                logger.info("Wake Agent connected to Relay wake channel.")
                while not stop_evt.is_set():
                    try:
                        raw = await asyncio.wait_for(ws.recv(), timeout=1.0)
                    except asyncio.TimeoutError:
                        continue
                    msg = json.loads(raw)
                    if msg.get("type") == "wake_request":
                        req_id = str(msg.get("request_id", ""))
                        client_id = str(msg.get("client_id", ""))
                        req_payload = msg.get("payload") or {}
                        try:
                            code, resp = verify_and_handle_wake_request(
                                req_payload,
                                source="relay",
                                main_port=main_port,
                                logger=logger,
                            )
                        except Exception as exc:
                            code, resp = 400, {"ok": False, "status": "error", "detail": str(exc)}
                        await ws.send(
                            json.dumps(
                                {
                                    "type": "wake_response",
                                    "client_id": client_id,
                                    "request_id": req_id,
                                    "status_code": code,
                                    "payload": resp,
                                }
                            )
                        )
        except Exception as exc:
            logger.debug(f"Relay wake listener retrying in {backoff}s ({exc})")
            await asyncio.sleep(backoff)
            backoff = min(backoff * 2, 30)


def _maybe_start_tray_icon(stop_evt: asyncio.Event, logger: logging.Logger) -> None:
    try:
        import pystray  # type: ignore
        from PIL import Image, ImageDraw

        img = Image.new("RGB", (64, 64), "#0F172A")
        d = ImageDraw.Draw(img)
        d.ellipse((10, 10, 54, 54), fill="#0284C7")
        d.text((22, 20), "W", fill="#FFFFFF")

        def _quit(icon, _item):
            stop_evt.set()
            icon.stop()

        icon = pystray.Icon(
            "CONNECTO_WakeAgent",
            img,
            "CONNECTO VIP Wake Agent",
            menu=pystray.Menu(pystray.MenuItem("Quit Wake Agent", _quit)),
        )
        threading.Thread(target=icon.run, daemon=True, name="wake-tray").start()
    except Exception:
        logger.info("Running Wake Agent without system tray icon (pystray not installed).")


async def run_wake_agent(port_override: int = 0) -> None:
    logger = setup_wake_logger()
    lock = SingleInstanceLock("wake_agent", WAKE_PID_PATH)
    acquired, existing_pid = lock.acquire()
    if not acquired:
        print(f"[INFO] CONNECTO Wake Agent is already running (PID {existing_pid}).")
        return

    settings = load_json_safe(SETTINGS_PATH, {})
    wake_port = port_override or int(settings.get("wake_port", DEFAULT_WAKE_PORT))
    stop_evt = asyncio.Event()
    _maybe_start_tray_icon(stop_evt, logger)

    ssl_kwargs: dict[str, Any] = {}
    cert_file = CERT_PATH if CERT_PATH.exists() and KEY_PATH.exists() else (LEGACY_CERT_PATH if LEGACY_CERT_PATH.exists() and LEGACY_KEY_PATH.exists() else None)
    key_file = KEY_PATH if cert_file == CERT_PATH else LEGACY_KEY_PATH
    if cert_file and key_file.exists():
        ssl_kwargs = {
            "ssl_keyfile": str(key_file),
            "ssl_certfile": str(cert_file),
            "ssl_version": ssl.PROTOCOL_TLS_SERVER,
        }
    else:
        try:
            from connecto import ensure_tls_certificate, detect_network_interfaces
            ensure_tls_certificate([i["ip"] for i in detect_network_interfaces()])
            if CERT_PATH.exists() and KEY_PATH.exists():
                ssl_kwargs = {
                    "ssl_keyfile": str(KEY_PATH),
                    "ssl_certfile": str(CERT_PATH),
                    "ssl_version": ssl.PROTOCOL_TLS_SERVER,
                }
        except Exception as exc:
            logger.warning(f"Could not auto-generate TLS certificate for Wake Agent: {exc}")

    app = create_wake_app(logger)
    config = uvicorn.Config(app=app, host="0.0.0.0", port=wake_port, log_level="warning", access_log=False, **ssl_kwargs)
    server = uvicorn.Server(config)

    async def _watch_stop() -> None:
        while not stop_evt.is_set():
            await asyncio.sleep(0.5)
        server.should_exit = True

    tasks = [
        asyncio.create_task(server.serve()),
        asyncio.create_task(relay_wake_listener_loop(logger, stop_evt)),
        asyncio.create_task(_watch_stop()),
    ]
    logger.info(f"CONNECTO VIP Wake Agent listening on :{wake_port} (strictly scoped to VIP server wake).")
    try:
        await tasks[0]
    finally:
        stop_evt.set()
        for t in tasks[1:]:
            t.cancel()
        await asyncio.gather(*tasks[1:], return_exceptions=True)
        lock.release()


def cli_status(port: int) -> int:
    try:
        resp = httpx.get(f"https://127.0.0.1:{port}/api/v1/wake/health", verify=False, timeout=2.0)
        if resp.status_code == 200:
            print(json.dumps(resp.json(), indent=2))
            return 0
    except Exception:
        pass
    print("Wake Agent is NOT running.")
    return 1


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="CONNECTO VIP Wake Agent")
    parser.add_argument("--port", type=int, default=0, help="Override Wake Agent HTTPS port (default 8767)")
    parser.add_argument("--status", action="store_true", help="Check Wake Agent health")
    ns = parser.parse_args()
    s = load_json_safe(SETTINGS_PATH, {})
    target_port = ns.port or int(s.get("wake_port", DEFAULT_WAKE_PORT))
    if ns.status:
        sys.exit(cli_status(target_port))
    try:
        asyncio.run(run_wake_agent(port_override=ns.port))
    except KeyboardInterrupt:
        print("\nCONNECTO Wake Agent stopped.")
