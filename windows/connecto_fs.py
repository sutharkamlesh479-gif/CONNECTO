r"""
CONNECTO FINAL — Multi-Drive & Authorized File System Module (connecto_fs.py)

Provides:
- Dynamic drive detection across Windows drives (C:\, D:\, E:\, etc.) and POSIX mounts
  with schema compatibility (drive_id/letter/name/mount + root/label aliases) and TTL caching
- Long-path (\\?\) Windows I/O helper, invalid/reserved filename validation, and reparse/symlink safety
- Strict path normalization, traversal prevention, and critical Windows system directory protection
- Paginated directory listing (offset/limit/total_count/has_more) preventing OOM & duplicate-key UI crashes
- Recycle Bin deletion via Win32 SHFileOperationW (safe staging fallback on non-Windows)
- Full file & folder operations: list, mkdir, create_file, rename, move, copy, delete, search, properties
"""

from __future__ import annotations

import ctypes
import hashlib
import mimetypes
import os
import shutil
import stat as stat_mod
import string
import sys
import threading
import time
from pathlib import Path
from typing import Any, Optional

import psutil
from fastapi import HTTPException

# Critical system folders protected from modification/deletion across any Windows drive
PROTECTED_SYSTEM_ROOT_FOLDERS = {
    "windows",
    "program files",
    "program files (x86)",
    "$recycle.bin",
    "system volume information",
    "recovery",
    "boot",
    "perflogs",
    "msocache",
}

SUPPORTED_NEW_FILE_EXTENSIONS = {
    ".txt", ".md", ".json", ".csv", ".log", ".yaml", ".yml",
    ".xml", ".ini", ".cfg", ".py", ".kt", ".java", ".html", ".css",
}

WINDOWS_RESERVED_NAMES = {
    "CON", "PRN", "AUX", "NUL",
    "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
    "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9",
}

_DRIVE_CACHE_LOCK = threading.Lock()
_DRIVE_CACHE_RAW: list[dict[str, Any]] = []
_DRIVE_CACHE_TS: float = 0.0
DRIVE_CACHE_TTL_SEC = 5.0


def to_win_io_path(path: Path | str) -> str:
    """Convert path to extended-length Windows path (\\\\?\\...) when >= 240 chars."""
    raw = str(path)
    if sys.platform != "win32":
        return raw
    norm = os.path.normpath(raw)
    if norm.startswith("\\\\?\\"):
        return norm
    if len(norm) < 240:
        return norm
    if norm.startswith("\\\\"):
        return "\\\\?\\UNC\\" + norm.lstrip("\\")
    return "\\\\?\\" + norm


def safe_resolve_path(path: Path) -> Path:
    """Resolve a path without crashing on broken symlinks or unmounted/long paths."""
    try:
        return path.resolve(strict=False)
    except (OSError, RuntimeError, ValueError):
        return Path(os.path.abspath(str(path)))


def validate_entry_name(name: str) -> str:
    """Validate single file or directory name across Windows & POSIX constraints."""
    clean = (name or "").strip()
    if not clean:
        raise HTTPException(status_code=400, detail="Name cannot be empty.")
    if clean in (".", ".."):
        raise HTTPException(status_code=400, detail="Invalid relative name.")
    if len(clean) > 255:
        raise HTTPException(status_code=400, detail="Name exceeds 255 characters.")
    if any(ord(ch) < 32 for ch in clean):
        raise HTTPException(status_code=400, detail="Name contains invalid control characters.")
    if any(ch in '<>:"/\\|?*' for ch in clean):
        raise HTTPException(status_code=400, detail='Name contains forbidden characters (< > : " / \\ | ? *).')
    if clean.endswith(".") or clean.endswith(" "):
        raise HTTPException(status_code=400, detail="Windows file/folder names cannot end with a dot or space.")
    stem = clean.split(".")[0].upper()
    if stem in WINDOWS_RESERVED_NAMES:
        raise HTTPException(status_code=400, detail=f"'{clean}' is a reserved Windows device name.")
    return clean


