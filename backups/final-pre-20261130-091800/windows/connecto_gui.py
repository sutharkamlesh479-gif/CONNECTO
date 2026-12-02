#!/usr/bin/env python3
"""
CONNECTO V3 — Windows Desktop GUI Server & Control Console

Hosts the ConnectoServerState, FastAPI/uvicorn TLS server, WebSocket,
Remote Desktop streamer, UDP/mDNS discovery, and optional Outbound Relay tunnel
inside a clean Tkinter + Pillow GUI without blocking UI responsiveness.
"""

from __future__ import annotations

import argparse
import asyncio
import datetime
import json
import os
import queue
import socket
import ssl
import sys
import threading
import time
from pathlib import Path
from typing import Any, Optional

import qrcode
import uvicorn

import connecto
from connecto_fs import detect_available_drives


class ConnectoBackendController:
    """Runs CONNECTO async server tasks on a dedicated background thread."""

    def __init__(self, port_override: int = 0, workspace_override: str = "", auto_approve: bool = False) -> None:
        self.port_override = port_override
        self.workspace_override = workspace_override
        self.auto_approve = auto_approve
        self.event_queue: queue.Queue[dict[str, Any]] = queue.Queue(maxsize=500)
        self.state: Optional[connecto.ConnectoServerState] = None
        self.server: Optional[uvicorn.Server] = None
        self.loop: Optional[asyncio.AbstractEventLoop] = None
        self.thread: Optional[threading.Thread] = None
        self.running = False
        self.last_error: Optional[str] = None

    def start(self) -> tuple[bool, str]:
        if self.running:
            return True, "Server already running."
        settings = connecto.load_settings()
        if self.port_override:
            settings["port"] = self.port_override
        port = int(settings.get("port", 8765))
        if not connecto.check_port_available("0.0.0.0", port):
            return False, f"Port {port} is already in use by another application."

        logger = connecto.setup_logging()
        workspace = Path(self.workspace_override).resolve() if self.workspace_override else connecto.WORKSPACE_DIR
        connecto.PID_PATH.write_text(str(os.getpid()), encoding="utf-8")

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
                try:
                    if connecto.PID_PATH.exists():
                        connecto.PID_PATH.unlink()
                except Exception:
                    pass
                state.emit_gui_event("server_stopped", {"error": self.last_error or ""})
                loop.close()

        self.thread = threading.Thread(target=_worker, name="connecto-server", daemon=True)
        self.thread.start()
        ready_evt.wait(timeout=4.0)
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
        self.running = False


