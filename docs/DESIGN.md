# MeterTwin 系统架构与技术设计文档

> **项目定位**：开源（`GPL-2.0`）多协议智能电表与 AMI 数字孪生工作台（Open-Source Multi-Protocol Smart Meter & AMI Digital Twin Workbench）。  
> **适用对象**：AMI / HES 主站研发与测试工程师、协议联调工程师、开源社区贡献者。  
> **核心理念**：以「规约无关的物理数字孪生内核 + 可插拔多规约 SPI + 双模 Netty 通信底座 + 零依赖 SQLite 存储」为核心，让日常 90% 的联调做到开箱即真，同时保留 10% 的专家级协议抓包、密文解密与异常注入能力。

---

## 一、技术栈与仓库目录结构

### 1.1 技术栈总览

| 分层 | 技术选型 | 说明 |
| :--- | :--- | :--- |
| **后端核心引擎** | Java 17 + Spring Boot 3.5 (WebFlux/RouterFunctions) + Netty 4 + Gurux DLMS 4.0.60 | 高并发 TCP 连接池、DLMS/COSEM & EDMI 协议栈、物理仿真引擎 |
| **持久化存储** | SQLite (`sqlite-jdbc`, WAL 模式) + Spring `JdbcClient` + 静态 JSON 词库 | 动静分离：标准词库走 Classpath JSON，运行时档案/状态/日志落盘单文件 `data/metertwin.db` |
| **前端工作台** | React 19 + TypeScript + Vite 6 + Tailwind CSS v3 + Zustand + Lucide Icons | 中/英双语（`zh-CN`/`en-US`）、日间/暗黑双主题、可拖拽分栏、WebSocket 实时推送 |
| **桌面端与容器化** | Tauri v2 (Rust Sidecar + 系统托盘) / Docker 多阶段镜像 | 支持免装 Java 的桌面 `.exe`（`jlink` 精简 JRE）及服务端压测部署 |

### 1.2 实际代码目录结构（`d:\workspace\metertwin`）

```text
metertwin/
├── core-engine/                          # Java 17 核心引擎 (Maven)
│   ├── data/                             # 运行时 SQLite (metertwin.db) 与工作区快照 (workspaces/)
│   └── src/main/
│       ├── java/io/metertwin/core/
│       │   ├── MeterTwinApp.java         # Spring Boot 入口
│       │   ├── api/                      # Functional Router 接口层 (Fleet/Sim/WorkbenchApiRouter, ApiErrorAdvice)
│       │   ├── spi/                      # 多规约扩展接口 (ProtocolSession, ProtocolCatalogProvider, FrameReply 等)
│       │   ├── model/                    # 领域模型 (ChannelConfig, VirtualMeterConfig, DcuConfig, MeterSimState 等)
│       │   ├── config/                   # CORS、WebSocket、预置规约模板注册表 (PresetTemplateRegistry)
│       │   ├── channel/                  # Netty 双模通信 (InboundTcpServer, OutboundTcpClient)
│       │   ├── dialect/                  # 接入方言编解码 (NONE / DLMS_DATA_NOTIFICATION / ASCII / CUSTOM_HEX)
│       │   ├── protocol/
│       │   │   ├── dlms/                 # VirtualDlmsServer, DlmsGatewayRouter, DlmsSapGatewayRouter, PushNotificationCodec
│       │   │   └── edmi/                 # EdmiMiniESession, EdmiMiniEDecoder
│       │   ├── catalog/                  # 多规约词库与 OBIS 6段解析 (Dlms/Edmi/AnsiC12CatalogProvider, CosemMetadataService)
│       │   ├── sim/                      # 物理仿真与虚拟时钟 (MeterPhysicsEngine, MeterSimulationService, ProfileDataService,
│       │   │                             # VirtualClockService, DlmsFrameDecoderService, LoadTestService)
│       │   ├── service/                  # 业务编排 (MeterManager, DcuTopologyService, CommandLedgerService, EventBroadcaster)
│       │   ├── importer/                 # 批量建表、CSV Diff 导入、多工作区快照 (QuickPaste/CsvArchive/WorkspaceBundleService)
│       │   └── storage/                  # SQLite 持久化 (Channel/Meter/Dcu/MeterTwinState/CustomCatalogRepository, PacketLogWriter)
│       └── resources/
│           ├── db/schema.sql             # SQLite WAL 建表与索引脚本
│           └── catalogs/                 # dlms-iec-standard.json, dlms-cosem-classes.json, edmi-registers.json, ansi-c1219-tables.json
├── web-ui/                               # React 19 + TS + Vite 6 前端工程
│   └── src/
│       ├── i18n/                         # zh-CN.ts / en-US.ts 双语字典
│       ├── api/client.ts                 # REST 客户端 + WebSocket 自动重连总线
│       ├── store/useAppStore.ts          # Zustand 全局状态管理
│       └── components/
│           ├── layout/                   # TopNavbar, KpiStrip, VirtualClockBar, QuickstartModal
│           ├── meters/                   # MeterMatrixSection (分页/排序/批量), AddEditMeterModal
│           ├── dcu/                      # DcuTopologyPanel (手风琴折叠/从表分页/载波通断/台区停电风暴)
│           ├── channels/                 # ChannelManagerPanel (双模通道配置与监听启停)
│           ├── twin/                     # DigitalTwinDrawer (6 大仿真舱页签: 表盘/工况与安全/曲线/告警/指令台账/解码抓包)
│           ├── explorer/                 # ProtocolExplorerModal (Ctrl+K 词典检索、6段码拆解、报文构造与一键接管)
│           ├── importer/                 # ImportExportModal (快速粘贴/CSV Diff/多工作区快照切换/自定义词库)
│           └── common/ConfirmModal.tsx   # 全局防误删与高危操作二次确认弹窗
├── src-tauri/                            # Tauri v2 桌面外壳 (Sidecar + 系统托盘)
├── scripts/                              # build-web-jar.ps1, build-desktop-exe.ps1
├── examples/                             # sample-meters-import.csv, custom-vendor-obis.json
├── docs/DESIGN.md                        # 本文档
├── Dockerfile & compose.yaml
└── README.md & README.zh-CN.md
```

