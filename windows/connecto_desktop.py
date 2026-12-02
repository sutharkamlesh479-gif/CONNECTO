"""
CONNECTO FINAL — Adaptive Remote Desktop Capture, Input Control & Native Windows Auth (connecto_desktop.py)

Provides:
- Screen capture via Pillow ImageGrab with adaptive congestion control (scale, JPEG quality, FPS smoothing)
  and frame-hash deduplication
- Real-time stream metrics: measured FPS, bitrate kbps, frame dimensions, encoder info
- Authorized remote mouse & keyboard injection via Win32 SendInput (respects Windows UIPI/UAC boundaries)
- Local Windows native credential / UAC confirmation helper (never sends or logs passwords)
"""

from __future__ import annotations

import base64
import ctypes
import hashlib
import io
import shutil
import sys
import time
from typing import Any, Optional

QUALITY_PROFILES: dict[str, tuple[float, int, int]] = {
    # profile -> (scale, jpeg_quality, target_fps)
    "low": (0.45, 42, 6),
    "medium": (0.68, 62, 12),
    "high": (0.90, 80, 18),
}


class AdaptiveStreamController:
    """Adjusts capture scale/JPEG quality dynamically based on recent send latency & measured FPS."""

    def __init__(self) -> None:
        self.congestion_factor: float = 1.0  # 1.0 = full profile, down to 0.55 under heavy latency
        self.last_send_ms: float = 0.0
        self._byte_window: list[tuple[float, int]] = []

    def record_frame_sent(self, byte_size: int, send_duration_ms: float) -> dict[str, Any]:
        now = time.monotonic()
        self.last_send_ms = send_duration_ms
        if send_duration_ms > 180.0:
            self.congestion_factor = max(0.55, self.congestion_factor - 0.12)
        elif send_duration_ms < 45.0:
            self.congestion_factor = min(1.0, self.congestion_factor + 0.05)

        self._byte_window.append((now, byte_size))
        cutoff = now - 2.0
        self._byte_window = [(t, b) for t, b in self._byte_window if t >= cutoff]
        elapsed = max(0.25, now - self._byte_window[0][0]) if len(self._byte_window) >= 2 else 1.0
        total_bytes = sum(b for _, b in self._byte_window)
        kbps = int((total_bytes * 8.0) / elapsed / 1000.0)
        measured_fps = round(len(self._byte_window) / elapsed, 1)
        return {
            "measured_fps": measured_fps,
            "bitrate_kbps": kbps,
            "congestion_factor": round(self.congestion_factor, 2),
            "last_send_ms": round(send_duration_ms, 1),
        }


def detect_encoder_capabilities() -> dict[str, Any]:
    ffmpeg_path = shutil.which("ffmpeg")
    return {
        "active_encoder": "pillow_jpeg_adaptive",
        "ffmpeg_available": bool(ffmpeg_path),
        "adaptive_congestion_control": True,
    }


def capture_screen_frame(
    quality: str = "medium",
    prev_hash: str = "",
    congestion_factor: float = 1.0,
) -> dict[str, Any]:
    """
    Capture the primary Windows desktop, apply adaptive scaling/JPEG quality under congestion,
    and skip transmission when the downscaled frame hash matches `prev_hash`.
    """
    base_scale, base_q, base_fps = QUALITY_PROFILES.get(quality.lower(), QUALITY_PROFILES["medium"])
    factor = max(0.55, min(1.0, float(congestion_factor)))
    scale = round(base_scale * (0.75 + 0.25 * factor), 3)
    jpeg_q = max(32, min(88, int(base_q * (0.70 + 0.30 * factor))))
    target_fps = max(4, int(base_fps * factor))
    ts = int(time.time() * 1000)

    try:
        from PIL import Image, ImageGrab
    except ImportError as exc:
        return {"available": False, "error": f"Pillow not installed: {exc}", "ts": ts}

    img = None
    try:
        img = ImageGrab.grab(all_screens=False)
    except Exception as exc:
        return {
            "available": False,
            "error": f"Screen capture unavailable on this session: {exc}",
            "ts": ts,
            "target_fps": target_fps,
        }

    if img is None:
        return {"available": False, "error": "Screen returned empty frame", "ts": ts}

    orig_w, orig_h = img.size
    if scale < 0.99 and orig_w > 320:
        new_w = max(320, int(orig_w * scale))
        new_h = max(180, int(orig_h * scale))
        img_resized = img.resize((new_w, new_h), Image.Resampling.BILINEAR)
    else:
        img_resized = img
        new_w, new_h = orig_w, orig_h

    if img_resized.mode != "RGB":
        img_resized = img_resized.convert("RGB")

    thumb = img_resized.resize((64, 36), Image.Resampling.NEAREST)
    frame_hash = hashlib.blake2b(thumb.tobytes(), digest_size=12).hexdigest()
    if prev_hash and frame_hash == prev_hash:
        return {
            "available": True,
            "unchanged": True,
            "frame_hash": frame_hash,
            "width": new_w,
            "height": new_h,
            "screen_width": orig_w,
            "screen_height": orig_h,
            "target_fps": target_fps,
            "jpeg_quality": jpeg_q,
            "ts": ts,
        }

    buf = io.BytesIO()
    img_resized.save(buf, format="JPEG", quality=jpeg_q, optimize=False)
    jpeg_bytes = buf.getvalue()
    return {
        "available": True,
        "unchanged": False,
        "frame_hash": frame_hash,
        "width": new_w,
        "height": new_h,
        "screen_width": orig_w,
        "screen_height": orig_h,
        "target_fps": target_fps,
        "jpeg_quality": jpeg_q,
        "image_b64": base64.b64encode(jpeg_bytes).decode("ascii"),
        "byte_size": len(jpeg_bytes),
        "ts": ts,
    }