def compute_sha256_bounded(path: Path, max_bytes: int = 128 * 1024 * 1024) -> Optional[str]:
    try:
        io_path = to_win_io_path(path)
        st = os.stat(io_path)
        if not stat_mod.S_ISREG(st.st_mode) or st.st_size > max_bytes:
            return None
        h = hashlib.sha256()
        with open(io_path, "rb") as f:
            while True:
                chunk = f.read(256 * 1024)
                if not chunk:
                    break
                h.update(chunk)
        return h.hexdigest()
    except OSError:
        return None


def _windows_volume_label(root: str) -> str:
    if sys.platform != "win32":
        return ""
    try:
        buf = ctypes.create_unicode_buffer(261)
        ok = ctypes.windll.kernel32.GetVolumeInformationW(
            ctypes.c_wchar_p(root),
            buf,
            261,
            None,
            None,
            None,
            None,
            0,
        )
        return buf.value.strip() if ok else ""
    except Exception:
        return ""


def _windows_drive_type_label(root: str) -> str:
    if sys.platform != "win32":
        return "Local Volume"
    try:
        dtype = ctypes.windll.kernel32.GetDriveTypeW(ctypes.c_wchar_p(root))
        return {
            2: "Removable Drive",
            3: "Local Disk",
            4: "Network Drive",
            5: "Optical Drive",
            6: "RAM Disk",
        }.get(dtype, "Drive")
    except Exception:
        return "Drive"


def _scan_raw_drives() -> list[dict[str, Any]]:
    raw_drives: list[dict[str, Any]] = []
    seen_mounts: set[str] = set()

    try:
        partitions = psutil.disk_partitions(all=False)
    except Exception:
        partitions = []

    for part in partitions:
        mount = getattr(part, "mountpoint", "") or ""
        if not mount:
            continue
        norm_key = mount.rstrip("\\/").upper()
        if norm_key in seen_mounts:
            continue
        seen_mounts.add(norm_key)

        try:
            usage = psutil.disk_usage(mount)
        except Exception:
            continue

        if sys.platform == "win32":
            letter = mount[:2].upper() if len(mount) >= 2 and mount[1] == ":" else norm_key
            vol_label = _windows_volume_label(mount)
            dtype_label = _windows_drive_type_label(mount)
            display_name = f"{vol_label} ({letter})" if vol_label else f"{dtype_label} ({letter})"
            drive_id = f"{letter}\\"
        else:
            letter = mount
            dtype_label = "Local Volume"
            display_name = "Root Volume (/)" if mount == "/" else Path(mount).name or mount
            drive_id = mount

        raw_drives.append(
            {
                "drive_id": drive_id,
                "root": drive_id,
                "letter": letter,
                "name": display_name,
                "label": display_name,
                "mount": mount,
                "fstype": getattr(part, "fstype", "") or "Unknown",
                "drive_type": dtype_label,
                "total_bytes": int(usage.total),
                "used_bytes": int(usage.used),
                "free_bytes": int(usage.free),
                "percent": round(float(usage.percent), 1),
                "is_ready": True,
            }
        )

    # Secondary check on Windows for unenumerated mapped/removable drives
    if sys.platform == "win32":
        try:
            bitmask = ctypes.windll.kernel32.GetLogicalDrives()
            for idx, ch in enumerate(string.ascii_uppercase):
                if bitmask & (1 << idx):
                    root = f"{ch}:\\"
                    key = f"{ch}:".upper()
                    if any(d["letter"].upper() == key for d in raw_drives):
                        continue
                    try:
                        usage = psutil.disk_usage(root)
                        vol_label = _windows_volume_label(root)
                        dtype_label = _windows_drive_type_label(root)
                        display_name = f"{vol_label} ({key})" if vol_label else f"{dtype_label} ({key})"
                        raw_drives.append(
                            {
                                "drive_id": root,
                                "root": root,
                                "letter": key,
                                "name": display_name,
                                "label": display_name,
                                "mount": root,
                                "fstype": "",
                                "drive_type": dtype_label,
                                "total_bytes": int(usage.total),
                                "used_bytes": int(usage.used),
                                "free_bytes": int(usage.free),
                                "percent": round(float(usage.percent), 1),
                                "is_ready": True,
                            }
                        )
                    except Exception:
                        continue
        except Exception:
            pass

    raw_drives.sort(key=lambda d: d["mount"].upper())
    return raw_drives


