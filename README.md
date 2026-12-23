# MeterTwin

[中文文档](./README.zh-CN.md) | **English**

Open-source **Multi-Protocol Smart Meter & AMI Digital Twin Workbench** (`DLMS/COSEM`, `EDMI Mini-E`, `ANSI C12.19` catalog SPI).

## Key Capabilities

- **Dual-Mode Transport Channels (Netty 4)**:
  - `INBOUND_SERVER` (e.g. `0.0.0.0:4059`): Poll virtual meters directly with `GXDLMSDirector` or Python scripts — zero external HES required.
  - `OUTBOUND_CLIENT`: Active TCP connections to external HES/IoT gateways with configurable dialects (`NONE`, `DLMS_DATA_NOTIFICATION`, `ASCII_TEMPLATE`, `CUSTOM_HEX_TEMPLATE`).
- **Virtual DCU Concentrator Topology**: Visual CRUD with pluggable `WRAPPER_E6_E7` transparent sub-meter envelope forwarding and `WRAPPER_SAP` routing.
- **Digital Twin Physics Engine**: 5 electrical personas, 24h SVG load curve, working-condition fault injection, per-OBIS overrides, Profile Generic & gap injection, Class 18 OTA Image Transfer, STS Token prepayment + limiter auto-trip, and unsolicited push (`DataNotification` / `EventNotification`).
- **Protocol Explorer (`Ctrl+K`)**: Multi-protocol bilingual catalog (`DLMS_COSEM`, `EDMI_CMD`, `ANSI_C12`), auto 6-byte Hex → OBIS recognition, 6-segment OBIS syntax breakdown (`Group A..F`), COSEM Class attributes/methods inspector, 1-click meter takeover, and Get-Request Hex builder.
- **Zero-Barrier Import / Export**: Quick Paste, CSV preview diff & commit, `.metertwin.json` full workspace bundles (`MERGE` / `REPLACE`), and custom vendor catalog uploads.
- **Bilingual & Dual-Theme Workbench (`web-ui`)**: React 19 + TypeScript + Tailwind CSS + Zustand with instant `zh-CN` / `en-US` and **Linear Light / Dark Digital Twin** switching.
- **Desktop & Container Ready**: Tauri v2 desktop shell (`src-tauri/`) with silent Java Sidecar + system tray, plus multi-stage `Dockerfile` and `compose.yaml`.

## Quick Start

### 1. Run Core Engine (`127.0.0.1:8090`)
```powershell
mvn spring-boot:run -f core-engine/pom.xml
```

### 2. Run Web Workbench (`127.0.0.1:5175`)
```powershell
cd web-ui
npm install
npm run dev
```

### 3. Connect `GXDLMSDirector` in 30 Seconds
1. Open **Channels** tab → click **Start** on `Local TCP Server (4059)`.
2. Open `GXDLMSDirector` → Interface: `Wrapper`, Host: `127.0.0.1`, Port: `4059`, Client SAP: `1`, Server SAP: `1` (No Auth demo meter `100000001`).
3. Click **Connect** → read Clock (`0.0.1.0.0.255`), Energy (`1.0.1.8.0.255`), or Load Profile 1 (`1.0.99.1.0.255`).

### 4. Docker Deployment
```bash
docker compose up --build -d
```

### 5. Build Single Web Jar / Desktop `.exe`
```powershell
.\scripts\build-web-jar.ps1
.\scripts\build-desktop-exe.ps1
```

## License

Released under the [GNU General Public License v2.0](./LICENSE).
