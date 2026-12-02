r"""
CONNECTO FINAL — Startup Manager, Single-Instance Lock & Windows Task Scheduler Helper (connecto_startup.py)

Supports clean, user-controlled Windows startup & lifecycle behavior:
- Start CONNECTO GUI/app after Windows login
- Start VIP Wake Agent automatically after Windows login
- Start main CONNECTO server automatically
- Start minimized
- Start only Wake Agent (leave main server stopped until woken by VIP)
- Stop main server on GUI exit
- Disable autostart cleanly (removes visible Task Scheduler entries)
- Cross-process SingleInstanceLock preventing duplicate GUI, Server, or Wake Agent processes
"""

from __future__ import annotations

import ctypes
import json
import os
import subprocess
import sys
from pathlib import Path
from typing import Any, Optional

import psutil

ROOT_DIR = Path(__file__).resolve().parent
CONFIG_DIR = ROOT_DIR / "config"
STARTUP_CONFIG_PATH = CONFIG_DIR / "startup.json"

TASK_NAME_GUI = "CONNECTO_MainApp"
TASK_NAME_WAKE = "CONNECTO_WakeAgent"
TASK_NAME_EMERGENCY = "CONNECTO_EmergencyAgent"

DEFAULT_STARTUP_SETTINGS: dict[str, Any] = {
    "start_connecto_on_login": False,
    "start_wake_agent_on_login": False,
    "start_emergency_agent_on_login": False,
    "auto_start_server": True,
    "start_minimized": False,
    "start_only_wake_agent": False,
    "start_only_emergency_agent": False,
    "stop_server_on_exit": True,
    "disable_autostart": True,
}


def load_startup_settings() -> dict[str, Any]:
    CONFIG_DIR.mkdir(parents=True, exist_ok=True)
    merged = dict(DEFAULT_STARTUP_SETTINGS)
    if STARTUP_CONFIG_PATH.exists():
        try:
            raw = json.loads(STARTUP_CONFIG_PATH.read_text(encoding="utf-8"))
            if isinstance(raw, dict):
                for k in DEFAULT_STARTUP_SETTINGS:
                    if k in raw:
                        merged[k] = bool(raw[k])
        except Exception:
            pass
    return merged


def save_startup_settings(updated: dict[str, Any]) -> dict[str, Any]:
    CONFIG_DIR.mkdir(parents=True, exist_ok=True)
    clean = dict(DEFAULT_STARTUP_SETTINGS)
    for k in DEFAULT_STARTUP_SETTINGS:
        if k in updated:
            clean[k] = bool(updated[k])
    if clean["disable_autostart"]:
        clean["start_connecto_on_login"] = False
        clean["start_wake_agent_on_login"] = False
        clean["start_emergency_agent_on_login"] = False
    STARTUP_CONFIG_PATH.write_text(json.dumps(clean, indent=2), encoding="utf-8")
    return clean


def resolve_python_executable(prefer_windowless: bool = False) -> str:
    venv_dir = ROOT_DIR / ".venv" / "Scripts"
    if sys.platform == "win32":
        if prefer_windowless and (venv_dir / "pythonw.exe").exists():
            return str(venv_dir / "pythonw.exe")
        if (venv_dir / "python.exe").exists():
            return str(venv_dir / "python.exe")
    return sys.executable


def build_task_command(component: str, settings: dict[str, Any]) -> str:
    py_exe = resolve_python_executable(prefer_windowless=(component in ("wake_agent", "emergency_agent")))
    if component == "wake_agent":
        script = str(ROOT_DIR / "connecto_wake_agent.py")
        return f'"{py_exe}" "{script}"'
    if component == "emergency_agent":
        script = str(ROOT_DIR / "connecto_emergency_agent.py")
        return f'"{py_exe}" "{script}"'
    script = str(ROOT_DIR / "connecto_gui.py")
    flags = []
    if settings.get("start_minimized"):
        flags.append("--minimized")
    if settings.get("start_only_wake_agent") or settings.get("start_only_emergency_agent"):
        flags.append("--no-autostart-server")
    flag_str = (" " + " ".join(flags)) if flags else ""
    return f'"{py_exe}" "{script}"{flag_str}'


