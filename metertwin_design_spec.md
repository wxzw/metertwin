# MeterTwin 完整系统设计文档与分步实施手册

- **项目名称**：`MeterTwin`（Open-Source Multi-Protocol Smart Meter & AMI Digital Twin Workbench）
- **目标仓库路径**：`d:\workspace\metertwin`（全新干净 Git 仓库，零历史敏感信息）
- **核心命名空间**：Java `io.metertwin.core` · 前端 `@metertwin/web-ui` · 桌面壳 `metertwin-desktop`
- **开源协议**：`GPL-2.0`（与 `org.gurux:gurux.dlms` 开源授权 100% 兼容合规）
- **技术栈总览**：
  - **后端核心引擎**：Java 17 + Spring Boot 3.5 + Netty 4 + Gurux DLMS 4.0.60 + **SQLite (`sqlite-jdbc` + `JdbcClient`, WAL 高并发单文件存储)**
  - **存储策略（动静分离）**：内置标准词库采用只读 **JSON 资源文件**（Git PR 友好）；运行时配置、千台表状态与历史抓包日志采用零安装 **嵌入式单文件 SQLite (`data/metertwin.db`)**；跨机分享与批量编辑采用 **`.metertwin.json` / `.csv` 导入导出**
  - **前端工作台**：React 19 + TypeScript + Vite 6 + Tailwind CSS v4 + Zustand + Lucide Icons（内置中/英双语 `i18n` 与 Linear 日间 / 数字孪生暗黑双主题）
  - **跨端分发形态**：**Tauri v2 (Rust)** 原生桌面端（内嵌 `jlink` 精简 JRE Sidecar，免装 Java 双击 `.exe` 即用 + 系统托盘后台挂机） + **Docker / Web** 服务端压测形态 + **CLI / MCP** 接口

---

## 一、总体架构与多规约扩展设计（Multi-Protocol SPI）

为确保项目不仅支持当前的 **DLMS/COSEM** 与 **EDMI Mini-E**，后续还能平滑接入 **ANSI C12.18 / C12.19 / C12.22**、**DL/T 645 / 698.45**、**IEC 62056-21** 或 **Modbus**，系统将**物理表计数字孪生状态（电量走字、三相电气量、继电器、时钟、曲线、事件）**与**具体通信规约编解码**彻底分层解耦。

```mermaid
flowchart TB
    subgraph External["外部客户端与主站"]
        HES["商业/自研 HES · IoT 网关 (TCP Server)"]
        ClientTools["GXDLMSDirector · ANSI 抄表器 · 自研客户端 (TCP Client)"]
        AIAgent["AI 编程助手 (Antigravity / Cursor via CLI/MCP)"]
    end

    subgraph DesktopOrDocker["MeterTwin 运行时 (Tauri v2 .exe 桌面端 / Docker Web 服务端)"]
        UI["React + TS + Tailwind 工作台 (沙盘矩阵 · 孪生舱 · DCU 拓扑 · Protocol Explorer Ctrl+K)"]
        TauriShell["Tauri v2 外壳 (仅桌面态: WebView2 窗口 · 系统托盘 · Sidecar 守护)"]

        subgraph CoreEngine["Java 17 核心引擎 (io.metertwin.core)"]
            REST["REST API + WebSocket 实时推送总线 (/ws/events)"]
            Importer["通用档案导入导出引擎 (Clipboard / CSV 映射 / .metertwin.json)"]
            Explorer["Protocol Explorer 引擎 (多规约双语词库 + OBIS 6段语法解析 + 报文构造器)"]

            subgraph Transport["双模网络通道层 (Netty 4)"]
                Outbound["OutboundChannel (主动连主站 + 可插拔登录/心跳方言)"]
                Inbound["InboundChannel (本地 TCP Server 监听 · 支持直连与多表路由)"]
                Gateway["CollectorGateway (虚拟 DCU 单链路多从表路由)"]
            end

            subgraph ProtocolSPI["多规约会话引擎层 (ProtocolSession SPI)"]
                DLMS["DLMS/COSEM 引擎 (Wrapper / HDLC / LLS / HLS-GMAC)"]
                EDMI["EDMI 命令引擎 (Mini-E / Mk10A)"]
                ANSI["ANSI C12 扩展桩 (C12.18/C12.22 + C12.19 Tables ST/MT)"]
            end

            subgraph TwinCore["规约无关的物理数字孪生与持久化内核"]
                Physics["MeterPhysicsEngine (5 类用电画像 · 24h 负荷波形 · 物理自洽计算)"]
                SimState["MeterTwinState (电量/工况/单指标 Override/冻结曲线/日志本/预付费/固件)"]
                SQLite[("SQLite 单文件库 metertwin.db (WAL 模式 · 局部状态更新 & 历史抓包检索)")]
            end
        end
    end

    TauriShell -->|"静默拉起 & 生命周期托管"| CoreEngine
    UI <-->|"HTTP / WebSocket"| REST
    Outbound -->|"TCP 主动上行"| HES
    ClientTools -->|"TCP 本地/局域网直连"| Inbound
    Gateway <-->|"透传信封 / SAP 路由"| Outbound
    Gateway <-->|"透传信封 / SAP 路由"| Inbound
    Outbound --> ProtocolSPI
    Inbound --> ProtocolSPI
    Gateway --> ProtocolSPI
    ProtocolSPI <--> TwinCore
    SimState <--> SQLite
    AIAgent <-->|"HTTP / MCP"| REST
```

### 多规约核心 SPI 接口定义（`io.metertwin.core.spi`）

所有协议共享同一套数字孪生状态 `MeterTwinState`，新增任意协议（如 ANSI C12）只需实现以下 3 个接口：

