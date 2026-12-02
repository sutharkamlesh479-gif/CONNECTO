#!/usr/bin/env python3
"""
CONNECTO FINAL — Secure Relay & Signaling Server (relay_server.py)

Allows CONNECTO Android and Windows PC (Main Server + VIP Wake Agent) to communicate
across different networks over outbound WSS without opening inbound Windows ports.

Features:
- Header-based secret authentication (X-Relay-Secret header; avoids secret in URLs/logs)
- Dual role tunnels per relay_id: 'main' (connecto.py) and 'wake_agent' (connecto_wake_agent.py)
- Relays tunneled HTTP/WS frames, cryptographic VIP wake packets (even when main server is stopped),
  and WebRTC P2P ICE/SDP signaling (rtc_offer, rtc_answer, rtc_ice)
- Relay RTT ping/pong heartbeat telemetry
"""

from __future__ import annotations

import argparse
import hmac
import json
import logging
import os
import time
import uuid
from typing import Any

import uvicorn
from fastapi import FastAPI, Header, Query, WebSocket, WebSocketDisconnect

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [RELAY %(levelname)s] %(message)s",
)
logger = logging.getLogger("connecto-relay")

app = FastAPI(title="CONNECTO Secure Relay FINAL", docs_url=None, redoc_url=None)

# Active tunnels keyed by relay_id
pc_tunnels: dict[str, dict[str, Any]] = {}
wake_tunnels: dict[str, dict[str, Any]] = {}
emergency_tunnels: dict[str, dict[str, Any]] = {}
client_sockets: dict[str, set[WebSocket]] = {}


def _expected_pc_secret() -> str:
    return os.environ.get("CONNECTO_RELAY_SECRET", "").strip()


@app.get("/health")
async def relay_health():
    return {
        "service": "connecto-relay",
        "protocol_version": "4.0",
        "active_pcs": len(pc_tunnels),
        "active_wake_agents": len(wake_tunnels),
        "active_emergency_agents": len(emergency_tunnels),
        "ts": int(time.time() * 1000),
    }


@app.get("/api/v2/relay/status")
@app.get("/api/v3/relay/status")
async def relay_pc_status(relay_id: str = Query(..., min_length=4, max_length=128)):
    entry = pc_tunnels.get(relay_id)
    wake_entry = wake_tunnels.get(relay_id)
    emg_entry = emergency_tunnels.get(relay_id)
    pc_name = (
        entry.get("pc_name", "")
        if entry
        else (
            wake_entry.get("pc_name", "")
            if wake_entry
            else (emg_entry.get("pc_name", "") if emg_entry else "")
        )
    )
    return {
        "relay_id": relay_id,
        "online": entry is not None,
        "wake_agent_online": wake_entry is not None,
        "emergency_agent_online": emg_entry is not None,
        "pc_name": pc_name,
        "connected_at": entry.get("connected_at", 0) if entry else 0,
    }


@app.websocket("/relay/pc")
async def relay_pc_ws(
    websocket: WebSocket,
    relay_id: str = Query(..., min_length=4, max_length=128),
    pc_name: str = Query(default="Windows-PC"),
    role: str = Query(default="main"),
    x_relay_secret: str = Header(default=""),
):
    # Prefer header secret; never require secret in query URL
    provided_secret = x_relay_secret.strip()
    expected = _expected_pc_secret()
    if expected and not hmac.compare_digest(expected, provided_secret):
        await websocket.close(code=4401, reason="Invalid relay secret")
        return

    raw_role = role.strip().lower()
    if raw_role == "wake_agent":
        norm_role = "wake_agent"
        target_map = wake_tunnels
    elif raw_role == "emergency_agent":
        norm_role = "emergency_agent"
        target_map = emergency_tunnels
    else:
        norm_role = "main"
        target_map = pc_tunnels
    await websocket.accept()

    tunnel_rec = {
        "ws": websocket,
        "pc_name": pc_name,
        "role": norm_role,
        "connected_at": int(time.time() * 1000),
        "last_seen": int(time.time() * 1000),
    }
    target_map[relay_id] = tunnel_rec
    logger.info(f"Tunnel connected: relay_id={relay_id} role={norm_role} pc_name={pc_name}")

    async def _broadcast_agent_state(event_name: str) -> None:
        for cws in list(client_sockets.get(relay_id, set())):
            try:
                await cws.send_json(
                    {
                        "relay_event": event_name,
                        "pc_name": pc_name,
                        "wake_agent_online": relay_id in wake_tunnels,
                        "emergency_agent_online": relay_id in emergency_tunnels,
                        "main_online": relay_id in pc_tunnels,
                    }
                )
            except Exception:
                pass

    if norm_role == "main":
        await _broadcast_agent_state("pc_online")
    elif norm_role == "wake_agent":
        await _broadcast_agent_state("wake_agent_online")
    elif norm_role == "emergency_agent":
        await _broadcast_agent_state("emergency_agent_online")

    try:
        while True:
            raw = await websocket.receive_text()
            if relay_id in target_map:
                target_map[relay_id]["last_seen"] = int(time.time() * 1000)
            msg = json.loads(raw)
            if msg.get("type") == "relay_ping":
                await websocket.send_json({"type": "relay_pong", "ts": msg.get("ts", int(time.time() * 1000))})
                continue

            target_client_id = msg.get("client_id")
            for cws in list(client_sockets.get(relay_id, set())):
                if target_client_id and getattr(cws, "_connecto_cid", None) != target_client_id:
                    continue
                try:
                    await cws.send_text(raw)
                except Exception:
                    pass
    except WebSocketDisconnect:
        pass
    finally:
        if target_map.get(relay_id, {}).get("ws") is websocket:
            target_map.pop(relay_id, None)
        logger.info(f"Tunnel disconnected: relay_id={relay_id} role={norm_role}")
        if norm_role == "main":
            await _broadcast_agent_state("pc_offline")
        elif norm_role == "wake_agent":
            await _broadcast_agent_state("wake_agent_offline")
        elif norm_role == "emergency_agent":
            await _broadcast_agent_state("emergency_agent_offline")


