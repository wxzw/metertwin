# MeterTwin 虚拟 STS Token 加密机与预付费全链路闭环设计文档

> **文档编号**：`MT-DES-HSM-001`  
> **关联系统**：`售电主站 (HES / Vending)`（主站 / 预付费售电管理平台） ↔ `MeterTwin Virtual HSM`（虚拟加密机） ↔ `MeterTwin Virtual Meter`（DLMS 数字孪生电表）  
> **参考国际标准**：`IEC 62055-41`（STS 应用层协议）、`IEC 62055-51`（STS 物理/传输层）、`IEC 62056-6-1 / 6-2`（DLMS/COSEM Class 111~115 预付费与 Token 网关）  
> **文档目的**：为在无物理硬件加密机（HSM / Security Module）的研发与测试环境下，完整支撑 **售电主站 电表重置（清零 / 清窃电 / 换密钥 / 功率限流）与日常售电充值生成 20 位标准 STS Token，并下发至虚拟电表真实验签执行** 提供可落地、可长期查阅的架构与协议规范。

---

## 一、背景痛点与设计目标

### 1.1 核心痛点
在预付费业务测试（如 **售电主站 (HES / Vending)** 售电与设备管理流程）中，售电系统本身不直接持有根密钥计算 Token，所有**电表重置**与**购电充值**操作均需调用外部硬件加密机（如 Prism TSM250 / STS600 安全模块或前置加密服务）：

1. **无硬件依赖阻塞联调**：开发、自动化回归与本地沙盘环境缺少物理加密机，或多人共享一台测试加密机导致端口争抢、网络不通。
2. **“先重置、后出码”存在严格密钥状态耦合**：
   - 当 售电主站 对电表执行**重置操作**（如出厂密钥初始化、供电组 `SGC` 过户、费率索引 `TI` 变更、密钥版本 `KRN` 升级、或 `TID` 防重放计数器翻转重置）时，加密机需使用**旧密钥**加密生成两组 20 位换密钥码（`KCT1` + `KCT2`），内嵌**新解码密钥**。
   - 重置完成后，售电主站 再次发起购电充值时，必须使用**新密钥**生成 20 位充值 Token。若仅用“固定假数字串”打桩，无法验证 售电主站 在重置前后的密钥状态同步、失败回滚与电表侧承接逻辑。
3. **电表侧缺乏真实解密与防重放校验**：MeterTwin 现有的 [MeterSimulationService.java](../core-engine/src/main/java/io/metertwin/core/sim/MeterSimulationService.java) 仅截取数字串尾号模拟随机充值金额，尚不支持按 `IEC 62055-41` 解密识别**重置类 Token**、校验 `CRC-16` 与 `TID` 防重放。

### 1.2 设计目标
1. **对 售电主站 零侵入伪装**：提供 **Netty TCP 指令服务（兼容标准 Prism TSM250 / STS600 帧格式）+ HTTP REST JSON 接口** 双模接入，并预留自定义协议扩展 SPI；售电主站 仅需将加密机地址指向 MeterTwin 即可走通全流程。
2. **标准 `IEC 62055-41` 纯软件算法内核**：基于 Java 17 标准密码库实现 `DKGA02` 单表密钥派生、`EA07`（64-bit DES/STA）加解密、16 位浮点电量编码、`CRC-16` 校验与 66-bit 转 20 位十进制 Token 编解码（预留 `EA11` 128-bit AES/MISTY1 扩展）。
3. **全业务指令覆盖**：
   - **重置与管理类（Class 2）**：余额清零（`Clear Credit`）、清除防窃电/开盖状态（`Clear Tamper`）、密钥重置/过户/TID 归零（`Key Change KCT1 & KCT2`）、最大功率限流设置（`Set Max Power Limit`）。
   - **购电充值类（Class 0）**：电量/金额充值（`Credit Transfer`）。
   - **诊断测试类（Class 1）**：电表自检测试码（`Initiate Meter Test`）。
4. **端到端数字孪生闭环**：升级 [VirtualDlmsServer.java](../core-engine/src/main/java/io/metertwin/core/protocol/dlms/VirtualDlmsServer.java) 支持 COSEM `Class 115 (Token Gateway, 0.0.19.40.0.255)` 的 `ACTION enter(token)` 与 `SET Attr#2`，在电表侧完成真实解密、`TID` 防重放、`KCT1+KCT2` 双步换密钥、清零拉闸、清窃电复归及充值合闸。
5. **可视化工作台与异常注入**：提供 Web UI 虚拟加密机控制台，支持**手动算码**、**20 位 Token 反向解密诊断器**、**售电主站 调用实时报文审计**，以及**加密机超时/错码/过期故障注入**（测试 售电主站 冲正与事务回滚）。

---

## 二、总体架构与全链路时序设计

### 2.1 模块分层架构图

```mermaid
flowchart TB
    subgraph External["外部业务系统"]
        售电主站_VEND["售电主站 (HES / Vending) 售电/管理模块 (HSM Client)"]
        售电主站_HES["售电主站 (HES / Vending) 采集主站 HES (DLMS Client)"]
    end

    subgraph MeterTwin["MeterTwin 核心引擎与工作台"]
        UI["Web UI 虚拟加密机控制台 (算码台 · Token反解器 · KMF密钥库 · 审计流)"]

        subgraph HsmSubsystem["新增：虚拟加密机子系统 (io.metertwin.core.hsm)"]
            TcpAdapter["Netty TCP 加密机服务端 (PrismSts600TcpServer, 默认端口 9060)"]
            RestAdapter["HTTP REST 加密机接口 (/api/hsm/v1/*)"]
            CustomSpi["HsmProtocolCodec SPI (可扩展厂商私有 TLV / SOAP 方言)"]
            FaultInj["HSM 故障注入器 (超时不回 / 非法SGC / 坏CRC废码 / 重复TID)"]
            HsmService["VirtualHsmService (业务编排 · 审计记录 · 状态同步)"]
            CryptoCore["StsCryptoEngine (DKGA02 密钥派生 · EA07 加解密 · 66-bit 编解码)"]
            KmfRepo[("SQLite: hsm_config / hsm_supply_keys / hsm_audit_logs")]
        end

        subgraph MeterSubsystem["升级：虚拟电表预付费与 DLMS 子系统"]
            DlmsGw["VirtualDlmsServer (COSEM Class 115 TokenGateway 0.0.19.40.0.255)"]
            MeterSts["MeterSimulationService (Token 解密验签 · TID 滑动窗口 · KCT 双步状态机)"]
            PrepayModel["PrepayState (余额 · 继电器 · 窃电锁存 · SGC/TI/KRN/DK)"]
            Clock["VirtualClockService (统一提供 TID 时间基准)"]
        end
    end

    售电主站_VEND -->|"1a. TCP 指令 (TR/CM/KC/SM?)"| TcpAdapter
    售电主站_VEND -->|"1b. HTTP POST JSON"| RestAdapter
    CustomSpi -.-> TcpAdapter
    TcpAdapter --> FaultInj --> HsmService
    RestAdapter --> FaultInj
    UI <-->|"HTTP / WS (HSM_AUDIT)"| RestAdapter
    HsmService <--> CryptoCore
    HsmService <--> KmfRepo
    Clock --> HsmService
    Clock --> MeterSts

    售电主站_HES -->|"2. DLMS ACTION/SET 下发 20 位 Token"| DlmsGw
    DlmsGw --> MeterSts
    MeterSts <--> CryptoCore
    MeterSts <--> PrepayModel
```