def detect_available_drives(
    authorized_drives: Optional[list[str]] = None,
    force_refresh: bool = False,
) -> list[dict[str, Any]]:
    """
    Dynamically inspect mounted drives/partitions without hardcoding drive letters.
    Returns backward-compatible drive dictionaries containing both:
    - drive_id / letter / name / mount
    - root / label aliases
    """
    global _DRIVE_CACHE_RAW, _DRIVE_CACHE_TS
    now = time.monotonic()
    with _DRIVE_CACHE_LOCK:
        if force_refresh or not _DRIVE_CACHE_RAW or (now - _DRIVE_CACHE_TS) >= DRIVE_CACHE_TTL_SEC:
            _DRIVE_CACHE_RAW = _scan_raw_drives()
            _DRIVE_CACHE_TS = now
        snapshot = [dict(d) for d in _DRIVE_CACHE_RAW]

    auth_set = {d.strip().rstrip("\\/").upper() for d in (authorized_drives or []) if d.strip()}
    for item in snapshot:
        letter = str(item.get("letter", ""))
        drive_id = str(item.get("drive_id", ""))
        mount = str(item.get("mount", ""))
        norm_mount = mount.rstrip("\\/").upper()
        if sys.platform == "win32":
            is_auth = (not auth_set and letter != "") or (letter.upper() in auth_set) or (drive_id.rstrip("\\/").upper() in auth_set)
        else:
            is_auth = (not auth_set) or (norm_mount in auth_set) or (mount in auth_set)
        item["authorized"] = bool(is_auth)
    return snapshot


def is_protected_windows_path(target: Path, workspace_dir: Path) -> bool:
    """
    Prevent accidental modification/deletion of Windows system directories.
    """
    resolved = safe_resolve_path(target)
    ws_resolved = safe_resolve_path(workspace_dir)
    if resolved == ws_resolved or resolved.is_relative_to(ws_resolved):
        return False

    parts = [p.lower() for p in resolved.parts]
    if sys.platform == "win32":
        if len(parts) == 1:
            return True  # Cannot rename/delete a drive root itself
        if len(parts) >= 2 and parts[1] in PROTECTED_SYSTEM_ROOT_FOLDERS:
            return True
        if len(parts) >= 3 and parts[1] == "programdata" and parts[2] == "microsoft":
            return True
        if resolved.name.lower() in {"ntuser.dat", "pagefile.sys", "hiberfil.sys", "swapfile.sys", "bootmgr"}:
            return True
    else:
        if str(resolved) in ("/", "/bin", "/boot", "/dev", "/etc", "/lib", "/proc", "/root", "/sbin", "/sys", "/usr", "/var"):
            return True
        if any(str(resolved).startswith(prefix) for prefix in ("/bin/", "/boot/", "/dev/", "/etc/", "/lib/", "/proc/", "/sbin/", "/sys/", "/usr/")):
            return True
    return False