@app.websocket("/relay/client")
async def relay_client_ws(
    websocket: WebSocket,
    relay_id: str = Query(..., min_length=4, max_length=128),
    device_id: str = Query(default=""),
):
    await websocket.accept()
    cid = device_id or str(uuid.uuid4())
    client_ip = websocket.client.host if websocket.client else ""
    setattr(websocket, "_connecto_cid", cid)
    client_sockets.setdefault(relay_id, set()).add(websocket)

    pc_entry = pc_tunnels.get(relay_id)
    wake_online = relay_id in wake_tunnels
    emergency_online = relay_id in emergency_tunnels
    if pc_entry is None:
        await websocket.send_json(
            {
                "relay_event": "pc_offline",
                "pc_name": "",
                "wake_agent_online": wake_online,
                "emergency_agent_online": emergency_online,
            }
        )
    else:
        await websocket.send_json(
            {
                "relay_event": "pc_online",
                "pc_name": pc_entry.get("pc_name", ""),
                "wake_agent_online": wake_online,
                "emergency_agent_online": emergency_online,
            }
        )

    try:
        while True:
            raw = await websocket.receive_text()
            msg = json.loads(raw)
            mtype = msg.get("type", "")
            msg["client_id"] = cid
            if client_ip:
                msg["client_ip"] = client_ip

            if mtype == "relay_ping":
                await websocket.send_json({"type": "relay_pong", "ts": msg.get("ts", int(time.time() * 1000))})
                continue

            # Route VIP wake requests to Wake Agent tunnel even when main PC tunnel is stopped
            if mtype == "wake_request":
                wake_entry = wake_tunnels.get(relay_id)
                if wake_entry is None:
                    # Fallback: if main server itself is already online, let client know
                    if relay_id in pc_tunnels:
                        await websocket.send_json(
                            {
                                "type": "wake_response",
                                "request_id": msg.get("request_id", ""),
                                "status_code": 200,
                                "payload": {
                                    "ok": True,
                                    "status": "already_running",
                                    "message": "CONNECTO main server is already online.",
                                },
                            }
                        )
                    else:
                        await websocket.send_json(
                            {
                                "type": "wake_response",
                                "request_id": msg.get("request_id", ""),
                                "status_code": 503,
                                "payload": {
                                    "ok": False,
                                    "status": "offline",
                                    "detail": "PC Wake Agent is not connected to relay (PC may be sleeping or off).",
                                },
                            }
                        )
                    continue
                await wake_entry["ws"].send_text(json.dumps(msg))
                continue

            # Route signed emergency actions & status queries strictly to the independent Emergency Control Agent tunnel
            if mtype == "emergency_request":
                emg_entry = emergency_tunnels.get(relay_id)
                if emg_entry is None:
                    await websocket.send_json(
                        {
                            "type": "emergency_response",
                            "request_id": msg.get("request_id", ""),
                            "status_code": 503,
                            "payload": {
                                "ok": False,
                                "status": "offline",
                                "detail": "Emergency Control Agent is not connected to relay (PC may be powered off, sleeping, or agent stopped).",
                            },
                        }
                    )
                    continue
                await emg_entry["ws"].send_text(json.dumps(msg))
                continue

            if mtype == "emergency_status_query":
                emg_entry = emergency_tunnels.get(relay_id)
                if emg_entry is None:
                    await websocket.send_json(
                        {
                            "type": "emergency_status_response",
                            "request_id": msg.get("request_id", ""),
                            "payload": {
                                "online": False,
                                "service": "connecto-emergency-agent",
                                "relay_connected": False,
                                "action_state": "offline",
                            },
                        }
                    )
                    continue
                await emg_entry["ws"].send_text(json.dumps(msg))
                continue

            pc_entry = pc_tunnels.get(relay_id)
            if pc_entry is None:
                await websocket.send_json(
                    {
                        "relay_event": "pc_offline",
                        "req_id": msg.get("req_id"),
                        "wake_agent_online": relay_id in wake_tunnels,
                        "emergency_agent_online": relay_id in emergency_tunnels,
                        "error": "Target Windows PC server is offline. If Wake Agent is online, you can send VIP Wake.",
                    }
                )
                continue
            await pc_entry["ws"].send_text(json.dumps(msg))
    except WebSocketDisconnect:
        pass
    finally:
        client_sockets.get(relay_id, set()).discard(websocket)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="CONNECTO FINAL Secure Relay & Signaling Server")
    parser.add_argument("--host", default="0.0.0.0")
    parser.add_argument("--port", type=int, default=int(os.environ.get("PORT", "9000")))
    args = parser.parse_args()
    uvicorn.run(
        app,
        host=args.host,
        port=args.port,
        log_level="info",
        ws_max_size=12 * 1024 * 1024,
    )