```java
public enum ProtocolFamily {
    DLMS_COSEM,   // IEC 62056 (Wrapper / HDLC)
    EDMI_CMD,     // EDMI Mini-E / Mk10
    ANSI_C12      // ANSI C12.18 / C12.19 / C12.22 (扩展预留)
}

/** 单表会话级协议处理器（替代原耦合的 DlmsEndpoint） */
public interface ProtocolSession {
    ProtocolFamily protocol();
    void resetSession();
    FrameReply processFrame(byte[] requestFrame);
    /** 构造主动上报帧（如 DLMS DataNotification / EventNotification 或 ANSI C12.22 自发上报） */
    Optional<byte[]> buildEventPushFrame(EventPushPayload payload);
}

/** 协议字典与语法解析提供者（供 Protocol Explorer Ctrl+K 统一检索） */
public interface ProtocolCatalogProvider {
    ProtocolFamily protocol();
    List<CatalogItem> builtInItems();
    /** 语法级实时拆解（如 DLMS A-B:C.D.E*F 六段码解析，或 ANSI ST-xxx / MT-xxx 表号解析） */
    Optional<CodeBreakdown> explainCode(String rawInput);
    /** 一键构造读取该数据项的测试请求报文 Hex */
    Optional<String> buildSampleReadFrameHex(CatalogItem item, MeterProfile profile);
}
```

---

## 二、仓库目录结构规划（`d:\workspace\metertwin`）

```text
metertwin/
├── core-engine/                          # Java 17 核心引擎 (Maven)
│   ├── pom.xml
│   └── src/
│       ├── main/
│       │   ├── java/io/metertwin/core/
│       │   │   ├── MeterTwinApplication.java
│       │   │   ├── config/               # CORS、WebSocket、预置规约模板注册表
│       │   │   ├── spi/                  # ProtocolFamily, ProtocolSession, ProtocolCatalogProvider
│       │   │   ├── storage/              # SqliteDatabaseInitializer (WAL), ChannelRepo, MeterRepo, DcuRepo, PacketLogWriter
│       │   │   ├── model/                # ChannelConfig, MeterConfig, DcuConfig, MeterTwinState 等
│       │   │   ├── channel/              # ChannelManager, OutboundTcpClient, InboundTcpServer
│       │   │   ├── dialect/              # TransportDialect (纯标准无头 / 标准通知 / ASCII / Custom Hex)
│       │   │   ├── dcu/                  # DcuTopologyService, CollectorGatewayRouter
│       │   │   ├── protocol/
│       │   │   │   ├── dlms/             # VirtualDlmsServer, DlmsFrameDecoder, DlmsCatalogProvider, ObisSyntaxParser
│       │   │   │   ├── edmi/             # EdmiMiniESession, EdmiCatalogProvider
│       │   │   │   └── ansi/             # AnsiC12CatalogProvider (内置核心 C12.19 ST 标准表词条与扩展骨架)
│       │   │   ├── sim/                  # MeterPhysicsEngine, TwinSimulationService, ProfileCurveService, LoadTestService
│       │   │   ├── importer/             # QuickPasteImporter, CsvArchiveImporter, WorkspaceBundleService
│       │   │   └── controller/           # ChannelController, MeterController, DcuController, SimController,
│       │   │                             # ExplorerController, ImportExportController, SystemHealthController
│       │   └── resources/
│       │       ├── application.yml
│       │       ├── db/
│       │       │   └── schema.sql                # SQLite 初始化建表与索引脚本 (WAL 高并发模式)
│       │       ├── catalogs/
│       │       │   ├── dlms-iec-standard.json    # 中英双语 IEC 62056-6-1 标准 OBIS 词库
│       │       │   ├── dlms-cosem-classes.json   # COSEM Class 属性/方法/Gurux 类映射 + Unit/DataType 枚举表
│       │       │   ├── edmi-registers.json       # EDMI 常用寄存器双语词库
│       │       │   └── ansi-c1219-tables.json    # ANSI C12.19 常用标准表 (ST-000..ST-064) 双语速查基础库
│       │       └── static/               # 构建打包时由 web-ui/dist 自动同步至此（供 Docker / Web 单 Jar 运行）
│       └── test/java/io/metertwin/core/  # 覆盖双模连接、DLMS LLS/HLS、DCU 路由、OBIS 解析、CSV 导入的完整测试集
├── web-ui/                               # React 19 + TypeScript + Tailwind CSS v4 + Vite 6 前端工程
│   ├── package.json
│   ├── vite.config.ts
│   ├── index.html
│   └── src/
│       ├── i18n/                         # zh-CN.ts / en-US.ts 双语字典与 Hook
│       ├── types/                        # 与后端严格对齐的 TypeScript 类型契约
│       ├── api/                          # REST 客户端与 WebSocket 自动重连订阅服务
│       ├── store/                        # Zustand 全局状态 (channels, meters, dcus, activeMeterId, theme, lang, logs)
│       └── components/
│           ├── layout/                   # TopNavbar, KpiStrip, WorkspaceTabs
│           ├── meters/                   # MeterFilterBar, BatchActionDock, MeterMatrixTable, AddEditMeterModal
│           ├── twin/                     # DigitalTwinDrawer (HeroReadout + 5 大仿真子面板)
│           ├── channels/                 # ChannelManagerModal (配置主动连接目标或本地 TCP 监听端口)
│           ├── dcu/                      # DcuTopologyPanel (新建/编辑 DCU、挂载从表、网关协议配置、分流日志)
│           ├── explorer/                 # ProtocolExplorerModal (Ctrl+K 全局唤起、6段码拆解卡片、Class透视、一键接管)
│           ├── importer/                 # ImportExportModal (剪贴板秒建 / CSV 拖拽列映射与 Diff 预览 / 沙盘包导出)
│           └── decoder/                  # PacketDecoderDrawer & LiveLogStream (OBIS 高亮点击联动 Explorer)
├── src-tauri/                            # Tauri v2 原生桌面端外壳 (Rust)
│   ├── Cargo.toml
│   ├── tauri.conf.json
│   ├── icons/
│   └── src/
│       └── main.rs                       # 动态端口分配、静默拉起内嵌 Java Sidecar、系统托盘菜单与后台挂表守护
├── examples/                             # 开箱示例文件
│   ├── sample-meters-import.csv          # 标准批量导表示例 CSV（含 P2P 与 DCU 挂载）
│   └── custom-vendor-obis.json           # 厂商私有扩展词库导入示例
├── scripts/
│   ├── build-web-jar.ps1                 # 编译前端 + 嵌入 Spring Boot 单可执行 Jar
│   └── build-desktop-exe.ps1             # jlink 裁剪最小 JRE + Tauri 打包免装 Java 的 Windows .exe
├── Dockerfile                            # 多阶段构建（Node 编前端 + Maven 编后端 + JRE 17 极简运行镜像）
├── compose.yaml
├── LICENSE                               # GPL-2.0
└── README.md & README.zh-CN.md
```

