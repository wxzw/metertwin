export type ThemeMode = 'light' | 'dark';
export type FontSizeMode = 'compact' | 'normal' | 'large';
export type LangCode = 'zh-CN' | 'en-US';
export type MainView = 'meters' | 'dcus' | 'channels' | 'hsm';
export type ProtocolFamily = 'DLMS_COSEM' | 'EDMI_CMD' | 'ANSI_C12';

export interface TransportDialect {
  framing: 'DLMS_WRAPPER' | 'DLMS_HDLC' | 'EDMI_MINI_E' | 'RAW_STREAM';
  loginType: 'NONE' | 'DLMS_DATA_NOTIFICATION' | 'ASCII_TEMPLATE' | 'CUSTOM_HEX_TEMPLATE';
  heartbeatType: 'NONE' | 'DLMS_DATA_NOTIFICATION' | 'ASCII_TEMPLATE' | 'CUSTOM_HEX_TEMPLATE';
  loginTemplate?: string;
  heartbeatTemplate?: string;
}

export interface ChannelConfig {
  id?: string;
  name: string;
  mode: 'INBOUND_SERVER' | 'OUTBOUND_CLIENT';
  host: string;
  port: number;
  protocolFamily: ProtocolFamily;
  inboundRouting?: 'BY_SERVER_SAP_OR_DEFAULT' | 'DEFAULT_ONLY';
  defaultMeterId?: string;
  autoStart?: boolean;
  description?: string;
  dialect?: TransportDialect;
}

export interface ChannelView {
  config: ChannelConfig;
  listening: boolean;
  boundPort: number;
  activeConnections: number;
  meterCount: number;
  onlineMeterCount: number;
  lastError?: string;
}

export interface MeterProfile {
  templateId?: string;
  name?: string;
  description?: string;
  protocolFamily?: ProtocolFamily;
  loginMode?: string;
  authLevel?: 'NONE' | 'LLS' | 'HLS_GMAC';
  clientSap?: number;
  serverSap?: number;
  publicClientSap?: number;
  llsPassword?: string;
  serverSystemTitle?: string;
  blockCipherKey?: string;
  authenticationKey?: string;
  permissiveAuth?: boolean;
  permissiveSap?: boolean;
  maxPduSize?: number;
  heartbeatIntervalSec?: number;
  autoReconnect?: boolean;
}

export interface CustomObisOverride {
  obis: string;
  name?: string;
  classId?: number;
  attrIndex?: number;
  value?: string;
  lockValue: boolean;
  faultMode: 'NONE' | 'ACCESS_DENIED' | 'OBJECT_UNDEFINED' | 'HARDWARE_FAULT' | 'TIMEOUT' | 'SLOW_DELAY';
  delayMs?: number;
}

export interface ImageTransferState {
  enabled: boolean;
  blockSize: number;
  status: number;
  imageIdentifier: string;
  imageSize: number;
  totalBlocks: number;
  receivedBlocks: number[];
  simulatedMissingBlocks: number[];
  simulateVerifyFail: boolean;
  simulateActivateFail: boolean;
  activeFirmwareVersion: string;
}

export interface PrepayState {
  prepayEnabled: boolean;
  balanceCurrency: number;
  tariffPerKwh: number;
  lowBalanceThreshold: number;
  autoDisconnectOnZero: boolean;
  limiterAutoTrip: boolean;
  limiterThresholdKw: number;
  limiterTripped: boolean;
  lastToken?: string;
  tokenCount: number;
  stsVerifyMode?: string;
  drn?: string;
  sgc?: string;
  tariffIndex?: number;
  keyRevision?: number;
  keyType?: number;
  baseDateYear?: number;
  minAcceptedTid?: number;
  recentAcceptedTids?: number[];
  pendingKctPart?: number | null;
  tamperLatched?: boolean;
  lowBalanceAlertLatched?: boolean;
  lastTokenStatusCode?: number;
  lastTokenStatusDesc?: string;
}

export interface TemplateStatusEntry {
  key: string;
  label: string;
  obis: string;
  configured: boolean;
  required: boolean;
  detail: string;
}