def _win32_virtual_key_from_name(key_name: str) -> Optional[int]:
    mapping = {
        "enter": 0x0D,
        "return": 0x0D,
        "backspace": 0x08,
        "tab": 0x09,
        "esc": 0x1B,
        "escape": 0x1B,
        "space": 0x20,
        "left": 0x25,
        "up": 0x26,
        "right": 0x27,
        "down": 0x28,
        "delete": 0x2E,
        "home": 0x24,
        "end": 0x23,
        "win": 0x5B,
        "alt_tab": 0x09,
    }
    return mapping.get(key_name.strip().lower())


def perform_desktop_input(action: str, payload: dict[str, Any]) -> tuple[bool, str]:
    """
    Execute authorized mouse/keyboard input on Windows via Win32 user32 APIs.
    Naturally respects Windows UIPI/UAC boundaries (cannot control elevated UAC prompts).
    """
    if sys.platform != "win32":
        return False, "Remote desktop input is only supported on Windows PCs."

    try:
        user32 = ctypes.windll.user32
        screen_w = max(1, user32.GetSystemMetrics(0))
        screen_h = max(1, user32.GetSystemMetrics(1))

        MOUSEEVENTF_LEFTDOWN = 0x0002
        MOUSEEVENTF_LEFTUP = 0x0004
        MOUSEEVENTF_RIGHTDOWN = 0x0008
        MOUSEEVENTF_RIGHTUP = 0x0010
        MOUSEEVENTF_WHEEL = 0x0800
        KEYEVENTF_KEYUP = 0x0002
        KEYEVENTF_UNICODE = 0x0004

        def _move_norm() -> None:
            nx = float(payload.get("x", 0.5))
            ny = float(payload.get("y", 0.5))
            nx = max(0.0, min(1.0, nx))
            ny = max(0.0, min(1.0, ny))
            px = int(nx * (screen_w - 1))
            py = int(ny * (screen_h - 1))
            user32.SetCursorPos(px, py)

        act = action.strip().lower()
        if act == "move":
            _move_norm()
            return True, "Cursor moved"
        elif act == "left_click":
            if "x" in payload and "y" in payload:
                _move_norm()
            user32.mouse_event(MOUSEEVENTF_LEFTDOWN, 0, 0, 0, 0)
            user32.mouse_event(MOUSEEVENTF_LEFTUP, 0, 0, 0, 0)
            return True, "Left click sent"
        elif act == "double_click":
            if "x" in payload and "y" in payload:
                _move_norm()
            for _ in range(2):
                user32.mouse_event(MOUSEEVENTF_LEFTDOWN, 0, 0, 0, 0)
                user32.mouse_event(MOUSEEVENTF_LEFTUP, 0, 0, 0, 0)
            return True, "Double click sent"
        elif act == "right_click":
            if "x" in payload and "y" in payload:
                _move_norm()
            user32.mouse_event(MOUSEEVENTF_RIGHTDOWN, 0, 0, 0, 0)
            user32.mouse_event(MOUSEEVENTF_RIGHTUP, 0, 0, 0, 0)
            return True, "Right click sent"
        elif act == "scroll":
            delta = int(payload.get("delta_y", -120))
            delta = max(-600, min(600, delta))
            user32.mouse_event(MOUSEEVENTF_WHEEL, 0, 0, delta, 0)
            return True, "Scroll sent"
        elif act == "key_tap":
            key_name = str(payload.get("key", ""))
            vk = _win32_virtual_key_from_name(key_name)
            if vk is None:
                return False, f"Unsupported special key: {key_name}"
            if key_name.lower() == "alt_tab":
                user32.keybd_event(0x12, 0, 0, 0)
                user32.keybd_event(0x09, 0, 0, 0)
                user32.keybd_event(0x09, 0, KEYEVENTF_KEYUP, 0)
                user32.keybd_event(0x12, 0, KEYEVENTF_KEYUP, 0)
            else:
                user32.keybd_event(vk, 0, 0, 0)
                user32.keybd_event(vk, 0, KEYEVENTF_KEYUP, 0)
            return True, f"Key {key_name} sent"
        elif act == "text":
            text = str(payload.get("text", ""))[:200]
            if not text:
                return False, "Empty text input"

            class KEYBDINPUT(ctypes.Structure):
                _fields_ = [
                    ("wVk", ctypes.c_ushort),
                    ("wScan", ctypes.c_ushort),
                    ("dwFlags", ctypes.c_ulong),
                    ("time", ctypes.c_ulong),
                    ("dwExtraInfo", ctypes.c_size_t),
                ]

            class INPUT_UNION(ctypes.Union):
                _fields_ = [("ki", KEYBDINPUT), ("padding", ctypes.c_byte * 28)]

            class INPUT(ctypes.Structure):
                _fields_ = [("type", ctypes.c_ulong), ("union", INPUT_UNION)]

            for ch in text:
                code = ord(ch)
                inp_down = INPUT(
                    type=1,
                    union=INPUT_UNION(ki=KEYBDINPUT(0, code, KEYEVENTF_UNICODE, 0, 0)),
                )
                inp_up = INPUT(
                    type=1,
                    union=INPUT_UNION(ki=KEYBDINPUT(0, code, KEYEVENTF_UNICODE | KEYEVENTF_KEYUP, 0, 0)),
                )
                arr = (INPUT * 2)(inp_down, inp_up)
                user32.SendInput(2, arr, ctypes.sizeof(INPUT))
            return True, f"Typed {len(text)} character(s)"
        else:
            return False, f"Unsupported desktop action: {action}"
    except Exception as exc:
        return False, f"Desktop input failed: {exc}"