---

## 二、总体架构与核心子系统设计

### 2.1 分层架构与数据流

```mermaid
flowchart TB
    subgraph External["外部系统与工具"]
        HES["HES 主站 / IoT 网关 (TCP Server)"]
        ClientTools["GXDLMSDirector / Gurux Client (TCP Client)"]
    end

    subgraph Runtime["MeterTwin 运行时 (Web / Docker / Tauri v2)"]
        UI["React 19 + Zustand 工作台"]

        subgraph Core["Java 17 核心引擎 (io.metertwin.core)"]
            API["Functional REST API + WS (/ws/events, 150ms STATE_BATCH 节流)"]
            Transport["Netty 4 双模通道 (InboundTcpServer / OutboundTcpClient)"]
            Gateway["DCU 网关路由 (0xE6/0xE7 透传 & SAP 路由 + 从表载波在线门控)"]
            SPI["多规约 SPI (VirtualDlmsServer / EdmiMiniESession / ANSI 词库)"]
            Sim["物理数字孪生内核 (PhysicsEngine · VirtualClock · ProfileData · CommandLedger)"]
            DB[("SQLite WAL (data/metertwin.db) + 快照 (data/workspaces/)")]
        end
    end

    UI <-->|"HTTP / WebSocket"| API
    ClientTools -->|"TCP 入站监听"| Transport
    Transport -->|"TCP 主动上行"| HES
    Transport --> Gateway --> SPI <--> Sim
    Sim <--> DB
```

---

### 2.2 物理数字孪生内核（三层渐进式仿真）

为了彻底解决传统模拟器“当前表码、分费率电量、历史曲线、日冻结与事件记录互相打架”的问题，系统采用 **单一状态源派生** 的物理仿真内核（`MeterPhysicsEngine` + `MeterSimulationService` + `ProfileDataService`）：

1. **五大人群用电画像（`MeterPersona`）**：
   - `RESIDENTIAL`（居民单相 `1P`）、`RESIDENTIAL_PV`（户用光伏双向 `1P`）、`COMMERCIAL`（商业三相 `3P`）、`INDUSTRIAL`（工业大负荷 `3P`）、`AGRICULTURAL`（农业排灌 `3P`）。
   - 每台表以 `hash(logicalAddr)` 作为确定性随机种子，天然生成互不重复的初始底度、相间微小偏差与 24h 负荷波动。
2. **时间槽确定性积分与物理守恒**：
   - 任意时刻电量按 15 分钟时间槽积分：$E_{\text{imp}}(t) = E_{\text{base}} + \Delta E_{\text{manual}} + \int P^{+}(\tau)\,d\tau$。
   - **严格自洽**：`T1~T4` 费率之和等于总电量；分相功率满足 $P_L = U_L I_L \cos\varphi_L$；当天 96 个 15 分钟负荷曲线增量之和严格等于次日 `00:00` 日冻结差值，不会误触发主站曲线/冻结超差告警。
   - **全字典兜底**：核心 5 大领域（电能量、瞬时量与电能质量、最大需量、Class 7 曲线与冻结、状态铭牌）由物理引擎实时驱动；其余扩展 OBIS 依据词库数据类型自动返回拟真默认值，减少无意义的 `UndefinedObject`。