---

## 三、六大核心子系统详细设计

### 1. 「动静分离」存储架构：嵌入式 SQLite (`WAL`) + 静态 JSON 词库

为同时兼顾 **免安装零配置**、**千台表高并发局部写入性能**、**数十万条抓包历史检索** 以及 **Git 协作/跨机分享友好性**，存储层采用三层分工：

1. **只读静态标准词库（Classpath JSON 资源）**：`resources/catalogs/*.json` 继续使用结构化 JSON，方便开源社区直接提交 PR 补充各国标准词条。
2. **运行时持久化引擎（嵌入式单文件 SQLite `data/metertwin.db`）**：
   - 使用轻量级 `org.xerial:sqlite-jdbc` + Spring Boot 3.5 原生 `JdbcClient`（**不引入**笨重的 Hibernate/JPA）。
   - 启动自动执行 `PRAGMA journal_mode = WAL; PRAGMA synchronous = NORMAL; PRAGMA foreign_keys = ON;`，实现读写不互斥与断电防损坏。
3. **跨机迁移与人工编辑（`.metertwin.json` / `.csv` 导入导出）**：随时可将 SQLite 中的沙盘全量快照导出为干净的人类可读 JSON 或 CSV。

#### SQLite 核心表结构设计（`db/schema.sql`）

```mermaid
erDiagram
    CHANNELS ||--o{ METERS : "hosts"
    CHANNELS ||--o{ DCUS : "hosts"
    DCUS ||--o{ DCU_CHILDREN : "routes"
    METERS ||--|| METER_TWIN_STATES : "persists_state"
    METERS ||--o{ PACKET_LOGS : "captures"

    CHANNELS {
        TEXT id PK
        TEXT name
        TEXT mode "OUTBOUND_CLIENT | INBOUND_SERVER"
        TEXT host
        INTEGER port
        TEXT protocol_family
        TEXT config_json "方言模板与路由配置"
        INTEGER updated_at
    }
    METERS {
        TEXT id PK
        TEXT logical_addr UK
        TEXT name
        TEXT channel_id FK
        TEXT template_id
        INTEGER auto_online
        TEXT profile_json "SAP/认证密钥/心跳周期"
        INTEGER created_at
    }
    DCUS {
        TEXT id PK
        TEXT logical_addr UK
        TEXT name
        TEXT channel_id FK
        TEXT gateway_mode "WRAPPER_E6_E7 | WRAPPER_SAP"
        TEXT profile_json
    }
    DCU_CHILDREN {
        TEXT dcu_id FK
        TEXT meter_addr UK
        TEXT route_key "ASCII表号或2B短地址"
        TEXT model_name
        TEXT profile_json
    }
    METER_TWIN_STATES {
        TEXT meter_addr PK
        TEXT persona
        TEXT condition
        REAL base_energy_kwh
        INTEGER invocation_counter "HLS帧计数器单行毫秒级更新"
        INTEGER relay_closed
        INTEGER time_offset_sec
        TEXT state_ext_json "Overrides/预付费/已写参数/事件列表"
        INTEGER updated_at
    }
    CUSTOM_CATALOG_ITEMS {
        TEXT id PK "protocol:code"
        TEXT protocol
        TEXT code
        TEXT item_json
        INTEGER updated_at
    }
    PACKET_LOGS {
        INTEGER id PK
        INTEGER ts_ms "索引: idx_logs_ts"
        TEXT meter_addr "索引: idx_logs_addr_ts"
        TEXT direction "UP | DOWN | SYS"
        TEXT level "INFO | WARN | ERROR"
        TEXT summary
        TEXT obis_tags "提取出的OBIS/寄存器列表, 供模糊检索"
        TEXT raw_hex
    }
```

- **高频写入与压测保护策略**：
  - **状态局部更新**：单表 HLS 帧计数器推进、拉合闸或电量基数变更仅触发单行主键 `UPDATE`，内存热缓存 + 异步微批落盘（500ms 合并），5,000 台虚拟表并发零锁抖动。
  - **抓包日志异步批量入库与自动滚动清理**：通信报文先入无锁内存队列 `ConcurrentLinkedQueue`，后台单线程每 250ms 批量事务写入 `packet_logs`，并按配置上限（默认保留最近 `100,000` 条，可调；压测模式开启时可仅落盘 `WARN/ERROR` 异常帧）自动滚动裁剪，既不撑爆内存也不撑爆磁盘。

---

### 2. 双模连接通道与接入方言（彻底剥离特定厂商主站强绑定）

