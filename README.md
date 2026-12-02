<!-- CONNECTO | Project README -->
<div align="center">

# CONNECTO

### Your Devices. One Secure Ecosystem.

**An Android ↔ Windows ecosystem for device connectivity, file management, remote desktop, activity visibility and authorized PC controls.**

[![Platform](https://img.shields.io/badge/Platform-Android%20%7C%20Windows-2563EB?style=for-the-badge)](#-platforms--technology)
[![Android](https://img.shields.io/badge/Android-Kotlin-3DDC84?style=for-the-badge&logo=android&logoColor=white)](#-platforms--technology)
[![Windows](https://img.shields.io/badge/Windows-Python-0078D4?style=for-the-badge&logo=windows&logoColor=white)](#-platforms--technology)
[![License](https://img.shields.io/badge/License-See%20Repository-64748B?style=for-the-badge)](#)

[Getting Started](INSTALLATION.md) · [Security](SECURITY.md) · [Protocol](protocol/PROTOCOL.md) · [Testing](TESTING.md)

</div>

---

## 🌐 What is CONNECTO?

CONNECTO connects an Android device with a Windows PC through a shared communication system. It combines device pairing, authenticated communication, file operations, screen sharing, PC activity information and permission-controlled remote actions in one ecosystem.

The project contains two primary applications:

- **Android app** — Kotlin, Jetpack Compose and Material 3.
- **Windows application** — Python server, desktop GUI and background agents.

Optional remote connectivity is supported through an outbound Cloud Relay.

## ✨ Core Features

| Feature | What it does |
|---|---|
| 🔎 Device Discovery | Connect through QR pairing, LAN discovery, manual IP or optional Relay |
| 📁 File Management | Browse multiple Windows drives, transfer files and manage folders |
| 🖥️ Remote Desktop | View the Windows desktop from Android and use permission-controlled remote input |
| 📲 Two-Way Screen Sharing | Share Windows screen to Android or Android screen to Windows with user consent |
| 📊 PC Activity | View desktop windows, background process information and optional Chrome tabs |
| 🔐 Device Security | Pairing approval, device identity, authentication and granular VIP permissions |
| ⚡ Authorized PC Controls | Permission-controlled power actions and independent Wake / Emergency agents |
| 🧰 Diagnostics | Connection status, server diagnostics and authentication benchmark tools |

## 🧭 How CONNECTO Works

The following diagram shows the typical connection and authorization flow.

```mermaid
flowchart TD
    A["📱 Android CONNECTO"] --> B{"Choose connection method"}
    B --> C["QR Pairing"]
    B --> D["LAN Discovery / Manual IP"]
    B --> E["Optional Cloud Relay"]
    C --> F["💻 Windows CONNECTO"]
    D --> F
    E --> G["☁️ Relay Tunnel"]
    G --> F
    F --> H["Windows pairing approval"]
    H --> I["🔐 Authenticate trusted device"]
    I --> J["Request required VIP permissions"]
    J --> K["Windows user approves selected scopes"]
    K --> L["Connected CONNECTO features"]
    L --> M["📁 File operations"]
    L --> N["🖥️ Remote desktop / screen sharing"]
    L --> O["📊 PC activity"]
    L --> P["⚡ Authorized PC controls"]
```

> Remote actions are subject to authentication, device trust and the relevant permission scope. Screen sharing from Android uses the Android system's screen-capture consent.

## 🧠 CONNECTO Architecture Mindmap

```mermaid
mindmap
  root((CONNECTO))
    Android App
      Jetpack Compose UI
      Device discovery
      Pairing and authentication
      File manager
      Remote desktop
      Phone screen sharing
      Device manager
    Windows Side
      FastAPI server
      Tkinter desktop GUI
      File system manager
      Desktop capture and input
      Activity monitor
      Wake agent
      Emergency agent
    Communication
      HTTPS and WebSockets
      TLS and certificate pinning
      LAN discovery
      Optional outbound Relay
      Shared protocol
    Security
      Device identity
      Authentication
      VIP permission scopes
      Token rotation
      Explicit approvals
```

## 🔄 Main Components

```mermaid
flowchart LR
    subgraph A["📱 ANDROID"]
      A1["Jetpack Compose"]
      A2["Network Client"]
      A3["Device Key Manager"]
      A4["Screen Share Service"]
    end

    subgraph C["🔐 COMMUNICATION & TRUST"]
      C1["HTTPS / WSS"]
      C2["TLS Certificate Pinning"]
      C3["Authentication"]
      C4["VIP Scope Checks"]
      C5["Optional Cloud Relay"]
    end

    subgraph W["💻 WINDOWS"]
      W1["FastAPI Server"]
      W2["Tkinter GUI"]
      W3["File System Manager"]
      W4["Desktop & Activity Services"]
      W5["Independent Agents"]
    end

    A1 --> A2
    A2 <--> C1
    A3 --> C3
    C1 <--> C2
    C2 <--> C3
    C3 --> C4
    C4 <--> W1
    C5 <--> W1
    W1 <--> W2
    W1 <--> W3
    W1 <--> W4
    W5 <--> C4
```

## 🛡️ Security & Privacy

CONNECTO includes multiple security controls documented in [SECURITY.md](SECURITY.md):

- Windows-side approval for new device pairing.
- Persistent Android ECDSA P-256 device identity.
- TLS transport and Android certificate pinning.
- Challenge-response authentication and rotating session tokens.
- Granular VIP permission scopes with explicit approval.
- Signed requests and single-use nonces for independent Wake and Emergency agents.
- Chrome tab sharing is optional and disabled by default.
- Android-to-Windows screen sharing requires Android's system consent.

**Important:** Review the security documentation and configure the application carefully before exposing any service or using remote connectivity. Never publish private keys, certificates, tokens, passwords, relay secrets or personal configuration files.

## 🧰 Platforms & Technology

| Area | Technology |
|---|---|
| Android | Kotlin, Jetpack Compose, Material 3 |
| Windows server | Python 3.11+, FastAPI, Uvicorn, WebSockets |
| Windows desktop UI | Tkinter |
| Android local security | Android Keystore, ECDSA P-256 |
| Communication | HTTPS, WebSockets, UDP discovery, optional outbound WSS Relay |
| PC information | psutil and Windows desktop APIs |

## 📂 Repository Structure

```text
CONNECTO/
├── app/                         # Android application source
├── windows/                     # Windows server, GUI and agents
├── protocol/
│   └── PROTOCOL.md              # Shared communication protocol
├── INSTALLATION.md              # Setup instructions
├── SECURITY.md                  # Security architecture
├── EMERGENCY_CONTROL.md         # Wake and emergency agent guide
├── REMOTE_RELAY_SETUP.md        # Optional remote relay setup
├── TESTING.md                   # Verification notes and device checklist
├── AUDIT_AND_BUG_LIST.md        # Audit notes and known issues
└── README.md
```

## 🚀 Getting Started

### 1. Windows

Requirements:
- Windows 10 or Windows 11
- Python 3.11 or newer

Open the `windows/` directory and run:

```text
CONNECTO START.bat
```

The launcher sets up the Python environment and starts the Windows application.

### 2. Android

- Install the provided `CONNECTO.apk`, or build the Android project using Android Studio.
- Open CONNECTO and complete the first-launch setup.
- Grant permissions only when needed by the feature you are using.

### 3. Connect your devices

1. Start CONNECTO on Windows.
2. Open CONNECTO on Android.
3. Choose QR Scan, Discover PC, Manual IP or configured Remote Relay.
4. Approve the pairing request on Windows.
5. Authenticate and request only the VIP permissions you need.

For complete instructions, see **[INSTALLATION.md](INSTALLATION.md)**.

## 📚 Documentation

| Document | Description |
|---|---|
| [Installation Guide](INSTALLATION.md) | Windows, Android, pairing and setup |
| [Security Architecture](SECURITY.md) | Security controls, trust model and privacy |
| [Communication Protocol](protocol/PROTOCOL.md) | REST, WebSocket, discovery and Relay protocol |
| [Emergency Control](EMERGENCY_CONTROL.md) | Independent Wake and Emergency agents |
| [Remote Relay Setup](REMOTE_RELAY_SETUP.md) | Optional remote connectivity |
| [Testing](TESTING.md) | Verification matrix and device checklist |
| [Audit & Bug List](AUDIT_AND_BUG_LIST.md) | Audit observations and known issues |

## ⚠️ Responsible Use

CONNECTO is intended for devices you own or are explicitly authorized to manage. Pair devices with consent, review permission requests carefully and keep credentials private. Do not use remote-control features to access another person's device without permission.

## 👨‍💻 Creator

<div align="center">

**Created and developed by Kamlesh Suthar**

*CONNECTO — Your Devices. One Secure Ecosystem.*

</div>

---

<div align="center">
  <sub>Built to bring your devices closer through one connected ecosystem.</sub>
</div>