def resolve_authorized_fs_path(
    workspace_dir: Path,
    authorized_drives: list[str],
    raw_path: str,
    write_intent: bool = False,
) -> Path:
    """
    Resolve either a workspace-relative path (empty / 'Downloads/...') or an explicit
    drive/absolute path ('C:\\Users\\...' or '/home/...'), ensuring:
    - No traversal tricks or null bytes
    - No access to internal .connecto_tmp / .connecto_trash
    - Target resides within workspace OR an explicitly authorized drive
    - No write/modify/delete inside critical Windows system folders
    """
    text = (raw_path or "").strip()
    if "\x00" in text:
        raise HTTPException(status_code=400, detail="Invalid path containing null byte.")

    ws_root = safe_resolve_path(workspace_dir)
    if not text or text == "workspace":
        return ws_root

    normalized_slashes = text.replace("\\", "/")
    if "/../" in f"/{normalized_slashes}/" or normalized_slashes.startswith("../") or normalized_slashes == "..":
        raise HTTPException(status_code=403, detail="Directory traversal segments ('..') are not allowed.")

    is_windows_abs = len(text) >= 2 and text[1] == ":" and text[0].isalpha()
    is_posix_abs = text.startswith("/")

    if not is_windows_abs and not is_posix_abs:
        clean = normalized_slashes.lstrip("/")
        if clean.startswith(".connecto_tmp") or clean.startswith(".connecto_trash"):
            raise HTTPException(status_code=403, detail="Internal staging directory is protected.")
        resolved = safe_resolve_path(ws_root / clean)
        if not (resolved == ws_root or resolved.is_relative_to(ws_root)):
            raise HTTPException(status_code=403, detail="Path escapes authorized workspace.")
        return resolved

    if is_windows_abs and len(text) == 2:
        text = text + "\\"

    candidate = safe_resolve_path(Path(text))

    if candidate == ws_root or candidate.is_relative_to(ws_root):
        if ".connecto_tmp" in candidate.parts or ".connecto_trash" in candidate.parts:
            raise HTTPException(status_code=403, detail="Internal staging directory is protected.")
        return candidate

    drives = detect_available_drives(authorized_drives, force_refresh=False)
    matching_drive = _match_drive(candidate, drives)
    if matching_drive is None:
        # Refresh cache once in case a USB drive was just plugged in
        drives = detect_available_drives(authorized_drives, force_refresh=True)
        matching_drive = _match_drive(candidate, drives)

    if matching_drive is None or not matching_drive.get("authorized", False):
        raise HTTPException(
            status_code=403,
            detail="Access to this drive is not authorized or drive is disconnected.",
        )

    if ".connecto_tmp" in candidate.parts or ".connecto_trash" in candidate.parts:
        raise HTTPException(status_code=403, detail="Internal staging directory is protected.")

    if write_intent and is_protected_windows_path(candidate, ws_root):
        raise HTTPException(
            status_code=403,
            detail="Blocked: Critical Windows system directories and files cannot be modified or deleted.",
        )
    return candidate


def _match_drive(candidate: Path, drives: list[dict[str, Any]]) -> Optional[dict[str, Any]]:
    matching_drive = None
    for d in drives:
        try:
            mount_path = safe_resolve_path(Path(d["mount"]))
            if candidate == mount_path or candidate.is_relative_to(mount_path):
                if matching_drive is None or len(d["mount"]) > len(matching_drive["mount"]):
                    matching_drive = d
        except Exception:
            continue
    return matching_drive


def move_to_recycle_bin(target: Path, workspace_dir: Path) -> tuple[bool, str]:
    """
    Prefer moving deleted files/folders to the Windows Recycle Bin.
    On non-Windows test systems moves into workspace/.connecto_trash for safe undoable delete.
    """
    resolved = safe_resolve_path(target)
    if sys.platform == "win32":
        try:
            from ctypes import wintypes

            class SHFILEOPSTRUCTW(ctypes.Structure):
                _fields_ = [
                    ("hwnd", wintypes.HWND),
                    ("wFunc", wintypes.UINT),
                    ("pFrom", wintypes.LPCWSTR),
                    ("pTo", wintypes.LPCWSTR),
                    ("fFlags", wintypes.WORD),
                    ("fAnyOperationsAborted", wintypes.BOOL),
                    ("hNameMappings", ctypes.c_void_p),
                    ("lpszProgressTitle", wintypes.LPCWSTR),
                ]

            FO_DELETE = 3
            FOF_ALLOWUNDO = 0x0040
            FOF_NOCONFIRMATION = 0x0010
            FOF_NOERRORUI = 0x0400
            FOF_SILENT = 0x0004

            op = SHFILEOPSTRUCTW(
                hwnd=None,
                wFunc=FO_DELETE,
                pFrom=str(resolved) + "\x00\x00",
                pTo=None,
                fFlags=FOF_ALLOWUNDO | FOF_NOCONFIRMATION | FOF_NOERRORUI | FOF_SILENT,
                fAnyOperationsAborted=False,
                hNameMappings=None,
                lpszProgressTitle=None,
            )
            ret = ctypes.windll.shell32.SHFileOperationW(ctypes.byref(op))
            if ret == 0 and not op.fAnyOperationsAborted and not resolved.exists():
                return True, "Moved to Windows Recycle Bin"
            return False, f"Windows Recycle Bin operation returned code {ret}"
        except Exception as exc:
            return False, f"Recycle Bin unavailable: {exc}"
    else:
        trash_dir = workspace_dir / ".connecto_trash"
        trash_dir.mkdir(parents=True, exist_ok=True)
        stamp = int(time.time() * 1000)
        dest = trash_dir / f"{stamp}_{resolved.name}"
        shutil.move(str(resolved), str(dest))
        return True, f"Moved to safe trash ({dest.name})"