export interface ObisReadRecord {
  timestamp: number;
  timeStr: string;
  obis: string;
  classId: number;
  attrIndex: number;
  name: string;
  resultText: string;
  ok: boolean;
  autoMocked: boolean;
}

export interface MeterSimSnapshot {
  logicalAddr: string;
  persona: string;
  personaLabel: string;
  personaSummary: string;
  phases: number;
  condition: string;
  conditionLabel: string;
  autoMockUnknown: boolean;
  stringAsVisible: boolean;
  lpGapEnabled: boolean;
  requireTemplateConfig: boolean;
  lpGapStartHour: number;
  lpGapEndHour: number;
  eventCount: number;
  writtenValues?: Record<string, string>;
  templateStatuses?: TemplateStatusEntry[];
  icFaultMode?: string;
  imageTransfer?: ImageTransferState;
  prepay?: PrepayState;
  impActiveTotal: number;
  impActiveT1: number;
  impActiveT2: number;
  impActiveT3: number;
  impActiveT4: number;
  expActiveTotal: number;
  impReactiveTotal: number;
  expReactiveTotal: number;
  apparentTotal: number;
  voltageL1: number;
  voltageL2: number;
  voltageL3: number;
  currentL1: number;
  currentL2: number;
  currentL3: number;
  neutralCurrent: number;
  activePowerTotal: number;
  activePowerL1: number;
  activePowerL2: number;
  activePowerL3: number;
  reactivePowerTotal: number;
  apparentPowerTotal: number;
  powerFactor: number;
  frequency: number;
  maxDemandActive: number;
  maxDemandActiveTime?: string;
  maxDemandReactive: number;
  bootFirmware: string;
  activeFirmware: string;
  batteryVoltage: number;
  signalStrength: number;
  errorRegister: number;
  alarmRegister: number;
  hourlyCurve: number[];
  activeItemFaultCount: number;
  overrides: Record<string, CustomObisOverride>;
  recentReads: ObisReadRecord[];
}

export interface VirtualMeterRuntime {
  meterId: string;
  logicalAddr: string;
  status: string;
  lastLoginTime?: number;
  lastHeartbeatTime?: number;
  timeOffsetSeconds: number;
  relayClosed: boolean;
  controlState: number;
  invocationCounter: number;
  simulateTimeout: boolean;
  simulateRelayFail: boolean;
  lastError?: string;
}

export interface MeterView {
  config: {
    id: string;
    logicalAddr: string;
    name: string;
    channelId: string;
    templateId: string;
    autoOnline: boolean;
    profile?: MeterProfile;
  };
  runtime: VirtualMeterRuntime;
  meterTimeIso: string;
  sim: MeterSimSnapshot;
}

export interface DcuChildNode {
  meterAddr: string;
  routeKey: string;
  modelName: string;
  online?: boolean;
  profile?: MeterProfile;
}

export interface DcuView {
  config: {
    id: string;
    logicalAddr: string;
    name: string;
    channelId: string;
    gatewayMode: 'WRAPPER_E6_E7' | 'WRAPPER_SAP';
    profile?: MeterProfile;
    children: DcuChildNode[];
  };
  runtime: VirtualMeterRuntime;
  childCount: number;
  onlineChildCount?: number;
  dcuTimeIso: string;
}

export interface CatalogItem {
  protocol: ProtocolFamily;
  code: string;
  hexCode: string;
  standardCode?: string;
  nameZh: string;
  nameEn: string;
  category: string;
  classId?: number;
  className?: string;
  defaultAttr?: number;
  dataType: string;
  scaler?: number;
  unitCode?: number;
  unitSymbol?: string;
  defaultValue?: string;
  source: string;
  vendorTag?: string;
}

export interface CodeBreakdown {
  protocol: ProtocolFamily;
  normalizedCode: string;
  standardCode?: string;
  hexCode: string;
  summaryZh: string;
  summaryEn: string;
  vendorSpecific: boolean;
  segments: Array<{
    key: string;
    rawValue: string;
    labelZh: string;
    labelEn: string;
    meaningZh: string;
    meaningEn: string;
  }>;
}

