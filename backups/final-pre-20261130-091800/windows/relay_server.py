#!/usr/bin/env python3
"""
CONNECTO V3 Optional Secure Relay Server (relay_server.py)

Allows CONNECTO Android and Windows PC to communicate across different networks
without opening inbound Windows ports or router port forwarding.

Both the Windows PC (outbound WSS) and Android phone (outbound WSS) connect to
this relay. The relay forwards authenticated JSON envelopes, tunneled HTTP
requests, and adaptive desktop stream frames between paired endpoints identified
by `relay_id` + `relay_secret`.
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
from fastapi import FastAPI, Query, WebSocket, WebSocketDisconnect

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [RELAY %(levelname)s] %(message)s",
)
logger = logging.getLogger("connecto-relay")

app = FastAPI(title="CONNECTO Secure Relay V3", docs_url=None, redoc_url=None)

# In-memory registry of active PC tunnels and Android client sockets keyed by relay_id
pc_tunnels: dict[str, dict[str, Any]] = {}
client_sockets: dict[str, set[WebSocket]] = {}


def _expected_pc_secret() -> str:
    return os.environ.get("CONNECTO_RELAY_SECRET", "").strip()


@app.get("/health")
async def relay_health():
    return {
        "service": "connecto-relay",
        "protocol_version": "3.0",
        "active_pcs": len(pc_tunnels),
        "ts": int(time.time() * 1000),
    }


@app.get("/api/v2/relay/status")
@app.get("/api/v3/relay/status")
async def relay_pc_status(relay_id: str = Query(..., min_length=4, max_length=128)):
    entry = pc_tunnels.get(relay_id)
    if not entry:
        return {"relay_id": relay_id, "online": False, "pc_name": "", "connected_at": 0}
    return {
        "relay_id": relay_id,
        "online": True,
        "pc_name": entry.get("pc_name", ""),
        "connected_at": entry.get("connected_at", 0),
    }


@app.websocket("/relay/pc")
async def relay_pc_ws(
    websocket: WebSocket,
    relay_id: str = Query(..., min_length=4, max_length=128),
    pc_name: str = Query(default="Windows-PC"),
    relay_secret: str = Query(default=""),
):
    expected = _expected_pc_secret()
    if expected and not hmac.compare_digest(expected, relay_secret):
        await websocket.close(code=4401, reason="Invalid relay secret")
        return

    await websocket.accept()
    pc_tunnels[relay_id] = {
        "ws": websocket,
        "pc_name": pc_name,
        "relay_secret": relay_secret,
        "connected_at": int(time.time() * 1000),
        "last_seen": int(time.time() * 1000),
    }
    logger.info(f"PC connected to relay: relay_id={relay_id} pc_name={pc_name}")

    for cws in list(client_sockets.get(relay_id, set())):
        try:
            await cws.send_json({"relay_event": "pc_online", "pc_name": pc_name})
        except Exception:
            pass

    try:
        while True:
            raw = await websocket.receive_text()
            if relay_id in pc_tunnels:
                pc_tunnels[relay_id]["last_seen"] = int(time.time() * 1000)
            msg = json.loads(raw)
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
        if pc_tunnels.get(relay_id, {}).get("ws") is websocket:
            pc_tunnels.pop(relay_id, None)
        logger.info(f"PC disconnected from relay: relay_id={relay_id}")
        for cws in list(client_sockets.get(relay_id, set())):
            try:
                await cws.send_json({"relay_event": "pc_offline", "pc_name": pc_name})
            except Exception:
                pass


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
    if pc_entry is None:
        await websocket.send_json({"relay_event": "pc_offline", "pc_name": ""})
    else:
        await websocket.send_json({"relay_event": "pc_online", "pc_name": pc_entry.get("pc_name", "")})

    try:
        while True:
            raw = await websocket.receive_text()
            msg = json.loads(raw)
            msg["client_id"] = cid
            if client_ip:
                msg["client_ip"] = client_ip
            pc_entry = pc_tunnels.get(relay_id)
            if pc_entry is None:
                await websocket.send_json(
                    {
                        "relay_event": "pc_offline",
                        "req_id": msg.get("req_id"),
                        "error": "Target Windows PC is offline or sleeping.",
                    }
                )
                continue
            await pc_entry["ws"].send_text(json.dumps(msg))
    except WebSocketDisconnect:
        pass
    finally:
        client_sockets.get(relay_id, set()).discard(websocket)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="CONNECTO V3 Optional Cloud Relay Server")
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