def list_directory_entries(
    target: Path,
    workspace_dir: Path,
    offset: int = 0,
    limit: int = 200,
) -> dict[str, Any]:
    """
    Safely list a directory with:
    - Logical path preservation (no symlink/junction .resolve() collapse causing duplicate keys!)
    - Windows long-path (\\?\) I/O support
    - Per-entry permission/reparse error isolation
    - Deterministic sorting & pagination (offset/limit/total_count/has_more)
    """
    resolved = safe_resolve_path(target)
    io_target = to_win_io_path(resolved)

    if not os.path.exists(io_target):
        raise HTTPException(status_code=404, detail="Directory not found or drive disconnected.")
    if not os.path.isdir(io_target):
        raise HTTPException(status_code=400, detail="Target path is not a directory.")

    safe_offset = max(0, int(offset))
    safe_limit = max(1, min(int(limit), 500))

    raw_items: list[tuple[bool, str, dict[str, Any]]] = []
    skipped_count = 0
    seen_logical_keys: set[str] = set()
    base_dir_str = str(resolved)

    try:
        with os.scandir(io_target) as scanner:
            for entry in scanner:
                name = entry.name
                if name in (".connecto_tmp", ".connecto_trash"):
                    continue
                try:
                    is_link = entry.is_symlink()
                    is_dir = entry.is_dir(follow_symlinks=False)
                    # For valid symlinked directories that aren't loops, check target dir flag cleanly
                    if is_link and not is_dir:
                        try:
                            is_dir = os.path.isdir(entry.path)
                        except OSError:
                            is_dir = False

                    st = entry.stat(follow_symlinks=False)
                    logical_path = os.path.normpath(os.path.join(base_dir_str, name))
                    dedupe_key = logical_path.lower() if sys.platform == "win32" else logical_path
                    if dedupe_key in seen_logical_keys:
                        skipped_count += 1
                        continue
                    seen_logical_keys.add(dedupe_key)

                    ext = "" if is_dir else os.path.splitext(name)[1].lower()
                    mime, _ = (None, None) if is_dir else mimetypes.guess_type(name)
                    readonly = bool(getattr(st, "st_file_attributes", 0) & getattr(stat_mod, "FILE_ATTRIBUTE_READONLY", 0x1))
                    if not readonly:
                        try:
                            readonly = not os.access(entry.path, os.W_OK)
                        except OSError:
                            readonly = False

                    item_dict = {
                        "name": name,
                        "path": logical_path,
                        "is_dir": bool(is_dir),
                        "size": 0 if is_dir else int(st.st_size),
                        "extension": ext,
                        "mime_type": "inode/directory" if is_dir else (mime or "application/octet-stream"),
                        "modified_ts": int(st.st_mtime * 1000),
                        "created_ts": int(st.st_ctime * 1000),
                        "readonly": readonly,
                        "is_symlink": bool(is_link),
                    }
                    raw_items.append((not is_dir, name.casefold(), item_dict))
                except (OSError, PermissionError, ValueError):
                    skipped_count += 1
                    continue
    except PermissionError:
        raise HTTPException(
            status_code=403,
            detail="Windows permission denied accessing this folder (UAC/ACL restricted).",
        )
    except OSError as exc:
        raise HTTPException(status_code=400, detail=f"Cannot read directory: {exc}")

    raw_items.sort(key=lambda tup: (tup[0], tup[1]))
    total_count = len(raw_items)
    page_slice = [tup[2] for tup in raw_items[safe_offset : safe_offset + safe_limit]]
    has_more = (safe_offset + len(page_slice)) < total_count

    parent_path = str(resolved.parent) if resolved.parent != resolved else ""
    return {
        "current_path": base_dir_str,
        "parent_path": parent_path,
        "workspace_root": str(safe_resolve_path(workspace_dir)),
        "entries": page_slice,
        "offset": safe_offset,
        "limit": safe_limit,
        "total_count": total_count,
        "has_more": has_more,
        "skipped_count": skipped_count,
    }