3. **双粒度异常注入（优先级：单点 Override > 整表工况 > 正常画像）**：
   - **整表运行工况（`WorkingCondition`）**：`NORMAL`、过压/欠压/失压、三相不平衡、停走 `PAUSED`、倒走 `REVERSE`、突增 `JUMP_UP (+50000)`、曲线缺数 `LP_GAP (02:00-04:00)`、慢响应 `SLOW_RESPONSE (2.5s)`、抄读超时 `TIMEOUT`、整表硬件故障 `HARDWARE_FAULT`。
   - **单 OBIS 精确接管（`CustomObisOverride`）**：针对任意 OBIS 单独锁定工程值或注入 `ACCESS_DENIED`、`OBJECT_UNDEFINED`、`HARDWARE_FAULT`、`TIMEOUT`、`SLOW_DELAY`。
4. **告警三路联动 & Class 7 定抄**：
   - 触发标准事件（`EventPreset`：停复电、开表盖/端钮盖、强磁场、过欠失压、电流反向等）时，同步完成 **主动 Push 帧上报（`DataNotification` / `EventNotification`）+ 写入表内 Logbook 事件本 + 联动状态字/工况**。
   - Class 7 `ProfileGeneric` 支持 `Attr 3 capture_objects`、`Attr 4 capture_period` 及时间范围 `Selective Access` 与 Gurux 自动分包应答。

---

### 2.3 双模网络通道、接入方言与虚拟 DCU 拓扑

1. **双模传输通道（`ChannelConfig`）**：
   - **`INBOUND_SERVER`（本地 TCP 监听服务端）**：Netty `ServerBootstrap` 绑定本地端口（如 `4059`），支持按 Wrapper `Server SAP` 多表路由或默认表直连，方便 `GXDLMSDirector` 等工具零主站直连。
   - **`OUTBOUND_CLIENT`（主动连主站客户端）**：共享 `NioEventLoopGroup` 高并发连接外部 HES（如 `127.0.0.1:6603/6604`），支持断线重连与周期心跳。
   - **可插拔接入方言（`TransportDialect`）**：支持 `NONE`（无私有头）、`DLMS_DATA_NOTIFICATION`（标准 Wrapper 注册/心跳通知帧）、`ASCII_TEMPLATE` 及带 `{ADDR_HEX}` / `{ADDR_LEN_HEX}` 的 `CUSTOM_HEX_TEMPLATE`。
2. **虚拟集中器（DCU）与 PLC 从表独立载波门控**：
   - 支持 **`WRAPPER_E6_E7`**（载荷首字节 `0xE6/0xE7` 透传包络）与 **`WRAPPER_SAP`**（按 Wrapper 头 2 字节 `Server SAP` 分发）两种网关路由模式。
   - **单台/批量 PLC 从表载波通断**：`DcuConfig.ChildNode` 持久化 `online` 状态；当单台从表被置为载波离线时，路由门控层静默丢弃发往该从表的透传帧（模拟现场载波超时），**同时保持 DCU 主站 TCP 连接及同 DCU 下其它在线从表不受影响**。
   - **台区停电风暴（Feeder Outage Storm）**：一键将 DCU 下挂从表批量置为 `LOSS_VOLTAGE` + 载波离线并并发推送 `POWER_DOWN (#1)` Last Gasp 告警，或一键台区复电恢复。

---

### 2.4 虚拟电网时钟、主站指令台账与安全调试

1. **全局虚拟电网时钟（`VirtualClockService`）**：
   - 统一接管物理走字积分、DLMS `0.0.1.0.0.255` 时钟对象、事件记录及 Class 7 历史冻结曲线时间基准。
   - 支持 **`1x / 60x / 600x / 3600x` 倍速加速**、**暂停/恢复**，以及一键跳变至 **跨日冻结前 `23:59:50`**、**月末跨月冻结前 `23:59:50`**、**峰时费率 `19:59:50`**、**`+1h / +1d / +30d`**。
2. **主站下行指令台账（`CommandLedgerService`）**：
   - 自动拦截并记录来自 HES 的全部 `SET` 与 `ACTION` 指令（远程拉合闸、远程对时、STS Token、TOU 费率激活、曲线捕获配置、OTA 升级、参数写入及异常拦截），保存解码参数、执行结果（`SUCCESS / FAILED / TIMEOUT`）及**状态前后 Diff**（如 `合闸 → 拉闸`、`旧时钟 → 新时钟`）。
