#!/usr/bin/env python3
"""
Verification suite for CONNECTO FINAL V4 Windows components.
Designed to run cleanly in BOTH full Windows dev environments (with FastAPI/cryptography/uvicorn/websockets)
AND minimal pure-stdlib Python 3.11 environments (using lightweight module shims + system openssl for real ECDSA P-256).

Validates:
- Syntax compilation of all V4 Python modules + extension & launcher presence
- Multi-drive filesystem pagination (offset/limit/has_more/total_count), logical key uniqueness, & traversal blocking
- Security helpers: Argon2id/scrypt/PBKDF2 records, timing benchmark, token hashing, secret redaction, scope normalization
- VIP Wake Agent (connecto_wake_agent.py): real ECDSA P-256 verification, replay/expiry protection, cross-privilege isolation
- Emergency Control Agent (connecto_emergency_agent.py): real ECDSA P-256 verification, separate permission gates,
  tamper resistance, rate limiting, {lock, sleep, hibernate, shutdown, restart, cancel} state machine, shell rejection
- Relay Server (relay_server.py): async multi-role routing (wake_agent + emergency_agent while main server offline,
  zero fallback to main when emergency_agent disconnects)
- Activity Monitor & Chrome Tabs privacy gating (disabled / incognito stripped) + V4 server routes
"""

from __future__ import annotations

import ast
import asyncio
import base64
import hashlib
import json
import logging
import os
import py_compile
import subprocess
import sys
import tempfile
import time
import types
import unittest
from pathlib import Path
from typing import Any, Optional

ROOT = Path(__file__).resolve().parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))


def _ensure_dependency_shims() -> dict[str, bool]:
    """
    Install lightweight stdlib shims ONLY for third-party libraries absent in the current Python runtime.
    If real packages are installed, the real libraries are used directly.
    """
    status = {"fastapi": True, "pydantic": True, "psutil": True, "httpx": True, "uvicorn": True, "websockets": True}

    try:
        import fastapi  # noqa: F401
    except ImportError:
        status["fastapi"] = False
        fastapi_mod = types.ModuleType("fastapi")
        fastapi_resp = types.ModuleType("fastapi.responses")

        class _HTTPException(Exception):
            def __init__(self, status_code: int, detail: str = "") -> None:
                super().__init__(detail)
                self.status_code = status_code
                self.detail = detail

        class _WebSocketDisconnect(Exception):
            pass

        class _JSONResponse:
            def __init__(self, content: Any, status_code: int = 200) -> None:
                self.content = content
                self.status_code = status_code

        class _FastAPI:
            def __init__(self, *args: Any, **kwargs: Any) -> None:
                pass

            def _passthrough(self, *_a: Any, **_kw: Any):
                def _dec(fn):
                    return fn
                return _dec

            get = _passthrough
            post = _passthrough
            websocket = _passthrough
            middleware = _passthrough

        fastapi_mod.FastAPI = _FastAPI  # type: ignore
        fastapi_mod.HTTPException = _HTTPException  # type: ignore
        fastapi_mod.Request = object  # type: ignore
        fastapi_mod.WebSocket = object  # type: ignore
        fastapi_mod.WebSocketDisconnect = _WebSocketDisconnect  # type: ignore
        fastapi_mod.Header = lambda default="": default  # type: ignore
        fastapi_mod.Query = lambda default=..., **_kw: default  # type: ignore
        fastapi_resp.JSONResponse = _JSONResponse  # type: ignore
        sys.modules["fastapi"] = fastapi_mod
        sys.modules["fastapi.responses"] = fastapi_resp

    try:
        import pydantic  # noqa: F401
    except ImportError:
        status["pydantic"] = False
        pyd_mod = types.ModuleType("pydantic")

        class _BaseModel:
            def __init__(self, **kwargs: Any) -> None:
                annotations = getattr(self.__class__, "__annotations__", {})
                for key in annotations:
                    if key in kwargs:
                        setattr(self, key, kwargs[key])
                    elif hasattr(self.__class__, key):
                        setattr(self, key, getattr(self.__class__, key))
                    else:
                        raise ValueError(f"Missing required field '{key}'")

        pyd_mod.BaseModel = _BaseModel  # type: ignore
        pyd_mod.Field = lambda default=..., **_kw: default  # type: ignore
        sys.modules["pydantic"] = pyd_mod

    try:
        import psutil  # noqa: F401
    except ImportError:
        status["psutil"] = False
        psutil_mod = types.ModuleType("psutil")
        psutil_mod.disk_partitions = lambda all=False: []  # type: ignore
        psutil_mod.disk_usage = lambda _p: types.SimpleNamespace(total=1000, used=400, free=600, percent=40.0)  # type: ignore
        psutil_mod.net_if_stats = lambda: {}  # type: ignore
        psutil_mod.net_if_addrs = lambda: {}  # type: ignore

        def _proc_iter(_attrs=None):
            return [
                types.SimpleNamespace(
                    info={
                        "pid": os.getpid(),
                        "name": "python3",
                        "exe": sys.executable,
                        "cpu_percent": 0.5,
                        "memory_info": types.SimpleNamespace(rss=24 * 1024 * 1024),
                        "status": "running",
                    }
                )
            ]

        psutil_mod.process_iter = _proc_iter  # type: ignore
        psutil_mod.NoSuchProcess = type("NoSuchProcess", (Exception,), {})  # type: ignore
        psutil_mod.AccessDenied = type("AccessDenied", (Exception,), {})  # type: ignore
        sys.modules["psutil"] = psutil_mod

    for pkg in ("httpx", "uvicorn", "websockets"):
        try:
            __import__(pkg)
        except ImportError:
            status[pkg] = False
            mod = types.ModuleType(pkg)
            if pkg == "uvicorn":
                mod.run = lambda *a, **kw: None  # type: ignore
                mod.Config = lambda *a, **kw: None  # type: ignore
                mod.Server = lambda *a, **kw: None  # type: ignore
            elif pkg == "httpx":
                mod.get = lambda *a, **kw: None  # type: ignore
                mod.post = lambda *a, **kw: None  # type: ignore
            elif pkg == "websockets":
                mod.connect = lambda *a, **kw: None  # type: ignore
            sys.modules[pkg] = mod

    return status