def search_filesystem(root: Path, query: str, limit: int = 100, max_depth: int = 6) -> list[dict[str, Any]]:
    needle = query.strip().lower()
    if not needle:
        return []
    safe_limit = max(1, min(int(limit), 300))
    results: list[dict[str, Any]] = []
    seen_keys: set[str] = set()
    skip_dirs = {".connecto_tmp", ".connecto_trash", "$recycle.bin", "system volume information", "node_modules", ".git"}

    def _walk(current: Path, depth: int) -> None:
        if len(results) >= safe_limit or depth > max_depth:
            return
        try:
            io_dir = to_win_io_path(current)
            with os.scandir(io_dir) as it:
                for entry in it:
                    if len(results) >= safe_limit:
                        return
                    name = entry.name
                    name_low = name.lower()
                    if name_low in skip_dirs:
                        continue
                    try:
                        is_link = entry.is_symlink()
                        is_dir = entry.is_dir(follow_symlinks=False)
                        logical_path = os.path.normpath(os.path.join(str(current), name))
                        dedupe_key = logical_path.lower() if sys.platform == "win32" else logical_path

                        if needle in name_low and dedupe_key not in seen_keys:
                            seen_keys.add(dedupe_key)
                            st = entry.stat(follow_symlinks=False)
                            ext = "" if is_dir else os.path.splitext(name)[1].lower()
                            results.append(
                                {
                                    "name": name,
                                    "path": logical_path,
                                    "is_dir": is_dir,
                                    "size": 0 if is_dir else int(st.st_size),
                                    "extension": ext,
                                    "mime_type": "inode/directory" if is_dir else (mimetypes.guess_type(name)[0] or "application/octet-stream"),
                                    "modified_ts": int(st.st_mtime * 1000),
                                    "created_ts": int(st.st_ctime * 1000),
                                    "readonly": False,
                                    "is_symlink": bool(is_link),
                                }
                            )
                        # Never recurse into symlinked directories to avoid directory cycles
                        if is_dir and not is_link:
                            _walk(Path(logical_path), depth + 1)
                    except OSError:
                        continue
        except OSError:
            return

    _walk(safe_resolve_path(root), 0)
    return results


def copy_or_move_entry(
    src: Path,
    dest_dir: Path,
    conflict_policy: str = "ask",
    is_move: bool = False,
) -> Path:
    src_res = safe_resolve_path(src)
    dest_dir_res = safe_resolve_path(dest_dir)
    io_src = to_win_io_path(src_res)
    io_dest_dir = to_win_io_path(dest_dir_res)

    if not os.path.exists(io_src):
        raise HTTPException(status_code=404, detail="Source item not found")
    if not os.path.exists(io_dest_dir) or not os.path.isdir(io_dest_dir):
        raise HTTPException(status_code=404, detail="Destination folder not found")

    if os.path.isdir(io_src) and (dest_dir_res == src_res or dest_dir_res.is_relative_to(src_res)):
        raise HTTPException(status_code=400, detail="Cannot copy or move a folder into itself.")

    candidate = dest_dir_res / src_res.name
    if candidate == src_res:
        if is_move:
            return candidate
        if conflict_policy == "ask":
            raise HTTPException(status_code=409, detail=f"'{src_res.name}' already exists in destination folder.")

    io_candidate = to_win_io_path(candidate)
    if os.path.exists(io_candidate):
        if conflict_policy == "ask":
            raise HTTPException(status_code=409, detail=f"'{src_res.name}' already exists in destination folder.")
        elif conflict_policy == "replace":
            if os.path.isdir(io_candidate):
                shutil.rmtree(io_candidate)
            else:
                os.unlink(io_candidate)
        else:
            stem = candidate.stem
            suffix = candidate.suffix if not os.path.isdir(io_src) else ""
            idx = 1
            while os.path.exists(to_win_io_path(candidate)):
                candidate = dest_dir_res / f"{stem}_{idx}{suffix}"
                idx += 1
            io_candidate = to_win_io_path(candidate)

    if is_move:
        shutil.move(io_src, io_candidate)
    else:
        if os.path.isdir(io_src):
            shutil.copytree(io_src, io_candidate, symlinks=True)
        else:
            shutil.copy2(io_src, io_candidate)
    return candidate
