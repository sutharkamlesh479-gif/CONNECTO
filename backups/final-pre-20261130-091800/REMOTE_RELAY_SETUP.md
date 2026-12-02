# CONNECTO V3 Optional Remote Access Relay Setup Guide

By default, CONNECTO operates strictly over your local Mobile Hotspot or Wi-Fi LAN (`connecto.py` rejects public WAN IPs).  
If you want to manage files, view your desktop, monitor PC health, close apps, or send power commands from **cellular data or a different Wi-Fi network**, CONNECTO V3 includes an optional **outbound-only Cloud Relay (`windows/relay_server.py`)**.

---

## 1. Architecture (Zero Open Windows Ports)

```text
[Android Phone]  ──(Outbound WSS TLS)──▶  [relay_server.py on VPS/PaaS]  ◀──(Outbound WSS TLS)──  [Windows connecto.py]
```

- Your Windows 11 laptop **never opens any inbound ports** and requires **no router port forwarding**.
- `connecto.py` initiates an **outbound** WebSocket connection to `/relay/pc` when `relay_enabled` is `true`.
- Your Android phone connects outbound to `/relay/client`, verifies `auth_token` or your **PC Security Password** (`PBKDF2-HMAC-SHA256` + HMAC-SHA256 challenge-response), and displays explicit connection status (`CONNECTED — REMOTE`, `PC OFFLINE`, or `RELAY UNAVAILABLE`).

---

## 2. Hosting Options & Typical Costs

| Hosting Option | HTTPS/WSS Included? | Typical Cost | Notes |
|---|---|---|---|
| **Render / Railway / Fly.io Web Service** | Yes (automatic `wss://`) | **$0 – $5 / month** | Free tiers may sleep on idle; $5/mo keeps relay responsive 24/7 |
| **DigitalOcean / Hetzner / AWS Lightsail VPS** | Via Nginx/Caddy (`wss://`) | **~$4 – $6 / month** | Predictable latency for Remote Desktop streaming |
| **Self-Hosted Home Linux Box behind Cloudflare Tunnel** | Yes (`wss://`) | **$0 / month** | Zero VPS cost if you already run an always-on Raspberry Pi / server |

---

## 3. Deploying `relay_server.py`

1. Install dependencies on your relay host:
   ```bash
   pip install fastapi "uvicorn[standard]"
   ```
2. Set an optional shared secret environment variable so unauthorized PCs cannot register on your relay:
   ```bash
   export CONNECTO_RELAY_SECRET="choose-a-long-random-secret"
   ```
3. Run the relay behind a TLS reverse proxy (Nginx / Caddy / Cloud PaaS TLS termination) so clients connect via **`wss://`**:
   ```bash
   python relay_server.py --host 0.0.0.0 --port 9000
   ```
4. Verify health:
   ```text
   GET https://relay.yourdomain.com/health  ->  {"service":"connecto-relay","protocol_version":"2.0",...}
   ```

---

## 4. Configuring Windows PC & Android Phone

1. **Set a PC Security Password first** (while on Local Wi-Fi / Hotspot):
   - In Android **Settings -> PC Security Password**, set a password (`>= 6` chars), **or** set it via the Windows console/GUI.
2. **Configure Relay on Windows** (`windows/config/settings.json` or pushed from Android **Settings -> Remote Access Relay Tunnel**):
   ```json
   {
     "relay_enabled": true,
     "relay_url": "wss://relay.yourdomain.com",
     "relay_id": "my-win11-laptop-unique-id",
     "relay_secret": "choose-a-long-random-secret"
   }
   ```
   > Security tip: Use a long, unguessable `relay_id` (e.g., 16+ random characters) in addition to your PC Security Password.
3. Start `CONNECTO START.bat` (or save settings from Android while connected locally).
4. On Android -> **Connect** -> select **`Remote (Relay)`** -> enter your Relay URL, PC Relay ID, and PC Security Password -> tap **Connect Remotely via Relay**.