### 2.2 “售电主站 重置 -> 正常生成充值 Token -> 下发电表”全闭环时序

```mermaid
sequenceDiagram
    autonumber
    participant 售电主站 as 售电主站 (HES / Vending) 系统
    participant HSM as MeterTwin 虚拟加密机
    participant Meter as MeterTwin 虚拟电表 (0.0.19.40.0.255)

    Note over 售电主站,Meter: 阶段一：售电主站 执行电表重置（密钥重置/过户 KC 或 清零/清窃电 CM）
    alt 场景 A：密钥/档案重置 (Key Change, 如出厂态重置或变更 SGC/TI/KRN/TID归零)
        售电主站->>HSM: 请求 KC (DRN, Old[SGC,TI,KRN,KT], New[SGC,TI,KRN,KT], RO=1)
        HSM->>HSM: DKGA02 派生 Old_DK 与 New_DK，用 Old_DK 加密封装新密钥高低位
        HSM-->>售电主站: 返回 KCT1 (20位) + KCT2 (20位)
        售电主站->>Meter: DLMS ACTION/SET 下发 KCT1
        Meter-->>售电主站: Status=KCT1_ACCEPTED_WAIT_KCT2 (暂存高32位新密钥)
        售电主站->>Meter: DLMS ACTION/SET 下发 KCT2
        Meter->>Meter: 拼合校验 New_DK 成功，原子切换 SGC/TI/KRN，RO=1 清空历史 TID
        Meter-->>售电主站: Status=ACCEPT (密钥与防重放窗口重置完成)
    else 场景 B：业务状态重置 (Clear Credit 余额清零 / Clear Tamper 清窃电)
        售电主站->>HSM: 请求 CM (DRN, SGC, TI, KRN, SubClass=CLEAR_CREDIT / CLEAR_TAMPER)
        HSM->>HSM: 用当前 DK 加密生成管理类 20 位 Token (含当前 TID)
        HSM-->>售电主站: 返回管理重置 Token (20位)
        售电主站->>Meter: DLMS ACTION/SET 下发重置 Token
        Meter->>Meter: 解密校验 CRC & TID -> 余额清零拉闸 或 解除窃电锁存告警
        Meter-->>售电主站: Status=ACCEPT
    end

    Note over 售电主站,Meter: 阶段二：重置完成后，售电主站 正常发起售电充值出码
    售电主站->>HSM: 请求 TR (DRN, New[SGC,TI,KRN], Amount=100.0 kWh)
    HSM->>HSM: 按重置后的新参数派生 New_DK，编码 16-bit 浮点电量 + 递增 TID + CRC16
    HSM-->>售电主站: 返回标准 20 位充值 Token (如 4829-1038-5726-1940-2851)
    售电主站->>Meter: DLMS ACTION/SET 下发 20 位充值 Token
    Meter->>Meter: 用 New_DK 解密成功 -> 校验 TID 未重放 -> 增加余额/电量并自动合闸
    Meter-->>售电主站: Status=ACCEPT (充值闭环完成)
```

---

## 三、IEC 62055-41 (STS) 算法与密钥体系规范

### 3.1 核心密码学参数词典

| 缩写 | 标准名称 | 格式与取值范围 | 业务作用 |
| :--- | :--- | :--- | :--- |
| **DRN** | Decoder Reference Number | 11 位或 13 位十进制数字（末位为 Luhn 校验位） | 电表唯一预付费表号（通常与电表逻辑地址/资产号绑定） |
| **IIN** | Issuer Identification Number | 6 位（默认 `600727` 对应 11 位 DRN）或 4 位（对应 13 位 DRN） | 发卡方标识，与 DRN 拼成 17 位标准 `PAN` |
| **SGC** | Supply Group Code | 6 位数字（`000000`~`999999`） | 供电局/售电组编码，决定使用哪把售电根密钥 `VK` |
| **KRN** | Key Revision Number | 1 位数字（`1`~`9`） | 供电组根密钥版本号 |
| **TI** | Tariff Index | 2 位数字（`01`~`99`） | 电表费率索引号（参与密钥派生，必须与表内一致） |
| **KT** | Key Type | `0`=DITK(初始化), `1`=DDTK(出厂默认), `2`=DUTK(一表一密), `3`=DCTK(公共) | 控制密钥派生策略；现场正式运行为 `2 (DUTK)`，出厂态常为 `1 (DDTK)` |
| **VK** | Vending / Supply Group Key | 64-bit（16 Hex，`EA07`）或 128-bit（32 Hex，`EA11`） | 存储在虚拟加密机 KMF 密钥库中的供电组主密钥 |
| **DK** | Meter Decoder Key | 64-bit（16 Hex，`EA07`） | 单表专用解码密钥，由 `VK` + 表档案经 `DKGA02` 派生 |
| **TID** | Token Identifier | 24-bit 无符号整数（`0` ~ `16,777,215` 分钟，约 31.9 年） | 自基准日（`1993-01-01` 或 `2014-01-01` UTC）起的分钟数，用于防重放 |

### 3.2 单表解码密钥派生规范（`DKGA02`）

1. **模式 `KT = 1`（`DDTK` 出厂默认密钥态）**：
   - 不与 `SGC` 绑定，所有处于出厂态的电表使用相同的 64-bit 默认密钥（可在 KMF 中配置全局 `DDTK_HEX`，默认内置标准测试密钥 `0x5A5A5A5A5A5A5A5A`），专门用于测试 **售电主站 新装表首次密钥初始化重置（`DDTK -> DUTK`）**。
