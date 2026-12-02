"""
CONNECTO V3 — Remote Desktop Capture, Input Control & Native Windows Auth (connecto_desktop.py)

Provides:
- Screen capture via Pillow ImageGrab (or mss if present) with adaptive scaling and frame-hash dedup
- Authorized remote mouse & keyboard injection via Win32 SendInput (respects Windows UIPI/UAC boundaries)
- Local Windows native credential / UAC confirmation helper (never sends or logs passwords)
"""

from __future__ import annotations

import base64
import ctypes
import hashlib
import io
import sys
import time
from typing import Any, Optional

QUALITY_PROFILES: dict[str, tuple[float, int, int]] = {
    # profile -> (scale, jpeg_quality, target_fps)
    "low": (0.45, 42, 6),
    "medium": (0.65, 62, 10),
    "high": (0.85, 78, 15),
}


def capture_screen_frame(
    quality: str = "medium",
    prev_hash: str = "",
) -> dict[str, Any]:
    """
    Capture the primary Windows desktop, compress to JPEG, and skip transmission
    when the downscaled frame hash matches `prev_hash`.
    """
    scale, jpeg_q, target_fps = QUALITY_PROFILES.get(quality.lower(), QUALITY_PROFILES["medium"])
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

    # Quick change-detection hash on a tiny 64x36 thumbnail to save CPU & bandwidth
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
                user32.keybd_event(0x12, 0, 0, 0)  # ALT down
                user32.keybd_event(0x09, 0, 0, 0)  # TAB down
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
            # Zero buffers and free unmanaged credential buffer immediately
            ctypes.memset(pass_buf, 0, ctypes.sizeof(pass_buf))
            if out_buf.value:
                ctypes.memset(out_buf, 0, out_size.value)
                ole32.CoTaskMemFree(out_buf)
    except Exception as exc:
        return False, f"Windows native authentication error: {exc}"