#### (1) 原工程耦合点清零清单
- **移除所有硬编码 ID 与主机校验**：彻底删除 `env-local-hes`、`env-local-dcu`、`hes-app:6604`、`6603/6604` 端口拦截逻辑，以及对 `data/archive/meters.json` 的强依赖。
- **中立化标识**：包名统一为 `io.metertwin.core`；默认 HLS `SystemTitle` 改为 `4D54574E30303031`（ASCII `MTWN0001`）；默认 LDN 前缀改为 `MTWN`。
- **删除仓库内所有私有脚本与 SQL**：新仓库不包含 `local-dlms.sql`、`local-dcu.sql`、`rollback-local-dlms.sql` 和 `refresh-archive.ps1`。

#### (2) `ChannelConfig` 双模通道模型
将原本单一的 `TargetEnv` 升级为双向通用的 **`ChannelConfig`**（持久化于 SQLite `channels` 表）：

```json
{
  "id": "ch-local-listener",
  "name": "Local TCP Server (4059 · Direct Client Polling)",
  "mode": "INBOUND_SERVER",
  "bindHost": "0.0.0.0",
  "port": 4059,
  "protocolFamily": "DLMS_COSEM",
  "inboundRouting": "BY_SERVER_SAP_OR_DEFAULT",
  "defaultMeterId": "meter-demo-001",
  "dialect": {
    "framing": "DLMS_WRAPPER",
    "loginType": "NONE",
    "heartbeatType": "NONE"
  }
}
```

支持两种核心模式：
1. **`INBOUND_SERVER`（本地 TCP 监听服务端 —— 开源用户零主站秒上手）**：
   - Netty `ServerBootstrap` 绑定指定本地端口（首次启动默认预置 `4059`，不自动占用除非点击「开启监听」或设为自动监听）。
   - **多表路由策略**：
     - 若连接的是 DLMS Wrapper 帧（`00 01 [ClientSAP 2B] [ServerSAP 2B] [Len 2B] ...`），优先按通道下绑定了对应 `serverSap` 的虚拟表路由；若未命中或同 SAP，路由至通道指定的 `defaultMeterId`。
     - 开源用户下载打开 `GXDLMSDirector`、Python `gurux.dlms` 脚本或串口转 TCP 工具，填 `127.0.0.1:4059` 即可直接连接并抄读虚拟表的所有 OBIS、曲线与拉合闸！
2. **`OUTBOUND_CLIENT`（电表/DCU 主动连主站客户端）**：
   - 保持现有高性能共享 `NioEventLoopGroup` 连接池，每台表独立 TCP 连接主动连向外部 HES / 物联网网关，支持断线自动重连与周期心跳。
   - **可配置接入方言 (`TransportDialect`)**：
     - `NONE`：建立 TCP 连接后不发私有头，直接等待主站下发标准 DLMS AARQ / SNRM。
     - `DLMS_DATA_NOTIFICATION`：连接建立后发送标准 Wrapper `DataNotification (0x0F)` 携带表号注册帧。
     - `ASCII_TEMPLATE`：按自定义文本模板发送登录/心跳（如 `LOGIN:{ADDR}\r\n`、`DRLI;{ADDR}`）。
     - `CUSTOM_HEX_TEMPLATE`：按自定义 Hex 模板发送，支持 `{ADDR_ASCII}`、`{ADDR_HEX}`、`{ADDR_LEN_HEX}`（自动计算字节长度，比原版更省心！）。

> [!NOTE]
> **私有主站联调的无缝兼容方式**：可在本地私有目录（已加入 `.gitignore`，不提交进开源仓库）编写轻量脚本，从外部主站数据库只读查出表号与 PLC 拓扑后，组装成 MeterTwin 标准请求调用 `POST http://127.0.0.1:8090/api/import/bundle`；登录帧配置保存为自定义方言模板即可，兼顾开源中立与内部联调效率。

---

### 3. 虚拟集中器（DCU / Collector）可视化拓扑子系统

不再依赖外部只读快照，DCU 与下挂关系成为独立持久化的 SQLite `dcus` / `dcu_children` 实体：

- **UI 直接可视化管理**：
  - 支持「＋ 新建虚拟 DCU」：设置集中器逻辑地址、所属通道（支持连向主站或绑定本地监听端口）、自身规约模板、网关路由封装方式。
  - **一键管理下挂从表**：支持直接新建下挂表，或将已有虚拟表批量挂载/解绑到某台 DCU 下，设置子表路由地址（ASCII 表号或 2 字节短地址 Hex）。
- **可插拔网关透传封装（`GatewayEnvelopeMode`）**：
  - `WRAPPER_GATEWAY_E6_E7`：Wrapper 载荷首字节 `0xE6`（下行：`[0xE6][NetId 1B][AddrLen 1B][ChildAddr][InnerPDU]`）/ `0xE7`（上行透传应答及主动告警透传上报）。
  - `WRAPPER_SAP_ROUTING`：无私有头，直接按 Wrapper 头中的 `Server SAP (wPort)` 将请求分发给不同子表，`Server SAP = 1` 由集中器自身响应。

---

### 4. `Protocol Explorer (Ctrl+K)` 多规约字典与调测闭环子系统

这是 MeterTwin 吸引开源社区的核心杀手锏功能，通过顶栏搜索按钮或全局快捷键 **`Ctrl + K` / `Cmd + K`** 在任意页面随时唤起。

#### (1) 统一词条数据模型（`CatalogItem`）

