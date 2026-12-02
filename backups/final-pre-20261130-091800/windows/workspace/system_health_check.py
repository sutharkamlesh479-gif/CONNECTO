"""Authorized workspace script: System Health Check for CONNECTO."""
import json
import platform
import shutil
import time
from pathlib import Path

try:
    import psutil
except ImportError:
    psutil = None


def main() -> None:
    report = {
        "timestamp": time.strftime("%Y-%m-%d %H:%M:%S"),
        "hostname": platform.node(),
        "os": f"{platform.system()} {platform.release()} ({platform.version()})",
        "architecture": platform.machine(),
        "python": platform.python_version(),
        "workspace_disk_free_gb": round(shutil.disk_usage(Path.cwd()).free / (1024 ** 3), 2),
    }
    if psutil is not None:
        vm = psutil.virtual_memory()
        report["cpu_percent"] = psutil.cpu_percent(interval=0.5)
        report["ram_percent"] = vm.percent
        report["ram_available_gb"] = round(vm.available / (1024 ** 3), 2)
        bat = psutil.sensors_battery()
        report["battery"] = (
            {"percent": bat.percent, "plugged": bat.power_plugged} if bat else None
        )
    print(json.dumps(report, indent=2))


if __name__ == "__main__":
    main()