2. **模式 `KT = 2`（`DUTK` 一表一密正式态，`DKGA02` 标准派生）**：
   - **构造 64-bit `PAN Block`（16 个 BCD 半字节）**：
     - 11 位 DRN：`IIN(6位, 600727)` + `DRN前10位(去掉末位Luhn)` -> 16 位数字 -> 按 BCD 编码为 8 字节 `PAN_BLOCK`。
     - 13 位 DRN：`IIN(4位, 0000)` + `DRN前12位(去掉末位Luhn)` -> 16 位数字 -> 按 BCD 编码为 8 字节 `PAN_BLOCK`。
   - **构造 64-bit `Control Block`（16 个 BCD 半字节）**：
     - 拼接：`KT(1位)` + `SGC(6位)` + `TI(2位)` + `KRN(1位)` + `Padding(6位, 由VK低位或0xF填充)` -> 8 字节 `CTRL_BLOCK`。
   - **DES 派生计算**：
     - 输入块 `DATA = PAN_BLOCK XOR CTRL_BLOCK`；
     - 使用供电组主密钥 `VK` 执行单块 64-bit `DES/ECB/NoPadding` 加密：`RAW_DK = DES_ENC(VK, DATA)`；
     - 按奇校验（Odd Parity）修正每字节最低位（或保持 56-bit 有效位一致），输出该表的 64-bit `Decoder Key (DK)`。

### 3.3 66-bit STS Token 明文帧结构与类型定义

每个标准 20 位 STS Token 解码后均为 **66 bits**：最高 2 位为 `Class (0~3)`，低 64 位为加密载荷块。`CRC-16`（多项式 `0x8005` / 反射 `0xA001`，初值 `0xFFFF`）对前 **50 bits**（`2-bit Class` + `48-bit 数据域`，按大端 7 字节右对齐或标准 STS 比特流顺序）计算得出。

#### 1) Class `0`：购电充值类 Token（Credit Transfer）
| 比特位 (`b65..b0`) | 字段 | 宽度 | 说明 |
| :--- | :--- | :--- | :--- |
| `b65..b64` | `Class` | 2 bits | 固定 `00` (`Class 0`) |
| `b63..b60` | `SubClass` | 4 bits | `0000` = 电表购电 (`Electricity`)，`0001` = 水，`0010` = 气，`0011` = 时间/金额 |
| `b59..b56` | `RND` | 4 bits | 4-bit 随机混淆盐值（防止相同分钟相同金额产生完全一致的 Token） |
| `b55..b32` | `TID` | 24 bits | 距基准年（如 `2014-01-01 00:00:00Z`）的分钟偏移量 |
| `b31..b16` | `Amount` | 16 bits | STS 16-bit 浮点转账值（高 2 位指数 $e$，低 14 位尾数 $m$，基本单位 `0.1 kWh` 或 `0.01 元`） |
| `b15..b0` | `CRC-16` | 16 bits | 前 50 bits 的 `CRC-16` 校验码 |

**16-bit 浮点电量编解码公式（IEC 62055-41）**：
设整数刻度值 $V = \text{round}(\text{Units} \times 10)$（单位 `0.1 kWh`）：
$$V(e, m) = \begin{cases} m, & e = 0 \\ 10^e \cdot m + \sum_{i=1}^{e} 16384 \cdot 10^{i-1}, & e \in \{1, 2, 3\} \end{cases}$$
最大可单笔表达 `1,820,442.3 kWh`，精确可逆。

#### 2) Class `2`：常规重置与管理类单码 Token（清零 / 清窃电 / 限流）
| 比特位 (`b65..b0`) | 字段 | 宽度 | 取值定义 |
| :--- | :--- | :--- | :--- |
| `b65..b64` | `Class` | 2 bits | 固定 `10` (`Class 2`) |
| `b63..b60` | `SubClass` | 4 bits | `0000` (`0`) = **设置最大功率限流 (`Set Max Power Limit`)**<br>`0001` (`1`) = **余额清零重置 (`Clear Credit`)**<br>`0010` (`2`) = 设置费率 (`Set Tariff Rate`)<br>`0101` (`5`) = **清除窃电/开盖状态 (`Clear Tamper Condition`)** |
| `b59..b56` | `RND` | 4 bits | 4-bit 随机盐值 |
| `b55..b32` | `TID` | 24 bits | 24-bit 防重放分钟时间戳 |
| `b31..b16` | `Data / Reg` | 16 bits | - `Clear Credit`：`0x0000`（清空电表全部信用寄存器）<br>- `Clear Tamper`：`0x0000`（复位窃电锁存）<br>- `Set Max Power Limit`：同上 16-bit 浮点编码（单位 `1 W` -> 转换为电表 `kW` 限流阈值） |
| `b15..b0` | `CRC-16` | 16 bits | 前 50 bits 的 `CRC-16` 校验码 |

#### 3) Class `2`：密钥重置双码 Token（`Key Change Token 1 & 2`）
> **关键机制**：`KCT1` 与 `KCT2` 均使用电表**重置前的旧密钥（`Old DK`）**进行加密，载荷中携带**新密钥（`New DK`）**的高 32 位与低 32 位，无 `TID` 字段（因此即使电表时钟或 `TID` 错乱也能强制重置恢复！）。

- **`KCT1`（SubClass = `0011` = `3`）**：
  - `b65..b64` = `10` (`Class 2`)，`b63..b60` = `0011` (`SubClass 3`)
  - `b59` = `RO`（Key Rollover 标志：`1` = **强制清空电表历史 TID 防重放记录**，`0` = 保留）
  - `b58` = `RES` (`0`)，`b57..b56` = `New KT`（新密钥类型 `0~3`）
  - `b55..b52` = `New KRN`（新密钥版本号 `1~9`），`b51..b48` = `KEN_HO` (`0x0`)
  - `b47..b16` = **`NKHO`（新 64-bit 解码密钥 `New DK` 的高 32 位）**
  - `b15..b0` = `CRC-16`
- **`KCT2`（SubClass = `0100` = `4`）**：
  - `b65..b64` = `10` (`Class 2`)，`b63..b60` = `0100` (`SubClass 4`)
  - `b59..b56` = `KEN_LO` (`0x0`)，`b55..b48` = **`New TI`（新费率索引 `1~99`，8-bit 无符号整数）**
  - `b47..b16` = **`NKLO`（新 64-bit 解码密钥 `New DK` 的低 32 位）**
  - `b15..b0` = `CRC-16`

### 3.4 加密与 20 位十进制编码流程（`EA07`）
1. **加密 64-bit 载荷**：提取低 64 位明文 `P64 = b63..b0`，使用目标 `DK` 执行 64-bit `EA07`（标准 DES 单块加密；同时支持切换纯表置换 `STA` 模式）：`C64 = DES_ENC(DK, P64)`。
2. **Class 位标准置换（Class-Bit Transposition）**：
   - 将高 2 位 `Class (b65, b64)` 与密文中的 `b28, b27` 互换位置（使首数字不再固定暴露 Token 类别，符合 `IEC 62055-41` 混淆规范）。