3. **HLS-GMAC 安全加密调试与快速接入**：
   - 支持在表盘直接观测帧计数器 `IC`，一键注入 `NORMAL / FREEZE_IC / JUMP_BACK / CORRUPT_AUTH` 故障。
   - 报文解码器（`DlmsFrameDecoderService`）支持传入 `EK / AK / SystemTitle` 解密密文帧。
   - 顶部「快速接入向导（`QuickstartModal`）」支持一键检查/拉起本地监听端口并**导出标准 `GXDLMSDirector` `.gxc` 设备工程文件**。

---

### 2.5 存储模型、高并发优化与工程防护

1. **SQLite WAL 核心表（`core-engine/src/main/resources/db/schema.sql`）**：
   - 核心表包括 `channels`、`meters`、`dcus`、`dcu_children`、`meter_twin_states`、`custom_catalog_items`、`packet_logs`。
   - `PacketLogWriter` 采用无锁队列异步批量入库，压测开启时可自动收敛日志写入。
2. **大规模舰队性能优化**：
   - **前端分页与排序**：电表列表与 DCU 从表均支持分页（`10/20/50/100 条/页`）及按在线优先/表号/电量/功率排序。
   - **后端轻量分页与 WS 节流**：提供 `GET /api/meters/paged` 轻量摘要分页接口（剔除 24h 数组等大字段），`EventBroadcaster` 对高频 `STATE_UPDATE` 按 150ms 窗口聚合为 `STATE_BATCH` 批量广播。
3. **多工作区快照与防误删护栏**：
   - 支持将当前环境保存为本地命名快照（`data/workspaces/*.metertwin.json`）并一键切换；执行切换或 `REPLACE` 覆盖导入前**自动备份** `_auto_before_switch` / `_auto_before_replace`。
   - 前端全局接入 `ConfirmModal`，对所有删除通道、电表、集中器、从表、快照及覆盖导入操作强制二次确认。

---

## 三、REST API 与 WebSocket 契约总览

| 领域 | 关键接口 | 说明 |
| :--- | :--- | :--- |
| **系统与压测** | `GET /api/health` · `/api/system/health` · `POST /api/system/shutdown`<br>`GET /api/loadtest` · `POST /api/loadtest/toggle` · `/reset` | 引擎健康探针、Sidecar 优雅退出、压测 TPS/P95 开关 |
| **通道管理** | `GET / POST / PUT / DELETE /api/channels`<br>`POST /api/channels/{id}/start` · `/stop` | 双模通道 CRUD 与入站端口监听启停 |
| **电表管理** | `GET /api/meters` · `GET /api/meters/paged`<br>`POST / PUT / DELETE /api/meters` · `POST /api/meters/batch-create`<br>`POST /api/meters/{id}/online` · `/offline` · `/heartbeat` · `/state`<br>`POST /api/meters/online-all` · `/offline-all` | 全量/轻量分页查询、建表与批量建表、单表/批量上下线、状态微调 |
| **DCU 拓扑** | `GET / POST / PUT / DELETE /api/dcus`<br>`POST /api/dcus/{id}/online` · `/offline` · `/heartbeat`<br>`POST /api/dcus/{id}/children` · `DELETE /api/dcus/{id}/children/{addr}`<br>`POST /api/dcus/{id}/children/status` · `/batch-remove` · `/storm` | DCU 启停、PLC 从表挂载/移除、单台或批量载波上下线、台区停复电风暴 |
| **数字孪生仿真** | `GET /api/sim/presets` · `GET /api/sim/{addr}`<br>`POST /api/sim/{addr}/persona` · `/condition` · `/base-energy` · `/flags`<br>`POST / DELETE /api/sim/{addr}/overrides`<br>`GET / DELETE /api/sim/{addr}/events` · `POST /api/sim/{addr}/events/trigger`<br>`GET /api/sim/{addr}/profile/preview` · `POST .../profile/gap` · `.../templates/*` · `.../ota/*` · `.../prepay/*` | 画像、工况、底度、单点覆写、告警与主动推送、曲线冻结、OTA 与 STS 预付费 |
| **虚拟时钟与台账** | `GET /api/clock` · `POST /api/clock/config` · `/jump`<br>`GET / DELETE /api/commands` · `GET / DELETE /api/sim/{addr}/commands` | 虚拟时间倍速/暂停/跳变；主站下行 SET/ACTION 指令台账 |
| **词典与解码日志** | `GET /api/explorer/search` · `/classes/{id}` · `/enums` · `POST /build-request`<br>`GET / POST / DELETE /api/explorer/custom-items`<br>`POST /api/decoder/decode` · `GET /api/logs/live` · `GET / DELETE /api/logs` | Protocol Explorer 检索与造帧、支持密钥的双向解码、抓包流检索 |
| **导入导出与工作区** | `POST /api/import/quick-paste` · `/csv/preview` · `/csv/commit`<br>`GET / POST /api/workspace/bundle`<br>`GET /api/workspace/profiles` · `POST .../{name}` · `.../{name}/load` · `DELETE .../{name}` | 剪贴板/CSV 导入、沙盘工程包导出覆盖、多工作区快照切换 |
| **弱网与 SLA 对账** | `GET /api/network-sim` · `POST /api/network-sim/preset/{id}`<br>`POST /api/network-sim/config` · `/reset-stats` · `/pin/{addr}` · `/wave`<br>`GET /api/network-sim/report.csv` | 5 套现场弱网预设、3 种物理断连形态、Pin 豁免、逐表 SLA 对账 CSV 导出 |
| **WebSocket 总线** | `WS /ws/events` | 实时事件类型：`LOG`、`LOG_CLEARED`、`STATE_UPDATE`、`STATE_BATCH`、`CHANNEL_UPDATE`、`METER_REMOVED`、`COMMAND_LEDGER`、`CLOCK_UPDATE`、`NETWORK_SIM_UPDATE` |