```typescript
export interface CatalogItem {
  protocol: 'DLMS_COSEM' | 'EDMI_CMD' | 'ANSI_C12';
  code: string;            // DLMS: "1.0.1.8.0.255" | EDMI: "F059" | ANSI: "ST-023"
  hexCode: string;         // DLMS: "01 00 01 08 00 FF"
  standardCode?: string;   // DLMS 标准写法: "1-0:1.8.0*255"
  nameZh: string;          // "正向有功总电能"
  nameEn: string;          // "Active energy import (+A) total"
  category: string;        // "energy" | "instantaneous" | "demand" | "profile" | "event" | "control" | "firmware" | "security" | "prepay"
  classId?: number;        // DLMS COSEM Class ID, 如 3
  className?: string;      // 如 "Register (GXDLMSRegister)"
  defaultAttr?: number;    // 默认读取属性索引, 如 2
  dataType: string;        // 如 "double_long_unsigned"
  scaler?: number;         // 如 -2
  unitCode?: number;       // 如 30
  unitSymbol?: string;     // 如 "Wh"
  defaultValue?: string;
  source: 'STANDARD' | 'VENDOR' | 'CUSTOM';
  vendorTag?: string;
}
```

#### (2) 全格式智能检索算法
用户输入任意字符串 `q` 时，后端/前端联合匹配：
1. **6 字节 Hex 自动归一化**：若去掉空格/横杠/0x 前缀后匹配 `^[0-9A-Fa-f]{12}$`（如 `01 00 01 08 00 FF` 或 `0100010800ff`），自动逐字节转十进制得到 `1.0.1.8.0.255`，并在搜索栏顶部显著标记：`已自动识别报文 Hex → OBIS 1.0.1.8.0.255`。
2. **蓝皮书标准格式归一化**：输入 `1-0:1.8.0*255` 或 `1-0:1.8.0`（省略 A/B/F 段简写码如 `1.8.0`），自动补齐匹配 `1.0.1.8.0.255`。
3. **协议枚举反查**：输入 `class 7`、`class 70`、`unit 30`、`tag 0x06`、`ST-023`、`F059` 或中英文词（如 `voltage`、`电压`、`disconnect`、`拉合闸`）均可精准命中。

#### (3) IEC 62056-6-1 OBIS 六段语法实时拆解器（`ObisSyntaxParser`）
只要搜索框中的输入能解析为 6 个 `0..255` 整数（即使不在任何静态词库中），立即生成结构化语法解释卡片：
- **Group A（介质 Media）**：`0`=抽象对象 (Abstract)、`1`=电力 (Electricity)、`7`=燃气 (Gas)、`8`=水 (Water) 等。
- **Group B（通道 Channel）**：`0`=无特定通道、`1..64`=测量通道号、`128..199`=厂商私有通道。
- **Group C（物理量 Physical Quantity）**：按介质精准映射，如电力下 `1/2`=正反向有功功率、`3/4`=正反向无功、`5..8`=四象限无功、`9/10`=视在、`13`=功率因数、`14`=频率、`21/41/61`=A/B/C 相有功、`31/51/71`=A/B/C 相电流、`32/52/72`=A/B/C 相电压、`91`=零线电流、`96`=服务与状态信息、`97`=错误/告警、`98`=冻结账单列表、`99`=负荷曲线记录；`128..199` 明确标注为 **厂商自定义物理量 (Manufacturer Specific)**。
- **Group D（处理方式 Processing）**：`6`=最大需量、`7`=当前瞬时值、`8`=时间积分累计电量、`29`=时间积分区间值等。
- **Group E（费率 / 谐波细项）**：`0`=总计 (Total)、`1..8`=费率 T1..T8（或在电压/电流瞬时量下提示第 N 次谐波）、`128..254`=厂商子项。
- **Group F（历史账期 Billing Period）**：`255`=当前最新值、`0..12`=第 N 历史结算周期数据。

#### (4) COSEM Class 属性/方法透视 +「所查即所测」四步闭环
选中任一条目后，右侧详情区提供：
1. **接口类结构表**：列出该 `Class ID` 的全部 `Attribute 1..N`（名称、类型、读写权限说明）与 `Method 1..M`（如 `Class 70 DisconnectControl` 的 `Method 1: remote_disconnect`, `Method 2: remote_reconnect`），以及 `Scaler / Unit` 换算公式展示。
2. **当前选中表计实时状态**：若工作台当前选中了某台虚拟表，实时展示该表此项的当前计算值（如 `1234.50 kWh (原始值 123450, scaler=-2, Wh)`）以及是否被 Override 接管。
3. **一键接管改值 / 故障注入**：点击按钮直接在当前弹窗内锁定该表该 OBIS 的返回值或注入异常（`UndefinedObject`、`ReadWriteDenied`、`HardwareFault`、`Timeout`、`Delay`），即时生效。
4. **一键生成测试请求报文**：点击「复制 Get-Request Hex」，调用 Gurux `GXDLMSClient` 实时生成读取该 `ClassId + OBIS + AttrIndex` 的标准 DLMS Wrapper 请求报文 Hex（支持复制纯 PDU 或带 Wrapper 头的完整 TCP 帧），可直接粘贴到外部调试工具验证。

---

### 5. 零门槛档案与词库导入导出子系统

统一设计 **`ImportExportModal`** 弹窗，包含 4 个标签页：

1. **快速粘贴建表（Quick Paste）**：
   - 多行文本框（支持换行、逗号、分号、Tab 分隔，直接从 Excel 或 SQL 查询结果粘贴一列表号），选择目标通道、规约模板（如 `STD_LLS`）、初始用电画像（或随机混排），一键批量入库。