3. **转 20 位十进制字符串**：
   - 将 66-bit 无符号大整数 `BigInteger(1, bytes9)` 格式化为左补零的 **20 位十进制字符串**（显示格式 `XXXX-XXXX-XXXX-XXXX-XXXX`，传输格式视协议定为纯 20 位数字 `XXXXXXXXXXXXXXXXXXXX`）。
4. **电表侧逆向解密**：
   - 20 位数字 -> 66-bit `BigInteger` -> 逆置换恢复 `b65, b64 (Class)` 与 `C64` -> `P64 = DES_DEC(DK, C64)` -> 重算前 50 bits 的 `CRC-16` 与 `b15..b0` 比对。若 `CRC-16` 一致则验签通过，否则报 `WRONG_KEY_OR_CRC_ERROR`。

---

## 四、虚拟加密机接入协议设计（面向 售电主站 对接）

为确保 售电主站 无论采用 TCP 安全模块指令还是 HTTP 前置服务都能即插即用，设计 `HsmProtocolCodec` 可插拔层，内置两套标准协议并开放扩展钩子。

### 4.1 协议一：Netty TCP 虚拟硬件安全模块（Prism TSM250 / STS600 兼容指令集）

默认监听独立端口（如 `0.0.0.0:9060`，可在 UI 修改并热启停），支持自动识别或指定 3 种常见物理帧边界：
- **`CRLF` 文本行模式（默认易调模式）**：`<CMD_ASCII>\r\n`
- **`STX_ETX_LRC` 工业串口透传模式**：`0x02 <CMD_ASCII> 0x03 <1-Byte XOR LRC>`
- **`LEN_PREFIX_2B` 大端双字节长度头模式**：`<2-Byte Length> <CMD_ASCII>`

#### 支持的核心指令报文规范

| 指令码 | 用途 | 请求帧示例（ASCII 载荷，字段以 `,` 或 `;` 分隔） | 成功响应帧示例 |
| :--- | :--- | :--- | :--- |
| **`SM?`** | 加密机心跳/状态自检 | `SM?` | `SM:00,OK,MT-VHSM-1.0,EA07,READY` |
| **`TR`** | **购电充值 Token (`Credit`)** | `TR,<DRN>,<SGC>,<TI>,<KRN>,<KT>,<SUBCLASS>,<UNITS>[,<TID_OPT>]`<br>例：`TR,01234567890,999999,01,1,2,0,100.5` | `TR:00,48291038572619402851,TID=6829140` |
| **`CM`** | **管理重置单码 (`Clear Credit` / `Clear Tamper` / `Max Power`)** | `CM,<DRN>,<SGC>,<TI>,<KRN>,<KT>,<ACTION>[,<VALUE>]`<br>`ACTION`：`CLEAR_CREDIT`(`1`) \| `CLEAR_TAMPER`(`5`) \| `MAX_POWER`(`0`)<br>例：`CM,01234567890,999999,01,1,2,CLEAR_CREDIT,0` | `CM:00,61049283746510293847,TID=6829141` |
| **`KC`** | **密钥/档案重置双码 (`Key Change KCT1 & KCT2`)** | `KC,<DRN>,<OLD_SGC>,<OLD_TI>,<OLD_KRN>,<OLD_KT>,<NEW_SGC>,<NEW_TI>,<NEW_KRN>,<NEW_KT>,<RO>`<br>例：`KC,01234567890,999999,01,1,1,999999,02,2,2,1` | `KC:00,59283746192038475610,30192837465019283746` |
| **`TK`** | 测试自检码 (`Class 1`) | `TK,<DRN>,<SGC>,<TI>,<KRN>,<KT>,<TEST_MASK>` | `TK:00,19283746509182736450` |

**标准错误响应码（支持在 UI 手动注入以测试 售电主站 异常处理）**：
- `00`：成功（`OK`）
- `01`：表号 `DRN` 格式或 Luhn 校验位非法（`ERR_INVALID_PAN`）
- `02`：供电组 `SGC` 或密钥版本 `KRN` 在加密机密钥库（KMF）中不存在（`ERR_UNKNOWN_SGC_KEY`）
- `03`：密钥版本已过期禁止售电（`ERR_KEY_EXPIRED`）
- `04`：充值金额/参数超出 STS 16-bit 浮点量程（`ERR_AMOUNT_RANGE`）
- `99`：加密机内部硬件故障模拟（`ERR_HSM_FAULT`）

> **自定义方言扩展预留（`HsmProtocolCodec SPI`）**：若 售电主站 现场加密机驱动采用特定厂商的定长二进制头、XML 或其它字段顺序，只需新增一个实现 `HsmProtocolCodec` 接口的转换器把入站字节流映射为内部统一的 `HsmCommandRequest`，无需修改任何 STS 密码算法与电表验签代码。

---

### 4.2 协议二：HTTP REST JSON 接口（供 售电主站 HTTP 适配器与前端工作台共用）

所有接口挂载在现有的 Spring Boot `RouterFunctions`（`8090` 端口 `/api/hsm/v1/...`）：

#### 1) 生成充值 Token：`POST /api/hsm/v1/tokens/credit`
```json
// Request
{
  "drn": "01234567890",
  "sgc": "999999",
  "ti": 1,
  "krn": 1,
  "kt": 2,
  "subClass": 0,
  "amountUnits": 100.0,
  "overrideTid": null,
  "syncApplyToVirtualMeter": false
}
// Response
{
  "code": "00",
  "token": "48291038572619402851",
  "tokenFormatted": "4829-1038-5726-1940-2851",
  "tokenClass": 0,
  "subClass": 0,
  "tid": 6829140,
  "tidUtcTime": "2026-12-26T09:00:00Z",
  "encodedUnits": 100.0,
  "crcHex": "0x8F42"
}
```

#### 2) 生成管理与状态重置 Token：`POST /api/hsm/v1/tokens/management`
```json
// Request
{
  "drn": "01234567890",
  "sgc": "999999",
  "ti": 1,
  "krn": 1,
  "kt": 2,
  "action": "CLEAR_CREDIT",   // 枚举: CLEAR_CREDIT | CLEAR_TAMPER | SET_MAX_POWER | METER_TEST
  "paramValue": 0.0,          // SET_MAX_POWER 时传入功率阈值 (单位 W 或 kW)
  "overrideTid": null
}
// Response
{
  "code": "00",
  "action": "CLEAR_CREDIT",
  "token": "61049283746510293847",
  "tokenFormatted": "6104-9283-7465-1029-3847",
  "tid": 6829141
}
```

