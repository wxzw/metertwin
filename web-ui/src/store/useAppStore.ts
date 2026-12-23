import { create } from 'zustand';
import { api, createEventsSocket } from '../api/client';
import type {
  ChannelView,
  CommandRecord,
  DcuView,
  FontSizeMode,
  HsmAuditEntry,
  HsmStatusSnapshot,
  LangCode,
  LoadTestMetrics,
  MainView,
  MeterLogEvent,
  MeterView,
  NetworkChaosSnapshot,
  SimPresets,
  ThemeMode,
  VirtualClockState,
} from '../types';

const THEME_KEY = 'metertwin.theme';
const FONT_SIZE_KEY = 'metertwin.fontSize';
const LANG_KEY = 'metertwin.lang';

function readTheme(): ThemeMode {
  const saved = localStorage.getItem(THEME_KEY);
  return saved === 'dark' ? 'dark' : 'light';
}

function readFontSize(): FontSizeMode {
  const saved = localStorage.getItem(FONT_SIZE_KEY);
  if (saved === 'compact' || saved === 'large') return saved;
  return 'normal';
}

function readLang(): LangCode {
  const saved = localStorage.getItem(LANG_KEY);
  return saved === 'en-US' ? 'en-US' : 'zh-CN';
}

function applyThemeDom(theme: ThemeMode) {
  document.documentElement.dataset.theme = theme;
  document.documentElement.style.colorScheme = theme;
  localStorage.setItem(THEME_KEY, theme);
}

function applyFontSizeDom(fontSize: FontSizeMode) {
  document.documentElement.dataset.fontSize = fontSize;
  localStorage.setItem(FONT_SIZE_KEY, fontSize);
}

export interface ConfirmDialogOptions {
  title: string;
  message: string;
  detail?: string;
  confirmLabel?: string;
  danger?: boolean;
  onConfirm: () => Promise<void> | void;
}

interface AppState {
  theme: ThemeMode;
  fontSize: FontSizeMode;
  lang: LangCode;
  activeView: MainView;
  wsConnected: boolean;
  loading: boolean;
  toast: string | null;

  channels: ChannelView[];
  meters: MeterView[];
  dcus: DcuView[];
  templates: any[];
  presets: SimPresets;
  loadTest: LoadTestMetrics | null;
  clock: VirtualClockState | null;
  networkSim: NetworkChaosSnapshot | null;
  hsmStatus: HsmStatusSnapshot | null;
  hsmAudits: HsmAuditEntry[];
  commands: CommandRecord[];
  logs: MeterLogEvent[];

  selectedAddr: string;
  selectedDcuId: string;
  selectedChannelId: string;
  checkedMeterIds: string[];

  explorerOpen: boolean;
  explorerInitialQuery: string;
  importModalOpen: boolean;
  networkSimModalOpen: boolean;
  hsmModalOpen: boolean;
  meterModalOpen: boolean;
  editingMeter: MeterView | null;
  confirmDialog: ConfirmDialogOptions | null;

  setActiveView: (v: MainView) => void;
  toggleTheme: () => void;
  setFontSize: (mode: FontSizeMode) => void;
  toggleLang: () => void;
  notify: (msg: string) => void;
  selectMeter: (addr: string) => void;
  selectDcu: (id: string) => void;
  selectChannel: (id: string) => void;
  toggleCheckMeter: (id: string) => void;
  setCheckedMeterIds: (ids: string[]) => void;

  openExplorer: (initialQuery?: string) => void;
  closeExplorer: () => void;
  setImportModalOpen: (open: boolean) => void;
  setNetworkSimModalOpen: (open: boolean) => void;
  setNetworkSim: (snap: NetworkChaosSnapshot) => void;
  setHsmModalOpen: (open: boolean) => void;
  setHsmStatus: (snap: HsmStatusSnapshot) => void;
  openMeterModal: (meter?: MeterView | null) => void;
  closeMeterModal: () => void;
  openConfirm: (opts: ConfirmDialogOptions) => void;
  closeConfirm: () => void;

  refreshAll: () => Promise<void>;
  init: () => () => void;
  clearLogs: () => Promise<void>;
  clearCommands: (addr?: string) => Promise<void>;
  setClockState: (clock: VirtualClockState) => void;
  toggleLoadTest: () => Promise<void>;
}