export interface ExplorerSearchResponse {
  query: string;
  hexRecognizedAs?: string;
  codeBreakdown?: CodeBreakdown;
  items: CatalogItem[];
  liveValues: Record<string, { displayValue: string; overridden: boolean; faultMode: string }>;
}

export interface CosemClassSpec {
  classId: number;
  name: string;
  guruxClass: string;
  descZh: string;
  descEn: string;
  attributes: Array<{ index: number; name: string; type: string; access: string }>;
  methods: Array<{ index: number; name: string; descZh: string; descEn: string }>;
}

export interface ProfilePreview {
  obis: string;
  name?: string;
  profileName?: string;
  capturePeriodSec: number;
  entriesInUse?: number;
  profileEntries?: number;
  presentEntries?: number;
  maxEntries?: number;
  gapActive?: boolean;
  gapEnabled?: boolean;
  gapWindow: string;
  templateReady: boolean;
  columns: Array<{ obis: string; label?: string; title?: string; unit?: string; classId?: number; attrIndex?: number }>;
  rows: Array<{ timestamp: string; missing: boolean; values: string[] }>;
}

export interface EventLogEntry {
  id: number;
  timestampMs: number;
  logbookObis: string;
  eventCode: number;
  name: string;
  source: string;
  pushed: boolean;
  pushFormat?: string;
}

export interface MeterLogEvent {
  id?: string | number;
  timestamp?: number;
  timeStr?: string;
  meterId?: string;
  logicalAddr?: string;
  direction: string;
  level: string;
  icon?: string;
  summary: string;
  hex?: string;
}

export interface LoadTestMetrics {
  enabled: boolean;
  totalRequests: number;
  totalResponses: number;
  errorCount: number;
  tps: number;
  avgLatencyMs: number;
  p95LatencyMs: number;
  onlineMeters: number;
  totalMeters: number;
  uptimeSec: number;
}

export interface DecodeResult {
  ok: boolean;
  protocol: string;
  frameType: string;
  summary: string;
  obisList: string[];
  obisDetails?: Array<{ obis: string; nameZh: string; nameEn: string; classId?: number }>;
  xml: string;
  rawHex: string;
  error?: string;
}

export interface CsvPreviewResult {
  totalRows: number;
  toCreate: number;
  toUpdate: number;
  dcusAffected: number;
  errors: string[];
  rows: Array<{
    lineNum: number;
    logicalAddr: string;
    name: string;
    channelId: string;
    templateId: string;
    dcuAddr: string;
    persona: string;
    baseKwh?: number;
    action: string;
  }>;
}

export interface SimPresets {
  personas: Array<{ id: string; label: string; phases: number; summary: string }>;
  conditions: Array<{ id: string; label: string }>;
  events: Array<{ id: string; code: number; label: string; logbookObis: string; category: string }>;
}

export interface VirtualClockState {
  virtualNowMs: number;
  virtualTimeIso: string;
  speedMultiplier: number;
  paused: boolean;
  offsetFromRealSec: number;
}

export interface CommandRecord {
  id: number;
  timestampMs: number;
  timeStr: string;
  logicalAddr: string;
  commandType: 'SET' | 'ACTION' | string;
  obis: string;
  attrOrMethod: string;
  labelZh: string;
  labelEn: string;
  params: string;
  status: 'SUCCESS' | 'FAILED' | 'TIMEOUT' | string;
  beforeState: string;
  afterState: string;
}

export interface PagedMetersResponse {
  total: number;
  onlineTotal: number;
  offlineTotal: number;
  filteredTotal: number;
  page: number;
  size: number;
  items: MeterView[];
}

export interface WorkspaceProfileMeta {
  name: string;
  updatedAtIso: string;
  channelCount: number;
  meterCount: number;
  dcuCount: number;
  sizeBytes: number;
}

export interface NetworkChaosConfig {
  enabled: boolean;
  preset: string;
  mode: 'NATURAL' | 'TARGET_SLA';
  disconnectMode: 'ABRUPT_RST' | 'SILENT_BLACKHOLE' | 'GRACEFUL_FIN' | 'MIXED';
  targetOnlineRatePct: number;
  churnRatePerMinPct: number;
  mtbfSec: number;
  mttrSec: number;
  flapProbabilityPct: number;
  waveEnabled: boolean;
  waveIntervalSec: number;
  waveDropRatioPct: number;
  extraDelayMs: number;
  packetLossPct: number;
  reconnectRatePerSec: number;
  includeDirectMeters: boolean;
  includeDcus: boolean;
  includePlcChildren: boolean;
}

