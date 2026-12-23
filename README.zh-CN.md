# MeterTwin 中文文档

**中文文档** | [English](./README.md)

开源**多协议智能电表与 AMI 数字孪生工作台**（支持 `DLMS/COSEM`、`EDMI Mini-E` 与 `ANSI C12.19` 词典扩展 SPI）。

## 核心特性

- **双模通信通道（Netty 4）**：
  - `INBOUND_SERVER`（默认示例 `0.0.0.0:4059`）：无需主站，打开 `GXDLMSDirector` 或自定义脚本直连本地端口即可抄读。
  - `OUTBOUND_CLIENT`：电表/DCU 主动连接外部 HES，支持可配置方言（无头标准帧、标准 `DataNotification`、ASCII 模板、自定义 Hex 模板）。
- **虚拟集中器（DCU）拓扑管理**：内置 `WRAPPER_E6_E7` 透传信封与 `WRAPPER_SAP` 路由双模式，可视化挂载/移除子表并点击直达子表数字孪生舱。
- **物理数字孪生内核**：5 类用电画像、24h SVG 负荷曲线、整表工况注入、单 OBIS 覆写与故障、Class 7 曲线与缺数空洞注入、Class 18 OTA 固件升级、STS 预付费充值与限流跳闸联动、主动告警上报。
- **`Protocol Explorer (Ctrl+K)` 多规约词典**：支持 6 字节 Hex 自动转 OBIS、IEC 62056-6-1 `A-B:C.D.E*F` 六段语法拆解、COSEM Class 属性/方法结构透视、当前选中表实时值对比、一键接管改值/注错、一键生成并复制 `Get-Request` Hex。
- **零门槛导入导出**：快速粘贴建表、CSV 预览 Diff 确认导入、`.metertwin.json` 全量沙盘工程包（Merge/Replace）、厂商自定义词库 JSON 导入。
- **双语双主题现代工作台（`web-ui`）**：React 19 + TypeScript + Tailwind CSS + Zustand，顶栏一键切换 **中/EN** 与 **Linear 极简日间 / 暗黑数字孪生** 双主题。
- **桌面端与容器化**：内置 Tauri v2 + Java Sidecar + 系统托盘桌面壳（`src-tauri/`）、`Dockerfile` 与 `compose.yaml`。

## 快速启动

### 1. 启动后端核心引擎（`127.0.0.1:8090`）
```powershell
mvn spring-boot:run -f core-engine/pom.xml
```

### 2. 启动前端工作台（`127.0.0.1:5175`）
```powershell
cd web-ui
npm install
npm run dev
```

### 3. Docker 部署
```bash
docker compose up --build -d
```

### 4. 一键打包单 Jar / Windows 桌面端
```powershell
.\scripts\build-web-jar.ps1
.\scripts\build-desktop-exe.ps1
```

示例文件位于 [examples/sample-meters-import.csv](./examples/sample-meters-import.csv) 与 [examples/custom-vendor-obis.json](./examples/custom-vendor-obis.json)，完整设计规范见 [metertwin_design_spec.md](./metertwin_design_spec.md)。

## 开源协议

基于 [GNU General Public License v2.0](./LICENSE) 发布。