#### 3) 生成密钥重置双码（KCT1 & KCT2）：`POST /api/hsm/v1/tokens/key-change`
```json
// Request
{
  "drn": "01234567890",
  "oldSgc": "999999", "oldTi": 1, "oldKrn": 1, "oldKt": 1,
  "newSgc": "999999", "newTi": 2, "newKrn": 2, "newKt": 2,
  "rolloverTid": true
}
// Response
{
  "code": "00",
  "kct1": "59283746192038475610",
  "kct1Formatted": "5928-3746-1920-3847-5610",
  "kct2": "30192837465019283746",
  "kct2Formatted": "3019-2837-4650-1928-3746",
  "rolloverTid": true,
  "newDecoderKeyFingerprint": "A94C...E1"
}
```

#### 4) 20 位 Token 反向解密诊断器：`POST /api/hsm/v1/tokens/decode`
用于联调排障——当 售电主站 生成了一个 20 位 Token 但下发电表失败时，粘贴表号与该 Token，自动遍历 KMF 密钥库定位原因：
```json
// Request
{
  "drn": "01234567890",
  "token": "4829-1038-5726-1940-2851"
}
// Response
{
  "valid": true,
  "matchedKey": { "sgc": "999999", "ti": 1, "krn": 1, "kt": 2 },
  "tokenClass": 0,
  "typeLabel": "CREDIT_ELECTRICITY (购电充值)",
  "decodedUnits": 100.0,
  "tid": 6829140,
  "tidUtcTime": "2026-12-26T09:00:00Z",
  "crcValid": true,
  "virtualMeterCheck": {
    "meterExists": true,
    "keyMatchesMeter": true,
    "tidReplayCheck": "PASS (大于表内最小水位 6829100 且未重复)"
  }
}
```

#### 5) 其它管理与控制接口
- `GET / POST /api/hsm/v1/config`：查询或修改 TCP 监听端口、帧模式、故障注入模式（`NORMAL / TIMEOUT / UNKNOWN_SGC / KRN_EXPIRED / CORRUPT_CRC / DUPLICATE_TID`），热重启 TCP 端口。
- `GET / POST / DELETE /api/hsm/v1/keys`：管理 KMF 供电组密钥（`SGC + KRN -> Vending Key Hex`）。
- `GET / DELETE /api/hsm/v1/audit-logs`：查询/清空 售电主站 调用加密机的实时流水日志。
- `POST /api/sim/{addr}/prepay/sts-profile`：查看或重置单台虚拟电表的 STS 密钥档案（一键恢复出厂 `DDTK` 或同步至指定 `SGC/TI/KRN` 并清空历史 `TID`）。

---

## 五、虚拟电表侧 DLMS/COSEM 验签与联动闭环设计

### 5.1 `PrepayState` 模型扩展（向下兼容）

在现有 [PrepayState.java](../core-engine/src/main/java/io/metertwin/core/model/PrepayState.java) 中扩展以下 STS 状态字段（随 `meter_twin_states.state_ext_json` 自动持久化到 SQLite，旧工作区快照反序列化时自动填充默认值）：

```java
// STS 密码学档案与状态机扩展字段
private String stsVerifyMode = "STRICT_OR_DEMO"; // STRICT(强制真验签) | STRICT_OR_DEMO(20位优先生效真验签,短码走演示) | DEMO_ONLY
private String drn = "";                         // 为空时自动从电表 logicalAddr 规范化推导 11/13 位 DRN
private String sgc = "999999";                   // 当前电表供电组编码
private int tariffIndex = 1;                     // 当前费率索引 TI (1~99)
private int keyRevision = 1;                     // 当前密钥版本 KRN (1~9)
private int keyType = 2;                         // 当前密钥类型 KT (1=DDTK出厂, 2=DUTK一表一密)
private int baseDateYear = 2014;                 // TID 基准年份 (1993 或 2014)
private String customDecoderKeyHex = "";         // 非空时直接使用(由 KCT 写入), 为空时按 DKGA02 动态派生

// TID 防重放窗口
private long minAcceptedTid = 0L;                // 历史滑动窗口水位线
private List<Long> recentAcceptedTids = new ArrayList<>(); // 最近 50 条已消费 TID 环形列表

// KCT1 + KCT2 双步换密钥暂存缓冲区 (5 分钟超时自动失效)
private Integer pendingKctPart = null;           // 1 (已收 KCT1 等 KCT2) 或 2 (已收 KCT2 等 KCT1)
private String pendingKeyHalfHex = null;         // 暂存的 32-bit 半密钥 (8 Hex)
private Integer pendingNewKrn = null;
private Integer pendingNewKt = null;
private Integer pendingNewTi = null;
private Boolean pendingRolloverTid = null;
private Long pendingKctExpiresAtMs = null;

// 窃电锁存与最近一次 Token 执行状态码
private boolean tamperLatched = false;           // 开盖/强磁触发后锁存为 true，需 Clear Tamper Token 解除
private int lastTokenStatusCode = 0;             // COSEM Class 115 标准状态码
private String lastTokenStatusDesc = "IDLE";
```

### 5.2 DLMS/COSEM 标准对象升级（`VirtualDlmsServer`）

除保留现有对 `0.0.19.40.0.255` `Data (Class 1) Attr#2` 的 `SET` 兼容外，正式升级为 **COSEM Class 115 `GXDLMSTokenGateway`（OBIS `0.0.19.40.0.255`）**，与主流 DLMS 预付费电表及 售电主站 (HES / Vending) HES 下发规约完全对齐：

| 访问方式 | 属性 / 方法 | 数据类型 | 行为说明 |
| :--- | :--- | :--- | :--- |
| `GET / SET` | `Attr 2: token` | `octet-string (20 bytes ASCII)` | 读取最近一次下发的 Token；通过 `SET` 写入 20 位数字时立即触发 STS 解密执行 |
| `GET` | `Attr 3: token_time` | `date-time` | 最近一次接收 Token 的虚拟电表时钟（取自 `VirtualClockService`） |
| `GET` | `Attr 5: token_delivery_method` | `enum` | `0 = REMOTE`（远程主站下发），`2 = LOCAL`（Web UI 面板本地按键输入） |
| `GET` | `Attr 6: token_status` | `structure { enum status_code, bit-string data_value }` | 返回标准执行结果枚举：`0=ACCEPT`, `1=KCT_PARTIAL_OK`, `3=DUPLICATE_TID`, `4=OLD_TID_EXPIRED`, `5=CRC_OR_KEY_ERR`, `6=FORMAT_ERR` |
| **`ACTION`** | **`Method 1: enter(data)`** | 入参：`octet-string`；回参：`int8 / structure` | **售电主站 HES 标准远程投币方法**：执行解密与状态变更，同步返回状态码并写入 `CommandLedgerService` |

