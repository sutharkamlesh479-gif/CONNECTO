# CONNECTO FINAL (V4) — Multi-Role Remote Relay Setup Guide

By default, CONNECTO accepts direct connections only over private Hotspot/Wi-Fi LAN subnets. To connect from cellular data or another network—including waking a stopped main server or triggering Emergency Control—deploy `windows/relay_server.py`.

---

## 1. Multi-Role Relay Architecture (Zero Open Windows Ports)

```text
[Android Phone]  ──(Outbound WSS)──▶  [relay_server.py]  ◀──(Outbound WSS)──  [connecto.py           role=main]
                                               │         ◀──(Outbound WSS)──  [connecto_wake_agent   role=wake_agent]
                                               │         ◀──(Outbound WSS)──  [connecto_emergency    role=emergency_agent]
```

- **Three Independent PC Tunnels per `relay_id`**:
  1. `role=main`: Main file, telemetry, desktop, activity, and REST/WS tunnel.
  2. `role=wake_agent`: Handles signed `wake_request` packets to start `connecto.py` when offline.
  3. `role=emergency_agent`: Exclusively handles `emergency_status_query` and signed `emergency_request` actions even when `connecto.py` is down, with **zero fallback** to `main`.
- **Header Secret Auth**: Windows PC agents authenticate via the `X-Relay-Secret` WebSocket header (never query strings).

---

## 2. Hosting & Running `relay_server.py`

1. Install relay dependencies on a Linux VPS, PaaS (Render / Railway / Fly.io), or home server:
   ```bash
   pip install fastapi "uvicorn[standard]"
   ```
2. Set your shared secret environment variable:
   ```bash
   export CONNECTO_RELAY_SECRET="choose-a-long-random-secret"
   ```
3. Run behind a TLS reverse proxy (Nginx / Caddy / Cloud PaaS TLS termination -> **`wss://`**):
   ```bash
   python relay_server.py --host 0.0.0.0 --port 9000
   ```
4. Check status endpoints:
   - `GET /health` -> `{"service":"connecto-relay","protocol_version":"4.0","active_pcs":...,"active_wake_agents":...,"active_emergency_agents":...}`
   - `GET /api/v3/relay/status?relay_id=<id>` -> reports `online`, `wake_agent_online`, and `emergency_agent_online`.

---

## 3. Windows & Android Configuration

1. On Windows (while locally connected, or via `windows/config/settings.json`), configure a **PC Security Password** and Relay settings:
   ```json
   {
     "relay_enabled": true,
     "relay_url": "wss://relay.yourdomain.com",
     "relay_id": "unique-unguessable-pc-id",
     "relay_secret": "choose-a-long-random-secret"
   }
   ```
2. Start `connecto_wake_agent.py`, `connecto_emergency_agent.py`, and/or `connecto.py`. Each enabled component maintains its own outbound WSS connection.
3. On Android -> **Connect -> Remote (Relay)**:
   - Enter Relay URL, Relay ID, and PC Security Password -> **Connect Remotely via Relay**.
   - If the main server is stopped (`PC OFFLINE`), tap **WAKE CONNECTO** to trigger `wake_agent` remotely, or open **Emergency Control** to reach `emergency_agent`.
