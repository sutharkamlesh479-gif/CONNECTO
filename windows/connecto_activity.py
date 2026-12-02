r"""
CONNECTO FINAL — PC Activity Monitor & Opt-In Chrome Tab Bridge (connecto_activity.py)

Provides:
- Genuine enumeration of visible open desktop windows (app name, window title, process name, PID,
  active/minimized state, CPU%, RAM MB) via Win32 EnumWindows + psutil
- Clear separation between visible user-facing desktop windows and background processes
- Never reads terminal command history buffers or keystrokes
- Privacy-preserving Chrome tab store fed ONLY by the explicit CONNECTO Chrome Extension / Native Bridge
  when user enables 'chrome_tabs_enabled' (excludes incognito tabs by default; never scrapes SQLite DBs)
"""

from __future__ import annotations

import os
import sys
import threading
import time
from typing import Any, Callable, Optional

import psutil

FRIENDLY_APP_NAMES: dict[str, str] = {
    "chrome.exe": "Google Chrome",
    "msedge.exe": "Microsoft Edge",
    "firefox.exe": "Mozilla Firefox",
    "code.exe": "Visual Studio Code",
    "explorer.exe": "File Explorer",
    "notepad.exe": "Notepad",
    "cmd.exe": "Command Prompt",
    "powershell.exe": "Windows PowerShell",
    "windowsterminal.exe": "Windows Terminal",
    "vlc.exe": "VLC Media Player",
    "spotify.exe": "Spotify",
    "discord.exe": "Discord",
    "slack.exe": "Slack",
    "winword.exe": "Microsoft Word",
    "excel.exe": "Microsoft Excel",
    "powerpnt.exe": "Microsoft PowerPoint",
    "obs64.exe": "OBS Studio",
    "steam.exe": "Steam",
}


class ChromeTabsStore:
    """In-memory store holding live tab metadata pushed explicitly by the CONNECTO Chrome Extension."""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._tabs: list[dict[str, Any]] = []
        self._updated_at_ms: int = 0
        self._extension_version: str = ""

    def update_tabs(
        self,
        tabs: list[dict[str, Any]],
        extension_version: str = "",
        include_incognito: bool = False,
    ) -> int:
        sanitized: list[dict[str, Any]] = []
        for raw in tabs[:200]:
            if not isinstance(raw, dict):
                continue
            is_incog = bool(raw.get("incognito", False))
            if is_incog and not include_incognito:
                continue
            sanitized.append(
                {
                    "tab_id": int(raw.get("tabId", raw.get("tab_id", 0)) or 0),
                    "window_id": int(raw.get("windowId", raw.get("window_id", 0)) or 0),
                    "title": str(raw.get("title", "Untitled"))[:160],
                    "url": str(raw.get("url", ""))[:512],
                    "active": bool(raw.get("active", False)),
                    "pinned": bool(raw.get("pinned", False)),
                    "audible": bool(raw.get("audible", False)),
                    "incognito": is_incog,
                }
            )
        with self._lock:
            self._tabs = sanitized
            self._updated_at_ms = int(time.time() * 1000)
            if extension_version:
                self._extension_version = extension_version[:32]
        return len(sanitized)

    def clear(self) -> None:
        with self._lock:
            self._tabs = []
            self._updated_at_ms = 0

    def snapshot(self, enabled: bool) -> dict[str, Any]:
        if not enabled:
            return {
                "enabled": False,
                "connected": False,
                "extension_version": "",
                "updated_at_ms": 0,
                "tabs": [],
                "status_message": "Chrome tab sharing is disabled in CONNECTO Windows settings.",
            }
        with self._lock:
            age_ms = (int(time.time() * 1000) - self._updated_at_ms) if self._updated_at_ms else 999_999_999
            connected = self._updated_at_ms > 0 and age_ms <= 60_000
            return {
                "enabled": True,
                "connected": connected,
                "extension_version": self._extension_version,
                "updated_at_ms": self._updated_at_ms,
                "tabs": list(self._tabs),
                "status_message": (
                    f"{len(self._tabs)} Chrome tab(s) active"
                    if connected
                    else "Waiting for CONNECTO Chrome Extension (install unpacked windows/chrome_extension)."
                ),
            }