2. **CSV 拖拽导入（支持列映射与增量 Diff）**：
   - 标准 CSV 模板列定义（除 `logical_addr` 外全部可选，缺省使用所选默认模板）：
     ```csv
     logical_addr,name,channel_id,template_id,auth_level,lls_password,system_title,block_cipher_key,auth_key,dcu_addr,persona,base_kwh
     100000001,Demo Single-Phase #1,ch-local-listener,STD_NONE,NONE,,,,,RESIDENTIAL,125.40
     100000002,Demo HLS Three-Phase,ch-local-listener,STD_HLS,HLS_GMAC,,4D54574E30303031,000102030405060708090A0B0C0D0E0F,D0D1D2D3D4D5D6D7D8D9DADBDCDDDEDF,,COMMERCIAL,3420.00
     200000001,PLC Child Meter #1,,STD_LLS,LLS,12345678,,,,DCU-90001,RESIDENTIAL_PV,88.10
     ```
   - 上传后先调用 `/api/import/csv/preview` 返回预览结果（`新增台数`、`更新已有台数`、`自动创建/挂载 DCU 数`、`格式错误行提示`），用户确认后一键提交。
3. **沙盘工程包（`.metertwin.json`）导入 / 导出**：
   - 将当前完整环境（`channels + meters + dcus + simStates + customCatalogItems`）打包为单个格式化 JSON 文件下载，或导入恢复（支持 `合并模式 Merge` 与 `覆盖替换模式 Replace`）。
4. **自定义规约词库导入（Custom Catalog）**：
   - 支持拖拽导入厂商扩展 OBIS JSON 或 CSV（`protocol,code,name_zh,name_en,category,class_id,attr_index,data_type,scaler,unit_code,default_value`），持久化至 SQLite `custom_catalog_items` 表，在 `Protocol Explorer (Ctrl+K)` 中立即可搜。

---

### 6. React 前端架构与 Tauri v2 桌面端（Sidecar + 系统托盘）设计

#### (1) React + TypeScript + Tailwind 前端视觉与交互规范
- **双主题无缝切换**：保留并精进极受好评的 **Linear 极简日间** 与 **暗黑数字孪生（Dark Digital Twin）** 两套 CSS 变量主题。
- **中 / 英双语（`zh-CN` / `en-US`）一键切换**：所有导航、KPI、按钮、工况名称、故障类型及内置词库均支持中英文即时切换，消除海外 GitHub 用户的使用门槛。
- **单屏高密度工作台布局**：
  - **顶栏**：品牌 Logo + 主视图切换（`电表沙盘 Meters` / `虚拟集中器 DCUs` / `连接通道 Channels`） + 中央醒目的 **`🔍 搜索 OBIS / 规约词典 (Ctrl+K)`** 搜索框按钮 + 右侧工具区（`导入/导出`、`压测模式 TPS/P95`、`中/EN`、`主题切换`、`WS 状态灯`）。
  - **主分栏**：左侧为 KPI 仪表条 + 多维过滤器 + 勾选批量操作浮动栏 + 电表矩阵列表；右侧为选中电表或 DCU 从表的 **数字孪生仿真舱（5 大子面板：实时表盘、整表工况与业务联动、24h 曲线与冻结、告警事件与主动上报、自定义规则 & 报文解码 & 实时通信日志）**。

#### (2) Tauri v2 桌面端与 Java Sidecar 生命周期流程

```mermaid
sequenceDiagram
    participant User as 用户 (Windows / macOS)
    participant Tauri as Tauri v2 外壳 (Rust)
    participant Engine as Java 17 Sidecar (内嵌 jlink JRE)
    participant Tray as 系统右下角托盘

    User->>Tauri: 双击启动 MeterTwin.exe
    Tauri->>Tauri: 探测空闲本地管理端口 (默认 18090) 与用户数据目录 (%APPDATA%/MeterTwin/data)
    Tauri->>Engine: CREATE_NO_WINDOW 静默启动 jre/bin/java -jar metertwin-core.jar --server.port=18090
    loop 健康检查 (每 150ms, 超时 15s)
        Tauri->>Engine: GET http://127.0.0.1:18090/api/system/health
    end
    Engine-->>Tauri: 200 OK (Engine Ready)
    Tauri->>User: WebView2 原生窗口展示完整工作台
    User->>Tauri: 点击窗口右上角 "×" 关闭按钮
    Tauri->>Tray: 隐藏窗口至系统托盘 (后台 TCP 虚拟表持续在线不断连!)
    Tray->>User: 托盘气泡提示 & 右键菜单 ("打开主界面" / "在线电表: N 台" / "全部下线" / "退出 MeterTwin")
    User->>Tray: 点击 "退出 MeterTwin"
    Tauri->>Engine: POST /api/system/shutdown (优雅断开全部 TCP 会话并落盘配置)
    Tauri->>Engine: 确认子进程退出 (超时则兜底终止进程树)
    Tauri->>User: 彻底退出应用
```

---

## 四、核心 REST API 与 WebSocket 契约总览

