r"""
CONNECTO V3 — Multi-Drive & Authorized File System Module (connecto_fs.py)

Provides:
- Dynamic drive detection across Windows drives (C:\, D:\, E:\, etc.) and POSIX mounts
- Strict path normalization, traversal prevention, and critical Windows system directory protection
- Recycle Bin deletion via Win32 SHFileOperationW (safe staging fallback on non-Windows)
- Full file & folder operations: list, mkdir, create_file, rename, move, copy, delete, search, properties
"""

from __future__ import annotations

import ctypes
import hashlib
import mimetypes
import os
import shutil
import string
import sys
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


def compute_sha256_bounded(path: Path, max_bytes: int = 128 * 1024 * 1024) -> Optional[str]:
    try:
        if not path.is_file() or path.stat().st_size > max_bytes:
            return None
        h = hashlib.sha256()
        with path.open("rb") as f:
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


def detect_available_drives(authorized_drives: Optional[list[str]] = None) -> list[dict[str, Any]]:
    """
    Dynamically inspect mounted drives/partitions without hardcoding drive letters.
    """
    auth_set = {d.strip().rstrip("\\/").upper() for d in (authorized_drives or []) if d.strip()}
    drives: list[dict[str, Any]] = []
    seen_mounts: set[str] = set()

    for part in psutil.disk_partitions(all=False):
        mount = part.mountpoint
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
            is_authorized = (not auth_set and letter != "") or (letter in auth_set) or (drive_id.upper() in auth_set)
        else:
            letter = mount
            display_name = "Root Volume (/)" if mount == "/" else Path(mount).name or mount
            drive_id = mount
            is_authorized = (not auth_set) or (norm_key in auth_set) or (mount in auth_set)

        drives.append(
            {
                "drive_id": drive_id,
                "letter": letter,
                "name": display_name,
                "mount": mount,
                "fstype": part.fstype or "Unknown",
                "total_bytes": usage.total,
                "used_bytes": usage.used,
                "free_bytes": usage.free,
                "percent": round(float(usage.percent), 1),
                "authorized": is_authorized,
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
                    if any(d["letter"].upper() == key for d in drives):
                        continue
                    try:
                        usage = psutil.disk_usage(root)
                        vol_label = _windows_volume_label(root)
                        dtype_label = _windows_drive_type_label(root)
                        display_name = f"{vol_label} ({key})" if vol_label else f"{dtype_label} ({key})"
                        drives.append(
                            {
                                "drive_id": root,
                                "letter": key,
                                "name": display_name,
                                "mount": root,
                                "fstype": "",
                                "total_bytes": usage.total,
                                "used_bytes": usage.used,
                                "free_bytes": usage.free,
                                "percent": round(float(usage.percent), 1),
                                "authorized": (not auth_set) or (key in auth_set) or (root.upper() in auth_set),
                            }
                        )
                    except Exception:
                        continue
        except Exception:
            pass

    drives.sort(key=lambda d: d["mount"].upper())
    return drives


def is_protected_windows_path(target: Path, workspace_dir: Path) -> bool:
    """
    Prevent accidental modification/deletion of Windows system directories.
    Reading properties/listing non-restricted folders can still respect OS permissions,
    but writes/renames/moves/deletes inside protected OS trees are strictly blocked.
    """
    resolved = target.resolve()
    if resolved == workspace_dir or resolved.is_relative_to(workspace_dir):
        return False

    parts = [p.lower() for p in resolved.parts]
    if sys.platform == "win32":
        # parts[0] is e.g. 'c:\\'
        if len(parts) == 1:
            return True  # Cannot rename/delete a drive root itself
        if len(parts) >= 2 and parts[1] in PROTECTED_SYSTEM_ROOT_FOLDERS:
            return True
        if len(parts) >= 3 and parts[1] == "programdata" and parts[2] == "microsoft":
            return True
        if resolved.name.lower() in {"ntuser.dat", "pagefile.sys", "hiberfil.sys", "swapfile.sys", "bootmgr"}:
            return True
    else:
        # On POSIX/Linux test hosts, block root & core system directories outside home/tmp/workspace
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
    - No access to internal .connecto_tmp
    - Target resides within workspace OR an explicitly authorized drive
    - No write/modify/delete inside critical Windows system folders
    """
    text = (raw_path or "").strip()
    if "\x00" in text:
        raise HTTPException(status_code=400, detail="Invalid path containing null byte.")

    if not text or text == "workspace":
        return workspace_dir.resolve()

    normalized_slashes = text.replace("\\", "/")
    if "/../" in f"/{normalized_slashes}/" or normalized_slashes.startswith("../") or normalized_slashes == "..":
        raise HTTPException(status_code=403, detail="Directory traversal segments ('..') are not allowed.")

    is_windows_abs = len(text) >= 2 and text[1] == ":" and text[0].isalpha()
    is_posix_abs = text.startswith("/")

    if not is_windows_abs and not is_posix_abs:
        # Workspace-relative path (backward-compatible with V1/V2)
        clean = normalized_slashes.lstrip("/")
        if clean.startswith(".connecto_tmp") or clean.startswith(".connecto_trash"):
            raise HTTPException(status_code=403, detail="Internal staging directory is protected.")
        resolved = (workspace_dir / clean).resolve()
        ws_root = workspace_dir.resolve()
        if not (resolved == ws_root or resolved.is_relative_to(ws_root)):
            raise HTTPException(status_code=403, detail="Path escapes authorized workspace.")
        return resolved

    # Absolute drive path
    if is_windows_abs and len(text) == 2:
        text = text + "\\"
    candidate = Path(text).resolve()

    ws_root = workspace_dir.resolve()
    if candidate == ws_root or candidate.is_relative_to(ws_root):
        if ".connecto_tmp" in candidate.parts or ".connecto_trash" in candidate.parts:
            raise HTTPException(status_code=403, detail="Internal staging directory is protected.")
        return candidate

    drives = detect_available_drives(authorized_drives)
    matching_drive = None
    for d in drives:
        try:
            mount_path = Path(d["mount"]).resolve()
            if candidate == mount_path or candidate.is_relative_to(mount_path):
                # Pick longest matching mountpoint (important for POSIX nested mounts)
                if matching_drive is None or len(d["mount"]) > len(matching_drive["mount"]):
                    matching_drive = d
        except Exception:
            continue

    if matching_drive is None or not matching_drive.get("authorized", False):
        raise HTTPException(
            status_code=403,
            detail="Access to this drive is not authorized. Enable drive access in CONNECTO Windows GUI or Settings.",
        )

    if ".connecto_tmp" in candidate.parts or ".connecto_trash" in candidate.parts:
        raise HTTPException(status_code=403, detail="Internal staging directory is protected.")

    if write_intent and is_protected_windows_path(candidate, ws_root):
        raise HTTPException(
            status_code=403,
            detail="Blocked: Critical Windows system directories and files cannot be modified or deleted.",
        )
    return candidate


def move_to_recycle_bin(target: Path, workspace_dir: Path) -> tuple[bool, str]:
    """
    Prefer moving deleted files/folders to the Windows Recycle Bin.
    On Windows uses SHFileOperationW with FOF_ALLOWUNDO.
    On non-Windows test systems moves into workspace/.connecto_trash for safe undoable delete.
    """
    resolved = target.resolve()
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

            # Double-null terminated string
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


def list_directory_entries(target: Path, workspace_dir: Path) -> dict[str, Any]:
    if not target.exists():
        raise HTTPException(status_code=404, detail="Directory not found")
    if not target.is_dir():
        raise HTTPException(status_code=400, detail="Target path is not a directory")

    entries: list[dict[str, Any]] = []
    try:
        children = list(target.iterdir())
    except PermissionError:
        raise HTTPException(status_code=403, detail="Windows permission denied accessing this folder (UAC/ACL restricted).")
    except OSError as exc:
        raise HTTPException(status_code=400, detail=f"Cannot read directory: {exc}")

    children.sort(key=lambda p: (not p.is_dir(), p.name.lower()))
    for item in children:
        if item.name in (".connecto_tmp", ".connecto_trash"):
            continue
        try:
            st = item.stat()
            is_dir = item.is_dir()
            ext = "" if is_dir else item.suffix.lower()
            mime, _ = (None, None) if is_dir else mimetypes.guess_type(item.name)
            entries.append(
                {
                    "name": item.name,
                    "path": str(item.resolve()),
                    "is_dir": is_dir,
                    "size": 0 if is_dir else st.st_size,
                    "extension": ext,
                    "mime_type": "inode/directory" if is_dir else (mime or "application/octet-stream"),
                    "modified_ts": int(st.st_mtime * 1000),
                    "created_ts": int(st.st_ctime * 1000),
                    "readonly": not os.access(item, os.W_OK),
                }
            )
        except OSError:
            continue

    resolved = target.resolve()
    parent_path = str(resolved.parent) if resolved.parent != resolved else ""
    return {
        "current_path": str(resolved),
        "parent_path": parent_path,
        "workspace_root": str(workspace_dir.resolve()),
        "entries": entries,
    }


def search_filesystem(root: Path, query: str, limit: int = 100, max_depth: int = 6) -> list[dict[str, Any]]:
    needle = query.strip().lower()
    if not needle:
        return []
    results: list[dict[str, Any]] = []
    skip_dirs = {".connecto_tmp", ".connecto_trash", "$recycle.bin", "system volume information", "node_modules", ".git"}

    def _walk(current: Path, depth: int) -> None:
        if len(results) >= limit or depth > max_depth:
            return
        try:
            with os.scandir(current) as it:
                for entry in it:
                    if len(results) >= limit:
                        return
                    name_low = entry.name.lower()
                    if name_low in skip_dirs:
                        continue
                    try:
                        is_dir = entry.is_dir(follow_symlinks=False)
                        if needle in name_low:
                            st = entry.stat(follow_symlinks=False)
                            results.append(
                                {
                                    "name": entry.name,
                                    "path": str(Path(entry.path).resolve()),
                                    "is_dir": is_dir,
                                    "size": 0 if is_dir else st.st_size,
                                    "extension": "" if is_dir else Path(entry.name).suffix.lower(),
                                    "mime_type": "inode/directory" if is_dir else (mimetypes.guess_type(entry.name)[0] or "application/octet-stream"),
                                    "modified_ts": int(st.st_mtime * 1000),
                                    "created_ts": int(st.st_ctime * 1000),
                                    "readonly": False,
                                }
                            )
                        if is_dir:
                            _walk(Path(entry.path), depth + 1)
                    except OSError:
                        continue
        except OSError:
            return

    _walk(root.resolve(), 0)
    return results


def copy_or_move_entry(
    src: Path,
    dest_dir: Path,
    conflict_policy: str = "ask",
    is_move: bool = False,
) -> Path:
    if not src.exists():
        raise HTTPException(status_code=404, detail="Source item not found")
    if not dest_dir.exists() or not dest_dir.is_dir():
        raise HTTPException(status_code=404, detail="Destination folder not found")

    src_res = src.resolve()
    dest_dir_res = dest_dir.resolve()
    if src_res.is_dir() and (dest_dir_res == src_res or dest_dir_res.is_relative_to(src_res)):
        raise HTTPException(status_code=400, detail="Cannot copy or move a folder into itself.")

    candidate = dest_dir_res / src_res.name
    if candidate == src_res:
        if is_move:
            return candidate
        # Copying into same directory automatically gets _copy suffix unless ask
        if conflict_policy == "ask":
            raise HTTPException(status_code=409, detail=f"'{src_res.name}' already exists in destination folder.")

    if candidate.exists():
        if conflict_policy == "ask":
            raise HTTPException(status_code=409, detail=f"'{src_res.name}' already exists in destination folder.")
        elif conflict_policy == "replace":
            if candidate.is_dir():
                shutil.rmtree(candidate)
            else:
                candidate.unlink()
        else:
            stem = candidate.stem
            suffix = candidate.suffix if not src_res.is_dir() else ""
            idx = 1
            while candidate.exists():
                candidate = dest_dir_res / f"{stem}_{idx}{suffix}"
                idx += 1

    if is_move:
        shutil.move(str(src_res), str(candidate))
    else:
        if src_res.is_dir():
            shutil.copytree(str(src_res), str(candidate))
        else:
            shutil.copy2(str(src_res), str(candidate))
    return candidate