const initialTheme = readTheme();
applyThemeDom(initialTheme);
const initialFontSize = readFontSize();
applyFontSizeDom(initialFontSize);

export const useAppStore = create<AppState>((set, get) => ({
  theme: initialTheme,
  fontSize: initialFontSize,
  lang: readLang(),
  activeView: 'meters',
  wsConnected: false,
  loading: false,
  toast: null,

  channels: [],
  meters: [],
  dcus: [],
  templates: [],
  presets: { personas: [], conditions: [], events: [] },
  loadTest: null,
  clock: null,
  networkSim: null,
  hsmStatus: null,
  hsmAudits: [],
  commands: [],
  logs: [],

  selectedAddr: '',
  selectedDcuId: '',
  selectedChannelId: '',
  checkedMeterIds: [],

  explorerOpen: false,
  explorerInitialQuery: '',
  importModalOpen: false,
  networkSimModalOpen: false,
  hsmModalOpen: false,
  meterModalOpen: false,
  editingMeter: null,
  confirmDialog: null,

  setActiveView: (v) => set({ activeView: v }),

  toggleTheme: () => {
    const next: ThemeMode = get().theme === 'light' ? 'dark' : 'light';
    applyThemeDom(next);
    set({ theme: next });
  },

  setFontSize: (fontSize) => {
    applyFontSizeDom(fontSize);
    set({ fontSize });
  },

  toggleLang: () => {
    const next: LangCode = get().lang === 'zh-CN' ? 'en-US' : 'zh-CN';
    localStorage.setItem(LANG_KEY, next);
    document.documentElement.lang = next;
    set({ lang: next });
  },

  notify: (msg) => {
    set({ toast: msg });
    window.setTimeout(() => {
      if (get().toast === msg) set({ toast: null });
    }, 3200);
  },

  selectMeter: (addr) => set({ selectedAddr: addr }),
  selectDcu: (id) => set({ selectedDcuId: id }),
  selectChannel: (id) => set({ selectedChannelId: id }),

  toggleCheckMeter: (id) => {
    const cur = get().checkedMeterIds;
    set({ checkedMeterIds: cur.includes(id) ? cur.filter((x) => x !== id) : [...cur, id] });
  },

  setCheckedMeterIds: (ids) => set({ checkedMeterIds: ids }),

  openExplorer: (initialQuery = '') => set({ explorerOpen: true, explorerInitialQuery: initialQuery }),
  closeExplorer: () => set({ explorerOpen: false }),
  setImportModalOpen: (open) => set({ importModalOpen: open }),
  setNetworkSimModalOpen: (open) => set({ networkSimModalOpen: open }),
  setNetworkSim: (networkSim) => set({ networkSim }),
  setHsmModalOpen: (open) => set((s) => ({ hsmModalOpen: open, activeView: open ? 'hsm' : s.activeView })),
  setHsmStatus: (hsmStatus) => set({ hsmStatus }),
  openMeterModal: (meter = null) => set({ meterModalOpen: true, editingMeter: meter }),
  closeMeterModal: () => set({ meterModalOpen: false, editingMeter: null }),
  openConfirm: (opts) => set({ confirmDialog: opts }),
  closeConfirm: () => set({ confirmDialog: null }),

  refreshAll: async () => {
    set({ loading: true });
    try {
      const [channels, meters, dcus, templates, presets, loadTest, live, clock, commands, networkSim, hsmStatus] = await Promise.all([
        api.channels(),
        api.meters(),
        api.dcus(),
        api.templates(),
        api.simPresets(),
        api.loadTest(),
        api.liveLogs(),
        api.getClock().catch(() => null),
        api.listCommands(undefined, 150).catch(() => []),
        api.getNetworkSim().catch(() => null),
        api.hsmStatus().catch(() => null),
      ]);
      const curAddr = get().selectedAddr;
      const curDcuId = get().selectedDcuId;
      const curChId = get().selectedChannelId;
      const validIds = new Set(meters.map((m) => m.config.id));
      const nextDcuId = dcus.some((d) => d.config.id === curDcuId) ? curDcuId : (dcus[0]?.config.id || '');
      const nextChId = channels.some((c) => c.config.id === curChId) ? curChId : (channels[0]?.config.id || '');
      set({
        channels,
        meters,
        dcus,
        templates,
        presets,
        loadTest,
        clock,
        commands,
        networkSim,
        hsmStatus,
        logs: [...live].reverse(),
        selectedAddr: curAddr || meters[0]?.config.logicalAddr || dcus[0]?.config.children[0]?.meterAddr || '',
        selectedDcuId: nextDcuId,
        selectedChannelId: nextChId,
        checkedMeterIds: get().checkedMeterIds.filter((id) => validIds.has(id)),
      });
    } catch (e: any) {
      get().notify(e.message || 'Failed to load data');
    } finally {
      set({ loading: false });
    }
  },

  init: () => {
    get().refreshAll();
    const disposeWs = createEventsSocket(
      (msg) => {
        if (msg.type === 'LOG' && msg.data) {
          set((s) => ({ logs: [msg.data, ...s.logs].slice(0, 260) }));
        } else if (msg.type === 'STATE_UPDATE' && msg.data) {
          set((s) => {
            const idx = s.meters.findIndex((m) => m.config.id === msg.data.config.id);
            if (idx < 0) return s;
            const copy = [...s.meters];
            copy[idx] = msg.data;
            return { meters: copy };
          });
        } else if (msg.type === 'STATE_BATCH' && Array.isArray(msg.data)) {
          set((s) => {
            const byId = new Map<string, MeterView>();
            for (const mv of msg.data as MeterView[]) {
              if (mv?.config?.id) byId.set(mv.config.id, mv);
            }
            if (byId.size === 0) return s;
            return { meters: s.meters.map((m) => byId.get(m.config.id) ?? m) };
          });
        } else if (msg.type === 'COMMAND_LEDGER' && msg.data) {
          set((s) => ({ commands: [msg.data as CommandRecord, ...s.commands].slice(0, 200) }));
        } else if (msg.type === 'CLOCK_UPDATE' && msg.data) {
          set({ clock: msg.data as VirtualClockState });
        } else if (msg.type === 'NETWORK_SIM_UPDATE' && msg.data) {
          set({ networkSim: msg.data as NetworkChaosSnapshot });
        } else if (msg.type === 'HSM_STATUS' && msg.data) {
          set({ hsmStatus: msg.data as HsmStatusSnapshot });
        } else if (msg.type === 'HSM_AUDIT' && msg.data) {
          set((s) => ({ hsmAudits: [msg.data as HsmAuditEntry, ...s.hsmAudits].slice(0, 150) }));
        } else if (msg.type === 'CHANNEL_UPDATE' && msg.data) {
          set((s) => {
            const idx = s.channels.findIndex((c) => c.config.id === msg.data.config.id);
            if (idx < 0) return s;
            const copy = [...s.channels];
            copy[idx] = msg.data;
            return { channels: copy };
          });
        } else if (msg.type === 'METER_REMOVED' && msg.data) {
          set((s) => ({ meters: s.meters.filter((m) => m.config.id !== msg.data) }));
        } else if (msg.type === 'LOG_CLEARED') {
          set({ logs: [] });
        }
      },
      (wsConnected) => {
        const wasConnected = get().wsConnected;
        set({ wsConnected });
        if (wsConnected && !wasConnected) {
          get().refreshAll();
        }
      }
    );

    const perfTimer = window.setInterval(() => {
      api.loadTest().then((loadTest) => set({ loadTest })).catch(() => {});
      api.getClock().then((clock) => set({ clock })).catch(() => {});
    }, 3000);

    return () => {
      disposeWs();
      window.clearInterval(perfTimer);
    };
  },

  clearLogs: async () => {
    await api.clearLogs();
    set({ logs: [] });
  },

  clearCommands: async (addr?: string) => {
    await api.clearCommands(addr);
    set((s) => ({
      commands: addr ? s.commands.filter((c) => c.logicalAddr !== addr) : [],
    }));
  },

  setClockState: (clock) => set({ clock }),

  toggleLoadTest: async () => {
    const next = !(get().loadTest?.enabled);
    const updated = await api.toggleLoadTest(next);
    set({ loadTest: updated });
  },
}));