| 领域 | 方法与路径 | 用途说明 |
| :--- | :--- | :--- |
| **系统与健康** | `GET /api/system/health` | 返回引擎状态、版本号、在线电表数、在线监听端口数（供 Tauri Sidecar 与托盘轮询） |
| **连接通道** | `GET / POST / PUT / DELETE /api/channels` | 增删改查双模通道（`OUTBOUND_CLIENT` / `INBOUND_SERVER`） |
| **连接通道控制** | `POST /api/channels/{id}/start` · `/stop` | 开启或停止 `INBOUND_SERVER` 本地监听端口 |
| **虚拟电表** | `GET / POST / PUT / DELETE /api/meters` | 电表档案 CRUD、批量生成（`/api/meters/batch-create`） |
| **电表会话控制** | `POST /api/meters/{id}/online` · `/offline` · `/heartbeat` | 单表或按通道批量上下线、手动触发心跳、状态微调（时钟偏移/拉合闸） |
| **虚拟集中器** | `GET / POST / PUT / DELETE /api/dcus` | 动态创建/修改/删除虚拟 DCU、绑定/解绑下挂 PLC 从表（`/api/dcus/{id}/children`） |
| **DCU 会话控制** | `POST /api/dcus/{id}/online` · `/offline` · `/heartbeat` | DCU 整机上下线与心跳触发 |
| **孪生仿真控制** | `GET / PUT /api/sim/meters/{addr}` | 读取/修改画像、整表工况、电量、曲线缺口、预付费、固件升级、单指标 Override 与主动事件推送 |
| **Protocol Explorer** | `GET /api/explorer/search?protocol=&q=&category=&meterAddr=` | 多格式检索词库 + 返回语法拆解结果（`codeBreakdown`）+ 附带指定虚拟表实时值 |
| **Protocol Explorer** | `GET /api/explorer/classes/{classId}` · `/enums` | 查询 COSEM Class 属性/方法详情、Unit 单位枚举表、DataType 标签表 |
| **Protocol Explorer** | `POST /api/explorer/build-request` | 生成指定词条的标准测试读取报文 Hex |
| **自定义词库** | `GET / POST / DELETE /api/explorer/custom-items` | 上传导入或管理用户/厂商自定义扩展词条 |
| **报文解码与抓包历史** | `POST /api/decoder/decode` · `GET / DELETE /api/logs` | 双向报文解码（自动注入双语词条名）与 SQLite 历史抓包日志多维检索（按表号/OBIS/级别/时间分页） |
| **通用导入导出** | `POST /api/import/quick-paste` · `/csv/preview` · `/csv/commit` | 剪贴板秒建表、CSV 拖拽预览与确认入库 |
| **沙盘工程包** | `GET / POST /api/workspace/bundle` | 整套沙盘工程 `.metertwin.json` 导出与导入（支持 `MERGE` / `REPLACE`） |
| **实时事件总线** | `WS /ws/events` | 实时推送电表/通道/DCU 状态变更、通信报文日志流、压测 TPS/P95 指标 |

---

## 五、分步实施计划（共 8 步，按步推进、每步可独立验收）

为了让整个改造过程稳扎稳打、随时可运行验证，后续动工时严格按以下 **8 个步骤** 顺序推进：

### Step 1：初始化 `d:\workspace\metertwin` 干净开源仓库、SQLite 存储底座与核心引擎脱敏迁移
- **实施内容**：
  1. 初始化 `d:\workspace\metertwin` 目录结构、`LICENSE`（GPL-2.0）、`.gitignore` 与 `core-engine/pom.xml`（引入 `spring-boot-starter-jdbc` 与 `org.xerial:sqlite-jdbc`）。
  2. 实现 `SqliteDatabaseInitializer`（自动创建 `data/metertwin.db`、启用 `WAL` 模式、执行 `db/schema.sql` 建表与索引）及异步微批抓包日志写入器 `PacketLogWriter`。
  3. 创建多规约基础 SPI（`ProtocolFamily`, `ProtocolSession`, `FrameReply`），将原工程成熟的数字孪生核心（物理走字 `MeterPhysicsEngine`、5 类用电画像、整表工况与单指标故障、曲线/日志本、预付费与固件升级、`VirtualDlmsServer`、`MiniE`、`PushNotificationCodec`、`LoadTestService`）迁移至 `io.metertwin.core`，**100% 清除所有厂商私有包名、特定主站名及内部硬编码痕迹**。
- **本步验收标准**：`mvn test` 编译零警告，SQLite `WAL` 库自动建表与读写单测通过，DLMS（NONE / LLS / HLS-GMAC）与 EDMI 核心会话单测全部通过，代码库全文检索零敏感词。

---

### Step 2：实现双模连接通道（主动上行 + 本地 TCP Server 监听）与可配置接入方言
- **实施内容**：
  1. 实现 `ChannelConfig` 与 `TransportDialect`（支持纯标准无登录帧、标准 `DataNotification`、ASCII 模板、带长度计算占位符的自定义 Hex 模板）。
  2. 重构 `OutboundTcpClient`（电表主动连主站）并全新实现 **`InboundTcpServer`**（虚拟表本地监听端口如 `4059`，支持按 Wrapper `Server SAP` 多表路由或默认表直连）。
  3. 更新 `StorageService` 首次启动种子数据为通用的 **开箱 Demo 沙盘**（1 个本地 `4059` 监听通道 + 1 个示例上行通道 + 3 台不同安全等级样表）。
- **本步验收标准**：编写集成测试验证：① Gurux 客户端直连本地 `InboundTcpServer` 端口可直接抄通时钟、电量、曲线与拉合闸（完全无需外部主站）；② `OutboundTcpClient` 主动连接模拟主站并发送各类方言登录/心跳帧均正常。

---

### Step 3：实现虚拟 DCU 可视化 CRUD 与通用档案导入导出引擎
- **实施内容**：
  1. 基于 SQLite `dcus` / `dcu_children` 表重构 `DcuTopologyService`：摆脱对旧快照文件的依赖，支持 REST API 动态新建/编辑/删除 DCU、挂载/解绑下挂从表，支持 `0xE6/0xE7` 信封透传与 `Wrapper SAP` 路由两种网关模式，首次启动默认种子自带 1 台演示 DCU 及 2 台下挂表。
  2. 实现 `QuickPasteImporter`（剪贴板文本批量建表）、`CsvArchiveImporter`（CSV 解析、增量 Diff 预览、自动绑定 DCU 关系）以及 `WorkspaceBundleService`（`.metertwin.json` 全量沙盘导入导出）。
  3. 提供 `examples/sample-meters-import.csv` 示例文件（并支持在本地私有目录通过一行命令调用 `/api/workspace/bundle` 导入外部主站档案）。
- **本步验收标准**：通过集成测试验证 DCU 动态增删从表与网关透传抄读、CSV 预览与导入幂等性、以及整套沙盘工程包的导出恢复闭环。

---