export interface NetworkChaosCategoryStats {
  total: number;
  online: number;
  chaosOffline: number;
  blackhole: number;
  manualOffline: number;
  instantOnlineRatePct: number;
  slaOnlineRatePct: number;
}

export interface NetworkChaosTrendPoint {
  tsMs: number;
  timeLabel: string;
  overallRatePct: number;
  directRatePct: number;
  plcRatePct: number;
  targetRatePct: number;
}

export interface DeviceChaosView {
  logicalAddr: string;
  deviceType: string;
  parentDcuAddr?: string;
  phase: string;
  pinned: boolean;
  recoverInSec: number;
  observedSec: number;
  onlineSec: number;
  slaRatePct: number;
  dropCount: number;
  flapCount: number;
}

export interface NetworkChaosSnapshot {
  config: NetworkChaosConfig;
  startedAtMs: number;
  elapsedRealSec: number;
  elapsedVirtualSec: number;
  waveCount: number;
  overall: NetworkChaosCategoryStats;
  direct: NetworkChaosCategoryStats;
  dcu: NetworkChaosCategoryStats;
  plc: NetworkChaosCategoryStats;
  pinnedAddrs: string[];
  trend: NetworkChaosTrendPoint[];
  activeDevices: Record<string, DeviceChaosView>;
}

export interface HsmConfig {
  id?: string;
  tcpEnabled: boolean;
  tcpHost: string;
  tcpPort: number;
  framingMode: 'AUTO' | 'CRLF' | 'STX_ETX_LRC' | 'LEN_PREFIX_2B' | string;
  defaultIin: string;
  defaultBaseYear: number;
  ddtkHex: string;
  faultMode: 'NORMAL' | 'TIMEOUT' | 'UNKNOWN_SGC' | 'KRN_EXPIRED' | 'CORRUPT_CRC' | 'DUPLICATE_TID' | string;
  updatedAt?: number;
}

export interface HsmStatusSnapshot {
  config: HsmConfig;
  tcpRunning: boolean;
  boundPort: number;
  lastBindError?: string | null;
  activeConnections: number;
  totalTcpRequests: number;
  dialect: string;
  supplyKeyCount: number;
}

export interface HsmSupplyKey {
  id?: string;
  sgc: string;
  krn: number;
  eaCode: number;
  vendingKeyHex: string;
  baseDateYear: number;
  status: 'ACTIVE' | 'EXPIRED' | string;
  remark?: string;
  updatedAt?: number;
}

export interface HsmAuditEntry {
  id: number;
  tsMs: number;
  timeStr: string;
  source: string;
  remoteAddr?: string;
  cmdType: string;
  drn?: string;
  reqSummary: string;
  rawRequest?: string;
  resultCode: string;
  tokensOut?: string;
  latencyMs: number;
}

export interface StsDecodedToken {
  rawDigits: string;
  formattedToken: string;
  tokenClass: number;
  subClass: number;
  tokenType: string;
  typeLabel: string;
  crcValid: boolean;
  expectedCrcHex: string;
  actualCrcHex: string;
  rnd: number;
  tid: number;
  tidUtcTime: string;
  transferUnits: number;
  rolloverTid?: boolean;
  newKt?: number;
  newKrn?: number;
  newTi?: number;
  keyHalfHex?: string;
  matchedSgc?: string;
  matchedTi?: number;
  matchedKrn?: number;
  matchedKt?: number;
  matchedDecoderKeyHex?: string;
}

export interface HsmDecodeDiagnosis {
  drn: string;
  tokenFormatted: string;
  valid: boolean;
  decoded: StsDecodedToken;
  diagnosis: string;
  virtualMeterCheck?: {
    keyMatchesMeter: boolean;
    meterActiveSgc: string;
    meterActiveTi: number;
    meterActiveKrn: number;
    meterActiveKt: number;
    tidReplayCheck: string;
  };
}
