#!/usr/bin/env python3
"""
Pure-stdlib verification suite for CONNECTO V2 Windows components.
Runs in environments without third-party PyPI packages (e.g. FastAPI/psutil)
to validate syntax, PBKDF2 challenge-response compatibility with Android,
configuration schemas, and launcher batch files.
"""

import ast
import hashlib
import hmac
import json
import py_compile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent


class TestConnectoV2Windows(unittest.TestCase):
    def test_python_files_compile(self) -> None:
        targets = [
            ROOT / "connecto.py",
            ROOT / "relay_server.py",
            ROOT / "workspace" / "system_health_check.py",
            ROOT / "workspace" / "workspace_cleanup_report.py",
        ]
        for path in targets:
            self.assertTrue(path.exists(), f"Missing {path}")
            py_compile.compile(str(path), doraise=True)

    def test_pbkdf2_vector_matches_android_kotlin(self) -> None:
        salt = bytes.fromhex("00112233445566778899aabbccddeeff")
        verifier = hashlib.pbkdf2_hmac("sha256", b"connecto-v2-secret", salt, 210_000)
        self.assertEqual(
            verifier.hex(),
            "1d0e40f714d1fb6b5a4df50bde31dcd2027244ea07182971d2d3e2312ebcd6ec",
        )
        proof = hmac.new(verifier, b"nonce-abc:dev-1", hashlib.sha256).hexdigest()
        self.assertEqual(
            proof,
            "655982b2393c2eb08e32554726fb397a51ad5c54abd64e2fd2bdb7728fdd8d87",
        )

    def test_settings_json_schema_has_v2_fields(self) -> None:
        settings_path = ROOT / "config" / "settings.json"
        data = json.loads(settings_path.read_text(encoding="utf-8"))
        for key in ("port", "discovery_port", "telemetry_interval_ms", "relay_enabled", "relay_url", "relay_id"):
            self.assertIn(key, data)

    def test_protected_process_policy_and_launchers_exist(self) -> None:
        src = (ROOT / "connecto.py").read_text(encoding="utf-8")
        tree = ast.parse(src)
        fn_names = {node.name for node in ast.walk(tree) if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef))}
        for required_fn in ("is_protected_process", "graceful_close_process", "relay_tunnel_loop", "check_port_available"):
            self.assertIn(required_fn, fn_names)

        for bat in ("CONNECTO START.bat", "CONNECTO STOP.bat", "CONNECTO STATUS.bat", "start_connecto.bat"):
            self.assertTrue((ROOT / bat).exists(), f"Missing launcher {bat}")


if __name__ == "__main__":
    unittest.main(verbosity=2)
