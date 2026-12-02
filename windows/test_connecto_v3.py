#!/usr/bin/env python3
"""
Pure-stdlib verification suite for CONNECTO V3 Windows components.
Validates:
- Syntax compilation of all V3 Python modules (connecto.py, connecto_fs.py, connecto_desktop.py, connecto_gui.py, relay_server.py)
- V3 settings.json fields (authorized_drives, token_ttl_hours, desktop_default_quality, require_local_windows_auth_for_power)
- VIP permission scopes, desktop capture profiles, protected Windows paths, and traversal blocking
- CONNECTO START.bat import-first check (avoids unnecessary pip install when packages exist)
"""

import ast
import json
import py_compile
import sys
import tempfile
import types
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent


def _import_connecto_fs_for_test():
    """Import connecto_fs even in minimal Python environments lacking fastapi/psutil."""
    try:
        import connecto_fs  # type: ignore
        return connecto_fs
    except ImportError:
        fake_fastapi = types.ModuleType("fastapi")

        class _FakeHTTPException(Exception):
            def __init__(self, status_code: int, detail: str = "") -> None:
                super().__init__(detail)
                self.status_code = status_code
                self.detail = detail

        fake_fastapi.HTTPException = _FakeHTTPException  # type: ignore
        fake_psutil = types.ModuleType("psutil")
        fake_psutil.disk_partitions = lambda all=False: []  # type: ignore
        fake_psutil.disk_usage = lambda p: types.SimpleNamespace(total=1000, used=400, free=600, percent=40.0)  # type: ignore

        sys.modules.setdefault("fastapi", fake_fastapi)
        sys.modules.setdefault("psutil", fake_psutil)
        if str(ROOT) not in sys.path:
            sys.path.insert(0, str(ROOT))
        import connecto_fs  # type: ignore
        return connecto_fs


class TestConnectoV3Windows(unittest.TestCase):
    def test_v3_python_modules_compile(self) -> None:
        targets = [
            ROOT / "connecto.py",
            ROOT / "connecto_fs.py",
            ROOT / "connecto_desktop.py",
            ROOT / "connecto_gui.py",
            ROOT / "relay_server.py",
        ]
        for path in targets:
            self.assertTrue(path.exists(), f"Missing V3 module {path}")
            py_compile.compile(str(path), doraise=True)

    def test_settings_json_has_v3_fields(self) -> None:
        settings = json.loads((ROOT / "config" / "settings.json").read_text(encoding="utf-8"))
        for key in (
            "token_ttl_hours",
            "desktop_default_quality",
            "authorized_drives",
            "require_local_windows_auth_for_power",
            "relay_enabled",
        ):
            self.assertIn(key, settings, f"Missing setting key {key}")

    def test_connecto_py_v3_routes_and_scopes_present(self) -> None:
        src = (ROOT / "connecto.py").read_text(encoding="utf-8")
        tree = ast.parse(src)
        fn_names = {node.name for node in ast.walk(tree) if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef))}
        for expected_fn in (
            "fs_drives",
            "fs_list",
            "fs_mkdir",
            "fs_create_file",
            "fs_rename",
            "fs_move",
            "fs_copy",
            "fs_delete",
            "fs_search",
            "fs_properties",
            "vip_permissions",
            "vip_request",
            "vip_status",
            "vip_revoke",
            "desktop_status",
            "desktop_control_toggle",
            "desktop_input",
            "auth_reverify",
        ):
            self.assertIn(expected_fn, fn_names, f"Missing V3 route handler {expected_fn}")

        sec_src = (ROOT / "connecto_security.py").read_text(encoding="utf-8")
        combined_scope_src = src + "\n" + sec_src
        for scope in (
            "file_view",
            "file_modify",
            "file_delete",
            "desktop_view",
            "remote_input",
            "app_manage",
            "power_control",
        ):
            self.assertIn(scope, combined_scope_src, f"Missing VIP scope {scope}")

    def test_connecto_fs_path_guard_and_safe_trash(self) -> None:
        cfs = _import_connecto_fs_for_test()
        with tempfile.TemporaryDirectory() as td:
            ws = Path(td) / "workspace"
            ws.mkdir()
            # Valid workspace path
            resolved = cfs.resolve_authorized_fs_path(ws, [], "Downloads", write_intent=True)
            self.assertEqual(resolved, (ws / "Downloads").resolve())

            # Traversal rejected
            with self.assertRaises(Exception):
                cfs.resolve_authorized_fs_path(ws, [], "../../etc/passwd", write_intent=False)

            # Internal tmp/trash blocked
            with self.assertRaises(Exception):
                cfs.resolve_authorized_fs_path(ws, [], ".connecto_tmp/x", write_intent=True)

            # Safe recycle fallback on non-Windows moves file into .connecto_trash
            sample = ws / "sample.txt"
            sample.write_text("hello connecto", encoding="utf-8")
            ok, _msg = cfs.move_to_recycle_bin(sample, ws)
            self.assertTrue(ok)
            self.assertFalse(sample.exists())
            self.assertTrue((ws / ".connecto_trash").exists())

            # Copy/move conflict policy 'ask' raises 409 when target exists
            src_file = ws / "a.txt"
            src_file.write_text("abc", encoding="utf-8")
            sub = ws / "sub"
            sub.mkdir()
            (sub / "a.txt").write_text("existing", encoding="utf-8")
            with self.assertRaises(Exception):
                cfs.copy_or_move_entry(src_file, sub, conflict_policy="ask", is_move=False)

    def test_desktop_module_profiles_and_virtual_keys(self) -> None:
        if str(ROOT) not in sys.path:
            sys.path.insert(0, str(ROOT))
        import connecto_desktop  # type: ignore

        self.assertIn("low", connecto_desktop.QUALITY_PROFILES)
        self.assertIn("medium", connecto_desktop.QUALITY_PROFILES)
        self.assertIn("high", connecto_desktop.QUALITY_PROFILES)
        self.assertEqual(connecto_desktop._win32_virtual_key_from_name("enter"), 0x0D)
        self.assertEqual(connecto_desktop._win32_virtual_key_from_name("escape"), 0x1B)

    def test_batch_launcher_checks_imports_first(self) -> None:
        bat = (ROOT / "CONNECTO START.bat").read_text(encoding="utf-8")
        self.assertIn("import fastapi", bat)
        self.assertIn("connecto_gui.py", bat)
        self.assertNotIn("--upgrade pip", bat)


if __name__ == "__main__":
    unittest.main(verbosity=2)