def launch_gui(args: argparse.Namespace) -> int:
    try:
        import tkinter as tk
        from tkinter import messagebox, simpledialog, ttk
        from tkinter.scrolledtext import ScrolledText
        from PIL import ImageTk
    except Exception as exc:
        print(f"[WARN] Tkinter GUI libraries unavailable ({exc}). Falling back to console server.")
        asyncio.run(connecto.run_server(args))
        return 0

    if sys.platform != "win32" and not os.environ.get("DISPLAY") and not os.environ.get("WAYLAND_DISPLAY"):
        print("[WARN] No graphical display detected. Running CONNECTO console server (--no-gui).")
        asyncio.run(connecto.run_server(args))
        return 0

    controller = ConnectoBackendController(
        port_override=args.port,
        workspace_override=args.workspace,
        auto_approve=args.auto_approve_for_tests,
    )

    root = tk.Tk()
    root.title("CONNECTO V3 — Windows PC Server")
    root.geometry("1120x780")
    root.minsize(920, 660)
    root.configure(bg="#0F172A")

    style = ttk.Style()
    try:
        style.theme_use("clam")
    except Exception:
        pass
    style.configure("TFrame", background="#0F172A")
    style.configure("Card.TFrame", background="#1E293B", relief="flat")
    style.configure("TLabel", background="#0F172A", foreground="#E2E8F0", font=("Segoe UI", 10))
    style.configure("Card.TLabel", background="#1E293B", foreground="#E2E8F0", font=("Segoe UI", 10))
    style.configure("Title.TLabel", background="#0F172A", foreground="#38BDF8", font=("Segoe UI", 18, "bold"))
    style.configure("CardTitle.TLabel", background="#1E293B", foreground="#93C5FD", font=("Segoe UI", 11, "bold"))

    # Top header
    header = ttk.Frame(root, padding=(16, 12))
    header.pack(fill="x")
    ttk.Label(header, text="CONNECTO V3 — Personal PC Connector", style="Title.TLabel").pack(side="left")

    status_var = tk.StringVar(value="STARTING...")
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
        text="Stop Server",
        bg="#EF4444",
        fg="#FFFFFF",
        font=("Segoe UI", 10, "bold"),
        relief="flat",
        padx=12,
        pady=4,
    )
    start_stop_btn.pack(side="right", padx=(0, 10))

    # Visible Remote Desktop / Control Warning Banner (Hidden when inactive)
    remote_banner = tk.Label(
        root,
        text="",
        bg="#B91C1C",
        fg="#FFFFFF",
        font=("Segoe UI", 11, "bold"),
        pady=6,
    )

    # Main 2-column grid
    body = ttk.Frame(root, padding=(14, 6, 14, 12))
    body.pack(fill="both", expand=True)
    body.columnconfigure(0, weight=2)
    body.columnconfigure(1, weight=3)
    body.rowconfigure(0, weight=1)

    left_col = ttk.Frame(body)
    left_col.grid(row=0, column=0, sticky="nsew", padx=(0, 8))
    right_col = ttk.Frame(body)
    right_col.grid(row=0, column=1, sticky="nsew", padx=(8, 0))

    # --- Left: QR & Connection Status ---
    qr_card = ttk.Frame(left_col, style="Card.TFrame", padding=12)
    qr_card.pack(fill="x", pady=(0, 10))
    ttk.Label(qr_card, text="Pairing QR & Local/Remote Info", style="CardTitle.TLabel").pack(anchor="w")

    qr_img_lbl = tk.Label(qr_card, bg="#FFFFFF", width=210, height=210)
    qr_img_lbl.pack(pady=8)
    qr_photo_ref: list[Any] = [None]

    pin_var = tk.StringVar(value="Pairing PIN: ------")
    info_var = tk.StringVar(value="PC IP: -- | Relay: Off\nConnected Device: None")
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
        pil_img = qr.make_image(fill_color="black", back_color="white").convert("RGB").resize((200, 200))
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
            return
        pw = simpledialog.askstring("CONNECTO PC Security", "Enter new CONNECTO PC security passphrase (min 6 chars):", show="*", parent=root)
        if not pw:
            return
        if len(pw) < 6:
            messagebox.showwarning("Invalid Passphrase", "Passphrase must be at least 6 characters.", parent=root)
            return
        st.set_passphrase(pw)
        st.logger.info("CONNECTO security passphrase updated from Windows GUI.")
        messagebox.showinfo("Saved", "Passphrase updated securely (PBKDF2-HMAC-SHA256).", parent=root)

    def on_toggle_power_win_auth() -> None:
        st = controller.state
        if not st:
            return
        cur = bool(st.settings.get("require_local_windows_auth_for_power", False))
        st.settings["require_local_windows_auth_for_power"] = not cur
        connecto.SETTINGS_PATH.write_text(json.dumps(st.settings, indent=2), encoding="utf-8")
        state_txt = "ENABLED" if not cur else "DISABLED"
        st.logger.info(f"Windows CredUI password check for remote shutdown/restart: {state_txt}")
        messagebox.showinfo("Power Auth Setting", f"Local Windows password check before shutdown/restart is now {state_txt}.", parent=root)

    tk.Button(btn_row, text="Refresh QR", command=on_refresh_pin, bg="#0284C7", fg="#FFFFFF", relief="flat", padx=10, pady=4).pack(side="left", padx=(0, 6))
    tk.Button(btn_row, text="Set PC Password", command=on_set_passphrase, bg="#475569", fg="#FFFFFF", relief="flat", padx=10, pady=4).pack(side="left", padx=(0, 6))
    tk.Button(btn_row, text="Power CredUI", command=on_toggle_power_win_auth, bg="#475569", fg="#FFFFFF", relief="flat", padx=10, pady=4).pack(side="left")

    # --- Left Bottom: Authorized Drives ---
    drives_card = ttk.Frame(left_col, style="Card.TFrame", padding=12)
    drives_card.pack(fill="both", expand=True)
    ttk.Label(drives_card, text="Authorized Windows Drives (Browse & File Ops)", style="CardTitle.TLabel").pack(anchor="w", pady=(0, 6))
    drives_list_frame = ttk.Frame(drives_card, style="Card.TFrame")
    drives_list_frame.pack(fill="both", expand=True)
    drive_vars: dict[str, tk.BooleanVar] = {}

    def populate_drives() -> None:
        for child in drives_list_frame.winfo_children():
            child.destroy()
        drive_vars.clear()
        auth_drives = list((controller.state.settings.get("authorized_drives") or []) if controller.state else [])
        drives = detect_available_drives(auth_drives)
        for d in drives:
            var = tk.BooleanVar(value=bool(d["authorized"]))
            drive_vars[d["root"]] = var
            txt = f"{d['root']}  ({d['label']}) — {d['free_bytes'] // (1024**3)} GB free / {d['total_bytes'] // (1024**3)} GB"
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

    def save_authorized_drives() -> None:
        st = controller.state
        if not st:
            return
        selected = [root_path for root_path, v in drive_vars.items() if v.get()]
        st.settings["authorized_drives"] = selected
        connecto.SETTINGS_PATH.write_text(json.dumps(st.settings, indent=2), encoding="utf-8")
        st.get_drives_cached(force=True)
        st.logger.info(f"Authorized Windows drives updated: {selected or ['Workspace Only']}")
        messagebox.showinfo("Drives Updated", f"Authorized drives saved ({len(selected)} enabled).", parent=root)

    tk.Button(drives_card, text="Apply Drive Access", command=save_authorized_drives, bg="#16A34A", fg="#FFFFFF", relief="flat", padx=10, pady=4).pack(anchor="e", pady=(6, 0))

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

    # --- Right Middle: Connected & Trusted Devices ---
    devices_card = ttk.Frame(right_col, style="Card.TFrame", padding=12)
    devices_card.pack(fill="x", pady=(0, 10))
    ttk.Label(devices_card, text="Trusted Devices & Granted VIP Permissions", style="CardTitle.TLabel").pack(anchor="w", pady=(0, 6))
    devices_box = ttk.Frame(devices_card, style="Card.TFrame")
    devices_box.pack(fill="x")

    def refresh_devices_ui() -> None:
        for child in devices_box.winfo_children():
            child.destroy()
        st = controller.state
        if not st:
            return
        active_lines: list[str] = []
        if not st.paired_devices:
            tk.Label(devices_box, text="No paired Android devices yet. Scan the QR code from CONNECTO Android.", bg="#1E293B", fg="#94A3B8", font=("Segoe UI", 9)).pack(anchor="w")
        for did, rec in list(st.paired_devices.items()):
            online = st.is_device_online(did)
            last_seen_ms = rec.get("last_seen", 0)
            last_str = datetime.datetime.fromtimestamp(last_seen_ms / 1000).strftime("%H:%M:%S") if last_seen_ms else "--"
            ip_str = rec.get("last_ip", "--")
            ctype = rec.get("connection_type", "Local")
            perms = st.get_device_permissions(did)
            granted = [k for k, v in perms.items() if v]
            if online:
                active_lines.append(f"{rec.get('device_name', did)} ({ip_str}, {ctype}, last {last_str})")

            row = tk.Frame(devices_box, bg="#0F172A", padx=8, pady=6)
            row.pack(fill="x", pady=3)
            dot = "ONLINE" if online else "OFFLINE"
            summary = f"{rec.get('device_name', did)} [{dot} | {ctype}]  IP: {ip_str}  Last: {last_str}\nScopes: {', '.join(granted) or 'None'}"
            tk.Label(row, text=summary, bg="#0F172A", fg="#4ADE80" if online else "#CBD5E1", justify="left", anchor="w", font=("Segoe UI", 9)).pack(side="left", fill="x", expand=True)

            def _revoke_dev(_did=did) -> None:
                if controller.loop and not controller.loop.is_closed():
                    asyncio.run_coroutine_threadsafe(st.revoke_device(_did), controller.loop)

            def _revoke_vip(_did=did) -> None:
                st.revoke_vip_scopes(_did, ["file_modify", "file_delete", "desktop_view", "remote_input", "app_manage", "power_control"])

            tk.Button(row, text="Revoke Device", bg="#DC2626", fg="#FFFFFF", relief="flat", padx=8, command=_revoke_dev).pack(side="right", padx=3)
            tk.Button(row, text="Revoke VIP", bg="#D97706", fg="#FFFFFF", relief="flat", padx=8, command=_revoke_vip).pack(side="right", padx=3)

        relay_txt = "Connected" if st.relay_connected else ("Enabled (Waiting)" if st.settings.get("relay_enabled") else "Local Only (Off)")
        info_var.set(
            f"Local Endpoint: https://{st.primary_ip}:{st.port} | Relay: {relay_txt}\n"
            f"Connected Device: {active_lines[0] if active_lines else 'None'}"
        )

    # --- Right Bottom: Transfer Activity & Live Logs ---
    logs_card = ttk.Frame(right_col, style="Card.TFrame", padding=12)
    logs_card.pack(fill="both", expand=True)
    ttk.Label(logs_card, text="Transfer Activity & Live Server Logs", style="CardTitle.TLabel").pack(anchor="w", pady=(0, 6))
    transfers_var = tk.StringVar(value="No recent file transfers.")
    tk.Label(logs_card, textvariable=transfers_var, bg="#1E293B", fg="#93C5FD", anchor="w", justify="left", font=("Segoe UI", 9)).pack(fill="x", pady=(0, 6))

    log_text = ScrolledText(logs_card, height=12, bg="#020617", fg="#E2E8F0", font=("Consolas", 9), relief="flat", state="disabled")
    log_text.pack(fill="both", expand=True)

    def append_log_line(line: str) -> None:
        log_text.configure(state="normal")
        log_text.insert("end", line + "\n")
        log_text.see("end")
        log_text.configure(state="disabled")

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

    def on_start_stop() -> None:
        if controller.running:
            controller.stop()
            status_var.set("STOPPED")
            status_lbl.configure(bg="#64748B")
            start_stop_btn.configure(text="Start Server", bg="#16A34A")
        else:
            ok, msg = controller.start()
            if not ok:
                messagebox.showerror("Start Failed", msg, parent=root)
                return
            status_var.set(f"LISTENING :{controller.state.port}" if controller.state else "LISTENING")
            status_lbl.configure(bg="#16A34A")
            start_stop_btn.configure(text="Stop Server", bg="#EF4444")
            refresh_qr_ui()
            populate_drives()
            refresh_devices_ui()

    start_stop_btn.configure(command=on_start_stop)

    def poll_events() -> None:
        while True:
            try:
                evt = controller.event_queue.get_nowait()
            except queue.Empty:
                break
            kind = evt.get("kind")
            if kind == "log":
                append_log_line(evt["data"].get("line", ""))
            elif kind in ("approval_added", "approval_removed"):
                refresh_approvals_ui()
            elif kind == "devices_changed":
                refresh_devices_ui()
            elif kind == "desktop_status_changed":
                refresh_remote_banner()
            elif kind == "transfer_update":
                refresh_transfers_ui()
            elif kind == "server_started":
                status_var.set(f"LISTENING :{evt['data'].get('port', '')}")
                status_lbl.configure(bg="#16A34A")
                refresh_qr_ui()
                populate_drives()
                refresh_devices_ui()
            elif kind == "server_stopped":
                status_var.set("STOPPED")
                status_lbl.configure(bg="#64748B")
                start_stop_btn.configure(text="Start Server", bg="#16A34A")
                refresh_remote_banner()
        root.after(250, poll_events)

    def on_close() -> None:
        controller.stop()
        root.destroy()

    root.protocol("WM_DELETE_WINDOW", on_close)

    ok, msg = controller.start()
    if ok and controller.state:
        status_var.set(f"LISTENING :{controller.state.port}")
        status_lbl.configure(bg="#16A34A")
        refresh_qr_ui()
        populate_drives()
        refresh_devices_ui()
        refresh_approvals_ui()
    else:
        status_var.set("ERROR")
        status_lbl.configure(bg="#DC2626")
        messagebox.showerror("CONNECTO Start Error", msg, parent=root)

    root.after(250, poll_events)
    root.mainloop()
    return 0


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="CONNECTO V3 Windows GUI Server")
    parser.add_argument("--no-gui", action="store_true", help="Run headless console server instead of Tkinter GUI")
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