### 5.3 各类型 Token 在虚拟电表内的状态联动规则

1. **防重放校验（适用于除 `KCT1/KCT2` 以外的所有带 `TID` 的 Token）**：
   - 若 `token.tid` 已存在于 `recentAcceptedTids` -> 拒绝执行，返回 `DUPLICATE_TID (3)`，记录告警日志。
   - 若 `token.tid < minAcceptedTid` -> 拒绝执行，返回 `OLD_TID_EXPIRED (4)`。
   - 执行成功后：将 `tid` 推入 `recentAcceptedTids`（满 50 条时淘汰最小的一条并更新 `minAcceptedTid`）。
2. **`Credit`（充值，Class 0）**：
   - 按单位换算增加余额（若 `subClass == 0` 购电量，可配置按 `units * tariffPerKwh` 折算货币或直接按度数计量；`subClass == 3` 直接累加货币值）；
   - 若 `balanceCurrency > 0` 且 `!tamperLatched` 且 `!limiterTripped`，**自动闭合继电器**（`relayClosed = true, controlState = 1`），记录事件 `71 (STS Token 充值成功)`。
3. **`Clear Credit`（余额清零重置，Class 2 SubClass 1）**：
   - 将 `balanceCurrency` 强制置为 `0.00`；
   - 若开启了 `autoDisconnectOnZero`，**立即触发继电器跳闸断电**（`relayClosed = false`），记录事件 `73 (STS 清零重置 Token 执行 -> 余额归零)`。
4. **`Clear Tamper`（清除窃电重置，Class 2 SubClass 5）**：
   - 将 `tamperLatched` 复位为 `false`，清除 `alarmRegister` 中的开盖/强磁窃电告警位，若整表处于窃电异常工况则恢复为 `WorkingCondition.NORMAL`；
   - 若当前余额 `> 0`，允许继电器恢复合闸，记录事件 `74 (STS 清窃电 Token 执行 -> 窃电状态解除)`。
5. **`Set Max Power Limit`（重置功率限额，Class 2 SubClass 0）**：
   - 将解码出的瓦特值转换为 `kW` 更新至 `PrepayState.limiterThresholdKw`，并启用 `limiterAutoTrip = true`，与现有物理引擎过载跳闸无缝联动。
6. **`Key Change`（密钥重置双码，`KCT1 + KCT2`）**：
   - 支持 **乱序到达**（先 `KCT1` 后 `KCT2`，或先 `KCT2` 后 `KCT1`）：
   - 收到第一条时：用当前 `Old DK` 解密校验 `CRC-16` -> 暂存半边密钥与新参数到 `pendingKct*`，返回 `KCT_PARTIAL_OK (1)`（等待第二条）。
   - 收到配对的第二条时：用当前 `Old DK` 解密校验 `CRC-16` -> 拼合 `NKHO (32b) + NKLO (32b)` 得到完整 64-bit `New DK` -> 原子更新电表的 `customDecoderKeyHex`、`keyRevision = newKrn`、`keyType = newKt`、`tariffIndex = newTi`（若该 `New DK` 与 KMF 中某个 `SGC` 派生结果吻合，自动同步更新显示的 `sgc` 字段）；
   - **若 `RO (Rollover) == 1`**：**彻底清空 `recentAcceptedTids` 并将 `minAcceptedTid` 归零**，完成完整的“密钥+防重放状态出厂重置”！

### 5.4 基于用电画像的日常耗电、欠费断电停走与 售电主站 主动告警上报

为支撑「新建预付费表 → 售电主站 充值 → 按用电类型日常耗电 → 余额预警/归零自动断电并向 售电主站 主动上送告警」的端到端无人值守仿真，在现有物理引擎（[MeterPersona.java](../core-engine/src/main/java/io/metertwin/core/model/MeterPersona.java)、[MeterPhysicsEngine.java](../core-engine/src/main/java/io/metertwin/core/sim/MeterPhysicsEngine.java)）基础上补齐以下三项闭环机制：

1. **按 5 类用电画像（`MeterPersona`）分时差异化耗电 + 虚拟时钟倍速加速**：
   - 每台表绑定各自的用电类型：**居民单相**（早晚双高峰）、**居民光伏**（午间反送电不扣费、晚间用电扣费）、**商业三相**（白昼营业高平台耗电）、**工业专变**（全天大负荷快速耗电）、**农业排灌**（定时段抽水高峰）；
   - 按 24h 分时负荷曲线实时积分正向有功电量 $\Delta E_{\text{imp}}$，并按 `cost = ΔE * tariffPerKwh` 扣减余额（或直接扣减剩余可用度数）；
   - 支持配合顶部 **全局虚拟电网时钟（`VirtualClockService` `60x / 600x / 3600x` 倍速或 `+1d / +30d` 跳变）**，可在几十秒内完整跑完数天乃至一个月的日常耗电与欠费过程。
2. **后台定时巡检与双级主动告警推送（Push Notification -> 售电主站 HES）**：
   - 新增后台轻量巡检任务（每 `2s` 扫描一次开启了 `prepayEnabled` 的在线电表，无需人工打开前端抽屉或等待主站轮询触发）；
   - **一级告警（低余额预警）**：当余额首次跌破 `lowBalanceThreshold`（如 `10.00` 元）时，置位低余额告警状态字、写入标准事件本，并调用 `PushNotificationCodec.buildPushFrame` + `EventPushProvider.sendPushFrameByAddr` **主动向 售电主站 TCP 通道推送低余额预警帧**（`lowBalanceAlertLatched = true`，充值恢复到阈值以上自动解除锁存）；
   - **二级动作与告警（余额归零断电 + 欠费跳闸上报）**：当余额跌至 `<= 0.00` 且开启 `autoDisconnectOnZero` 时，**立即断开继电器**（`relayClosed = false, controlState = 0`），写入继电器控制事件本（`0.0.99.98.2.255`, `code = 72`），并**同步向 售电主站 主动推送欠费拉闸告警报文**（支持 `DATA_NOTIFICATION` 等通道方言）。
3. **断电拉闸期间“零电流 + 表码严格冻结停走”保护**：
   - 当继电器因欠费或限流断开（`relayClosed == false`）时，不仅三相电流与有功功率归零，物理引擎同时**记录拉闸时间锚点 `relayOpenAnchorEpochSec`** 冻结累计电量积分；
   - 确保断电期间表码严格停走，避免再次通过 售电主站 充值复电合闸瞬间被“停电期间虚增的时间积分电量”误扣余额；复电合闸时将停电持续时长累加至免计费时间偏移量，从断电前的真实表码平滑恢复走字。

