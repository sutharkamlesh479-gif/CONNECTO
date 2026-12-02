#!/usr/bin/env python3
"""
CONNECTO FINAL — Windows Desktop GUI Server & Control Console (connecto_gui.py)

Hosts ConnectoServerState, FastAPI/uvicorn TLS server, WebSocket, Adaptive Remote Desktop,
Phone Screen Viewer, Wake Agent manager, Startup Manager, Chrome Bridge settings,
and secret-redacted Diagnostics without blocking the Tkinter UI thread.
"""

from __future__ import annotations

import argparse
import asyncio
import base64
import datetime
import io
import json
import os
import queue
import ssl
import subprocess
import sys
import threading
import time
from pathlib import Path
from typing import Any, Optional

import httpx
import qrcode
import uvicorn

import connecto
from connecto_fs import detect_available_drives
from connecto_security import ALL_VIP_SCOPES, benchmark_kdf_once, format_fingerprint_short, redact_secrets
from connecto_startup import (
    SingleInstanceLock,
    apply_windows_startup_tasks,
    get_prelogin_service_guidance,
    load_startup_settings,
    query_windows_startup_status,
    resolve_python_executable,
)


class ConnectoBackendController:
    """Runs CONNECTO async server tasks on a dedicated background thread."""

    def __init__(self, port_override: int = 0, workspace_override: str = "", auto_approve: bool = False) -> None:
        self.port_override = port_override
        self.workspace_override = workspace_override
        self.auto_approve = auto_approve
        self.event_queue: queue.Queue[dict[str, Any]] = queue.Queue(maxsize=800)
        self.state: Optional[connecto.ConnectoServerState] = None
        self.server: Optional[uvicorn.Server] = None
        self.loop: Optional[asyncio.AbstractEventLoop] = None
        self.thread: Optional[threading.Thread] = None
        self.running = False
        self.last_error: Optional[str] = None
        self._server_lock: Optional[SingleInstanceLock] = None

    def start(self) -> tuple[bool, str]:
        if self.running:
            return True, "Server already running."

        srv_lock = SingleInstanceLock("main_server", connecto.PID_PATH)
        acquired, existing_pid = srv_lock.acquire()
        if not acquired:
            return False, f"CONNECTO main server is already running (PID {existing_pid})."

        settings = connecto.load_settings()
        if self.port_override:
            settings["port"] = self.port_override
        port = int(settings.get("port", 8765))
        if not connecto.check_port_available("0.0.0.0", port):
            srv_lock.release()
            return False, f"Port {port} is already in use by another application."

        self._server_lock = srv_lock
        logger = connecto.setup_logging()
        workspace = Path(self.workspace_override).resolve() if self.workspace_override else connecto.WORKSPACE_DIR

        state = connecto.ConnectoServerState(
            logger=logger,
            settings=settings,
            workspace_dir=workspace,
            auto_approve=self.auto_approve,
        )
        state.gui_events = self.event_queue
        state.attach_gui_log_handler()
        self.state = state
        self.last_error = None
        self.running = True

        ready_evt = threading.Event()

        def _worker() -> None:
            loop = asyncio.new_event_loop()
            asyncio.set_event_loop(loop)
            self.loop = loop
            state.loop = loop
            try:
                loop.run_until_complete(self._serve_async(state, ready_evt))
            except Exception as exc:
                self.last_error = str(exc)
                logger.error(f"Server exited with error: {exc}")
            finally:
                self.running = False
                ready_evt.set()
                if self._server_lock is not None:
                    self._server_lock.release()
                    self._server_lock = None
                state.emit_gui_event("server_stopped", {"error": self.last_error or ""})
                loop.close()

        self.thread = threading.Thread(target=_worker, name="connecto-server", daemon=True)
        self.thread.start()
        ready_evt.wait(timeout=5.0)
        if self.last_error:
            return False, self.last_error
        return True, f"Listening on {state.primary_ip}:{state.port}"

    async def _serve_async(self, state: connecto.ConnectoServerState, ready_evt: threading.Event) -> None:
        app = connecto.create_app(state)
        loop = asyncio.get_running_loop()
        udp_transport = None
        try:
            udp_transport, _ = await loop.create_datagram_endpoint(
                lambda: connecto.UdpDiscoveryProtocol(state),
                local_addr=("0.0.0.0", state.discovery_port),
                allow_broadcast=True,
            )
        except OSError as exc:
            state.logger.warning(f"UDP discovery port {state.discovery_port} unavailable: {exc}")

        config = uvicorn.Config(
            app=app,
            host="0.0.0.0",
            port=state.port,
            ssl_keyfile=str(connecto.KEY_PATH),
            ssl_certfile=str(connecto.CERT_PATH),
            ssl_version=ssl.PROTOCOL_TLS_SERVER,
            log_level="warning",
            access_log=False,
        )
        server = uvicorn.Server(config)
        self.server = server
        connecto.print_banner_and_qr(state, show_qr=False)

        tasks = [
            asyncio.create_task(server.serve()),
            asyncio.create_task(connecto.telemetry_broadcaster_loop(state)),
            asyncio.create_task(connecto.desktop_streamer_loop(state)),
            asyncio.create_task(connecto.mdns_responder_loop(state)),
            asyncio.create_task(connecto.bluetooth_spp_listener_loop(state)),
            asyncio.create_task(connecto.relay_tunnel_loop(state, app)),
            asyncio.create_task(connecto.chrome_loopback_bridge_loop(state)),
        ]

        async def _watch_shutdown() -> None:
            await state.shutdown_event.wait()
            server.should_exit = True

        tasks.append(asyncio.create_task(_watch_shutdown()))
        state.emit_gui_event("server_started", {"ip": state.primary_ip, "port": state.port})
        ready_evt.set()
        try:
            await tasks[0]
        finally:
            state.shutdown_event.set()
            if udp_transport is not None:
                udp_transport.close()
            for t in tasks[1:]:
                t.cancel()
            await asyncio.gather(*tasks[1:], return_exceptions=True)

    def stop(self) -> None:
        if self.state is not None:
            if self.loop and not self.loop.is_closed():
                self.loop.call_soon_threadsafe(self.state.shutdown_event.set)
                if self.server is not None:
                    self.loop.call_soon_threadsafe(setattr, self.server, "should_exit", True)
            if self.thread and self.thread.is_alive():
                self.thread.join(timeout=4.0)
        if self._server_lock is not None:
            self._server_lock.release()
            self._server_lock = None
        self.running = False


def _is_wake_agent_running(wake_port: int) -> bool:
    try:
        resp = httpx.get(f"https://127.0.0.1:{wake_port}/api/v1/wake/health", verify=False, timeout=1.0)
        return resp.status_code == 200 and resp.json().get("service") == "connecto_wake_agent"
    except Exception:
        return False


