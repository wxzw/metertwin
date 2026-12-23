import type {
  CatalogItem,
  ChannelConfig,
  ChannelView,
  CommandRecord,
  CosemClassSpec,
  CsvPreviewResult,
  CustomObisOverride,
  DcuChildNode,
  DcuView,
  DecodeResult,
  EventLogEntry,
  ExplorerSearchResponse,
  LoadTestMetrics,
  MeterLogEvent,
  MeterSimSnapshot,
  MeterView,
  PagedMetersResponse,
  ProfilePreview,
  ProtocolFamily,
  SimPresets,
  VirtualClockState,
  WorkspaceProfileMeta,
} from '../types';

let cachedBaseUrl: string | null = null;
let resolvingBasePromise: Promise<string> | null = null;

function isTauriDesktop(): boolean {
  return typeof window !== 'undefined' && '__TAURI_INTERNALS__' in window;
}

export async function getApiBaseUrl(): Promise<string> {
  if (!isTauriDesktop()) return '';
  if (cachedBaseUrl !== null) return cachedBaseUrl;
  if (!resolvingBasePromise) {
    resolvingBasePromise = import('@tauri-apps/api/core')
      .then(({ invoke }) => invoke<number>('get_backend_port'))
      .then((port) => {
        cachedBaseUrl = `http://127.0.0.1:${port}`;
        return cachedBaseUrl;
      })
      .catch(() => {
        cachedBaseUrl = 'http://127.0.0.1:18090';
        return cachedBaseUrl;
      });
  }
  return resolvingBasePromise;
}

async function http<T = any>(url: string, init?: RequestInit): Promise<T> {
  const base = await getApiBaseUrl();
  const fullUrl = url.startsWith('http') ? url : `${base}${url}`;
  const res = await fetch(fullUrl, {
    headers: { 'Content-Type': 'application/json', ...(init?.headers || {}) },
    ...init,
  });
  const text = await res.text();
  const data = text ? JSON.parse(text) : {};
  if (!res.ok) {
    throw new Error(data.message || `HTTP ${res.status}`);
  }
  return data as T;
}