---

## 六、持久化存储设计（SQLite `schema.sql` 增量表）

遵循项目零外部数据库依赖原则，在 `core-engine/src/main/resources/db/schema.sql` 中新增 3 张轻量表（应用启动时自动幂等建表并写入默认测试密钥）：

```sql
-- 1. 虚拟加密机全局运行配置表 (单行 id='default')
CREATE TABLE IF NOT EXISTS hsm_config (
    id                TEXT PRIMARY KEY,
    tcp_enabled       INTEGER NOT NULL DEFAULT 1,
    tcp_host          TEXT NOT NULL DEFAULT '0.0.0.0',
    tcp_port          INTEGER NOT NULL DEFAULT 9060,
    framing_mode      TEXT NOT NULL DEFAULT 'AUTO',      -- AUTO | CRLF | STX_ETX_LRC | LEN_PREFIX_2B
    default_iin       TEXT NOT NULL DEFAULT '600727',
    default_base_year INTEGER NOT NULL DEFAULT 2014,
    ddtk_hex          TEXT NOT NULL DEFAULT '5A5A5A5A5A5A5A5A',
    fault_mode        TEXT NOT NULL DEFAULT 'NORMAL',    -- NORMAL | TIMEOUT | UNKNOWN_SGC | KRN_EXPIRED | CORRUPT_CRC | DUPLICATE_TID
    updated_at        INTEGER NOT NULL
);

-- 2. 虚拟加密机供电组密钥库 (KMF - Key Management File)
CREATE TABLE IF NOT EXISTS hsm_supply_keys (
    id              TEXT PRIMARY KEY,
    sgc             TEXT NOT NULL,                       -- 6位供电组号, 如 '999999', '600727'
    krn             INTEGER NOT NULL,                    -- 密钥版本 1~9
    ea_code         INTEGER NOT NULL DEFAULT 7,          -- 7=EA07(64-bit DES/STA), 11=EA11(128-bit)
    vending_key_hex TEXT NOT NULL,                       -- 16位或32位 Hex 主密钥
    base_date_year  INTEGER NOT NULL DEFAULT 2014,
    status          TEXT NOT NULL DEFAULT 'ACTIVE',      -- ACTIVE | EXPIRED
    remark          TEXT,
    updated_at      INTEGER NOT NULL,
    UNIQUE (sgc, krn)
);

-- 3. 加密机调用审计流水表 (记录所有来自 售电主站 TCP/HTTP 与手动工作台的算码历史)
CREATE TABLE IF NOT EXISTS hsm_audit_logs (
    id              INTEGER PRIMARY KEY AUTOINCREMENT,
    ts_ms           INTEGER NOT NULL,
    source          TEXT NOT NULL,                       -- TCP_HSM | HTTP_API | WEB_UI
    remote_addr     TEXT,
    cmd_type        TEXT NOT NULL,                       -- CREDIT | CLEAR_CREDIT | CLEAR_TAMPER | SET_MAX_POWER | KEY_CHANGE | HEALTH
    drn             TEXT,
    req_summary     TEXT NOT NULL,
    raw_request     TEXT,
    result_code     TEXT NOT NULL,
    tokens_out      TEXT,                                -- 生成的20位Token(KCT时以逗号分隔两组)
    latency_ms      INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_hsm_audit_ts ON hsm_audit_logs(ts_ms DESC);
CREATE INDEX IF NOT EXISTS idx_hsm_audit_drn ON hsm_audit_logs(drn, ts_ms DESC);
```

> **开箱即用种子数据**：首次启动自动预置 3 组常用测试密钥（`SGC=999999 / KRN=1`、`SGC=999999 / KRN=2`、`SGC=600727 / KRN=1`）及全局出厂密钥 `DDTK`，并与新建虚拟电表的默认 `PrepayState (SGC=999999, TI=1, KRN=1, KT=2)` 自动对齐，做到**零配置即可跑通 售电主站 重置与充值**。

---

## 七、前端工作台交互设计（`web-ui`）

1. **顶栏全局入口（`TopNavbar.tsx`）**：
   - 在「网络波动模拟」旁新增 **「虚拟加密机 (STS HSM)」** 按钮，带实时呼吸灯状态徽标（如 `TCP :9060 运行中` 或 `故障注入中`）。
2. **独立模态窗 `VirtualHsmModal.tsx`（4 个功能页签）**：
   - **Tab 1 · 手动算码与闭环投递台**：
     - 下拉选择沙盘内已有虚拟电表（自动带出该表当前 `DRN / SGC / TI / KRN / KT`）或手动输入任意表号；
     - 一键切换操作类型：`购电充值`、`清零重置 (Clear Credit)`、`清窃电重置 (Clear Tamper)`、`密钥重置 (Key Change KCT1&2)`、`最大功率限流`；
     - 生成带连字符高亮的 20 位 Token，提供 **「复制 Token」** 与 **「一键下发至该虚拟表验证」** 按钮。
   - **Tab 2 · Token 反向解密诊断器**：
     - 输入任意 20 位 Token（支持带空格/横杠粘贴）+ 表号，实时解出其内部的 `Class/SubClass`、充值度数/重置指令、`TID` 对应的时间戳、`CRC-16` 校验结果，以及与目标虚拟电表当前密钥/防重放窗口的匹配诊断结论。
   - **Tab 3 · 售电主站 联调监控与故障注入**：
     - TCP 端口（默认 `9060`）启停、帧格式（`AUTO / CRLF / STX_ETX_LRC / LEN_PREFIX_2B`）切换、故障注入模式一键切换；
     - WebSocket (`HSM_AUDIT` 事件) 实时滚动展示 售电主站 发来的请求参数、原始报文与返回的 20 位 Token。
   - **Tab 4 · KMF 虚拟密钥库管理**：
     - 增删改查 `SGC + KRN` 主密钥（支持一键随机生成合规奇校验 DES 密钥，或填入与真实物理测试表一致的测试根密钥）。
3. **单表数字孪生抽屉增强（`DigitalTwinDrawer.tsx` -> 预付费/安全区域）**：
   - 展示当前电表的 STS 密钥档案（`DRN`、`SGC`、`TI`、`KRN`、`KT`、`最小水位 TID`、`窃电锁存状态`、`KCT 待配对状态`）；
   - 提供 **「一键重置电表密钥档案（恢复出厂 DDTK / 清空 TID 历史）」** 快捷按钮，方便反复回归测试 售电主站 重置业务。

