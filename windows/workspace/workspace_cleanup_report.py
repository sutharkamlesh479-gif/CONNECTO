"""Authorized workspace script: Inspect and report leftover partial transfer files."""
import json
from pathlib import Path


def main() -> None:
    workspace = Path.cwd()
    tmp_dir = workspace / ".connecto_tmp"
    files = [p for p in workspace.iterdir() if p.is_file()]
    dirs = [p for p in workspace.iterdir() if p.is_dir() and not p.name.startswith(".")]
    partial_count = len(list(tmp_dir.glob("*"))) if tmp_dir.exists() else 0
    summary = {
        "workspace_path": str(workspace),
        "file_count": len(files),
        "folder_count": len(dirs),
        "total_bytes": sum(f.stat().st_size for f in files),
        "incomplete_transfers": partial_count,
    }
    print(json.dumps(summary, indent=2))


if __name__ == "__main__":
    main()