export const api = {
  health: () => http('/api/system/health'),
  templates: () => http<any[]>('/api/templates'),
  channels: () => http<ChannelView[]>('/api/channels'),
  saveChannel: (body: ChannelConfig) => http<ChannelView>('/api/channels', { method: 'POST', body: JSON.stringify(body) }),
  deleteChannel: (id: string) => http(`/api/channels/${id}`, { method: 'DELETE' }),
  startChannel: (id: string) => http<ChannelView>(`/api/channels/${id}/start`, { method: 'POST' }),
  stopChannel: (id: string) => http<ChannelView>(`/api/channels/${id}/stop`, { method: 'POST' }),

  meters: () => http<MeterView[]>('/api/meters'),
  metersPaged: (params: { page?: number; size?: number; status?: string; q?: string; channelId?: string; persona?: string; condition?: string; sort?: string }) => {
    const sp = new URLSearchParams();
    Object.entries(params).forEach(([k, v]) => {
      if (v !== undefined && v !== null && v !== '') sp.set(k, String(v));
    });
    return http<PagedMetersResponse>(`/api/meters/paged?${sp.toString()}`);
  },
  createMeter: (body: any) => http<MeterView>('/api/meters', { method: 'POST', body: JSON.stringify(body) }),
  updateMeter: (id: string, body: any) => http<MeterView>(`/api/meters/${id}`, { method: 'PUT', body: JSON.stringify(body) }),
  batchMeters: (body: any) => http<MeterView[]>('/api/meters/batch-create', { method: 'POST', body: JSON.stringify(body) }),
  deleteMeter: (id: string) => http(`/api/meters/${id}`, { method: 'DELETE' }),
  meterOnline: (id: string) => http<MeterView>(`/api/meters/${id}/online`, { method: 'POST' }),
  meterOffline: (id: string) => http<MeterView>(`/api/meters/${id}/offline`, { method: 'POST' }),
  onlineAll: (channelId?: string) =>
    http(`/api/meters/online-all${channelId ? `?channelId=${encodeURIComponent(channelId)}` : ''}`, { method: 'POST' }),
  offlineAll: (channelId?: string) =>
    http(`/api/meters/offline-all${channelId ? `?channelId=${encodeURIComponent(channelId)}` : ''}`, { method: 'POST' }),
  meterHeartbeat: (id: string) => http(`/api/meters/${id}/heartbeat`, { method: 'POST' }),
  meterState: (id: string, body: any) => http<MeterView>(`/api/meters/${id}/state`, { method: 'POST', body: JSON.stringify(body) }),

  dcus: () => http<DcuView[]>('/api/dcus'),
  createDcu: (body: any) => http<DcuView>('/api/dcus', { method: 'POST', body: JSON.stringify(body) }),
  updateDcu: (id: string, body: any) => http<DcuView>(`/api/dcus/${id}`, { method: 'PUT', body: JSON.stringify(body) }),
  deleteDcu: (id: string) => http(`/api/dcus/${id}`, { method: 'DELETE' }),
  dcuOnline: (id: string) => http<DcuView>(`/api/dcus/${id}/online`, { method: 'POST' }),
  dcuOffline: (id: string) => http<DcuView>(`/api/dcus/${id}/offline`, { method: 'POST' }),
  dcuHeartbeat: (id: string) => http(`/api/dcus/${id}/heartbeat`, { method: 'POST' }),
  addDcuChild: (id: string, body: DcuChildNode) =>
    http<DcuView>(`/api/dcus/${id}/children`, { method: 'POST', body: JSON.stringify(body) }),
  setDcuChildrenStatus: (id: string, meterAddrs: string[] | null, online: boolean) =>
    http<DcuView>(`/api/dcus/${id}/children/status`, { method: 'POST', body: JSON.stringify({ meterAddrs, online }) }),
  batchRemoveDcuChildren: (id: string, meterAddrs: string[]) =>
    http<DcuView>(`/api/dcus/${id}/children/batch-remove`, { method: 'POST', body: JSON.stringify({ meterAddrs }) }),
  triggerDcuStorm: (id: string, body: { powerDown: boolean; ratioPercent?: number; pushNow?: boolean }) =>
    http<{ ok: boolean; dcuAddr: string; powerDown: boolean; affectedCount: number; pushedCount: number; eventCode: number }>(
      `/api/dcus/${id}/storm`,
      { method: 'POST', body: JSON.stringify(body) }
    ),
  removeDcuChild: (id: string, addr: string) =>
    http<DcuView>(`/api/dcus/${id}/children/${encodeURIComponent(addr)}`, { method: 'DELETE' }),

  simPresets: () => http<SimPresets>('/api/sim/presets'),
  simSnap: (addr: string) => http<MeterSimSnapshot>(`/api/sim/${encodeURIComponent(addr)}`),
  setPersona: (addr: string, persona: string) =>
    http<MeterSimSnapshot>(`/api/sim/${encodeURIComponent(addr)}/persona`, { method: 'POST', body: JSON.stringify({ persona }) }),
  setCondition: (addr: string, condition: string) =>
    http<MeterSimSnapshot>(`/api/sim/${encodeURIComponent(addr)}/condition`, { method: 'POST', body: JSON.stringify({ condition }) }),
  setBaseEnergy: (addr: string, targetKwh: number, lock: boolean) =>
    http<MeterSimSnapshot>(`/api/sim/${encodeURIComponent(addr)}/base-energy`, { method: 'POST', body: JSON.stringify({ targetKwh, lock }) }),
  setSimFlags: (addr: string, body: any) =>
    http<MeterSimSnapshot>(`/api/sim/${encodeURIComponent(addr)}/flags`, { method: 'POST', body: JSON.stringify(body) }),
  upsertOverride: (addr: string, body: CustomObisOverride) =>
    http<MeterSimSnapshot>(`/api/sim/${encodeURIComponent(addr)}/overrides`, { method: 'POST', body: JSON.stringify(body) }),
  removeOverride: (addr: string, obis: string) =>
    http<MeterSimSnapshot>(`/api/sim/${encodeURIComponent(addr)}/overrides?obis=${encodeURIComponent(obis)}`, { method: 'DELETE' }),
  listEvents: (addr: string) => http<EventLogEntry[]>(`/api/sim/${encodeURIComponent(addr)}/events`),
  clearEvents: (addr: string) => http(`/api/sim/${encodeURIComponent(addr)}/events`, { method: 'DELETE' }),
  triggerEvent: (addr: string, body: any) =>
    http<{ event: EventLogEntry; pushed: boolean }>(`/api/sim/${encodeURIComponent(addr)}/events/trigger`, {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  profilePreview: (addr: string, obis: string, rows = 20) =>
    http<ProfilePreview>(`/api/sim/${encodeURIComponent(addr)}/profile/preview?obis=${encodeURIComponent(obis)}&rows=${rows}`),
  setLpGap: (addr: string, enabled: boolean, startHour: number, endHour: number) =>
    http<MeterSimSnapshot>(`/api/sim/${encodeURIComponent(addr)}/profile/gap`, {
      method: 'POST',
      body: JSON.stringify({ enabled, startHour, endHour }),
    }),
  templatesReady: (addr: string) =>
    http<MeterSimSnapshot>(`/api/sim/${encodeURIComponent(addr)}/templates/ready`, { method: 'POST' }),
  templatesReset: (addr: string) =>
    http<MeterSimSnapshot>(`/api/sim/${encodeURIComponent(addr)}/templates/reset`, { method: 'POST' }),
  otaConfig: (addr: string, body: any) =>
    http<MeterSimSnapshot>(`/api/sim/${encodeURIComponent(addr)}/ota/config`, { method: 'POST', body: JSON.stringify(body) }),
  otaReset: (addr: string) =>
    http<MeterSimSnapshot>(`/api/sim/${encodeURIComponent(addr)}/ota/reset`, { method: 'POST' }),
  prepayConfig: (addr: string, body: any) =>
    http<MeterSimSnapshot>(`/api/sim/${encodeURIComponent(addr)}/prepay/config`, { method: 'POST', body: JSON.stringify(body) }),
  applyToken: (addr: string, token: string, creditAmount?: number) =>
    http<{ message: string; snapshot: MeterSimSnapshot }>(`/api/sim/${encodeURIComponent(addr)}/prepay/token`, {
      method: 'POST',
      body: JSON.stringify({ token, creditAmount }),
    }),
  prepayStsProfile: (addr: string, body: any) =>
    http<MeterSimSnapshot>(`/api/sim/${encodeURIComponent(addr)}/prepay/sts-profile`, {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  prepayStsReset: (addr: string, mode: 'FACTORY_DDTK' | 'DEFAULT_DUTK' | 'CLEAR_TID_ONLY') =>
    http<MeterSimSnapshot>(`/api/sim/${encodeURIComponent(addr)}/prepay/sts-reset`, {
      method: 'POST',
      body: JSON.stringify({ mode }),
    }),

  getClock: () => http<VirtualClockState>('/api/clock'),
  configClock: (body: { speedMultiplier?: number; paused?: boolean; offsetFromRealSec?: number }) =>
    http<VirtualClockState>('/api/clock/config', { method: 'POST', body: JSON.stringify(body) }),
  jumpClock: (preset: string) =>
    http<VirtualClockState>('/api/clock/jump', { method: 'POST', body: JSON.stringify({ preset }) }),
  listCommands: (addr?: string, limit = 100) => {
    const sp = new URLSearchParams({ limit: String(limit) });
    if (addr) sp.set('addr', addr);
    return http<CommandRecord[]>(`/api/commands?${sp.toString()}`);
  },
  clearCommands: (addr?: string) =>
    http(`/api/commands${addr ? `?addr=${encodeURIComponent(addr)}` : ''}`, { method: 'DELETE' }),

  explorerSearch: (protocol: ProtocolFamily | 'ALL', q: string, category: string, meterAddr?: string) => {
    const params = new URLSearchParams();
    if (protocol !== 'ALL') params.set('protocol', protocol);
    if (q) params.set('q', q);
    if (category && category !== 'all') params.set('category', category);
    if (meterAddr) params.set('meterAddr', meterAddr);
    return http<ExplorerSearchResponse>(`/api/explorer/search?${params.toString()}`);
  },
  cosemClass: (classId: number) => http<CosemClassSpec>(`/api/explorer/classes/${classId}`),
  buildRequest: (body: { protocol: string; code: string; classId?: number; attrIndex?: number; meterAddr?: string }) =>
    http<{ wrapperHex: string; pduHex: string }>('/api/explorer/build-request', { method: 'POST', body: JSON.stringify(body) }),
  customItems: () => http<CatalogItem[]>('/api/explorer/custom-items'),
  saveCustomItem: (body: CatalogItem) => http<CatalogItem>('/api/explorer/custom-items', { method: 'POST', body: JSON.stringify(body) }),
  batchCustomItems: (items: CatalogItem[]) =>
    http<{ imported: number }>('/api/explorer/custom-items/batch', { method: 'POST', body: JSON.stringify(items) }),
  deleteCustomItem: (protocol: string, code: string) =>
    http(`/api/explorer/custom-items?protocol=${encodeURIComponent(protocol)}&code=${encodeURIComponent(code)}`, { method: 'DELETE' }),

  decodeHex: (hex: string, meterAddr?: string, keys?: { blockCipherKey?: string; authenticationKey?: string; systemTitle?: string }) =>
    http<DecodeResult>('/api/decoder/decode', {
      method: 'POST',
      body: JSON.stringify({ hex, meterAddr, ...(keys || {}) }),
    }),

  liveLogs: () => http<MeterLogEvent[]>('/api/logs/live'),
  clearLogs: () => http('/api/logs', { method: 'DELETE' }),
  loadTest: () => http<LoadTestMetrics>('/api/loadtest'),
  toggleLoadTest: (enabled: boolean) =>
    http<LoadTestMetrics>('/api/loadtest/toggle', { method: 'POST', body: JSON.stringify({ enabled }) }),
  resetLoadTest: () => http<LoadTestMetrics>('/api/loadtest/reset', { method: 'POST' }),

  quickPaste: (body: any) => http<{ createdCount: number; skippedExisting: number }>('/api/import/quick-paste', {
    method: 'POST',
    body: JSON.stringify(body),
  }),
  csvPreview: (csvText: string, defaultChannelId?: string, defaultTemplateId?: string) =>
    http<CsvPreviewResult>('/api/import/csv/preview', {
      method: 'POST',
      body: JSON.stringify({ csvText, defaultChannelId, defaultTemplateId }),
    }),
  csvCommit: (csvText: string, defaultChannelId?: string, defaultTemplateId?: string) =>
    http<{ created: number; updated: number; dcuChildrenBound: number; errors: string[] }>('/api/import/csv/commit', {
      method: 'POST',
      body: JSON.stringify({ csvText, defaultChannelId, defaultTemplateId }),
    }),
  exportBundle: () => http<any>('/api/workspace/bundle'),
  importBundle: (bundle: any, mode: 'MERGE' | 'REPLACE') =>
    http<any>(`/api/workspace/bundle?mode=${mode}`, { method: 'POST', body: JSON.stringify(bundle) }),
  listWorkspaceProfiles: () => http<WorkspaceProfileMeta[]>('/api/workspace/profiles'),
  saveWorkspaceProfile: (name: string) =>
    http<WorkspaceProfileMeta>(`/api/workspace/profiles/${encodeURIComponent(name)}`, { method: 'POST' }),
  loadWorkspaceProfile: (name: string) =>
    http<any>(`/api/workspace/profiles/${encodeURIComponent(name)}/load`, { method: 'POST' }),
  deleteWorkspaceProfile: (name: string) =>
    http(`/api/workspace/profiles/${encodeURIComponent(name)}`, { method: 'DELETE' }),

  // Network Chaos & SLA Audit
  getNetworkSim: () => http<import('../types').NetworkChaosSnapshot>('/api/network-sim'),
  applyNetworkSimPreset: (presetId: string) =>
    http<import('../types').NetworkChaosSnapshot>(`/api/network-sim/preset/${encodeURIComponent(presetId)}`, { method: 'POST' }),
  updateNetworkSimConfig: (cfg: import('../types').NetworkChaosConfig) =>
    http<import('../types').NetworkChaosSnapshot>('/api/network-sim/config', { method: 'POST', body: JSON.stringify(cfg) }),
  resetNetworkSimStats: () =>
    http<import('../types').NetworkChaosSnapshot>('/api/network-sim/reset-stats', { method: 'POST' }),
  toggleNetworkSimPin: (addr: string) =>
    http<import('../types').NetworkChaosSnapshot>(`/api/network-sim/pin/${encodeURIComponent(addr)}`, { method: 'POST' }),
  triggerNetworkSimWave: () =>
    http<import('../types').NetworkChaosSnapshot>('/api/network-sim/wave', { method: 'POST' }),
  networkSimReportCsvUrl: () => '/api/network-sim/report.csv',

  // Virtual STS Token HSM
  hsmStatus: () => http<import('../types').HsmStatusSnapshot>('/api/hsm/v1/status'),
  hsmUpdateConfig: (cfg: Partial<import('../types').HsmConfig>) =>
    http<import('../types').HsmStatusSnapshot>('/api/hsm/v1/config', { method: 'POST', body: JSON.stringify(cfg) }),
  hsmListKeys: () => http<import('../types').HsmSupplyKey[]>('/api/hsm/v1/keys'),
  hsmUpsertKey: (key: Partial<import('../types').HsmSupplyKey>) =>
    http<import('../types').HsmSupplyKey>('/api/hsm/v1/keys', { method: 'POST', body: JSON.stringify(key) }),
  hsmRandomKey: () => http<{ vendingKeyHex: string }>('/api/hsm/v1/keys/random', { method: 'POST' }),
  hsmDeleteKey: (id: string) => http(`/api/hsm/v1/keys/${encodeURIComponent(id)}`, { method: 'DELETE' }),
  hsmAuditLogs: (drn?: string, limit = 100) => {
    const sp = new URLSearchParams({ limit: String(limit) });
    if (drn) sp.set('drn', drn);
    return http<import('../types').HsmAuditEntry[]>(`/api/hsm/v1/audit-logs?${sp.toString()}`);
  },
  hsmClearAuditLogs: () => http('/api/hsm/v1/audit-logs', { method: 'DELETE' }),
  hsmGenerateCredit: (body: {
    drn?: string;
    meterAddr?: string;
    sgc?: string;
    ti?: number;
    krn?: number;
    kt?: number;
    subClass?: number;
    amountUnits: number;
    overrideTid?: number | null;
    syncApplyToVirtualMeter?: boolean;
    source?: string;
  }) =>
    http<{
      code: string;
      drn: string;
      token: string;
      tokenFormatted: string;
      tid: number;
      tidUtcTime: string;
      encodedUnits: number;
      appliedMeterMessage?: string;
    }>('/api/hsm/v1/tokens/credit', { method: 'POST', body: JSON.stringify(body) }),
  hsmGenerateManagement: (body: {
    drn?: string;
    meterAddr?: string;
    sgc?: string;
    ti?: number;
    krn?: number;
    kt?: number;
    action: 'CLEAR_CREDIT' | 'CLEAR_TAMPER' | 'SET_MAX_POWER' | 'METER_TEST' | string;
    paramValue?: number;
    overrideTid?: number | null;
    syncApplyToVirtualMeter?: boolean;
    source?: string;
  }) =>
    http<{
      code: string;
      drn: string;
      action: string;
      token: string;
      tokenFormatted: string;
      tid: number;
      tidUtcTime: string;
      paramValue: number;
      appliedMeterMessage?: string;
    }>('/api/hsm/v1/tokens/management', { method: 'POST', body: JSON.stringify(body) }),
  hsmGenerateKeyChange: (body: {
    drn?: string;
    meterAddr?: string;
    oldSgc: string;
    oldTi: number;
    oldKrn: number;
    oldKt: number;
    newSgc: string;
    newTi: number;
    newKrn: number;
    newKt: number;
    rolloverTid: boolean;
    syncApplyToVirtualMeter?: boolean;
    source?: string;
  }) =>
    http<{
      code: string;
      drn: string;
      kct1: string;
      kct1Formatted: string;
      kct2: string;
      kct2Formatted: string;
      rolloverTid: boolean;
      newDecoderKeyHex: string;
      appliedMeterMessage?: string;
    }>('/api/hsm/v1/tokens/key-change', { method: 'POST', body: JSON.stringify(body) }),
  hsmDecodeToken: (body: { drn?: string; meterAddr?: string; token: string }) =>
    http<import('../types').HsmDecodeDiagnosis>('/api/hsm/v1/tokens/decode', { method: 'POST', body: JSON.stringify(body) }),
};

export function createEventsSocket(
  onPacket: (msg: { type: string; data?: any }) => void,
  onStatus: (connected: boolean) => void
): () => void {
  let disposed = false;
  let timer: number | undefined;
  let ws: WebSocket | null = null;

  const connect = async () => {
    if (disposed) return;
    let wsUrl: string;
    if (isTauriDesktop()) {
      const base = await getApiBaseUrl();
      const wsBase = base.replace(/^http/i, 'ws');
      wsUrl = `${wsBase}/ws/events`;
    } else {
      const proto = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
      wsUrl = `${proto}//${window.location.host}/ws/events`;
    }
    if (disposed) return;
    ws = new WebSocket(wsUrl);
    ws.onopen = () => onStatus(true);
    ws.onmessage = (ev) => {
      try {
        onPacket(JSON.parse(ev.data));
      } catch {
        // ignore invalid message
      }
    };
    ws.onclose = () => {
      onStatus(false);
      if (!disposed) {
        timer = window.setTimeout(connect, 2200);
      }
    };
    ws.onerror = () => {
      ws?.close();
    };
  };

  connect();
  return () => {
    disposed = true;
    if (timer) window.clearTimeout(timer);
    ws?.close();
  };
}