_DEP_STATUS = _ensure_dependency_shims()

import connecto_activity  # noqa: E402
import connecto_emergency_agent  # noqa: E402
import connecto_fs  # noqa: E402
import connecto_security  # noqa: E402
import connecto_wake_agent  # noqa: E402
import relay_server  # noqa: E402


class _OpensslP256Helper:
    """Real ECDSA P-256 (prime256v1) keypair generator & signer backed by /usr/bin/openssl."""

    def __init__(self, workdir: Path) -> None:
        self.workdir = workdir
        self.priv_pem = workdir / "dev_ec_priv.pem"
        self.pub_pem = workdir / "dev_ec_pub.pem"
        self.pub_der = workdir / "dev_ec_pub.der"
        subprocess.run(
            ["openssl", "ecparam", "-name", "prime256v1", "-genkey", "-noout", "-out", str(self.priv_pem)],
            check=True,
            capture_output=True,
        )
        subprocess.run(
            ["openssl", "ec", "-in", str(self.priv_pem), "-pubout", "-out", str(self.pub_pem)],
            check=True,
            capture_output=True,
        )
        subprocess.run(
            ["openssl", "ec", "-in", str(self.priv_pem), "-pubout", "-outform", "DER", "-out", str(self.pub_der)],
            check=True,
            capture_output=True,
        )
        der_bytes = self.pub_der.read_bytes()
        self.spki_b64 = base64.b64encode(der_bytes).decode("ascii")
        self.fingerprint = hashlib.sha256(der_bytes).hexdigest().lower()

    def sign_b64(self, message: str) -> str:
        msg_path = self.workdir / "msg_to_sign.txt"
        sig_path = self.workdir / "msg_sig.der"
        msg_path.write_bytes(message.encode("utf-8"))
        subprocess.run(
            ["openssl", "dgst", "-sha256", "-sign", str(self.priv_pem), "-out", str(sig_path), str(msg_path)],
            check=True,
            capture_output=True,
        )
        return base64.b64encode(sig_path.read_bytes()).decode("ascii")

    @staticmethod
    def verify_with_openssl(public_key_spki_b64: str, payload_text: str, signature_b64: str) -> bool:
        try:
            der_pub = base64.b64decode(public_key_spki_b64.strip(), validate=True)
            der_sig = base64.b64decode(signature_b64.strip(), validate=True)
            b64_lines = "\n".join(base64.encodebytes(der_pub).decode("ascii").splitlines())
            pem = f"-----BEGIN PUBLIC KEY-----\n{b64_lines}\n-----END PUBLIC KEY-----\n"
            with tempfile.TemporaryDirectory() as td:
                tp = Path(td)
                pub_f = tp / "pub.pem"
                sig_f = tp / "sig.der"
                msg_f = tp / "msg.txt"
                pub_f.write_text(pem, encoding="utf-8")
                sig_f.write_bytes(der_sig)
                msg_f.write_bytes(payload_text.encode("utf-8"))
                res = subprocess.run(
                    ["openssl", "dgst", "-sha256", "-verify", str(pub_f), "-signature", str(sig_f), str(msg_f)],
                    capture_output=True,
                )
                return res.returncode == 0
        except Exception:
            return False