def _is_emergency_agent_running(emergency_port: int) -> bool:
    for scheme in ("https", "http"):
        try:
            resp = httpx.get(f"{scheme}://127.0.0.1:{emergency_port}/api/v1/emergency/status", verify=False, timeout=1.0)
            if resp.status_code == 200 and resp.json().get("service") == "connecto-emergency-agent":
                return True
        except Exception:
            continue
    return False


def launch_gui(args: argparse.Namespace) -> int:
    try:
        import tkinter as tk
        from tkinter import filedialog, messagebox, simpledialog, ttk
        from tkinter.scrolledtext import ScrolledText
        from PIL import Image, ImageTk
    except Exception as exc:
        print(f"[WARN] Tkinter GUI libraries unavailable ({exc}). Falling back to console server.")
        asyncio.run(connecto.run_server(args))
        return 0

    if sys.platform != "win32" and not os.environ.get("DISPLAY") and not os.environ.get("WAYLAND_DISPLAY"):
        print("[WARN] No graphical display detected. Running CONNECTO console server (--no-gui).")
        asyncio.run(connecto.run_server(args))
        return 0

    gui_lock = SingleInstanceLock("gui")
    gui_ok, existing_gui_pid = gui_lock.acquire()
    if not gui_ok:
        messagebox.showinfo("CONNECTO Already Running", f"CONNECTO GUI is already open (PID {existing_gui_pid}).")
        return 0

    startup_cfg = load_startup_settings()
    settings_snapshot = connecto.load_settings()

    controller = ConnectoBackendController(
        port_override=args.port,
        workspace_override=args.workspace,
        auto_approve=args.auto_approve_for_tests,
    )
    wake_proc_holder: list[Optional[subprocess.Popen]] = [None]
    emergency_proc_holder: list[Optional[subprocess.Popen]] = [None]
    last_phone_frame_ts: list[float] = [0.0]
    phone_fps_counter: list[int] = [0]

    root = tk.Tk()
    root.title("CONNECTO FINAL — Windows PC Management Console")
    root.geometry("1200x820")
    root.minsize(980, 680)
    root.configure(bg="#0F172A")

    if args.minimized or startup_cfg.get("start_minimized", False):
        root.iconify()

    style = ttk.Style()
    try:
        style.theme_use("clam")
    except Exception:
        pass
    style.configure("TFrame", background="#0F172A")
    style.configure("Card.TFrame", background="#1E293B", relief="flat")
    style.configure("TLabel", background="#0F172A", foreground="#E2E8F0", font=("Segoe UI", 10))
    style.configure("Card.TLabel", background="#1E293B", foreground="#E2E8F0", font=("Segoe UI", 10))
    style.configure("Title.TLabel", background="#0F172A", foreground="#38BDF8", font=("Segoe UI", 17, "bold"))
    style.configure("CardTitle.TLabel", background="#1E293B", foreground="#93C5FD", font=("Segoe UI", 11, "bold"))
    style.configure("TNotebook", background="#0F172A", borderwidth=0)
    style.configure("TNotebook.Tab", background="#1E293B", foreground="#CBD5E1", padding=(12, 6), font=("Segoe UI", 9, "bold"))
    style.map("TNotebook.Tab", background=[("selected", "#0284C7")], foreground=[("selected", "#FFFFFF")])

    # Top header
    header = ttk.Frame(root, padding=(16, 10))
    header.pack(fill="x")
    ttk.Label(header, text="CONNECTO FINAL — PC Management Console", style="Title.TLabel").pack(side="left")

    status_var = tk.StringVar(value="IDLE")
    status_lbl = tk.Label(
        header,
        textvariable=status_var,
        bg="#334155",
        fg="#FFFFFF",
        font=("Segoe UI", 10, "bold"),
        padx=12,
        pady=5,
    )
    status_lbl.pack(side="right")

    start_stop_btn = tk.Button(
        header,
        text="Start Server",
        bg="#16A34A",
        fg="#FFFFFF",
        font=("Segoe UI", 10, "bold"),
        relief="flat",
        padx=12,
        pady=4,
    )
    start_stop_btn.pack(side="right", padx=(0, 10))

    # Remote Desktop / Control Warning Banner (Hidden when inactive)
    remote_banner = tk.Label(
        root,
        text="",
        bg="#B91C1C",
        fg="#FFFFFF",
        font=("Segoe UI", 11, "bold"),
        pady=6,
    )

    body = ttk.Frame(root, padding=(14, 6, 14, 12))
    body.pack(fill="both", expand=True)
    body.columnconfigure(0, weight=2)
    body.columnconfigure(1, weight=3)
    body.rowconfigure(0, weight=1)

    left_col = ttk.Frame(body)
    left_col.grid(row=0, column=0, sticky="nsew", padx=(0, 8))
    right_col = ttk.Frame(body)
    right_col.grid(row=0, column=1, sticky="nsew", padx=(8, 0))

    # --- Left Top: QR & Connection Status ---
    qr_card = ttk.Frame(left_col, style="Card.TFrame", padding=12)
    qr_card.pack(fill="x", pady=(0, 10))
    ttk.Label(qr_card, text="Pairing QR & Endpoints", style="CardTitle.TLabel").pack(anchor="w")

    qr_img_lbl = tk.Label(qr_card, bg="#FFFFFF", width=190, height=190)
    qr_img_lbl.pack(pady=6)
    qr_photo_ref: list[Any] = [None]

    pin_var = tk.StringVar(value="Pairing PIN: ------")
    info_var = tk.StringVar(value="Server not started yet.")
    tk.Label(qr_card, textvariable=pin_var, bg="#1E293B", fg="#FDE047", font=("Consolas", 13, "bold")).pack(anchor="w")
    tk.Label(qr_card, textvariable=info_var, bg="#1E293B", fg="#CBD5E1", justify="left", font=("Segoe UI", 9)).pack(anchor="w", pady=(4, 8))

    btn_row = ttk.Frame(qr_card, style="Card.TFrame")
    btn_row.pack(fill="x")

    def refresh_qr_ui() -> None:
        st = controller.state
        if not st:
            return
        qr_data = st.qr_payload_json()
        qr = qrcode.QRCode(border=1, box_size=6)
        qr.add_data(qr_data)
        qr.make(fit=True)
        pil_img = qr.make_image(fill_color="black", back_color="white").convert("RGB").resize((190, 190))
        tk_img = ImageTk.PhotoImage(pil_img)
        qr_photo_ref[0] = tk_img
        qr_img_lbl.configure(image=tk_img)
        pin_var.set(f"Pairing PIN: {st.pairing_pin}   (PC: {st.server_name})")

    def on_refresh_pin() -> None:
        if controller.state:
            controller.state.refresh_pairing_pin()
            refresh_qr_ui()

    def on_set_passphrase() -> None:
        st = controller.state
        if not st:
            messagebox.showinfo("Server Stopped", "Start the CONNECTO server first to update passphrase.", parent=root)
            return
        pw = simpledialog.askstring("CONNECTO PC Security", "Enter new CONNECTO PC security passphrase (min 6 chars):", show="*", parent=root)
        if not pw:
            return
        if len(pw) < 6:
            messagebox.showwarning("Invalid Passphrase", "Passphrase must be at least 6 characters.", parent=root)
            return
        res = st.set_passphrase(pw)
        st.logger.info(f"CONNECTO security passphrase updated ({res.get('kdf')}, {res.get('kdf_ms')} ms).")
        messagebox.showinfo("Saved", f"Passphrase updated ({res.get('kdf')}, {res.get('kdf_ms')} ms).", parent=root)

    def on_toggle_power_win_auth() -> None:
        st = controller.state
        if not st:
            return
        cur = bool(st.settings.get("require_local_windows_auth_for_power", False))
        st.settings["require_local_windows_auth_for_power"] = not cur
        connecto.SETTINGS_PATH.write_text(json.dumps(st.settings, indent=2), encoding="utf-8")
        state_txt = "ENABLED" if not cur else "DISABLED"
        st.logger.info(f"Windows CredUI check for shutdown/restart: {state_txt}")
        messagebox.showinfo("Power Auth Setting", f"Local Windows password check before shutdown/restart is now {state_txt}.", parent=root)

    tk.Button(btn_row, text="Refresh QR", command=on_refresh_pin, bg="#0284C7", fg="#FFFFFF", relief="flat", padx=9, pady=4).pack(side="left", padx=(0, 5))
    tk.Button(btn_row, text="Set Password", command=on_set_passphrase, bg="#475569", fg="#FFFFFF", relief="flat", padx=9, pady=4).pack(side="left", padx=(0, 5))
    tk.Button(btn_row, text="Power CredUI", command=on_toggle_power_win_auth, bg="#475569", fg="#FFFFFF", relief="flat", padx=9, pady=4).pack(side="left")

    # --- Left Bottom: Authorized Drives (non-blocking async population) ---
    drives_card = ttk.Frame(left_col, style="Card.TFrame", padding=12)
    drives_card.pack(fill="both", expand=True)
    ttk.Label(drives_card, text="Authorized Windows Drives (Browse & File Ops)", style="CardTitle.TLabel").pack(anchor="w", pady=(0, 6))
    drives_list_frame = ttk.Frame(drives_card, style="Card.TFrame")
    drives_list_frame.pack(fill="both", expand=True)
    drive_vars: dict[str, tk.BooleanVar] = {}

    def render_drives_list(drives: list[dict[str, Any]]) -> None:
        for child in drives_list_frame.winfo_children():
            child.destroy()
        drive_vars.clear()
        if not drives:
            tk.Label(drives_list_frame, text="No drives detected.", bg="#1E293B", fg="#94A3B8", font=("Segoe UI", 9)).pack(anchor="w")
            return
        for d in drives:
            drive_root = str(d.get("root") or d.get("drive_id") or d.get("mount") or "")
            drive_label = str(d.get("label") or d.get("name") or "Drive")
            if not drive_root:
                continue
            free_gb = int(d.get("free_bytes", 0) or 0) // (1024 ** 3)
            total_gb = int(d.get("total_bytes", 0) or 0) // (1024 ** 3)
            var = tk.BooleanVar(value=bool(d.get("authorized", False)))
            drive_vars[drive_root] = var
            txt = f"{drive_root}  ({drive_label}) — {free_gb} GB free / {total_gb} GB"
            cb = tk.Checkbutton(
                drives_list_frame,
                text=txt,
                variable=var,
                bg="#1E293B",
                fg="#E2E8F0",
                selectcolor="#0F172A",
                activebackground="#1E293B",
                activeforeground="#FFFFFF",
                anchor="w",
            )
            cb.pack(fill="x", pady=2)

    def populate_drives_async(force: bool = False) -> None:
        def _bg() -> None:
            auth_drives = list((controller.state.settings.get("authorized_drives") or []) if controller.state else (settings_snapshot.get("authorized_drives") or []))
            drives = detect_available_drives(auth_drives, force_refresh=force)
            controller.event_queue.put({"kind": "drives_loaded", "data": {"drives": drives}})

        threading.Thread(target=_bg, daemon=True, name="gui-drive-scan").start()

    def save_authorized_drives() -> None:
        selected = [root_path for root_path, v in drive_vars.items() if v.get()]

        def _bg() -> None:
            st = controller.state
            if st:
                st.settings["authorized_drives"] = selected
                connecto.SETTINGS_PATH.write_text(json.dumps(st.settings, indent=2), encoding="utf-8")
                st.get_drives_cached(force=True)
                st.logger.info(f"Authorized Windows drives updated: {selected or ['Workspace Only']}")
            else:
                s = connecto.load_settings()
                s["authorized_drives"] = selected
                connecto.SETTINGS_PATH.write_text(json.dumps(s, indent=2), encoding="utf-8")
            controller.event_queue.put({"kind": "drives_saved", "data": {"count": len(selected)}})

        threading.Thread(target=_bg, daemon=True, name="gui-drive-save").start()

    drive_btn_bar = ttk.Frame(drives_card, style="Card.TFrame")
    drive_btn_bar.pack(fill="x", pady=(6, 0))
    tk.Button(drive_btn_bar, text="Rescan Drives", command=lambda: populate_drives_async(True), bg="#475569", fg="#FFFFFF", relief="flat", padx=8, pady=4).pack(side="left")
    tk.Button(drive_btn_bar, text="Apply Drive Access", command=save_authorized_drives, bg="#16A34A", fg="#FFFFFF", relief="flat", padx=10, pady=4).pack(side="right")

    # --- Right Top: Pending Pairing & VIP Approvals ---
    approvals_card = ttk.Frame(right_col, style="Card.TFrame", padding=12)
    approvals_card.pack(fill="x", pady=(0, 10))
    ttk.Label(approvals_card, text="Pending Pairing & VIP Permission Requests", style="CardTitle.TLabel").pack(anchor="w", pady=(0, 6))
    approvals_box = ttk.Frame(approvals_card, style="Card.TFrame")
    approvals_box.pack(fill="x")

    def refresh_approvals_ui() -> None:
        for child in approvals_box.winfo_children():
            child.destroy()
        st = controller.state
        if not st or not st.pending_approvals:
            tk.Label(approvals_box, text="No pending requests.", bg="#1E293B", fg="#94A3B8", font=("Segoe UI", 9)).pack(anchor="w")
            return
        for aid, item in list(st.pending_approvals.items()):
            row = tk.Frame(approvals_box, bg="#0F172A", padx=8, pady=6)
            row.pack(fill="x", pady=3)
            kind = item.get("kind", "general").upper()
            tk.Label(row, text=f"[{kind}] {item['prompt']}", bg="#0F172A", fg="#F8FAFC", justify="left", anchor="w", font=("Segoe UI", 9)).pack(side="left", fill="x", expand=True)
            tk.Button(row, text="Approve", bg="#16A34A", fg="#FFFFFF", relief="flat", padx=10, command=lambda _aid=aid: st.resolve_approval(_aid, True)).pack(side="right", padx=4)
            tk.Button(row, text="Reject", bg="#DC2626", fg="#FFFFFF", relief="flat", padx=10, command=lambda _aid=aid: st.resolve_approval(_aid, False)).pack(side="right")

    # --- Right Notebook Tabs ---
    notebook = ttk.Notebook(right_col)
    notebook.pack(fill="both", expand=True)

    tab_devices = ttk.Frame(notebook, style="Card.TFrame", padding=10)
    tab_startup = ttk.Frame(notebook, style="Card.TFrame", padding=10)
    tab_activity = ttk.Frame(notebook, style="Card.TFrame", padding=10)
    tab_phone_view = ttk.Frame(notebook, style="Card.TFrame", padding=10)
    tab_logs = ttk.Frame(notebook, style="Card.TFrame", padding=10)

    notebook.add(tab_devices, text="Devices & VIP Wake")
    notebook.add(tab_startup, text="Startup Manager")
    notebook.add(tab_activity, text="Activity & Chrome")
    notebook.add(tab_phone_view, text="Phone Screen Viewer")
    notebook.add(tab_logs, text="Logs & Diagnostics")

    # ==== TAB 1: Devices & VIP Wake ====
    wake_bar = tk.Frame(tab_devices, bg="#0F172A", padx=10, pady=8)
    wake_bar.pack(fill="x", pady=(0, 8))
    wake_status_var = tk.StringVar(value="Wake Agent: Checking...")
    tk.Label(wake_bar, textvariable=wake_status_var, bg="#0F172A", fg="#38BDF8", font=("Segoe UI", 9, "bold")).pack(side="left")

    def refresh_wake_status_async() -> None:
        wake_port = int((controller.state.settings.get("wake_port") if controller.state else settings_snapshot.get("wake_port", 8767)) or 8767)

        def _bg() -> None:
            alive = _is_wake_agent_running(wake_port)
            controller.event_queue.put({"kind": "wake_agent_status", "data": {"alive": alive, "port": wake_port}})

        threading.Thread(target=_bg, daemon=True).start()

    def start_wake_agent_proc() -> None:
        wake_port = int((controller.state.settings.get("wake_port") if controller.state else settings_snapshot.get("wake_port", 8767)) or 8767)
        if _is_wake_agent_running(wake_port):
            refresh_wake_status_async()
            return
        py_exe = resolve_python_executable(prefer_windowless=False)
        script = str(connecto.BASE_DIR / "connecto_wake_agent.py")
        flags = getattr(subprocess, "CREATE_NO_WINDOW", 0) if sys.platform == "win32" else 0
        try:
            wake_proc_holder[0] = subprocess.Popen(
                [py_exe, script],
                cwd=str(connecto.BASE_DIR),
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
                creationflags=flags,
            )
            root.after(1200, refresh_wake_status_async)
        except Exception as exc:
            messagebox.showerror("Wake Agent Error", str(exc), parent=root)

    def stop_wake_agent_proc() -> None:
        proc = wake_proc_holder[0]
        if proc and proc.poll() is None:
            proc.terminate()
            wake_proc_holder[0] = None
        root.after(400, refresh_wake_status_async)

    tk.Button(wake_bar, text="Refresh", command=refresh_wake_status_async, bg="#475569", fg="#FFFFFF", relief="flat", padx=8).pack(side="right", padx=3)
    tk.Button(wake_bar, text="Stop Wake Agent", command=stop_wake_agent_proc, bg="#DC2626", fg="#FFFFFF", relief="flat", padx=8).pack(side="right", padx=3)
    tk.Button(wake_bar, text="Start Wake Agent", command=start_wake_agent_proc, bg="#0284C7", fg="#FFFFFF", relief="flat", padx=8).pack(side="right", padx=3)

    emg_bar = tk.Frame(tab_devices, bg="#0F172A", padx=10, pady=8)
    emg_bar.pack(fill="x", pady=(0, 8))
    emg_status_var = tk.StringVar(value="Emergency Agent: Checking...")
    tk.Label(emg_bar, textvariable=emg_status_var, bg="#0F172A", fg="#FCA5A5", font=("Segoe UI", 9, "bold")).pack(side="left")

    def refresh_emergency_status_async() -> None:
        emg_port = int((controller.state.settings.get("emergency_port") if controller.state else settings_snapshot.get("emergency_port", 8769)) or 8769)

        def _bg() -> None:
            alive = _is_emergency_agent_running(emg_port)
            controller.event_queue.put({"kind": "emergency_agent_status", "data": {"alive": alive, "port": emg_port}})

        threading.Thread(target=_bg, daemon=True).start()

    def start_emergency_agent_proc() -> None:
        emg_port = int((controller.state.settings.get("emergency_port") if controller.state else settings_snapshot.get("emergency_port", 8769)) or 8769)
        if _is_emergency_agent_running(emg_port):
            refresh_emergency_status_async()
            return
        py_exe = resolve_python_executable(prefer_windowless=False)
        script = str(connecto.BASE_DIR / "connecto_emergency_agent.py")
        flags = getattr(subprocess, "CREATE_NO_WINDOW", 0) if sys.platform == "win32" else 0
        try:
            emergency_proc_holder[0] = subprocess.Popen(
                [py_exe, script],
                cwd=str(connecto.BASE_DIR),
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
                creationflags=flags,
            )
            root.after(1200, refresh_emergency_status_async)
        except Exception as exc:
            messagebox.showerror("Emergency Agent Error", str(exc), parent=root)

    def stop_emergency_agent_proc() -> None:
        emg_port = int((controller.state.settings.get("emergency_port") if controller.state else settings_snapshot.get("emergency_port", 8769)) or 8769)
        proc = emergency_proc_holder[0]
        if proc and proc.poll() is None:
            proc.terminate()
            emergency_proc_holder[0] = None
        else:
            for scheme in ("https", "http"):
                try:
                    httpx.post(f"{scheme}://127.0.0.1:{emg_port}/api/v1/local/shutdown", verify=False, timeout=1.0)
                    break
                except Exception:
                    continue
        root.after(400, refresh_emergency_status_async)

    tk.Button(emg_bar, text="Refresh", command=refresh_emergency_status_async, bg="#475569", fg="#FFFFFF", relief="flat", padx=8).pack(side="right", padx=3)
    tk.Button(emg_bar, text="Stop Emergency", command=stop_emergency_agent_proc, bg="#DC2626", fg="#FFFFFF", relief="flat", padx=8).pack(side="right", padx=3)
    tk.Button(emg_bar, text="Start Emergency", command=start_emergency_agent_proc, bg="#B91C1C", fg="#FFFFFF", relief="flat", padx=8).pack(side="right", padx=3)

    devices_box = ttk.Frame(tab_devices, style="Card.TFrame")
    devices_box.pack(fill="both", expand=True)

    wake_logs_var = tk.StringVar(value="Wake & Emergency logs: none yet.")
    tk.Label(tab_devices, textvariable=wake_logs_var, bg="#1E293B", fg="#94A3B8", justify="left", anchor="w", font=("Consolas", 8)).pack(fill="x", pady=(6, 0))

    def refresh_devices_ui() -> None:
        for child in devices_box.winfo_children():
            child.destroy()
        st = controller.state
        active_lines: list[str] = []
        if not st:
            tk.Label(devices_box, text="Start server to inspect live device sessions.", bg="#1E293B", fg="#94A3B8", font=("Segoe UI", 9)).pack(anchor="w")
            return
        active_devs = [(did, rec) for did, rec in list(st.paired_devices.items()) if not rec.get("revoked", False)]
        if not active_devs:
            tk.Label(devices_box, text="No paired Android devices yet. Scan the QR code from CONNECTO Android.", bg="#1E293B", fg="#94A3B8", font=("Segoe UI", 9)).pack(anchor="w")

        for did, rec in active_devs:
            online = st.is_device_online(did)
            last_seen_ms = rec.get("last_seen", 0)
            last_str = datetime.datetime.fromtimestamp(last_seen_ms / 1000).strftime("%H:%M:%S") if last_seen_ms else "--"
            ip_str = rec.get("last_ip", "--")
            ctype = rec.get("connection_type", "Local")
            fp_disp = format_fingerprint_short(rec.get("key_fingerprint", ""))
            wake_ok = bool(rec.get("vip_wake_allowed", False))
            emg_ok = bool(rec.get("emergency_control_allowed", False))
            perms = st.get_device_permissions(did)
            granted = [k for k, v in perms.items() if v]
            if online:
                active_lines.append(f"{rec.get('device_name', did)} ({ip_str}, {ctype}, last {last_str})")

            row = tk.Frame(devices_box, bg="#0F172A", padx=8, pady=6)
            row.pack(fill="x", pady=3)
            dot = "ONLINE" if online else "OFFLINE"
            summary = (
                f"{rec.get('device_name', did)} [{dot} | {ctype}]  IP: {ip_str}  Last: {last_str}\n"
                f"Key FP: {fp_disp}  |  VIP Wake: {'ALLOWED' if wake_ok else 'Blocked'}  |  Emergency: {'ALLOWED' if emg_ok else 'Blocked'}\n"
                f"Scopes: {', '.join(granted) or 'None'}"
            )
            tk.Label(row, text=summary, bg="#0F172A", fg="#4ADE80" if online else "#CBD5E1", justify="left", anchor="w", font=("Segoe UI", 9)).pack(side="left", fill="x", expand=True)

            def _revoke_dev(_did=did) -> None:
                if controller.loop and not controller.loop.is_closed():
                    asyncio.run_coroutine_threadsafe(st.revoke_device(_did), controller.loop)

            def _revoke_vip(_did=did) -> None:
                st.revoke_vip_scopes(_did, [s for s in ALL_VIP_SCOPES if s != "pc_status"])

            def _toggle_wake(_did=did, _cur=wake_ok) -> None:
                st.set_vip_wake_allowed(_did, not _cur)
                refresh_devices_ui()

            def _toggle_emergency(_did=did, _cur=emg_ok) -> None:
                st.set_emergency_control_allowed(_did, not _cur)
                refresh_devices_ui()

            tk.Button(row, text="Revoke", bg="#DC2626", fg="#FFFFFF", relief="flat", padx=6, command=_revoke_dev).pack(side="right", padx=2)
            tk.Button(row, text="Revoke VIP", bg="#D97706", fg="#FFFFFF", relief="flat", padx=6, command=_revoke_vip).pack(side="right", padx=2)
            tk.Button(
                row,
                text="Dis. Emg" if emg_ok else "Allow Emg",
                bg="#B91C1C" if not emg_ok else "#475569",
                fg="#FFFFFF",
                relief="flat",
                padx=6,
                command=_toggle_emergency,
            ).pack(side="right", padx=2)
            tk.Button(
                row,
                text="Dis. Wake" if wake_ok else "Allow Wake",
                bg="#0F766E" if not wake_ok else "#475569",
                fg="#FFFFFF",
                relief="flat",
                padx=6,
                command=_toggle_wake,
            ).pack(side="right", padx=2)

        relay_txt = "Connected" if st.relay_connected else ("Enabled (Waiting)" if st.settings.get("relay_enabled") else "Local Only (Off)")
        info_var.set(
            f"Local Endpoint: https://{st.primary_ip}:{st.port} | Wake: :{st.settings.get('wake_port', 8767)} | Emergency: :{st.settings.get('emergency_port', 8769)}\n"
            f"Relay: {relay_txt} | Active Device: {active_lines[0] if active_lines else 'None'}"
        )

        # Wake & Emergency logs summary
        summary_lines: list[str] = []
        wake_logs_path = connecto.CONFIG_DIR / "wake_logs.json"
        if wake_logs_path.exists():
            try:
                wlogs = json.loads(wake_logs_path.read_text(encoding="utf-8"))[:2]
                for w in wlogs:
                    summary_lines.append(f"Wake: {w.get('time_str')} | {w.get('device_name') or w.get('device_id')} | {w.get('status')} ({w.get('reason')})")
            except Exception:
                pass
        emg_logs_path = connecto.CONFIG_DIR / "emergency_logs.json"
        if emg_logs_path.exists():
            try:
                elogs = json.loads(emg_logs_path.read_text(encoding="utf-8"))[:2]
                for e in elogs:
                    summary_lines.append(f"Emergency [{e.get('action')}]: {e.get('time_str')} | {e.get('device_name') or e.get('device_id')} | {e.get('status')}")
            except Exception:
                pass
        if summary_lines:
            wake_logs_var.set("\n".join(summary_lines))

    # ==== TAB 2: Startup Manager ====
    ttk.Label(tab_startup, text="Windows Login & Startup Preferences (config/startup.json)", style="CardTitle.TLabel").pack(anchor="w", pady=(0, 8))
    startup_vars: dict[str, tk.BooleanVar] = {}
    startup_labels = [
        ("start_connecto_on_login", "Start CONNECTO GUI automatically after Windows login"),
        ("start_wake_agent_on_login", "Start CONNECTO VIP Wake Agent automatically after Windows login"),
        ("start_emergency_agent_on_login", "Start CONNECTO Emergency Control Agent automatically after Windows login"),
        ("auto_start_server", "Start main CONNECTO server automatically when GUI opens"),
        ("start_minimized", "Start minimized to taskbar"),
        ("start_only_wake_agent", "Start ONLY Wake Agent on launch (keep main server stopped until woken)"),
        ("start_only_emergency_agent", "Start ONLY Emergency Agent on launch (keep main server stopped)"),
        ("stop_server_on_exit", "Stop main CONNECTO server automatically when GUI window closes (agents keep running)"),
        ("disable_autostart", "Disable all Windows login autostart tasks (Task Scheduler)"),
    ]
    for key, label in startup_labels:
        v = tk.BooleanVar(value=bool(startup_cfg.get(key, False)))
        startup_vars[key] = v
        tk.Checkbutton(
            tab_startup,
            text=label,
            variable=v,
            bg="#1E293B",
            fg="#E2E8F0",
            selectcolor="#0F172A",
            activebackground="#1E293B",
            activeforeground="#FFFFFF",
            anchor="w",
        ).pack(fill="x", pady=2)

    startup_status_var = tk.StringVar(value="")
    tk.Label(tab_startup, textvariable=startup_status_var, bg="#1E293B", fg="#93C5FD", justify="left", font=("Segoe UI", 9)).pack(anchor="w", pady=(8, 6))

    def on_apply_startup() -> None:
        payload = {k: var.get() for k, var in startup_vars.items()}

        def _bg() -> None:
            res = apply_windows_startup_tasks(payload)
            controller.event_queue.put({"kind": "startup_applied", "data": res})

        threading.Thread(target=_bg, daemon=True).start()

    def on_show_prelogin_info() -> None:
        info = get_prelogin_service_guidance()
        messagebox.showinfo(
            "Pre-Login Windows Service Info",
            f"Recommended: {info['recommended_mode']}\n\n"
            f"Why: {info['limitation_note']}\n\n"
            f"Optional Elevated Service (requires Admin):\n"
            f"Wake: {info['prelogin_wake_cmd']}\n"
            f"Emergency: {info['prelogin_emergency_cmd']}",
            parent=root,
        )

    startup_btn_row = ttk.Frame(tab_startup, style="Card.TFrame")
    startup_btn_row.pack(fill="x", pady=6)
    tk.Button(startup_btn_row, text="Pre-Login Service Info", command=on_show_prelogin_info, bg="#475569", fg="#FFFFFF", relief="flat", padx=10, pady=5).pack(side="left")
    tk.Button(startup_btn_row, text="Save & Apply Startup Settings", command=on_apply_startup, bg="#0284C7", fg="#FFFFFF", relief="flat", padx=12, pady=5).pack(side="right")

    # ==== TAB 3: Activity & Chrome Bridge ====
    ttk.Label(tab_activity, text="PC Activity Monitor & Opt-In Chrome Tab Bridge", style="CardTitle.TLabel").pack(anchor="w", pady=(0, 8))
    chrome_enabled_var = tk.BooleanVar(value=bool(settings_snapshot.get("chrome_tabs_enabled", False)))
    chrome_incog_var = tk.BooleanVar(value=bool(settings_snapshot.get("chrome_include_incognito", False)))

    def on_save_chrome_settings() -> None:
        st = controller.state
        target_settings = st.settings if st else settings_snapshot
        target_settings["chrome_tabs_enabled"] = bool(chrome_enabled_var.get())
        target_settings["chrome_include_incognito"] = bool(chrome_incog_var.get())
        if st and not chrome_enabled_var.get():
            st.chrome_tabs_store.clear()
        connecto.SETTINGS_PATH.write_text(json.dumps(target_settings, indent=2), encoding="utf-8")
        messagebox.showinfo("Chrome Bridge Updated", "Saved Chrome Tab sharing preferences.", parent=root)

    tk.Checkbutton(
        tab_activity,
        text="Enable Chrome Tab Information (opt-in; requires CONNECTO Chrome Extension)",
        variable=chrome_enabled_var,
        command=on_save_chrome_settings,
        bg="#1E293B",
        fg="#E2E8F0",
        selectcolor="#0F172A",
        anchor="w",
    ).pack(fill="x", pady=4)
    tk.Checkbutton(
        tab_activity,
        text="Include Incognito tabs (unchecked by default for privacy)",
        variable=chrome_incog_var,
        command=on_save_chrome_settings,
        bg="#1E293B",
        fg="#E2E8F0",
        selectcolor="#0F172A",
        anchor="w",
    ).pack(fill="x", pady=4)

    bridge_port = int(settings_snapshot.get("chrome_bridge_port", 8768))
    bridge_token = str(settings_snapshot.get("chrome_bridge_token", ""))
    tk.Label(
        tab_activity,
        text=(
            f"Loopback Chrome Extension Endpoint: http://127.0.0.1:{bridge_port}/local/chrome_tabs\n"
            f"Extension Folder: {connecto.BASE_DIR / 'chrome_extension'}\n"
            f"Install via chrome://extensions -> Developer mode -> Load unpacked -> paste Bridge Token below."
        ),
        bg="#1E293B",
        fg="#CBD5E1",
        justify="left",
        font=("Segoe UI", 9),
    ).pack(anchor="w", pady=(8, 8))

    def copy_bridge_token() -> None:
        tok = str((controller.state.settings.get("chrome_bridge_token") if controller.state else settings_snapshot.get("chrome_bridge_token")) or "")
        root.clipboard_clear()
        root.clipboard_append(tok)
        messagebox.showinfo("Copied", "Chrome Bridge Token copied to clipboard.", parent=root)

    tk.Button(tab_activity, text="Copy Chrome Bridge Token", command=copy_bridge_token, bg="#0284C7", fg="#FFFFFF", relief="flat", padx=10, pady=5).pack(anchor="w")

    # ==== TAB 4: Phone Screen Viewer ====
    phone_header = ttk.Frame(tab_phone_view, style="Card.TFrame")
    phone_header.pack(fill="x", pady=(0, 6))
    phone_info_var = tk.StringVar(value="Idle — Start 'Share Phone Screen to PC' from Android Remote Desktop tab.")
    tk.Label(phone_header, textvariable=phone_info_var, bg="#1E293B", fg="#93C5FD", font=("Segoe UI", 9, "bold")).pack(side="left")

    phone_img_lbl = tk.Label(tab_phone_view, bg="#020617", fg="#64748B", text="No active Android screen stream.")
    phone_img_lbl.pack(fill="both", expand=True)
    phone_photo_ref: list[Any] = [None]

    def clear_phone_viewer() -> None:
        phone_photo_ref[0] = None
        phone_img_lbl.configure(image="", text="No active Android screen stream.")
        phone_info_var.set("Idle — Start 'Share Phone Screen to PC' from Android Remote Desktop tab.")

    tk.Button(phone_header, text="Clear Viewer", command=clear_phone_viewer, bg="#475569", fg="#FFFFFF", relief="flat", padx=8, pady=3).pack(side="right")

    def render_phone_frame(data: dict[str, Any]) -> None:
        b64 = data.get("image_b64", "")
        if not b64:
            return
        try:
            raw = base64.b64decode(b64)
            pil_img = Image.open(io.BytesIO(raw))
            max_w = max(320, phone_img_lbl.winfo_width() or 540)
            max_h = max(240, phone_img_lbl.winfo_height() or 380)
            pil_img.thumbnail((max_w, max_h), Image.Resampling.BILINEAR)
            tk_img = ImageTk.PhotoImage(pil_img)
            phone_photo_ref[0] = tk_img
            phone_img_lbl.configure(image=tk_img, text="")
            now = time.monotonic()
            phone_fps_counter[0] += 1
            if now - last_phone_frame_ts[0] >= 1.0:
                fps = phone_fps_counter[0]
                phone_fps_counter[0] = 0
                last_phone_frame_ts[0] = now
                phone_info_var.set(f"Streaming from {data.get('device_name', 'Android')} — {data.get('width', 0)}x{data.get('height', 0)} | ~{fps} FPS")
        except Exception:
            pass

    # ==== TAB 5: Logs & Diagnostics ====
    transfers_var = tk.StringVar(value="Transfers: No recent file transfers.")
    tk.Label(tab_logs, textvariable=transfers_var, bg="#1E293B", fg="#93C5FD", anchor="w", justify="left", font=("Segoe UI", 9)).pack(fill="x", pady=(0, 6))

    diag_bar = ttk.Frame(tab_logs, style="Card.TFrame")
    diag_bar.pack(fill="x", pady=(0, 6))

    log_text = ScrolledText(tab_logs, height=13, bg="#020617", fg="#E2E8F0", font=("Consolas", 9), relief="flat", state="disabled")
    log_text.pack(fill="both", expand=True)

    def append_log_line(line: str) -> None:
        safe_line = redact_secrets(line)
        log_text.configure(state="normal")
        log_text.insert("end", safe_line + "\n")
        log_text.see("end")
        log_text.configure(state="disabled")

    def on_copy_diagnostics() -> None:
        bundle = controller.state.collect_diagnostics_bundle() if controller.state else {"status": "server_stopped", "startup": query_windows_startup_status()}
        txt = json.dumps(bundle, indent=2)
        root.clipboard_clear()
        root.clipboard_append(txt)
        messagebox.showinfo("Copied", "Redacted diagnostics bundle copied to clipboard.", parent=root)

    def on_export_safe_logs() -> None:
        bundle = controller.state.collect_diagnostics_bundle() if controller.state else {"status": "server_stopped", "startup": query_windows_startup_status()}
        out = filedialog.asksaveasfilename(
            parent=root,
            title="Export Safe Redacted CONNECTO Diagnostics",
            defaultextension=".json",
            initialfile=f"connecto-diagnostics-{datetime.datetime.now().strftime('%Y%m%d-%H%M%S')}.json",
            filetypes=[("JSON Files", "*.json")],
        )
        if not out:
            return
        Path(out).write_text(json.dumps(bundle, indent=2), encoding="utf-8")
        messagebox.showinfo("Exported", f"Saved redacted diagnostics to {out}", parent=root)

    def on_clear_logs() -> None:
        log_text.configure(state="normal")
        log_text.delete("1.0", "end")
        log_text.configure(state="disabled")

    def on_health_check() -> None:
        st = controller.state
        port = st.port if st else int(settings_snapshot.get("port", 8765))
        wake_port = int((st.settings.get("wake_port") if st else settings_snapshot.get("wake_port", 8767)) or 8767)
        emg_port = int((st.settings.get("emergency_port") if st else settings_snapshot.get("emergency_port", 8769)) or 8769)

        def _bg() -> None:
            main_ok = False
            try:
                r = httpx.get(f"https://127.0.0.1:{port}/api/v1/health", verify=False, timeout=2.0)
                main_ok = r.status_code == 200
            except Exception:
                pass
            wake_ok = _is_wake_agent_running(wake_port)
            emg_ok = _is_emergency_agent_running(emg_port)
            controller.event_queue.put({
                "kind": "health_checked",
                "data": {"main_ok": main_ok, "port": port, "wake_ok": wake_ok, "wake_port": wake_port, "emg_ok": emg_ok, "emg_port": emg_port},
            })

        threading.Thread(target=_bg, daemon=True).start()

    def on_bench_auth() -> None:
        def _bg() -> None:
            res = benchmark_kdf_once()
            controller.event_queue.put({"kind": "auth_bench", "data": res})

        threading.Thread(target=_bg, daemon=True).start()

    tk.Button(diag_bar, text="Copy Diagnostics", command=on_copy_diagnostics, bg="#0284C7", fg="#FFFFFF", relief="flat", padx=8, pady=3).pack(side="left", padx=(0, 4))
    tk.Button(diag_bar, text="Export Safe Logs", command=on_export_safe_logs, bg="#0F766E", fg="#FFFFFF", relief="flat", padx=8, pady=3).pack(side="left", padx=(0, 4))
    tk.Button(diag_bar, text="Health Check", command=on_health_check, bg="#475569", fg="#FFFFFF", relief="flat", padx=8, pady=3).pack(side="left", padx=(0, 4))
    tk.Button(diag_bar, text="Auth Benchmark", command=on_bench_auth, bg="#475569", fg="#FFFFFF", relief="flat", padx=8, pady=3).pack(side="left", padx=(0, 4))
    tk.Button(diag_bar, text="Clear Logs", command=on_clear_logs, bg="#334155", fg="#FFFFFF", relief="flat", padx=8, pady=3).pack(side="right")

    def refresh_remote_banner() -> None:
        st = controller.state
        if not st or not st.desktop_streams:
            if remote_banner.winfo_manager():
                remote_banner.pack_forget()
            return
        any_ctrl = any(v.get("control_enabled", False) for v in st.desktop_streams.values())
        if any_ctrl:
            remote_banner.configure(text="WARNING: REMOTE DESKTOP VIEWING & MOUSE/KEYBOARD CONTROL IS ACTIVE", bg="#B91C1C")
        else:
            remote_banner.configure(text="REMOTE DESKTOP VIEWING IS ACTIVE (View-Only Mode)", bg="#D97706")
        if not remote_banner.winfo_manager():
            remote_banner.pack(fill="x", before=body)

    def refresh_transfers_ui() -> None:
        st = controller.state
        if not st or not st.recent_transfers:
            transfers_var.set("Transfers: No recent file transfers.")
            return
        lines = []
        for tr in list(st.recent_transfers)[:3]:
            mb = round(tr.get("total_bytes", 0) / (1024 * 1024), 2)
            lines.append(f"• {tr.get('filename')} ({tr.get('direction')}, {mb} MB) — {tr.get('status')}")
        transfers_var.set("\n".join(lines))

    def start_server_async() -> None:
        status_var.set("STARTING...")
        status_lbl.configure(bg="#D97706")

        def _bg() -> None:
            ok, msg = controller.start()
            if not ok:
                controller.event_queue.put({"kind": "start_failed", "data": {"msg": msg}})

        threading.Thread(target=_bg, daemon=True, name="gui-server-start").start()

    def stop_server_async() -> None:
        status_var.set("STOPPING...")
        threading.Thread(target=controller.stop, daemon=True, name="gui-server-stop").start()

    def on_start_stop() -> None:
        if controller.running:
            stop_server_async()
        else:
            start_server_async()

    start_stop_btn.configure(command=on_start_stop)

    def poll_events() -> None:
        while True:
            try:
                evt = controller.event_queue.get_nowait()
            except queue.Empty:
                break
            kind = evt.get("kind")
            data = evt.get("data") or {}
            if kind == "log":
                append_log_line(data.get("line", ""))
            elif kind in ("approval_added", "approval_removed"):
                refresh_approvals_ui()
            elif kind == "devices_changed":
                refresh_devices_ui()
            elif kind == "desktop_status_changed":
                refresh_remote_banner()
            elif kind == "transfer_update":
                refresh_transfers_ui()
            elif kind == "phone_screen_start":
                notebook.select(tab_phone_view)
                phone_info_var.set(f"Connected phone screen: {data.get('device_name', 'Android')}")
            elif kind == "phone_screen_frame":
                render_phone_frame(data)
            elif kind == "phone_screen_stop":
                clear_phone_viewer()
            elif kind == "drives_loaded":
                render_drives_list(data.get("drives") or [])
            elif kind == "drives_saved":
                messagebox.showinfo("Drives Updated", f"Authorized drives saved ({data.get('count', 0)} enabled).", parent=root)
            elif kind == "wake_agent_status":
                alive = bool(data.get("alive"))
                wport = data.get("port", 8767)
                wake_status_var.set(f"Wake Agent: {'ACTIVE (HTTPS :' + str(wport) + ')' if alive else 'Stopped (Port :' + str(wport) + ')'}")
            elif kind == "emergency_agent_status":
                alive = bool(data.get("alive"))
                eport = data.get("port", 8769)
                emg_status_var.set(f"Emergency Agent: {'ACTIVE (HTTPS :' + str(eport) + ')' if alive else 'Stopped (Port :' + str(eport) + ')'}")
            elif kind == "startup_applied":
                startup_status_var.set(str(data.get("message", "Saved.")))
                messagebox.showinfo("Startup Settings", str(data.get("message", "Saved.")), parent=root)
            elif kind == "health_checked":
                messagebox.showinfo(
                    "CONNECTO Health Check",
                    f"Main Server (:{data['port']}): {'HEALTHY' if data['main_ok'] else 'STOPPED'}\n"
                    f"Wake Agent (:{data['wake_port']}): {'HEALTHY' if data['wake_ok'] else 'STOPPED'}\n"
                    f"Emergency Agent (:{data['emg_port']}): {'HEALTHY' if data['emg_ok'] else 'STOPPED'}",
                    parent=root,
                )
            elif kind == "auth_bench":
                messagebox.showinfo(
                    "Authentication KDF Benchmark",
                    f"Active KDF: {data.get('kdf')}\n"
                    f"Argon2id installed: {data.get('argon2_available')}\n"
                    f"ECDSA P-256 available: {data.get('ecdsa_available')}\n"
                    f"Hash create: {data.get('create_ms')} ms | Verify: {data.get('verify_ms')} ms",
                    parent=root,
                )
            elif kind == "start_failed":
                status_var.set("ERROR")
                status_lbl.configure(bg="#DC2626")
                start_stop_btn.configure(text="Start Server", bg="#16A34A")
                messagebox.showerror("CONNECTO Start Error", data.get("msg", "Failed to start"), parent=root)
            elif kind == "server_started":
                status_var.set(f"LISTENING :{data.get('port', '')}")
                status_lbl.configure(bg="#16A34A")
                start_stop_btn.configure(text="Stop Server", bg="#EF4444")
                refresh_qr_ui()
                populate_drives_async(False)
                refresh_devices_ui()
                refresh_approvals_ui()
            elif kind == "server_stopped":
                status_var.set("STOPPED")
                status_lbl.configure(bg="#64748B")
                start_stop_btn.configure(text="Start Server", bg="#16A34A")
                refresh_remote_banner()
                refresh_devices_ui()
        root.after(120, poll_events)

    def on_close() -> None:
        cfg = load_startup_settings()
        if cfg.get("stop_server_on_exit", True):
            controller.stop()
        gui_lock.release()
        root.destroy()

    root.protocol("WM_DELETE_WINDOW", on_close)

    # Initial non-blocking startup sequence
    populate_drives_async(False)
    refresh_wake_status_async()
    refresh_emergency_status_async()

    wake_only_mode = bool(args.wake_only or args.no_autostart_server or startup_cfg.get("start_only_wake_agent") or not startup_cfg.get("auto_start_server", True))
    emg_only_mode = bool(getattr(args, "emergency_only", False) or startup_cfg.get("start_only_emergency_agent"))
    if wake_only_mode or emg_only_mode:
        if wake_only_mode:
            start_wake_agent_proc()
        if emg_only_mode or startup_cfg.get("start_emergency_agent_on_login"):
            start_emergency_agent_proc()
        status_var.set("AGENT-ONLY MODE")
        status_lbl.configure(bg="#0284C7")
        info_var.set("Main server paused (Independent Agent mode active). Click Start Server or send VIP Wake from Android.")
    else:
        start_server_async()
        if startup_cfg.get("start_wake_agent_on_login"):
            start_wake_agent_proc()
        if startup_cfg.get("start_emergency_agent_on_login"):
            start_emergency_agent_proc()

    root.after(120, poll_events)
    root.mainloop()
    return 0


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="CONNECTO FINAL Windows GUI Server")
    parser.add_argument("--no-gui", action="store_true", help="Run headless console server instead of Tkinter GUI")
    parser.add_argument("--minimized", action="store_true", help="Start GUI window minimized")
    parser.add_argument("--no-autostart-server", action="store_true", help="Open GUI without immediately starting main server")
    parser.add_argument("--wake-only", action="store_true", help="Start Wake Agent only on launch")
    parser.add_argument("--emergency-only", action="store_true", help="Start Emergency Control Agent only on launch")
    parser.add_argument("--host", default="0.0.0.0", help="Bind interface (for --no-gui)")
    parser.add_argument("--port", type=int, default=0, help="HTTPS/WSS port override")
    parser.add_argument("--workspace", default="", help="Workspace directory override")
    parser.add_argument("--no-qr", action="store_true", help="Skip ASCII QR in headless mode")
    parser.add_argument("--auto-approve-for-tests", action="store_true", help="Auto-approve for test harness only")
    return parser.parse_args()


if __name__ == "__main__":
    parsed = parse_args()
    if parsed.no_gui:
        asyncio.run(connecto.run_server(parsed))
    else:
        sys.exit(launch_gui(parsed))