### Step 4：构建 `Protocol Explorer` 多规约词典引擎、OBIS 六段语法解析器与报文构造器
- **实施内容**：
  1. 整理内置双语标准词库资源：`dlms-iec-standard.json`（中英双语蓝皮书核心 OBIS）、`dlms-cosem-classes.json`（核心 COSEM Class 属性/方法表 + Unit 单位码 + DataType 标签表）、`edmi-registers.json` 与 `ansi-c1219-tables.json`（常用 ANSI C12.19 标准表词条，验证多规约架构）。
  2. 实现 `ObisSyntaxParser`（IEC 62056-6-1 `A-B:C.D.E*F` 六段码中英双语实时语法拆解，含厂商私有段识别）及多格式归一化搜索引擎（自动把 `01 00 01 08 00 FF` 或 `1-0:1.8.0*255` 转为标准码检索）。
  3. 实现 `ExplorerController`：联合返回词库匹配、六段语法拆解、当前选中虚拟表实时仿真值、自定义词库导入接口，以及 `build-request` 标准读取报文 Hex 生成器。
  4. 升级 `DlmsFrameDecoderService`，使解析出的每条报文自动附带词库中英名称映射。
- **本步验收标准**：单元测试覆盖 Hex OBIS 转换、未知冷门 OBIS 六段语法拆解、生成的 `Get-Request` Hex 帧可直接发回给 `VirtualDlmsServer` 并成功拿到 `Get-Response` 应答。

---

### Step 5：搭建 React + TypeScript + Tailwind 前端底座、双语双主题与主沙盘界面
- **实施内容**：
  1. 初始化 `web-ui/`（Vite 6 + React 19 + TypeScript + Tailwind CSS v4 + Zustand + Lucide Icons）。
  2. 建立 Linear 极简日间 / 暗黑数字孪生双主题视觉系统与 `zh-CN` / `en-US` 国际化切换机制。
  3. 实现 REST + WebSocket 实时状态同步层、顶栏导航、连接通道管理弹窗（新建/启停本地 TCP 监听端口或主动上行目标）、KPI 统计条、多维筛选器、电表沙盘矩阵表格、新建/编辑电表弹窗与批量浮动操作栏。
- **本步验收标准**：`npm run build` 零类型错误，前端连接后端可完整操作通道启停、虚拟表增删改、批量换画像/设工况与实时状态刷新，中英文与亮暗主题切换流畅。

---

### Step 6：实现数字孪生仿真舱、DCU 拓扑管理、导入导出向导与 `Ctrl+K` Protocol Explorer 前端
- **实施内容**：
  1. 完成右侧 **数字孪生仿真舱** 全部 5 大交互面板（实时表盘点击直改工程值 + 单指标异常下拉、整表工况 + 预付费/限流/固件升级联动、24h SVG 负荷曲线 + Class 7 冻结表预览、事件触发与主动 Push 上报、自定义规则 + 报文双向解码器 + 实时通信日志流）。
  2. 完成 **虚拟 DCU 拓扑视图**（可视化新建 DCU、管理下挂从表、分表日志过滤）。
  3. 完成 **导入 / 导出向导弹窗**（剪贴板粘贴、CSV 拖拽预览确认、沙盘 JSON 导入导出、自定义词库上传）。
  4. 完成全局 **`Protocol Explorer (Ctrl+K)` 弹窗**：支持多规约 Tab、Hex/OBIS 实时搜索、顶部六段码语法拆解可视化卡片、COSEM Class 属性/方法详情抽屉、当前表实时值对比、一键接管改值、一键复制读取报文 Hex，以及通信日志中点击任意 OBIS 直接跳转联动。
- **本步验收标准**：全链路前端交互闭环跑通，按键 `Ctrl+K` 可秒开词典完成“粘贴 Hex 查定义 → 看表实时值 → 一键改值/注错 → 复制测试报文解码验证”。

---

### Step 7：Web 单包联编、Docker 容器化与 Tauri v2 桌面端（Sidecar + 托盘 + 免装 Java `.exe`）封装
- **实施内容**：
  1. 编写 `scripts/build-web-jar.ps1` 与多阶段 `Dockerfile` / `compose.yaml`，支持一键打出内嵌最新 React 前端的单个 Spring Boot Jar 及轻量 Docker 镜像。
  2. 初始化 `src-tauri/`（Tauri v2）：实现 Rust 侧空闲端口探测、内嵌 `jlink` JRE Sidecar 无黑框拉起、`/api/system/health` 握手、窗口关闭最小化至系统托盘（托盘菜单实时显示在线表数与快捷下线/退出）、退出时优雅清理 Java 进程。
  3. 编写 `scripts/build-desktop-exe.ps1`，使用本机 JDK 17 `jlink` 自动裁剪最小运行时（包含 `java.sql` 以支撑 SQLite JDBC）并调用 Tauri 打包产出免装 Java 的桌面应用。
- **本步验收标准**：Web 单 Jar 模式与 Tauri 桌面端模式均可独立启动运行，关闭桌面窗口可缩入系统托盘保持 TCP 虚拟表在线不断连，彻底退出无残留后台进程。

---

### Step 8：开源文档、示例集与 GitHub Actions 自动化发布收尾
- **实施内容**：
  1. 编写高质量英文主文档 `README.md` 与中文文档 `README.zh-CN.md`（包含特性矩阵、架构图、`GXDLMSDirector` 30 秒直连上手教程、CSV 导入规范、Tauri 桌面版与 Docker 部署指南）。
  2. 补齐 `.github/workflows/release.yml`（自动化构建测试、Windows `.exe` / macOS `.dmg` 与 Docker 镜像流水线）与轻量 CLI/MCP 调用说明，执行全量端到端回归检查。
- **本步验收标准**：全新克隆仓库后无需任何外部私有环境即可一键构建、全部自动化测试 100% 通过，达到直接推送到 GitHub 开源发布的完成度。