class _MockWebSocket:
    """In-memory async bidirectional WebSocket double for testing relay_server.py."""

    def __init__(self, client_host: str = "127.0.0.1") -> None:
        self.inbound: asyncio.Queue[Optional[str]] = asyncio.Queue()
        self.outbound: asyncio.Queue[str] = asyncio.Queue()
        self.accepted = False
        self.closed_code: Optional[int] = None
        self.client = types.SimpleNamespace(host=client_host)

    async def accept(self) -> None:
        self.accepted = True

    async def close(self, code: int = 1000, reason: str = "") -> None:
        self.closed_code = code
        await self.inbound.put(None)

    async def receive_text(self) -> str:
        item = await self.inbound.get()
        if item is None:
            raise relay_server.WebSocketDisconnect()
        return item

    async def send_text(self, text: str) -> None:
        await self.outbound.put(text)

    async def send_json(self, obj: Any) -> None:
        await self.outbound.put(json.dumps(obj))


class TestConnectoV4Windows(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        # Use real Python `cryptography` when installed; otherwise verify genuinely via system OpenSSL ECDSA P-256
        if not connecto_security.HAS_CRYPTO_EC:
            cls._orig_wake_verify = connecto_wake_agent.verify_device_signature
            cls._orig_emg_verify = connecto_emergency_agent.verify_device_signature
            connecto_wake_agent.verify_device_signature = _OpensslP256Helper.verify_with_openssl
            connecto_emergency_agent.verify_device_signature = _OpensslP256Helper.verify_with_openssl

    @classmethod
    def tearDownClass(cls) -> None:
        if not connecto_security.HAS_CRYPTO_EC:
            connecto_wake_agent.verify_device_signature = cls._orig_wake_verify
            connecto_emergency_agent.verify_device_signature = cls._orig_emg_verify

    def test_v4_python_modules_compile_and_assets_exist(self) -> None:
        modules = [
            "connecto.py",
            "connecto_fs.py",
            "connecto_desktop.py",
            "connecto_gui.py",
            "relay_server.py",
            "connecto_security.py",
            "connecto_wake_agent.py",
            "connecto_emergency_agent.py",
            "connecto_startup.py",
            "connecto_activity.py",
            "connecto_chrome_native_host.py",
        ]
        for mod in modules:
            p = ROOT / mod
            self.assertTrue(p.exists(), f"Missing V4 module {p}")
            py_compile.compile(str(p), doraise=True)

        settings = json.loads((ROOT / "config" / "settings.json").read_text(encoding="utf-8"))
        for key in (
            "port",
            "wake_port",
            "emergency_port",
            "chrome_bridge_port",
            "chrome_tabs_enabled",
            "chrome_include_incognito",
            "desktop_default_quality",
            "relay_enabled",
        ):
            self.assertIn(key, settings, f"Missing V4 settings key {key}")
        self.assertEqual(int(settings["wake_port"]), 8767)
        self.assertEqual(int(settings["emergency_port"]), 8769)

        manifest = json.loads((ROOT / "chrome_extension" / "manifest.json").read_text(encoding="utf-8"))
        self.assertEqual(manifest.get("manifest_version"), 3)
        self.assertIn("tabs", manifest.get("permissions", []))

    def test_fs_pagination_unique_logical_keys_and_guards(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            ws = Path(td) / "workspace"
            target = ws / "ManyItems"
            target.mkdir(parents=True)
            for i in range(5):
                (target / f"dir_{i:02d}").mkdir()
            for i in range(15):
                (target / f"file_{i:02d}.txt").write_text(f"payload-{i}", encoding="utf-8")

            p1 = connecto_fs.list_directory_entries(target, ws, offset=0, limit=7)
            p2 = connecto_fs.list_directory_entries(target, ws, offset=7, limit=7)
            p3 = connecto_fs.list_directory_entries(target, ws, offset=14, limit=7)

            self.assertEqual(p1["total_count"], 20)
            self.assertEqual(len(p1["entries"]), 7)
            self.assertTrue(p1["has_more"])
            self.assertEqual(len(p2["entries"]), 7)
            self.assertTrue(p2["has_more"])
            self.assertEqual(len(p3["entries"]), 6)
            self.assertFalse(p3["has_more"])

            all_paths = [e["path"] for e in (p1["entries"] + p2["entries"] + p3["entries"])]
            self.assertEqual(len(all_paths), 20)
            self.assertEqual(len(set(all_paths)), 20, "Directory listing must not emit duplicate keys")

            # Traversal and null bytes must be blocked
            with self.assertRaises(Exception):
                connecto_fs.resolve_authorized_fs_path(ws, [], "../outside", write_intent=False)
            with self.assertRaises(Exception):
                connecto_fs.resolve_authorized_fs_path(ws, [], "bad\x00name", write_intent=False)

    def test_security_kdf_tokens_redaction_and_scopes(self) -> None:
        pw = "ConnectoV4!UltraStrong#2026"
        rec, meta = connecto_security.create_salted_password_record(pw)
        ok, verify_ms = connecto_security.verify_password_record(pw, rec)
        self.assertTrue(ok)
        self.assertGreaterEqual(verify_ms, 0.0)
        bad_ok, _ = connecto_security.verify_password_record("WrongPassword!", rec)
        self.assertFalse(bad_ok)

        salt_hex, iters, verifier_hex = connecto_security.extract_verifier_hex_from_record(rec)
        self.assertEqual(salt_hex, meta["salt_hex"])
        self.assertGreater(iters, 0)
        self.assertEqual(verifier_hex, meta["pbkdf2_verifier_hex"])

        bench = connecto_security.benchmark_kdf_once()
        self.assertTrue(bench["verified"])
        self.assertIn(bench["kdf"], ("argon2id", "scrypt", "pbkdf2_hmac_sha256"))

        issued = connecto_security.issue_session_tokens()
        self.assertNotEqual(issued["access_token"], issued["access_token_hash"])
        self.assertNotEqual(issued["refresh_token"], issued["refresh_token_hash"])

        self.assertEqual(connecto_security.normalize_scope("app_manage"), "activity_monitor")
        scrubbed = connecto_security.redact_secrets("Authorization: Bearer tok_secret123 refresh_token=ref_999")
        self.assertNotIn("tok_secret123", scrubbed)
        self.assertNotIn("ref_999", scrubbed)

    def test_wake_agent_ecdsa_security_replay_and_cross_privilege_isolation(self) -> None:
        silent_logger = logging.getLogger("test_wake_silent")
        silent_logger.addHandler(logging.NullHandler())

        with tempfile.TemporaryDirectory() as td:
            helper = _OpensslP256Helper(Path(td))
            paired = {
                "dev-wake-1": {
                    "device_id": "dev-wake-1",
                    "device_name": "Pixel 9",
                    "revoked": False,
                    "vip_wake_allowed": True,
                    "emergency_control_allowed": False,
                    "public_key_spki_b64": helper.spki_b64,
                    "key_fingerprint": helper.fingerprint,
                    "permissions": {
                        "vip_wake": True,
                        "emergency_power_control": False,
                        "power_control": False,
                    },
                },
                "dev-emg-only": {
                    "device_id": "dev-emg-only",
                    "device_name": "Tablet",
                    "revoked": False,
                    "vip_wake_allowed": False,
                    "emergency_control_allowed": True,
                    "public_key_spki_b64": helper.spki_b64,
                    "key_fingerprint": helper.fingerprint,
                    "permissions": {
                        "vip_wake": False,
                        "emergency_power_control": True,
                        "power_control": True,
                    },
                },
            }

            started_ports: list[int] = []

            def fake_starter(port: int, _log: logging.Logger) -> tuple[bool, str]:
                started_ports.append(port)
                return True, "started"

            now_ms = int(time.time() * 1000)
            nonce1 = "wake_nonce_0001_abcdef"
            msg1 = connecto_wake_agent.build_wake_canonical_message("dev-wake-1", helper.fingerprint, now_ms, nonce1)
            sig1 = helper.sign_b64(msg1)

            code, resp = connecto_wake_agent.verify_and_handle_wake_request(
                {
                    "device_id": "dev-wake-1",
                    "key_fingerprint": helper.fingerprint,
                    "timestamp_ms": now_ms,
                    "nonce": nonce1,
                    "signature_b64": sig1,
                    "action": "wake_server",
                },
                paired_devices_override=paired,
                starter_fn=fake_starter,
                main_port=8765,
                logger=silent_logger,
            )
            self.assertEqual(code, 200, resp)
            self.assertTrue(resp["ok"])
            self.assertEqual(started_ports, [8765])

            # Replay exact nonce -> rejected 401
            code_rep, _ = connecto_wake_agent.verify_and_handle_wake_request(
                {
                    "device_id": "dev-wake-1",
                    "key_fingerprint": helper.fingerprint,
                    "timestamp_ms": now_ms,
                    "nonce": nonce1,
                    "signature_b64": sig1,
                    "action": "wake_server",
                },
                paired_devices_override=paired,
                starter_fn=fake_starter,
                logger=silent_logger,
            )
            self.assertEqual(code_rep, 401)

            # Invalid signature -> rejected 401
            nonce2 = "wake_nonce_0002_abcdef"
            code_bad_sig, _ = connecto_wake_agent.verify_and_handle_wake_request(
                {
                    "device_id": "dev-wake-1",
                    "key_fingerprint": helper.fingerprint,
                    "timestamp_ms": now_ms,
                    "nonce": nonce2,
                    "signature_b64": base64.b64encode(b"tampered-signature-bytes").decode("ascii"),
                    "action": "wake_server",
                },
                paired_devices_override=paired,
                starter_fn=fake_starter,
                logger=silent_logger,
            )
            self.assertEqual(code_bad_sig, 401)

            # Disallowed action (shell / shutdown) -> rejected 403
            code_act, _ = connecto_wake_agent.verify_and_handle_wake_request(
                {
                    "device_id": "dev-wake-1",
                    "key_fingerprint": helper.fingerprint,
                    "timestamp_ms": now_ms,
                    "nonce": "wake_nonce_0003_abcdef",
                    "signature_b64": sig1,
                    "action": "shutdown",
                },
                paired_devices_override=paired,
                starter_fn=fake_starter,
                logger=silent_logger,
            )
            self.assertEqual(code_act, 403)

            # Cross-privilege isolation: emergency_power_control + power_control without vip_wake -> rejected 403
            nonce4 = "wake_nonce_0004_abcdef"
            msg4 = connecto_wake_agent.build_wake_canonical_message("dev-emg-only", helper.fingerprint, now_ms, nonce4)
            code_iso, _ = connecto_wake_agent.verify_and_handle_wake_request(
                {
                    "device_id": "dev-emg-only",
                    "key_fingerprint": helper.fingerprint,
                    "timestamp_ms": now_ms,
                    "nonce": nonce4,
                    "signature_b64": helper.sign_b64(msg4),
                    "action": "wake_server",
                },
                paired_devices_override=paired,
                starter_fn=fake_starter,
                logger=silent_logger,
            )
            self.assertEqual(code_iso, 403)

    def test_emergency_agent_ecdsa_actions_tamper_isolation_and_ratelimit(self) -> None:
        silent_logger = logging.getLogger("test_emg_silent")
        silent_logger.addHandler(logging.NullHandler())

        with tempfile.TemporaryDirectory() as td:
            helper = _OpensslP256Helper(Path(td))
            paired = {
                "dev-emg-ok": {
                    "device_id": "dev-emg-ok",
                    "device_name": "Pixel Emergency",
                    "revoked": False,
                    "vip_wake_allowed": False,
                    "emergency_control_allowed": True,
                    "public_key_spki_b64": helper.spki_b64,
                    "key_fingerprint": helper.fingerprint,
                    "permissions": {
                        "vip_wake": False,
                        "power_control": False,
                        "emergency_power_control": True,
                    },
                },
                "dev-wake-and-power-only": {
                    "device_id": "dev-wake-and-power-only",
                    "device_name": "NonEmergencyPhone",
                    "revoked": False,
                    "vip_wake_allowed": True,
                    "emergency_control_allowed": False,
                    "public_key_spki_b64": helper.spki_b64,
                    "key_fingerprint": helper.fingerprint,
                    "permissions": {
                        "vip_wake": True,
                        "power_control": True,
                        "emergency_power_control": False,
                    },
                },
                "dev-revoked": {
                    "device_id": "dev-revoked",
                    "device_name": "LostPhone",
                    "revoked": True,
                    "vip_wake_allowed": True,
                    "emergency_control_allowed": True,
                    "public_key_spki_b64": helper.spki_b64,
                    "key_fingerprint": helper.fingerprint,
                    "permissions": {"emergency_power_control": True},
                },
            }

            state_obj = connecto_emergency_agent.EmergencyActionState()
            executed: list[tuple[str, int]] = []

            def fake_exec(action: str, delay: int) -> tuple[bool, str, bool]:
                executed.append((action, delay))
                return True, f"Executed {action} ({delay}s)", True

            now_ms = int(time.time() * 1000)

            def _make_req(dev_id: str, action: str, delay: int, nonce: str, ts_ms: Optional[int] = None) -> dict[str, Any]:
                t_val = now_ms if ts_ms is None else ts_ms
                canon = connecto_security.build_emergency_canonical_message(
                    dev_id, helper.fingerprint, action, delay, t_val, nonce
                )
                return {
                    "device_id": dev_id,
                    "key_fingerprint": helper.fingerprint,
                    "action": action,
                    "delay_seconds": delay,
                    "timestamp_ms": t_val,
                    "nonce": nonce,
                    "signature_b64": helper.sign_b64(canon),
                }

            # All 6 allowed actions work with valid signature & separate emergency grant
            for idx, (act, delay, expected_state) in enumerate(
                [
                    ("lock", 0, "completed"),
                    ("sleep", 0, "completed"),
                    ("hibernate", 0, "completed"),
                    ("shutdown", 30, "pending"),
                    ("cancel", 0, "cancelled"),
                    ("restart", 45, "pending"),
                ]
            ):
                req = _make_req("dev-emg-ok", act, delay, f"emg_nonce_ok_{idx:02d}_abcdef")
                code, resp = connecto_emergency_agent.verify_and_handle_emergency_request(
                    req,
                    paired_devices_override=paired,
                    executor_fn=fake_exec,
                    action_state=state_obj,
                    logger=silent_logger,
                    bypass_rate_limit=True,
                )
                self.assertEqual(code, 200, resp)
                self.assertTrue(resp["ok"])
                self.assertEqual(resp["action_state"], expected_state)

            self.assertEqual(len(executed), 6)

            # Tampered delay (signed with 30, payload changed to 0) -> 401
            tampered_delay = _make_req("dev-emg-ok", "shutdown", 30, "emg_nonce_tamper_delay_01")
            tampered_delay["delay_seconds"] = 0
            c1, _ = connecto_emergency_agent.verify_and_handle_emergency_request(
                tampered_delay,
                paired_devices_override=paired,
                executor_fn=fake_exec,
                action_state=state_obj,
                logger=silent_logger,
                bypass_rate_limit=True,
            )
            self.assertEqual(c1, 401)

            # Tampered action (signed with lock, payload changed to shutdown) -> 401
            tampered_act = _make_req("dev-emg-ok", "lock", 0, "emg_nonce_tamper_act_01")
            tampered_act["action"] = "shutdown"
            c2, _ = connecto_emergency_agent.verify_and_handle_emergency_request(
                tampered_act,
                paired_devices_override=paired,
                executor_fn=fake_exec,
                action_state=state_obj,
                logger=silent_logger,
                bypass_rate_limit=True,
            )
            self.assertEqual(c2, 401)

            # Expired timestamp -> 403
            old_ts = now_ms - 600_000
            c3, _ = connecto_emergency_agent.verify_and_handle_emergency_request(
                _make_req("dev-emg-ok", "lock", 0, "emg_nonce_expired_0001", ts_ms=old_ts),
                paired_devices_override=paired,
                executor_fn=fake_exec,
                action_state=state_obj,
                logger=silent_logger,
                bypass_rate_limit=True,
            )
            self.assertEqual(c3, 403)

            # Nonce replay -> 403
            rep_req = _make_req("dev-emg-ok", "lock", 0, "emg_nonce_replay_0001")
            c4a, _ = connecto_emergency_agent.verify_and_handle_emergency_request(
                rep_req,
                paired_devices_override=paired,
                executor_fn=fake_exec,
                action_state=state_obj,
                logger=silent_logger,
                bypass_rate_limit=True,
            )
            self.assertEqual(c4a, 200)
            c4b, _ = connecto_emergency_agent.verify_and_handle_emergency_request(
                rep_req,
                paired_devices_override=paired,
                executor_fn=fake_exec,
                action_state=state_obj,
                logger=silent_logger,
                bypass_rate_limit=True,
            )
            self.assertEqual(c4b, 403)

            # Cross-privilege isolation: vip_wake + power_control without emergency permission -> 403
            c5, _ = connecto_emergency_agent.verify_and_handle_emergency_request(
                _make_req("dev-wake-and-power-only", "lock", 0, "emg_nonce_crosspriv_01"),
                paired_devices_override=paired,
                executor_fn=fake_exec,
                action_state=state_obj,
                logger=silent_logger,
                bypass_rate_limit=True,
            )
            self.assertEqual(c5, 403)

            # Revoked device -> 403
            c6, _ = connecto_emergency_agent.verify_and_handle_emergency_request(
                _make_req("dev-revoked", "lock", 0, "emg_nonce_revoked_0001"),
                paired_devices_override=paired,
                executor_fn=fake_exec,
                action_state=state_obj,
                logger=silent_logger,
                bypass_rate_limit=True,
            )
            self.assertEqual(c6, 403)

            # Arbitrary shell action -> 403
            c7, _ = connecto_emergency_agent.verify_and_handle_emergency_request(
                _make_req("dev-emg-ok", "cmd /c whoami", 0, "emg_nonce_shell_00001"),
                paired_devices_override=paired,
                executor_fn=fake_exec,
                action_state=state_obj,
                logger=silent_logger,
                bypass_rate_limit=True,
            )
            self.assertEqual(c7, 403)

            # Rate limiting (> EMERGENCY_RATE_MAX requests inside 60s window) -> 429
            got_429 = False
            for r_i in range(connecto_emergency_agent.EMERGENCY_RATE_MAX + 3):
                rc, _ = connecto_emergency_agent.verify_and_handle_emergency_request(
                    _make_req("dev-emg-ok", "lock", 0, f"emg_nonce_rate_{r_i:02d}_abc"),
                    source="rate_test",
                    paired_devices_override=paired,
                    executor_fn=fake_exec,
                    action_state=state_obj,
                    logger=silent_logger,
                    bypass_rate_limit=False,
                )
                if rc == 429:
                    got_429 = True
                    break
            self.assertTrue(got_429, "Expected 429 rate_limited after exceeding burst limit")

    def test_relay_server_independent_agent_routing(self) -> None:
        async def _scenario() -> None:
            relay_server.pc_tunnels.clear()
            relay_server.wake_tunnels.clear()
            relay_server.emergency_tunnels.clear()
            relay_server.client_sockets.clear()

            wake_ws = _MockWebSocket()
            emg_ws = _MockWebSocket()
            client_ws = _MockWebSocket()
            relay_id = "pc-relay-v4-test"

            wake_task = asyncio.create_task(
                relay_server.relay_pc_ws(wake_ws, relay_id=relay_id, pc_name="LAPTOP", role="wake_agent", x_relay_secret="")
            )
            emg_task = asyncio.create_task(
                relay_server.relay_pc_ws(emg_ws, relay_id=relay_id, pc_name="LAPTOP", role="emergency_agent", x_relay_secret="")
            )
            await asyncio.sleep(0.05)

            client_task = asyncio.create_task(
                relay_server.relay_client_ws(client_ws, relay_id=relay_id, device_id="android-test-1")
            )
            hello = json.loads(await asyncio.wait_for(client_ws.outbound.get(), timeout=2.0))
            self.assertEqual(hello["relay_event"], "pc_offline")
            self.assertTrue(hello["wake_agent_online"])
            self.assertTrue(hello["emergency_agent_online"])

            # 1. emergency_status_query routes ONLY to emergency_tunnels while main server is offline
            await client_ws.inbound.put(json.dumps({"type": "emergency_status_query", "request_id": "req-st-1"}))
            forwarded_q = json.loads(await asyncio.wait_for(emg_ws.outbound.get(), timeout=2.0))
            self.assertEqual(forwarded_q["type"], "emergency_status_query")
            await emg_ws.inbound.put(
                json.dumps(
                    {
                        "type": "emergency_status_response",
                        "client_id": "android-test-1",
                        "request_id": "req-st-1",
                        "payload": {"online": True, "action_state": "idle"},
                    }
                )
            )
            st_resp = json.loads(await asyncio.wait_for(client_ws.outbound.get(), timeout=2.0))
            self.assertEqual(st_resp["type"], "emergency_status_response")
            self.assertTrue(st_resp["payload"]["online"])

            # 2. wake_request routes ONLY to wake_tunnels while main server is offline
            await client_ws.inbound.put(json.dumps({"type": "wake_request", "request_id": "req-wk-1", "payload": {}}))
            forwarded_wk = json.loads(await asyncio.wait_for(wake_ws.outbound.get(), timeout=2.0))
            self.assertEqual(forwarded_wk["type"], "wake_request")
            await wake_ws.inbound.put(
                json.dumps(
                    {
                        "type": "wake_response",
                        "client_id": "android-test-1",
                        "request_id": "req-wk-1",
                        "status_code": 200,
                        "payload": {"ok": True, "status": "started"},
                    }
                )
            )
            wk_resp = json.loads(await asyncio.wait_for(client_ws.outbound.get(), timeout=2.0))
            self.assertEqual(wk_resp["type"], "wake_response")
            self.assertEqual(wk_resp["status_code"], 200)

            # 3. Disconnect emergency_agent while MAIN server IS online -> emergency_request MUST return 503 offline (never fall back to main!)
            await emg_ws.inbound.put(None)
            await asyncio.wait_for(emg_task, timeout=2.0)
            offline_evt = json.loads(await asyncio.wait_for(client_ws.outbound.get(), timeout=2.0))
            self.assertEqual(offline_evt["relay_event"], "emergency_agent_offline")

            main_ws = _MockWebSocket()
            main_task = asyncio.create_task(
                relay_server.relay_pc_ws(main_ws, relay_id=relay_id, pc_name="LAPTOP", role="main", x_relay_secret="")
            )
            _ = json.loads(await asyncio.wait_for(client_ws.outbound.get(), timeout=2.0))  # pc_online event

            await client_ws.inbound.put(json.dumps({"type": "emergency_request", "request_id": "req-emg-off", "payload": {}}))
            emg_off_resp = json.loads(await asyncio.wait_for(client_ws.outbound.get(), timeout=2.0))
            self.assertEqual(emg_off_resp["type"], "emergency_response")
            self.assertEqual(emg_off_resp["status_code"], 503)
            self.assertTrue(main_ws.outbound.empty(), "Emergency request MUST NEVER fall back to main tunnel")

            await client_ws.inbound.put(None)
            await wake_ws.inbound.put(None)
            await main_ws.inbound.put(None)
            await asyncio.gather(client_task, wake_task, main_task)

        asyncio.run(_scenario())

    def test_activity_chrome_privacy_and_v4_server_endpoints(self) -> None:
        store = connecto_activity.ChromeTabsStore()
        # Update with 1 regular + 1 incognito tab when include_incognito=False
        count = store.update_tabs(
            [
                {"tabId": 1, "windowId": 1, "title": "CONNECTO Docs", "url": "https://example.com", "active": True},
                {"tabId": 2, "windowId": 1, "title": "Private Tab", "url": "https://secret.local", "incognito": True},
            ],
            extension_version="1.0.0",
            include_incognito=False,
        )
        self.assertEqual(count, 1)

        snap_disabled = store.snapshot(enabled=False)
        self.assertFalse(snap_disabled["enabled"])
        self.assertEqual(snap_disabled["tabs"], [])

        snap_enabled = store.snapshot(enabled=True)
        self.assertTrue(snap_enabled["enabled"])
        self.assertTrue(snap_enabled["connected"])
        self.assertEqual(len(snap_enabled["tabs"]), 1)
        self.assertEqual(snap_enabled["tabs"][0]["title"], "CONNECTO Docs")

        act = connecto_activity.collect_pc_activity(include_background=True)
        self.assertIn("open_windows", act)
        self.assertIn("background_apps", act)

        src = (ROOT / "connecto.py").read_text(encoding="utf-8")
        tree = ast.parse(src)
        fn_names = {n.name for n in ast.walk(tree) if isinstance(n, (ast.FunctionDef, ast.AsyncFunctionDef))}
        for fn in (
            "auth_refresh",
            "vip_wake_allow",
            "vip_emergency_allow",
            "activity_overview",
            "activity_chrome_tabs",
            "activity_chrome_config",
            "diagnostics_summary",
            "diagnostics_benchmark_auth",
        ):
            self.assertIn(fn, fn_names, f"Missing V4 connecto.py endpoint {fn}")
        for ws_msg in ("desktop_pause", "desktop_resume", "phone_screen_start", "phone_screen_frame", "phone_screen_stop"):
            self.assertIn(ws_msg, src, f"Missing V4 WebSocket message handler {ws_msg}")


if __name__ == "__main__":
    unittest.main(verbosity=2)