def get_prelogin_service_guidance() -> dict[str, Any]:
    """
    Evaluate pre-login Windows Service availability without hidden auto-elevation.
    Running agents before Windows user login requires elevated Administrator privileges
    and an interactive-independent wrapper (e.g. NSSM/WinSW), because standard Python Task Scheduler
    tasks run ONLOGON under the user session.
    """
    py_exe = resolve_python_executable(prefer_windowless=False)
    wake_script = str(ROOT_DIR / "connecto_wake_agent.py")
    emg_script = str(ROOT_DIR / "connecto_emergency_agent.py")
    return {
        "supported": sys.platform == "win32",
        "requires_admin": True,
        "recommended_mode": "ONLOGON Task Scheduler (no Admin UAC required)",
        "prelogin_wake_cmd": f'nssm install CONNECTO_WakeService "{py_exe}" "{wake_script}" --no-tray',
        "prelogin_emergency_cmd": f'nssm install CONNECTO_EmergencyService "{py_exe}" "{emg_script}" --no-tray',
        "limitation_note": (
            "If the laptop has just rebooted and is waiting at the Windows lock/login screen before sign-in, "
            "ONLOGON agents start once a user signs in (unless wrapped as an elevated LocalSystem service via NSSM/WinSW). "
            "Sleep & Modern Standby keep background agents active across lock/sleep."
        ),
    }