---

## 八、代码落盘路径与分阶段实施路线图

### 8.1 新增与修改文件清单

```text
core-engine/src/main/java/io/metertwin/core/
├── hsm/                                      # [新增包] 虚拟加密机核心子系统
│   ├── crypto/
│   │   ├── StsPanUtil.java                   # 11/13位 DRN 规范化、Luhn 校验与 PAN Block 构造
│   │   ├── StsAmountCodec.java               # IEC 62055-41 16-bit 浮点转账值精确编解码
│   │   ├── StsKeyDeriver.java                # DKGA02 密钥派生与 DDTK 出厂密钥处理
│   │   └── StsTokenCodec.java                # 66-bit 组帧、CRC-16、EA07(DES) 加解密、Class 位置换与 20位十进制互转
│   ├── model/
│   │   ├── HsmConfig.java                    # 加密机端口、帧格式与故障注入配置模型
│   │   ├── HsmSupplyKey.java                 # KMF 供电组密钥实体
│   │   ├── HsmAuditEntry.java                # 算码审计流水记录
│   │   └── StsDecodedToken.java              # 解密后的强类型 Token 结构
│   ├── protocol/
│   │   ├── HsmProtocolCodec.java             # [SPI] 加密机报文编解码扩展接口
│   │   ├── PrismSts600Codec.java             # 标准 Prism TSM250 / STS600 指令解析器
│   │   └── VirtualHsmTcpServer.java          # Netty 4 独立 TCP 监听服务端
│   ├── storage/
│   │   └── HsmRepository.java                # SQLite hsm_config / hsm_supply_keys / hsm_audit_logs 仓储
│   └── service/
│       └── VirtualHsmService.java            # 算码编排、反解诊断、故障注入与审计广播
├── api/
│   └── HsmApiRouter.java                     # [新增] /api/hsm/v1/* REST 路由
├── model/
│   └── PrepayState.java                      # [修改] 扩展 SGC/TI/KRN/TID 窗口/KCT 双步状态与窃电锁存
├── sim/
│   └── MeterSimulationService.java           # [修改] 接入 StsTokenCodec 真实验签与 5 类重置/充值动作联动
└── protocol/dlms/
    └── VirtualDlmsServer.java                # [修改] 升级挂载 COSEM Class 115 GXDLMSTokenGateway (SET + ACTION)

web-ui/src/
├── components/hsm/
│   └── VirtualHsmModal.tsx                   # [新增] 虚拟加密机 4 页签控制台弹窗
├── components/twin/
│   └── DigitalTwinDrawer.tsx                 # [修改] 预付费面板展示 STS 档案、TID 窗口与真实验签状态
└── i18n/
    ├── zh-CN.ts                              # [修改] 中文字典
    └── en-US.ts                              # [修改] 英文字典
```

### 8.2 分步实施与验收计划

| 阶段 | 任务内容 | 验收标准 |
| :--- | :--- | :--- |
| **Phase 1：STS 算法内核** | 实现 `hsm/crypto/*` 全套算法与单元测试 | 16-bit 浮点量程边界无损互转；`Credit / Clear Credit / Clear Tamper / KCT1&2` 生成 20 位数字后逆向解密 100% 还原明文与 `CRC-16`；错密钥解密必报 `CRC` 失败 |
| **Phase 2：虚拟加密机服务** | 实现 SQLite 表、`VirtualHsmService`、`HsmApiRouter` 与 Netty `VirtualHsmTcpServer` | 通过 TCP (`9060`) 发送 `SM?`、`TR`、`CM`、`KC` 指令及调用 HTTP REST 接口均可毫秒级返回 20 位合规 Token；开启 `TIMEOUT / UNKNOWN_SGC` 故障注入生效 |
| **Phase 3：虚拟电表验签闭环** | 升级 `PrepayState`、`MeterSimulationService` 与 `VirtualDlmsServer` (`Class 115`) | 1. 充值码下发后精确加额合闸，**同一 Token 二次重放被电表以 `DUPLICATE_TID` 拒绝**；<br>2. 下发 `Clear Credit` 余额归零跳闸；下发 `Clear Tamper` 解除开盖窃电锁存；<br>3. 下发 `KCT1 + KCT2`（含乱序）成功切换电表密钥并重置 `TID`，随后仅新密钥生成的充值 Token 可通过验签 |
| **Phase 4：Web UI 工作台** | 开发 `VirtualHsmModal`、升级孪生舱预付费卡片及中英双语适配 | 前端可可视化启停加密机、实时观测 售电主站 请求流水、手动算码一键投递虚拟表、粘贴任意 20 位 Token 反向解密诊断 |

---

## 九、售电主站 联调测试场景核对表（Test Matrix）

后续与 **售电主站 (HES / Vending)** 联调时，可直接按以下标准用例逐项验收：

1. **【重置场景 1：新表/出厂态密钥初始化】**：将虚拟表设为出厂态 `KT=1 (DDTK)` -> 在 售电主站 触发电表开户/密钥初始化 -> 售电主站 调虚拟加密机 `KC` 生成 `KCT1 + KCT2` 并下发电表 -> 验证电表切换为 `KT=2 (DUTK)` 一表一密态 -> 售电主站 紧接着正常购电生成充值 Token 下发成功。
2. **【重置场景 2：过户/退户余额清零】**：电表当前余额 `150.00` 且合闸运行 -> 售电主站 发起清零重置 -> 虚拟加密机返回 `Clear Credit` Token -> 下发电表后验证余额变为 `0.00`、继电器自动拉闸。
3. **【重置场景 3：现场开盖窃电告警恢复】**：在 MeterTwin 触发「开表盖/强磁场」使电表进入 `tamperLatched=true` 跳闸锁死（此时普通充值无法合闸） -> 售电主站 发起清窃电重置生成 `Clear Tamper` Token -> 下发后验证电表解除锁存并恢复供电。
4. **【重置场景 4：换供电组/换费率/TID 翻转重置】**：在 售电主站 修改电表 `SGC` 或 `TI`（勾选 `RO=1`） -> 生成并下发 `KCT1 + KCT2` -> 验证旧密钥生成的未消费 Token 立即失效，只有新参数生成的 Token 能充值成功。
5. **【异常场景 5：防重放与冲正回滚测试】**：
   - 将同一个 20 位充值 Token 连续下发两次，验证第二次返回 `DUPLICATE_TID` 拒收且余额不重复累加；
   - 在虚拟加密机控制台开启 `TIMEOUT` 故障注入，在 售电主站 点击重置或购电，验证 售电主站 不会误扣款或卡死订单状态。