def _enumerate_windows_win32() -> list[dict[str, Any]]:
    import ctypes
    from ctypes import wintypes

    user32 = ctypes.windll.user32
    foreground_hwnd = user32.GetForegroundWindow()
    found: list[dict[str, Any]] = []

    @ctypes.WINFUNCTYPE(wintypes.BOOL, wintypes.HWND, wintypes.LPARAM)
    def _cb(hwnd, _lparam):
        if not user32.IsWindowVisible(hwnd):
            return True
        length = user32.GetWindowTextLengthW(hwnd)
        if length <= 0:
            return True
        buf = ctypes.create_unicode_buffer(length + 1)
        user32.GetWindowTextW(hwnd, buf, length + 1)
        title = buf.value.strip()
        if not title:
            return True
        # Skip invisible tool/ownerless shell frames if desired
        pid = wintypes.DWORD()
        user32.GetWindowThreadProcessId(hwnd, ctypes.byref(pid))
        found.append(
            {
                "hwnd": int(hwnd),
                "pid": int(pid.value),
                "window_title": title[:180],
                "is_minimized": bool(user32.IsIconic(hwnd)),
                "is_active": bool(hwnd == foreground_hwnd),
            }
        )
        return True

    user32.EnumWindows(_cb, 0)
    return found


def collect_pc_activity(
    is_protected_fn: Optional[Callable[[int, str, Optional[str]], bool]] = None,
    include_background: bool = True,
) -> dict[str, Any]:
    """
    Collect open visible desktop windows separately from background processes.
    """
    proc_map: dict[int, dict[str, Any]] = {}
    background_apps: list[dict[str, Any]] = []

    for proc in psutil.process_iter(["pid", "name", "exe", "cpu_percent", "memory_info", "status"]):
        try:
            info = proc.info
            pid = int(info["pid"])
            proc_name = info.get("name") or "unknown"
            exe_path = info.get("exe")
            mem_mb = round((info["memory_info"].rss if info.get("memory_info") else 0) / (1024 * 1024), 1)
            cpu_pct = round(float(info.get("cpu_percent") or 0.0), 1)
            low = proc_name.lower()
            friendly = FRIENDLY_APP_NAMES.get(low, proc_name.removesuffix(".exe"))
            protected = is_protected_fn(pid, proc_name, exe_path) if is_protected_fn else False
            entry = {
                "pid": pid,
                "app_name": friendly,
                "process_name": proc_name,
                "cpu_percent": cpu_pct,
                "memory_mb": mem_mb,
                "status": info.get("status") or "running",
                "can_close": not protected,
            }
            proc_map[pid] = entry
        except (psutil.NoSuchProcess, psutil.AccessDenied):
            continue

    open_windows: list[dict[str, Any]] = []
    windowed_pids: set[int] = set()

    if sys.platform == "win32":
        try:
            raw_wins = _enumerate_windows_win32()
            for w in raw_wins:
                pid = w["pid"]
                pinfo = proc_map.get(pid, {})
                windowed_pids.add(pid)
                open_windows.append(
                    {
                        "pid": pid,
                        "app_name": pinfo.get("app_name", f"PID {pid}"),
                        "process_name": pinfo.get("process_name", ""),
                        "window_title": w["window_title"],
                        "is_active": w["is_active"],
                        "is_minimized": w["is_minimized"],
                        "state_label": "Active" if w["is_active"] else ("Minimized" if w["is_minimized"] else "Open"),
                        "cpu_percent": pinfo.get("cpu_percent", 0.0),
                        "memory_mb": pinfo.get("memory_mb", 0.0),
                        "can_close": pinfo.get("can_close", False),
                    }
                )
        except Exception:
            pass

    open_windows.sort(key=lambda item: (not item["is_active"], item["is_minimized"], -item["memory_mb"]))

    if include_background:
        for pid, entry in proc_map.items():
            if pid in windowed_pids:
                continue
            if entry["memory_mb"] < 2.0 and sys.platform == "win32":
                continue
            background_apps.append(entry)
        background_apps.sort(key=lambda item: (item["memory_mb"], item["cpu_percent"]), reverse=True)

    return {
        "platform": sys.platform,
        "open_windows": open_windows[:60],
        "background_apps": background_apps[:50],
        "window_count": len(open_windows),
        "background_count": len(background_apps),
    }