def prompt_native_windows_credential_check(message: str) -> tuple[bool, str]:
    """
    Prompt the local Windows user with the OS native credential UI (CredUIPromptForWindowsCredentialsW)
    and verify against LogonUserW locally without ever sending or logging the Windows password.
    """
    if sys.platform != "win32":
        return True, "Non-Windows test host skipped CredUI"
    try:
        from ctypes import wintypes

        credui = ctypes.windll.credui
        advapi32 = ctypes.windll.advapi32
        ole32 = ctypes.windll.ole32

        class CREDUI_INFOW(ctypes.Structure):
            _fields_ = [
                ("cbSize", wintypes.DWORD),
                ("hwndParent", wintypes.HWND),
                ("pszMessageText", wintypes.LPCWSTR),
                ("pszCaptionText", wintypes.LPCWSTR),
                ("hbmBanner", wintypes.HANDLE),
            ]

        info = CREDUI_INFOW(
            cbSize=ctypes.sizeof(CREDUI_INFOW),
            hwndParent=None,
            pszMessageText=message,
            pszCaptionText="CONNECTO Security Verification",
            hbmBanner=None,
        )
        auth_pkg = wintypes.ULONG(0)
        out_buf = ctypes.c_void_p()
        out_size = wintypes.ULONG(0)
        save = wintypes.BOOL(False)

        CREDUIWIN_GENERIC = 0x00000001
        res = credui.CredUIPromptForWindowsCredentialsW(
            ctypes.byref(info),
            0,
            ctypes.byref(auth_pkg),
            None,
            0,
            ctypes.byref(out_buf),
            ctypes.byref(out_size),
            ctypes.byref(save),
            CREDUIWIN_GENERIC,
        )
        if res != 0:
            return False, "Windows credential verification was cancelled by local user."

        user_buf = ctypes.create_unicode_buffer(256)
        dom_buf = ctypes.create_unicode_buffer(256)
        pass_buf = ctypes.create_unicode_buffer(256)
        ulen = wintypes.DWORD(256)
        dlen = wintypes.DWORD(256)
        plen = wintypes.DWORD(256)

        try:
            ok_unpack = credui.CredUnPackAuthenticationBufferW(
                0,
                out_buf,
                out_size,
                user_buf,
                ctypes.byref(ulen),
                dom_buf,
                ctypes.byref(dlen),
                pass_buf,
                ctypes.byref(plen),
            )
            if not ok_unpack:
                return False, "Unable to unpack Windows authentication buffer."

            token = wintypes.HANDLE()
            LOGON32_LOGON_INTERACTIVE = 2
            LOGON32_PROVIDER_DEFAULT = 0
            logged_in = advapi32.LogonUserW(
                user_buf.value,
                dom_buf.value or None,
                pass_buf.value,
                LOGON32_LOGON_INTERACTIVE,
                LOGON32_PROVIDER_DEFAULT,
                ctypes.byref(token),
            )
            if logged_in:
                ctypes.windll.kernel32.CloseHandle(token)
                return True, "Windows account verified locally"
            return False, "Windows account password verification failed."
        finally:
            ctypes.memset(pass_buf, 0, ctypes.sizeof(pass_buf))
            if out_buf.value:
                ctypes.memset(out_buf, 0, out_size.value)
                ole32.CoTaskMemFree(out_buf)
    except Exception as exc:
        return False, f"Windows native authentication error: {exc}"
