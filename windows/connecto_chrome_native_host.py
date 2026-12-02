r"""
CONNECTO FINAL — Chrome Native Messaging Host Helper (connecto_chrome_native_host.py)

Optional stdin/stdout 4-byte length-prefixed Native Messaging forwarder that validates
tab metadata JSON from Chrome and forwards strictly over loopback to the local CONNECTO bridge.
"""

from __future__ import annotations

import json
import struct
import sys
from pathlib import Path

import httpx

CONFIG_DIR = Path(__file__).resolve().parent / "config"
SETTINGS_PATH = CONFIG_DIR / "settings.json"


def _read_native_message() -> dict:
    raw_len = sys.stdin.buffer.read(4)
    if len(raw_len) < 4:
        return {}
    msg_len = struct.unpack("<I", raw_len)[0]
    if msg_len <= 0 or msg_len > 4 * 1024 * 1024:
        return {}
    payload = sys.stdin.buffer.read(msg_len)
    return json.loads(payload.decode("utf-8"))


def _write_native_message(obj: dict) -> None:
    encoded = json.dumps(obj).encode("utf-8")
    sys.stdout.buffer.write(struct.pack("<I", len(encoded)))
    sys.stdout.buffer.write(encoded)
    sys.stdout.buffer.flush()


def main() -> int:
    msg = _read_native_message()
    if not msg:
        return 0
    settings = {}
    if SETTINGS_PATH.exists():
        try:
            settings = json.loads(SETTINGS_PATH.read_text(encoding="utf-8"))
        except Exception:
            settings = {}
    bridge_port = int(settings.get("chrome_bridge_port", 8768))
    bridge_token = str(settings.get("chrome_bridge_token", "")).strip()
    try:
        resp = httpx.post(
            f"http://127.0.0.1:{bridge_port}/local/chrome_tabs",
            headers={"X-Connecto-Bridge-Token": bridge_token},
            json=msg,
            timeout=2.0,
        )
        _write_native_message({"ok": resp.status_code == 200, "status": resp.status_code})
    except Exception as exc:
        _write_native_message({"ok": False, "error": str(exc)})
    return 0


if __name__ == "__main__":
    sys.exit(main())