def _run_schtasks(args: list[str]) -> tuple[bool, str]:
    if sys.platform != "win32":
        return False, "Windows Task Scheduler is only available on Windows 11/10."
    try:
        res = subprocess.run(
            ["schtasks", *args],
            capture_output=True,
            text=True,
            timeout=10,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        output = (res.stdout or res.stderr or "").strip()
        return res.returncode == 0, output or f"exit={res.returncode}"
    except Exception as exc:
        return False, str(exc)


def apply_windows_startup_tasks(settings: dict[str, Any]) -> dict[str, Any]:
    """
    Create or remove visible Windows Task Scheduler tasks according to startup.json.
    Never creates hidden/obfuscated persistence entries.
    """
    saved = save_startup_settings(settings)
    if sys.platform != "win32":
        return {
            "platform": sys.platform,
            "applied": False,
            "message": "Startup preferences saved to config/startup.json (Task Scheduler sync applies on Windows).",
            "settings": saved,
        }

    results: list[str] = []
    if saved["disable_autostart"] or not saved["start_connecto_on_login"]:
        ok, msg = _run_schtasks(["/Delete", "/TN", TASK_NAME_GUI, "/F"])
        results.append(f"{TASK_NAME_GUI}: removed" if ok else f"{TASK_NAME_GUI}: not active ({msg})")
    else:
        cmd = build_task_command("gui", saved)
        ok, msg = _run_schtasks(["/Create", "/TN", TASK_NAME_GUI, "/TR", cmd, "/SC", "ONLOGON", "/RL", "LIMITED", "/F"])
        results.append(f"{TASK_NAME_GUI}: {'registered' if ok else f'failed ({msg})'}")

    if saved["disable_autostart"] or not saved["start_wake_agent_on_login"]:
        ok, msg = _run_schtasks(["/Delete", "/TN", TASK_NAME_WAKE, "/F"])
        results.append(f"{TASK_NAME_WAKE}: removed" if ok else f"{TASK_NAME_WAKE}: not active ({msg})")
    else:
        cmd = build_task_command("wake_agent", saved)
        ok, msg = _run_schtasks(["/Create", "/TN", TASK_NAME_WAKE, "/TR", cmd, "/SC", "ONLOGON", "/RL", "LIMITED", "/F"])
        results.append(f"{TASK_NAME_WAKE}: {'registered' if ok else f'failed ({msg})'}")

    if saved["disable_autostart"] or not saved["start_emergency_agent_on_login"]:
        ok, msg = _run_schtasks(["/Delete", "/TN", TASK_NAME_EMERGENCY, "/F"])
        results.append(f"{TASK_NAME_EMERGENCY}: removed" if ok else f"{TASK_NAME_EMERGENCY}: not active ({msg})")
    else:
        cmd = build_task_command("emergency_agent", saved)
        ok, msg = _run_schtasks(["/Create", "/TN", TASK_NAME_EMERGENCY, "/TR", cmd, "/SC", "ONLOGON", "/RL", "LIMITED", "/F"])
        results.append(f"{TASK_NAME_EMERGENCY}: {'registered' if ok else f'failed ({msg})'}")

    return {
        "platform": sys.platform,
        "applied": True,
        "message": " | ".join(results),
        "settings": saved,
    }


def query_windows_startup_status() -> dict[str, Any]:
    saved = load_startup_settings()
    if sys.platform != "win32":
        return {
            "platform": sys.platform,
            "gui_task_registered": False,
            "wake_task_registered": False,
            "emergency_task_registered": False,
            "settings": saved,
        }
    ok_gui, _ = _run_schtasks(["/Query", "/TN", TASK_NAME_GUI])
    ok_wake, _ = _run_schtasks(["/Query", "/TN", TASK_NAME_WAKE])
    ok_emg, _ = _run_schtasks(["/Query", "/TN", TASK_NAME_EMERGENCY])
    return {
        "platform": sys.platform,
        "gui_task_registered": ok_gui,
        "wake_task_registered": ok_wake,
        "emergency_task_registered": ok_emg,
        "settings": saved,
    }


class SingleInstanceLock:
    """
    Cross-platform single-instance lock preventing duplicate CONNECTO GUI, Server, or Wake Agent processes.
    Uses Win32 CreateMutexW on Windows + POSIX fcntl/PID file verification on Linux/macOS.
    """

    def __init__(self, name: str, pid_file: Optional[Path] = None) -> None:
        self.name = name
        self.pid_file = pid_file or (CONFIG_DIR / f"{name}.lock.pid")
        self._mutex_handle: Any = None
        self._fd: Any = None
        self.acquired = False

    def acquire(self) -> tuple[bool, Optional[int]]:
        CONFIG_DIR.mkdir(parents=True, exist_ok=True)
        existing_pid: Optional[int] = None

        if sys.platform == "win32":
            try:
                mutex_name = f"Local\\CONNECTO_{self.name}_LOCK"
                handle = ctypes.windll.kernel32.CreateMutexW(None, False, ctypes.c_wchar_p(mutex_name))
                err = ctypes.windll.kernel32.GetLastError()
                ERROR_ALREADY_EXISTS = 183
                if err == ERROR_ALREADY_EXISTS:
                    if handle:
                        ctypes.windll.kernel32.CloseHandle(handle)
                    existing_pid = self._read_live_pid()
                    return False, existing_pid
                self._mutex_handle = handle
            except Exception:
                pass
        else:
            try:
                import fcntl

                fd = open(self.pid_file, "a+", encoding="utf-8")
                try:
                    fcntl.flock(fd.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
                    self._fd = fd
                except BlockingIOError:
                    existing_pid = self._read_live_pid()
                    fd.close()
                    return False, existing_pid
            except Exception:
                pass

        # Double check PID file in case mutex wasn't created by older version
        live = self._read_live_pid()
        if live is not None and live != os.getpid():
            return False, live

        try:
            self.pid_file.seek(0) if self._fd else None
            if self._fd:
                self._fd.truncate(0)
                self._fd.write(str(os.getpid()))
                self._fd.flush()
            else:
                self.pid_file.write_text(str(os.getpid()), encoding="utf-8")
        except Exception:
            pass
        self.acquired = True
        return True, None

    def _read_live_pid(self) -> Optional[int]:
        try:
            if not self.pid_file.exists():
                return None
            raw = self.pid_file.read_text(encoding="utf-8").strip()
            if not raw.isdigit():
                return None
            pid = int(raw)
            if pid != os.getpid() and psutil.pid_exists(pid):
                return pid
        except Exception:
            pass
        return None

    def release(self) -> None:
        if not self.acquired:
            return
        self.acquired = False
        if self._mutex_handle is not None and sys.platform == "win32":
            try:
                ctypes.windll.kernel32.CloseHandle(self._mutex_handle)
            except Exception:
                pass
            self._mutex_handle = None
        if self._fd is not None:
            try:
                import fcntl

                fcntl.flock(self._fd.fileno(), fcntl.LOCK_UN)
                self._fd.close()
            except Exception:
                pass
            self._fd = None
        try:
            if self.pid_file.exists():
                raw = self.pid_file.read_text(encoding="utf-8").strip()
                if raw == str(os.getpid()):
                    self.pid_file.unlink()
        except Exception:
            pass