---

## 四、现场网络波动模拟与在线率对账（Network Chaos & SLA Audit）

为满足 AMI 主站系统（HES）对**现场复杂网络下设备在线率统计准确性**的专项测试需求，系统内置了独立的网络混沌与基准对账模块（`NetworkChaosService` + `NetworkChaosApiRouter` + `NetworkChaosModal`）：

### 4.1 设计目标与核心能力

1. **三种物理级断连形态（直击主站真实痛点）**：
   - **静默黑洞（僵尸连接 / 心跳超时）**：不断开 TCP Socket，静默抑制心跳发送并丢弃下行报文，专门验证主站**心跳超时判离线**与僵尸连接清理是否准确。
   - **突发性硬断（拔电源/信号中断）**：通过 `SO_LINGER=0` 强制 `RST` 或直接中断链路，不发优雅 `FIN`。
   - **优雅下线（`FIN`）**：标准关闭链路，验证常规重启下线流程。
2. **双模式调度引擎（`NetworkChaosService`）**：
   - **自然弱网模式**：每台设备独立运行 `ONLINE ↔ OFFLINE ↔ FLAPPING (高频闪断)` 状态机，支持配置 MTBF / MTTR、关联性基站拥塞掉线波，以及下行报文 RTT 延迟抖动/丢包。
   - **精准在线率靶向校准模式**：设定目标在线率（如 `85.0%`）与换手率，闭环维持实际在线规模，用于数学级核对主站在线率公式。
   - **安全护栏**：接管 `OutboundTcpClient` 重连定时防止冲突；恢复上线采用令牌桶限速爬坡（10~20 台/秒）避免惊群；支持当前联调表自动/手动「Pin 豁免」；尊重用户手动 `MANUAL_OFFLINE`。
3. **5 套开箱场景预设**：
   - `理想专线 (100%)`、`城网常规 4G (~95%)`、`偏远弱网/地下室 (~80%)`、`基站拥塞震荡 (55%↔90%)`、`精准目标在线率校准 (自定义 %)`。
4. **独立统计与 Ground Truth 对账账本**：
   - 分别统计**直连表 / DCU / PLC 从表**的**实时瞬时在线率**与**时间加权可用率（SLA）**（可与 `VirtualClockService` 加速联动）。
   - 支持**一键导出逐表在线率对账 CSV**（含 `LDN、类型、累计在线秒数、掉线次数、闪断次数、理论在线率 %`），直接与主站在线率报表逐表比对误差。

---

## 五、虚拟 STS Token 加密机与预付费重置闭环（专项设计）

针对 **AMI 售电主站（HES / Vending）** 预付费业务在无物理硬件加密机环境下的**电表重置（清零 `Clear Credit`、清窃电 `Clear Tamper`、密钥重置 `Key Change KCT1&2`、最大功率限流）与日常售电充值出码及虚拟电表真实验签闭环**需求，详见独立专项设计文档：

- **[虚拟 STS Token 加密机与预付费全链路闭环设计文档](./VIRTUAL_HSM_STS_DESIGN.md)**（涵盖 `IEC 62055-41` 66-bit 帧结构、`DKGA02` 密钥派生、`EA07` 加解密、Prism TSM250/STS600 TCP 指令集与 HTTP REST 双模协议、COSEM `Class 115 Token Gateway` 电表验签状态机、SQLite KMF 表结构及分阶段实施路线图）。
