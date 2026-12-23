import { useEffect, useMemo, useState } from 'react';
import {
  BellRing,
  BookOpen,
  ClipboardCheck,
  Clock,
  Cpu,
  Crosshair,
  Gauge,
  Pause,
  Play,
  Power,
  PowerOff,
  RefreshCw,
  Send,
  Shuffle,
  Sliders,
  Terminal,
  Trash2,
  TrendingUp,
  Zap,
} from 'lucide-react';
import { api } from '../../api/client';
import { getMessages } from '../../i18n';
import { useAppStore } from '../../store/useAppStore';
import type { DecodeResult, EventLogEntry, MeterSimSnapshot, ProfilePreview } from '../../types';

type TwinTab = 'readout' | 'linkage' | 'profiles' | 'events' | 'commands' | 'logs';

const COL_LABEL_EN: Record<string, string> = {
  '+A 总': '+A Total',
  '-A 总': '-A Total',
  '+R 总': '+R Total',
  '-R 总': '-R Total',
  '正向有功总': 'Import Active (+A)',
  '反向有功总': 'Export Active (-A)',
  '正向无功总': 'Import Reactive (+R)',
  '反向无功总': 'Export Reactive (-R)',
  '总有功功率': 'Active Power',
  '有功功率': 'Active Power',
  '总无功功率': 'Reactive Power',
  'A相电压': 'Voltage L1',
  'B相电压': 'Voltage L2',
  'C相电压': 'Voltage L3',
  'A相电流': 'Current L1',
  'B相电流': 'Current L2',
  'C相电流': 'Current L3',
  '功率因数': 'Power Factor',
  '状态字': 'Status Word',
  '事件代码': 'Event Code',
  '事件码': 'Event Code',
  '事件描述': 'Description',
  '告警寄存器': 'Alarm Register',
};

function formatPacketDir(dir: string, isZh: boolean): string {
  if (!isZh) return dir;
  if (dir === 'UP') return '上行 UP';
  if (dir === 'DOWN') return '下行 DOWN';
  if (dir === 'RX') return '接收 RX';
  if (dir === 'TX') return '发送 TX';
  return dir;
}

function formatPacketSummary(summary: string, isZh: boolean): string {
  if (!isZh || !summary) return summary;
  return summary
    .replace('Heartbeat frame sent', '已发送心跳保活帧')
    .replace('Received login/heartbeat ACK', '收到主站登录/心跳确认 (ACK)')
    .replace('Login frame sent', '已发送设备登录注册帧')
    .replace('Outbound TCP connected', '主动上行 TCP 连接已建立')
    .replace('Outbound TCP disconnected', '主动上行 TCP 连接已断开');
}

export function DigitalTwinDrawer() {
  const {
    lang,
    selectedAddr,
    meters,
    presets,
    logs,
    commands,
    clearLogs,
    clearCommands,
    openExplorer,
    setHsmModalOpen,
    refreshAll,
    notify,
  } = useAppStore();
  const t = getMessages(lang);
  const isZh = lang === 'zh-CN';

  const [tab, setTab] = useState<TwinTab>('readout');
  const [snap, setSnap] = useState<MeterSimSnapshot | null>(null);
  const [preview, setPreview] = useState<ProfilePreview | null>(null);
  const [events, setEvents] = useState<EventLogEntry[]>([]);
  const [profileObis, setProfileObis] = useState('1.0.99.1.0.255');
  const [hoverHour, setHoverHour] = useState<number | null>(null);
  const [connBusy, setConnBusy] = useState(false);
  const [cmdScope, setCmdScope] = useState<'meter' | 'all'>('meter');
  const [logsPaused, setLogsPaused] = useState(false);
  const [frozenLogs, setFrozenLogs] = useState(logs);

  const [baseKwh, setBaseKwh] = useState(0);
  const [lockKwh, setLockKwh] = useState(false);
  const [ovObis, setOvObis] = useState('');
  const [ovVal, setOvVal] = useState('');
  const [ovFault, setOvFault] = useState<any>('NONE');
  const [clockShift, setClockShift] = useState(0);

  const [stsToken, setStsToken] = useState('');
  const [limKw, setLimKw] = useState(15);
  const [otaMissing, setOtaMissing] = useState('');

  const [evPreset, setEvPreset] = useState('METER_COVER_OPEN');
  const [evPushFmt, setEvPushFmt] = useState('DATA_NOTIFICATION');
  const [evLink, setEvLink] = useState(true);
  const [evPushNow, setEvPushNow] = useState(true);

  const [hexIn, setHexIn] = useState('');
  const [decoded, setDecoded] = useState<DecodeResult | null>(null);
  const [pktFilter, setPktFilter] = useState('');
  const [showCipherKeys, setShowCipherKeys] = useState(false);
  const [decEk, setDecEk] = useState('');
  const [decAk, setDecAk] = useState('');
  const [decSysTitle, setDecSysTitle] = useState('');

  const meterObj = useMemo(() => meters.find((m) => m.config.logicalAddr === selectedAddr), [meters, selectedAddr]);
  const isOnline = meterObj?.runtime.status === 'ONLINE';

  const visibleCommands = useMemo(() => {
    if (cmdScope === 'all') return commands;
    return commands.filter((c) => c.logicalAddr === selectedAddr);
  }, [commands, cmdScope, selectedAddr]);

  const meterLogs = useMemo(() => {
    const src = logsPaused ? frozenLogs : logs;
    const q = pktFilter.trim().toLowerCase();
    const base = selectedAddr ? src.filter((l) => l.logicalAddr === selectedAddr) : src;
    const pool = base.length > 0 ? base : src;
    if (!q) return pool.slice(0, 80);
    return pool.filter((l) => `${l.logicalAddr || ''} ${l.summary || ''}`.toLowerCase().includes(q)).slice(0, 80);
  }, [logs, frozenLogs, logsPaused, selectedAddr, pktFilter]);

  const loadAll = async () => {
    if (!selectedAddr) return;
    try {
      const [s, p, evs] = await Promise.all([
        api.simSnap(selectedAddr),
        api.profilePreview(selectedAddr, profileObis, 18),
        api.listEvents(selectedAddr),
      ]);
      setSnap(s);
      setBaseKwh(Number(s.impActiveTotal.toFixed(2)));
      setLimKw(s.prepay?.limiterThresholdKw ?? 15);
      setPreview(p);
      setEvents(evs);
    } catch (e: any) {
      notify(e.message);
    }
  };

  useEffect(() => {
    loadAll();
  }, [selectedAddr, profileObis]);

  if (!selectedAddr || !snap) {
    return (
      <div style={{ flex: 1, display: 'grid', placeItems: 'center', color: 'var(--mt-text-subtle)', padding: 32, background: 'var(--mt-surface)' }}>
        <div style={{ textAlign: 'center', maxWidth: 340 }}>
          <Cpu size={32} style={{ opacity: 0.35, margin: '0 auto 10px' }} />
          <div style={{ fontSize: 'var(--mt-fs-base)', lineHeight: 1.6 }}>{t.twinEmptyHint}</div>
        </div>
      </div>
    );
  }

  const isSinglePhase = snap.phases === 1;
  const condLabel = t.conditions[snap.condition] || snap.conditionLabel;
  const currentHour = new Date().getHours();
  const curvePts = snap.hourlyCurve || [];
  const peakKw = curvePts.length ? Math.max(...curvePts) : 0;
  const curveMax = Math.max(0.5, peakKw) * 1.18;
  const svgW = 760;
  const svgH = 165;
  const padLeft = 42;
  const padRight = 16;
  const plotW = svgW - padLeft - padRight;
  const xOf = (i: number) => padLeft + (i / Math.max(1, curvePts.length - 1)) * plotW;
  const yOf = (v: number) => svgH - 24 - (v / curveMax) * (svgH - 38);

  const linePath = curvePts.map((v, i) => `${i === 0 ? 'M' : 'L'}${xOf(i).toFixed(1)},${yOf(v).toFixed(1)}`).join(' ');
  const areaPath = linePath ? `${linePath} L${xOf(curvePts.length - 1).toFixed(1)},${svgH - 24} L${padLeft},${svgH - 24} Z` : '';

  const tabs: Array<{ id: TwinTab; label: string; icon: React.ReactNode; badge?: number }> = [
    { id: 'readout', label: isZh ? '实时表盘' : 'Telemetry', icon: <Gauge size={13} /> },
    { id: 'linkage', label: isZh ? '工况与安全' : 'Condition', icon: <Sliders size={13} /> },
    { id: 'profiles', label: isZh ? '曲线冻结' : 'Profiles', icon: <TrendingUp size={13} /> },
    { id: 'events', label: isZh ? '告警上报' : 'Alarms', icon: <BellRing size={13} />, badge: events.length },
    { id: 'commands', label: isZh ? '指令台账' : 'Commands', icon: <ClipboardCheck size={13} />, badge: commands.filter((c) => c.logicalAddr === selectedAddr).length || undefined },
    { id: 'logs', label: isZh ? '解码抓包' : 'Packet Lab', icon: <Terminal size={13} />, badge: Object.keys(snap.overrides || {}).length || undefined },
  ];

  const handleDecode = async (hex?: string) => {
    const src = (hex ?? hexIn).trim();
    if (!src) return;
    setHexIn(src);
    try {
      const keys = showCipherKeys && (decEk || decAk || decSysTitle)
        ? { blockCipherKey: decEk || undefined, authenticationKey: decAk || undefined, systemTitle: decSysTitle || undefined }
        : undefined;
      setDecoded(await api.decodeHex(src, selectedAddr, keys));
    } catch (e: any) {
      notify(e.message);
    }
  };

  const handleToggleMeterConn = async () => {
    if (!meterObj) return;
    setConnBusy(true);
    try {
      if (isOnline) await api.meterOffline(meterObj.config.id);
      else await api.meterOnline(meterObj.config.id);
      await refreshAll();
    } catch (e: any) {
      notify(e.message);
    } finally {
      setConnBusy(false);
    }
  };

  const genRandomToken = async () => {
    try {
      const res = await api.hsmGenerateCredit({
        meterAddr: selectedAddr,
        drn: selectedAddr,
        sgc: snap.prepay?.sgc || '999999',
        ti: snap.prepay?.tariffIndex || 1,
        krn: snap.prepay?.keyRevision || 1,
        kt: snap.prepay?.keyType ?? 2,
        amountUnits: 100,
        source: 'WEB_UI',
      });
      setStsToken(res.tokenFormatted);
      notify(isZh ? `虚拟加密机已生成 100 kWh 标准 STS Token (TID=${res.tid})` : `Generated 100 kWh STS Token (TID=${res.tid})`);
    } catch (e: any) {
      notify(e.message);
    }
  };

  // Dynamic 1P / 3P electrical telemetry (no B/C phase zero cards on 1P, no firmware static card, no fake progress bars)
  const telemetryItems = isSinglePhase
    ? [
        { label: isZh ? '相电压 (Ua)' : 'Voltage (L1)', val: `${snap.voltageL1.toFixed(1)} V`, raw: snap.voltageL1.toFixed(1), obis: '1.0.32.7.0.255' },
        { label: isZh ? '相电流 (Ia)' : 'Current (L1)', val: `${snap.currentL1.toFixed(2)} A`, raw: snap.currentL1.toFixed(2), obis: '1.0.31.7.0.255' },
        { label: t.metricFreq, val: `${snap.frequency.toFixed(2)} Hz`, raw: snap.frequency.toFixed(2), obis: '1.0.14.7.0.255' },
        { label: t.metricMaxDemand, val: `${snap.maxDemandActive.toFixed(2)} kW`, raw: snap.maxDemandActive.toFixed(2), obis: '1.0.1.6.0.255' },
      ]
    : [
        { label: t.metricUa, val: `${snap.voltageL1.toFixed(1)} V`, raw: snap.voltageL1.toFixed(1), obis: '1.0.32.7.0.255' },
        { label: t.metricUb, val: `${snap.voltageL2.toFixed(1)} V`, raw: snap.voltageL2.toFixed(1), obis: '1.0.52.7.0.255' },
        { label: t.metricUc, val: `${snap.voltageL3.toFixed(1)} V`, raw: snap.voltageL3.toFixed(1), obis: '1.0.72.7.0.255' },
        { label: t.metricIa, val: `${snap.currentL1.toFixed(2)} A`, raw: snap.currentL1.toFixed(2), obis: '1.0.31.7.0.255' },
        { label: t.metricIb, val: `${snap.currentL2.toFixed(2)} A`, raw: snap.currentL2.toFixed(2), obis: '1.0.51.7.0.255' },
        { label: t.metricIc, val: `${snap.currentL3.toFixed(2)} A`, raw: snap.currentL3.toFixed(2), obis: '1.0.71.7.0.255' },
        { label: t.metricFreq, val: `${snap.frequency.toFixed(2)} Hz`, raw: snap.frequency.toFixed(2), obis: '1.0.14.7.0.255' },
        { label: t.metricMaxDemand, val: `${snap.maxDemandActive.toFixed(2)} kW`, raw: snap.maxDemandActive.toFixed(2), obis: '1.0.1.6.0.255' },
      ];

  const handleApplyToken = async () => {
    const raw = stsToken.replace(/\D/g, '');
    if (raw.length !== 20) {
      notify(isZh ? '请输入完整的 20 位数字 Token' : 'Enter a 20-digit STS token');
      return;
    }
    try {
      const r = await api.applyToken(selectedAddr, raw);
      setSnap(r.snapshot);
      await refreshAll();
      notify(r.message);
    } catch (e: any) {
      notify(e.message);
    }
  };

  return (
    <div style={{ display: 'flex', flexDirection: 'column', overflow: 'hidden', flex: 1, minHeight: 0, background: 'var(--mt-surface)' }}>
      {/* Top Meter Identity Header + Secondary Metadata Row + Light Compact Overview Strip */}
      <div style={{ padding: '12px 16px 10px', borderBottom: '1px solid var(--mt-border)', flexShrink: 0 }}>
        {/* Row 1: Identity & Primary Controls */}
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 10, flexWrap: 'wrap' }}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 8, minWidth: 0, flexWrap: 'wrap' }}>
            <span className={meterObj ? (isOnline ? 'mt-dot-online' : 'mt-dot-offline') : 'mt-dot'} style={!meterObj ? { background: 'var(--mt-accent)' } : undefined} />
            <span className="mt-mono" style={{ fontWeight: 700, fontSize: 'var(--mt-fs-lg)', color: 'var(--mt-text)' }}>
              {selectedAddr}
            </span>
            {meterObj?.config.name && (
              <span style={{ fontSize: 'var(--mt-fs-base)', color: 'var(--mt-text-muted)', fontWeight: 500 }}>{meterObj.config.name}</span>
            )}
            <span
              style={{
                fontSize: 'var(--mt-fs-xs)',
                color: snap.condition === 'NORMAL' ? 'var(--mt-ok)' : 'var(--mt-warn)',
                fontWeight: 500,
              }}
            >
              · {condLabel}
            </span>
          </div>

          <div style={{ display: 'flex', alignItems: 'center', gap: 6, flexShrink: 0 }}>
            {meterObj && (
              <button
                type="button"
                disabled={connBusy}
                className={`mt-btn mt-btn-sm ${isOnline ? 'mt-btn-danger' : 'mt-btn-ok'}`}
                onClick={handleToggleMeterConn}
              >
                {isOnline ? <PowerOff size={12.5} /> : <Power size={12.5} />}
                <span>{isOnline ? t.goOffline : t.goOnline}</span>
              </button>
            )}

            <select
              className="mt-input mt-input-sm"
              value={snap.persona}
              onChange={(e) => api.setPersona(selectedAddr, e.target.value).then((s) => { setSnap(s); refreshAll(); })}
            >
              {presets.personas.map((p) => (
                <option key={p.id} value={p.id}>{t.personas[p.id] || p.label}</option>
              ))}
            </select>

            <button type="button" className="mt-btn mt-btn-sm" style={{ width: 28, padding: 0 }} onClick={loadAll} title={isZh ? '刷新实时快照' : 'Refresh telemetry'}>
              <RefreshCw size={12.5} />
            </button>
          </div>
        </div>

        {/* Row 2: Secondary Metadata (Firmware, Protocol Template, Phase, Status) */}
        <div
          className="mt-mono"
          style={{
            display: 'flex',
            alignItems: 'center',
            gap: 10,
            flexWrap: 'wrap',
            fontSize: 'var(--mt-fs-2xs)',
            color: 'var(--mt-text-subtle)',
            marginTop: 4,
            marginBottom: 10,
          }}
        >
          <span>{isSinglePhase ? t.lcdPhaseSingle : t.lcdPhaseThree}</span>
          <span>·</span>
          <span>{isZh ? '规约模板' : 'Template'}: <strong style={{ color: 'var(--mt-text-muted)', fontWeight: 600 }}>{meterObj?.config.templateId || 'PLC_SUB'}</strong></span>
          <span>·</span>
          <span>{isZh ? '固件' : 'FW'}: <strong style={{ color: 'var(--mt-text-muted)', fontWeight: 600 }}>{snap.activeFirmware}</strong></span>
          {meterObj?.config.profile?.authLevel && (
            <>
              <span>·</span>
              <span>Auth: <strong style={{ color: 'var(--mt-text-muted)', fontWeight: 600 }}>{meterObj.config.profile.authLevel}</strong></span>
            </>
          )}
        </div>

        {/* Clean Light/Dark Integrated Data Overview Strip (No deep-black LCD block) */}
        <div
          style={{
            background: 'var(--mt-surface-2)',
            border: '1px solid var(--mt-border)',
            borderLeft: '3px solid var(--mt-accent)',
            borderRadius: 6,
            padding: '10px 14px',
            display: 'grid',
            gridTemplateColumns: 'minmax(0, 1.35fr) minmax(0, 1fr) minmax(0, 1fr) minmax(0, 1fr)',
            gap: 14,
            alignItems: 'center',
          }}
        >
          <div style={{ minWidth: 0 }}>
            <div style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>{t.lcdImportEnergy}</div>
            <div className="mt-mono" style={{ fontSize: 'var(--mt-fs-2xl)', fontWeight: 700, color: 'var(--mt-text)', lineHeight: 1.2, marginTop: 2 }}>
              {snap.impActiveTotal.toFixed(2)}{' '}
              <span style={{ fontSize: 'var(--mt-fs-xs)', fontWeight: 500, color: 'var(--mt-text-subtle)' }}>kWh</span>
            </div>
          </div>

          <div style={{ borderLeft: '1px solid var(--mt-border)', paddingLeft: 12, minWidth: 0 }}>
            <div style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>{t.lcdActivePower}</div>
            <div className="mt-mono" style={{ fontSize: 'var(--mt-fs-lg)', fontWeight: 700, color: 'var(--mt-ok)', marginTop: 2 }}>
              {snap.activePowerTotal.toFixed(2)}{' '}
              <span style={{ fontSize: 'var(--mt-fs-2xs)', fontWeight: 500, color: 'var(--mt-text-subtle)' }}>kW</span>
            </div>
            <div className="mt-mono" style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>
              PF {snap.powerFactor.toFixed(3)}
            </div>
          </div>

          <div style={{ borderLeft: '1px solid var(--mt-border)', paddingLeft: 12, minWidth: 0 }}>
            <div style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>{t.lcdExportEnergy}</div>
            <div className="mt-mono" style={{ fontSize: 'var(--mt-fs-md)', fontWeight: 600, color: 'var(--mt-text)', marginTop: 2 }}>
              {snap.expActiveTotal.toFixed(2)}{' '}
              <span style={{ fontSize: 'var(--mt-fs-2xs)', fontWeight: 400, color: 'var(--mt-text-subtle)' }}>kWh</span>
            </div>
            <div className="mt-mono" style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>
              Q {snap.reactivePowerTotal.toFixed(2)} kvar
            </div>
          </div>

          <div style={{ borderLeft: '1px solid var(--mt-border)', paddingLeft: 12, minWidth: 0 }}>
            <div style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>{t.lcdMeterClock}</div>
            <div className="mt-mono" style={{ fontSize: 'var(--mt-fs-md)', fontWeight: 600, color: 'var(--mt-text)', marginTop: 2 }}>
              {meterObj?.meterTimeIso?.slice(11) || new Date().toTimeString().slice(0, 8)}
            </div>
            <div className="mt-mono" style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)', display: 'flex', alignItems: 'center', gap: 5 }}>
              <span>{snap.frequency.toFixed(2)} Hz</span>
              <span>·</span>
              <span style={{ display: 'inline-flex', alignItems: 'center', gap: 4, color: meterObj ? (meterObj.runtime.relayClosed ? 'var(--mt-ok)' : 'var(--mt-warn)') : 'var(--mt-text-subtle)' }}>
                {meterObj && <span className={meterObj.runtime.relayClosed ? 'mt-dot-online' : 'mt-dot-warn'} />}
                {meterObj ? (meterObj.runtime.relayClosed ? t.relayClosed : t.relayOpen) : 'PLC'}
              </span>
            </div>
          </div>
        </div>
      </div>

      {/* Sub-Navigation Tabs */}
      <div
        style={{
          display: 'flex',
          gap: 4,
          padding: '0 14px',
          borderBottom: '1px solid var(--mt-border)',
          background: 'var(--mt-surface-2)',
          flexShrink: 0,
          overflowX: 'auto',
        }}
      >
        {tabs.map((tb) => {
          const active = tab === tb.id;
          return (
            <button
              type="button"
              key={tb.id}
              onClick={() => setTab(tb.id)}
              style={{
                border: 'none',
                borderBottom: active ? '2px solid var(--mt-accent)' : '2px solid transparent',
                background: 'transparent',
                color: active ? 'var(--mt-text)' : 'var(--mt-text-muted)',
                padding: '8px 10px',
                fontSize: 'var(--mt-fs-xs)',
                fontWeight: active ? 600 : 500,
                display: 'inline-flex',
                alignItems: 'center',
                gap: 5,
                cursor: 'pointer',
                whiteSpace: 'nowrap',
              }}
            >
              <span style={{ color: active ? 'var(--mt-accent)' : 'var(--mt-text-subtle)', display: 'inline-flex' }}>{tb.icon}</span>
              <span>{tb.label}</span>
              {tb.badge !== undefined && tb.badge > 0 && (
                <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-2xs)', color: active ? 'var(--mt-accent)' : 'var(--mt-text-subtle)', fontWeight: 600 }}>
                  {tb.badge}
                </span>
              )}
            </button>
          );
        })}
      </div>

      {/* Tab Content Canvas */}
      <div className="mt-scroll" style={{ flex: 1, overflow: 'auto', padding: 16 }}>
        {tab === 'readout' && (
          <div className="mt-animate-in" style={{ display: 'grid', gridTemplateColumns: 'minmax(0, 1.15fr) minmax(0, 1fr)', gap: 20, alignItems: 'start' }}>
            {/* Left: Dynamic 1P / 3P Electrical Telemetry */}
            <div style={{ display: 'grid', gap: 12, minWidth: 0 }}>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
                <span style={{ fontSize: 'var(--mt-fs-xs)', fontWeight: 600, color: 'var(--mt-text-muted)' }}>
                  {isSinglePhase
                    ? (isZh ? '单相电气遥测 (1P)' : 'Single-Phase Telemetry (1P)')
                    : t.phaseMatrixTitle}
                </span>
                <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>
                  {isZh ? '点击卡片查看 OBIS 定义' : 'Click cell for OBIS info'}
                </span>
              </div>

              <div
                style={{
                  display: 'grid',
                  gridTemplateColumns: isSinglePhase ? 'repeat(2, minmax(0, 1fr))' : 'repeat(3, minmax(0, 1fr))',
                  gap: 8,
                }}
              >
                {telemetryItems.map((cell) => {
                  const isOverridden = !!snap.overrides?.[cell.obis];
                  return (
                    <div
                      key={cell.obis}
                      className="mt-subcard mt-subcard-hover"
                      style={{
                        padding: '10px 12px',
                        cursor: 'pointer',
                        borderColor: isOverridden ? 'var(--mt-warn-border)' : 'var(--mt-border)',
                        background: isOverridden ? 'var(--mt-warn-soft)' : 'var(--mt-surface-2)',
                      }}
                      onClick={() => openExplorer(cell.obis)}
                    >
                      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>
                        <span>{cell.label}</span>
                        <div style={{ display: 'flex', gap: 4 }}>
                          <button
                            type="button"
                            className="mt-icon-btn"
                            style={{ width: 20, height: 20 }}
                            title={isZh ? '填入右侧单点覆写' : 'Fill override form'}
                            onClick={(e) => {
                              e.stopPropagation();
                              setOvObis(cell.obis);
                              setOvVal(String(cell.raw));
                            }}
                          >
                            <Crosshair size={11.5} />
                          </button>
                          <span style={{ display: 'inline-flex', alignItems: 'center', padding: '0 2px' }}>
                            <BookOpen size={11} />
                          </span>
                        </div>
                      </div>
                      <div className="mt-mono" style={{ fontSize: 'var(--mt-fs-xl)', fontWeight: 700, color: 'var(--mt-text)', marginTop: 4 }}>
                        {cell.val}
                      </div>
                      <div className="mt-mono" style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)', marginTop: 4 }}>
                        {cell.obis}
                      </div>
                    </div>
                  );
                })}
              </div>

              {/* For Single-Phase Meters: Use Freed Space for Compact 24h Load Trend Sparkline */}
              {isSinglePhase && curvePts.length > 0 && (
                <div style={{ paddingTop: 12, borderTop: '1px solid var(--mt-border)' }}>
                  <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 6 }}>
                    <span style={{ fontSize: 'var(--mt-fs-xs)', fontWeight: 600, color: 'var(--mt-text-muted)' }}>
                      {isZh ? '今日实时负荷趋势 (24h)' : '24h Active Load Trend'}
                    </span>
                    <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>
                      {isZh ? `峰值 ${peakKw.toFixed(2)} kW · 当前 ${String(currentHour).padStart(2, '0')}:00` : `Peak ${peakKw.toFixed(2)} kW`}
                    </span>
                  </div>
                  <svg viewBox={`0 0 ${svgW} 118`} style={{ width: '100%', height: 110, display: 'block' }}>
                    <line x1={padLeft} y1={16} x2={svgW - padRight} y2={16} stroke="var(--mt-border)" strokeDasharray="3 3" />
                    <line x1={padLeft} y1={56} x2={svgW - padRight} y2={56} stroke="var(--mt-border)" strokeDasharray="3 3" />
                    <line x1={padLeft} y1={96} x2={svgW - padRight} y2={96} stroke="var(--mt-border)" />
                    <text x={padLeft - 6} y={19} textAnchor="end" fontSize="9.5" fill="var(--mt-text-subtle)" className="mt-mono">{curveMax.toFixed(1)}</text>
                    <text x={padLeft - 6} y={59} textAnchor="end" fontSize="9.5" fill="var(--mt-text-subtle)" className="mt-mono">{(curveMax / 2).toFixed(1)}</text>
                    <text x={padLeft - 6} y={99} textAnchor="end" fontSize="9.5" fill="var(--mt-text-subtle)" className="mt-mono">0.0</text>
                    <path
                      d={curvePts.map((v, i) => `${i === 0 ? 'M' : 'L'}${xOf(i).toFixed(1)},${(96 - (v / curveMax) * 80).toFixed(1)}`).join(' ')}
                      fill="none"
                      stroke="var(--mt-accent)"
                      strokeWidth="2"
                      strokeLinecap="round"
                      strokeLinejoin="round"
                    />
                    {curvePts.map((v, i) => (i % 6 === 0 ? (
                      <text key={i} x={xOf(i)} y={112} textAnchor="middle" fontSize="9.5" fill="var(--mt-text-subtle)" className="mt-mono">
                        {String(i).padStart(2, '0')}:00
                      </text>
                    ) : null))}
                  </svg>
                </div>
              )}
            </div>

            {/* Right: Flat Divider-Separated Action Sections (No card-in-card borders, single primary CTA) */}
            <div style={{ display: 'flex', flexDirection: 'column', gap: 0, borderLeft: '1px solid var(--mt-border)', paddingLeft: 18, minWidth: 0 }}>
              {/* Section 1: Prepaid Quick Token (Primary Solid CTA) */}
              {snap.prepay?.prepayEnabled && (
                <div style={{ paddingBottom: 14, display: 'grid', gap: 8 }}>
                  <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8, flexWrap: 'wrap' }}>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                      <strong style={{ fontSize: 'var(--mt-fs-sm)' }}>{isZh ? '预付费余额 & 快捷输 Token' : 'Prepaid Balance & Quick Token'}</strong>
                      <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-base)', fontWeight: 700, color: (snap.prepay.balanceCurrency ?? 0) <= 0 ? 'var(--mt-err)' : 'var(--mt-ok)' }}>
                        ¥{(snap.prepay.balanceCurrency ?? 0).toFixed(2)}
                      </span>
                      <span style={{ display: 'inline-flex', alignItems: 'center', gap: 4, fontSize: 'var(--mt-fs-2xs)', color: (meterObj?.runtime?.relayClosed ?? true) ? 'var(--mt-ok)' : 'var(--mt-err)' }}>
                        <span className={(meterObj?.runtime?.relayClosed ?? true) ? 'mt-dot-online' : 'mt-dot-err'} />
                        {(meterObj?.runtime?.relayClosed ?? true) ? (isZh ? '合闸' : 'Closed') : (isZh ? '已跳闸' : 'Tripped')}
                      </span>
                    </div>
                    <button type="button" className="mt-btn mt-btn-xs" onClick={() => setHsmModalOpen(true)}>
                      {isZh ? '打开加密机工作台' : 'Open HSM'}
                    </button>
                  </div>
                  <div style={{ display: 'flex', gap: 6 }}>
                    <input
                      className="mt-input mt-mono"
                      style={{ flex: 1, fontSize: 'var(--mt-fs-xs)' }}
                      value={stsToken}
                      onChange={(e) => setStsToken(e.target.value)}
                      placeholder={isZh ? '输入或粘贴 20 位 STS 数字 Token' : 'Paste 20-digit STS Token'}
                    />
                    <button type="button" className="mt-btn" onClick={genRandomToken} title={isZh ? '生成 100kWh 测试 Token' : 'Generate 100kWh Token'}>
                      <Shuffle size={12.5} />
                    </button>
                    <button type="button" className="mt-btn mt-btn-primary" onClick={handleApplyToken}>
                      {isZh ? '充入电表' : 'Apply'}
                    </button>
                  </div>
                </div>
              )}

              {/* Section 2: Base Energy Calibration (Neutral Outlined CTA) */}
              <div style={{ paddingTop: snap.prepay?.prepayEnabled ? 14 : 0, paddingBottom: 14, borderTop: snap.prepay?.prepayEnabled ? '1px solid var(--mt-border)' : 'none', display: 'grid', gap: 8 }}>
                <div>
                  <strong style={{ fontSize: 'var(--mt-fs-sm)' }}>{t.baseEnergy}</strong>
                  <div style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-text-subtle)', marginTop: 2 }}>{t.baseEnergyDesc}</div>
                </div>
                <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                  <input
                    className="mt-input mt-mono"
                    type="number"
                    step="0.1"
                    style={{ width: 136, fontWeight: 600 }}
                    value={baseKwh}
                    onChange={(e) => setBaseKwh(Number(e.target.value))}
                  />
                  <label style={{ display: 'flex', alignItems: 'center', gap: 5, fontSize: 'var(--mt-fs-xs)', cursor: 'pointer', color: 'var(--mt-text-muted)' }}>
                    <input type="checkbox" checked={lockKwh} onChange={(e) => setLockKwh(e.target.checked)} />
                    <span>{t.lockVal}</span>
                  </label>
                  <button
                    type="button"
                    className="mt-btn"
                    style={{ marginLeft: 'auto' }}
                    onClick={() => api.setBaseEnergy(selectedAddr, baseKwh, lockKwh).then((s) => { setSnap(s); refreshAll(); notify(t.save); })}
                  >
                    {t.apply}
                  </button>
                </div>
              </div>

              {/* Section 3: OBIS Override / Fault Injection (Neutral Outlined CTA) */}
              <div style={{ paddingTop: 14, borderTop: '1px solid var(--mt-border)', display: 'grid', gap: 8 }}>
                <div>
                  <strong style={{ fontSize: 'var(--mt-fs-sm)' }}>{t.quickOverride}</strong>
                  <div style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-text-subtle)', marginTop: 2 }}>{t.quickOverrideDesc}</div>
                </div>
                <div style={{ display: 'flex', gap: 5, flexWrap: 'wrap' }}>
                  {['1.0.1.8.0.255', '1.0.32.7.0.255', '1.0.31.7.0.255', '0.0.96.3.10.255'].map((presetObis) => (
                    <button
                      type="button"
                      key={presetObis}
                      className="mt-btn mt-mono"
                      style={{ padding: '2px 7px', fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-muted)' }}
                      onClick={() => setOvObis(presetObis)}
                    >
                      {presetObis}
                    </button>
                  ))}
                </div>
                <div style={{ display: 'grid', gridTemplateColumns: '1.3fr 1fr', gap: 8 }}>
                  <input className="mt-input mt-mono" value={ovObis} onChange={(e) => setOvObis(e.target.value)} placeholder="OBIS (e.g. 1.0.32.7.0.255)" />
                  <input className="mt-input mt-mono" value={ovVal} onChange={(e) => setOvVal(e.target.value)} placeholder={isZh ? '覆写值 (如 245.5)' : 'Value (e.g. 245.5)'} />
                </div>
                <div style={{ display: 'flex', gap: 8 }}>
                  <select className="mt-input" style={{ flex: 1 }} value={ovFault} onChange={(e) => setOvFault(e.target.value)}>
                    <option value="NONE">{t.faultNone}</option>
                    <option value="ACCESS_DENIED">{t.faultAccess}</option>
                    <option value="OBJECT_UNDEFINED">{t.faultUndef}</option>
                    <option value="HARDWARE_FAULT">{t.faultHw}</option>
                    <option value="TIMEOUT">{t.faultTimeout}</option>
                    <option value="SLOW_DELAY">{t.faultDelay}</option>
                  </select>
                  <button
                    type="button"
                    className="mt-btn"
                    onClick={() => {
                      if (!ovObis.trim()) {
                        notify(isZh ? '请先输入或点选目标 OBIS 码' : 'Please enter an OBIS code');
                        return;
                      }
                      api.upsertOverride(selectedAddr, {
                        obis: ovObis.trim(), value: ovVal, lockValue: ovFault === 'NONE' || !!ovVal, faultMode: ovFault,
                      }).then((s) => { setSnap(s); refreshAll(); notify(`${ovObis} → ${ovFault}`); });
                    }}
                  >
                    {t.apply}
                  </button>
                </div>

                {Object.keys(snap.overrides || {}).length > 0 && (
                  <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap', paddingTop: 6 }}>
                    {Object.values(snap.overrides).map((ov) => (
                      <span key={ov.obis} className="mt-pill mt-pill-warn">
                        <span className="mt-mono">{ov.obis}</span>
                        <span>= {ov.faultMode !== 'NONE' ? ov.faultMode : ov.value}</span>
                        <Trash2
                          size={11}
                          style={{ cursor: 'pointer' }}
                          onClick={() => api.removeOverride(selectedAddr, ov.obis).then((s) => { setSnap(s); refreshAll(); })}
                        />
                      </span>
                    ))}
                  </div>
                )}
              </div>
            </div>
          </div>
        )}

        {tab === 'linkage' && (
          <div className="mt-animate-in" style={{ display: 'grid', gridTemplateColumns: 'minmax(0, 1fr) minmax(0, 1fr)', gap: 16, alignItems: 'start' }}>
            <div style={{ display: 'grid', gap: 14, minWidth: 0 }}>
              <div className="mt-subcard" style={{ padding: 14 }}>
                <strong style={{ fontSize: 'var(--mt-fs-sm)', display: 'block', marginBottom: 10 }}>{t.condSectionTitle}</strong>
                <div style={{ display: 'grid', gridTemplateColumns: 'repeat(2, minmax(0, 1fr))', gap: 6 }}>
                  {presets.conditions.map((c) => {
                    const active = snap.condition === c.id;
                    const isNormal = c.id === 'NORMAL';
                    return (
                      <button
                        type="button"
                        key={c.id}
                        className="mt-btn"
                        style={{
                          justifyContent: 'flex-start',
                          padding: '7px 10px',
                          borderColor: active ? (isNormal ? 'var(--mt-ok)' : 'var(--mt-warn)') : 'var(--mt-border-strong)',
                          background: active ? (isNormal ? 'var(--mt-ok-soft)' : 'var(--mt-warn-soft)') : 'var(--mt-surface)',
                          color: active ? (isNormal ? 'var(--mt-ok)' : 'var(--mt-warn)') : 'var(--mt-text)',
                          fontWeight: active ? 600 : 500,
                        }}
                        onClick={() => api.setCondition(selectedAddr, c.id).then((s) => { setSnap(s); refreshAll(); })}
                      >
                        <span className={active ? (isNormal ? 'mt-dot-online' : 'mt-dot-warn') : 'mt-dot-offline'} />
                        <span style={{ overflow: 'hidden', textOverflow: 'ellipsis' }}>
                          {(t.conditions[c.id] || c.label).replace('02:00-04:00', '02:00-05:00')}
                        </span>
                      </button>
                    );
                  })}
                </div>
              </div>

              {meterObj && (
                <div className="mt-subcard" style={{ padding: 14, display: 'grid', gap: 10 }}>
                  <strong style={{ fontSize: 'var(--mt-fs-sm)' }}>{t.relayAndClockTitle}</strong>
                  <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                    <button
                      type="button"
                      className={`mt-btn mt-btn-sm ${meterObj.runtime.relayClosed ? 'mt-btn-ok' : 'mt-btn-danger'}`}
                      onClick={() => api.meterState(meterObj.config.id, { relayClosed: !meterObj.runtime.relayClosed }).then(refreshAll)}
                    >
                      <Zap size={12.5} />
                      <span>{meterObj.runtime.relayClosed ? t.relayClosed : t.relayOpen}</span>
                    </button>

                    <div style={{ display: 'flex', gap: 4, flexWrap: 'wrap' }}>
                      {[-3600, -60, 0, 60, 3600].map((sec) => (
                        <button
                          type="button"
                          key={sec}
                          className="mt-btn mt-btn-sm mt-mono"
                          style={{ padding: '0 7px' }}
                          onClick={() => {
                            setClockShift(sec);
                            api.meterState(meterObj.config.id, { timeOffsetSeconds: sec }).then(refreshAll);
                          }}
                        >
                          {sec > 0 ? `+${sec}s` : `${sec}s`}
                        </button>
                      ))}
                    </div>
                  </div>
                  <div style={{ display: 'flex', gap: 7, maxWidth: 340 }}>
                    <input className="mt-input mt-mono" type="number" style={{ flex: 1 }} value={clockShift} onChange={(e) => setClockShift(Number(e.target.value))} />
                    <button type="button" className="mt-btn" onClick={() => api.meterState(meterObj.config.id, { timeOffsetSeconds: clockShift }).then(refreshAll)}>
                      <Clock size={12.5} /> {t.clockOffset}
                    </button>
                  </div>
                </div>
              )}
            </div>

            <div style={{ display: 'grid', gap: 14, minWidth: 0 }}>
              <div className="mt-subcard" style={{ padding: 14, display: 'grid', gap: 10, minWidth: 0 }}>
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 6 }}>
                  <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                    <strong style={{ fontSize: 'var(--mt-fs-sm)' }}>{t.prepayTitle}</strong>
                    <label style={{ display: 'inline-flex', alignItems: 'center', gap: 4, fontSize: 'var(--mt-fs-xs)', cursor: 'pointer', color: 'var(--mt-text-muted)' }}>
                      <input
                        type="checkbox"
                        checked={Boolean(snap.prepay?.prepayEnabled)}
                        onChange={(e) => api.prepayConfig(selectedAddr, { prepayEnabled: e.target.checked }).then((s) => { setSnap(s); refreshAll(); })}
                      />
                      <span>{isZh ? '实时扣费联动' : 'Auto Deduct'}</span>
                    </label>
                  </div>
                  <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-md)', fontWeight: 700, color: (snap.prepay?.balanceCurrency ?? 0) <= (snap.prepay?.lowBalanceThreshold ?? 10) ? 'var(--mt-warn)' : 'var(--mt-ok)' }}>
                    ¥ {snap.prepay?.balanceCurrency?.toFixed(2) ?? '0.00'}
                  </span>
                </div>

                <div style={{ fontSize: 'var(--mt-fs-2xs)', padding: '6px 9px', borderRadius: 6, background: 'var(--mt-surface)', border: '1px solid var(--mt-border)', display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 6 }}>
                  <span className="mt-mono" style={{ color: 'var(--mt-text-muted)' }}>
                    SGC={snap.prepay?.sgc || '999999'} · TI={snap.prepay?.tariffIndex || 1} · KRN={snap.prepay?.keyRevision || 1} · {snap.prepay?.keyType === 1 ? 'DDTK(出厂)' : 'DUTK'} · TID#{snap.prepay?.recentAcceptedTids?.length ?? 0}
                  </span>
                  <div style={{ display: 'flex', gap: 4, alignItems: 'center' }}>
                    {snap.prepay?.tamperLatched && (
                      <span className="mt-pill mt-pill-warn" style={{ fontSize: 'var(--mt-fs-2xs)' }}>{isZh ? '窃电锁存' : 'Tamper'}</span>
                    )}
                    {snap.prepay?.pendingKctPart && (
                      <span className="mt-pill mt-pill-neutral mt-mono" style={{ fontSize: 'var(--mt-fs-2xs)' }}>
                        WAIT KCT{snap.prepay.pendingKctPart === 1 ? '2' : '1'}
                      </span>
                    )}
                  </div>
                </div>

                <div style={{ display: 'flex', gap: 6 }}>
                  <input className="mt-input mt-mono" style={{ flex: 1 }} value={stsToken} onChange={(e) => setStsToken(e.target.value)} placeholder="XXXX-XXXX-XXXX-XXXX-XXXX" />
                  <button type="button" className="mt-btn" onClick={genRandomToken} title={isZh ? '生成 100kWh 真实 STS Token' : 'Generate real 100kWh STS Token'}>
                    <Shuffle size={12.5} />
                  </button>
                  <button type="button" className="mt-btn mt-btn-primary" onClick={handleApplyToken}>
                    {isZh ? '充入电表' : 'Apply'}
                  </button>
                </div>

                <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
                  <button type="button" className="mt-btn mt-btn-sm" onClick={() => setHsmModalOpen(true)}>
                    {isZh ? '打开加密机工作台' : 'Open HSM Workbench'}
                  </button>
                  <button
                    type="button"
                    className="mt-btn mt-btn-sm"
                    onClick={() => api.prepayStsReset(selectedAddr, 'FACTORY_DDTK').then((s) => { setSnap(s); notify(isZh ? '已重置为出厂密钥态 (KT=1 DDTK) 并清空 TID' : 'Reset to factory DDTK'); refreshAll(); })}
                  >
                    {isZh ? '恢复出厂密钥 (DDTK)' : 'Reset DDTK'}
                  </button>
                  <button
                    type="button"
                    className="mt-btn mt-btn-sm"
                    onClick={() => api.prepayStsReset(selectedAddr, 'CLEAR_TID_ONLY').then((s) => { setSnap(s); notify(isZh ? '已清空表内历史 TID 防重放窗口' : 'Cleared TID history'); refreshAll(); })}
                  >
                    {isZh ? '清空 TID 防重放' : 'Clear TIDs'}
                  </button>
                </div>

                <div style={{ display: 'flex', alignItems: 'center', gap: 8, fontSize: 'var(--mt-fs-xs)' }}>
                  <span style={{ color: 'var(--mt-text-muted)', whiteSpace: 'nowrap' }}>{t.limiterThreshold}:</span>
                  <input className="mt-input mt-mono" type="number" style={{ maxWidth: 120 }} value={limKw} onChange={(e) => setLimKw(Number(e.target.value))} />
                  <button type="button" className="mt-btn" onClick={() => api.prepayConfig(selectedAddr, { limiterAutoTrip: true, limiterThresholdKw: limKw }).then(setSnap)}>
                    {t.apply}
                  </button>
                </div>
              </div>

              <div className="mt-subcard" style={{ padding: 14, display: 'grid', gap: 10 }}>
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
                  <strong style={{ fontSize: 'var(--mt-fs-sm)' }}>{isZh ? 'DLMS 安全加密与帧计数器 (HLS-GMAC / IC)' : 'DLMS Security & Invocation Counter'}</strong>
                  <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-text-muted)' }}>
                    IC: {meterObj?.runtime.invocationCounter ?? 1}
                  </span>
                </div>
                <div className="mt-mono" style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-muted)' }}>
                  Auth: {meterObj?.config.profile?.authLevel || 'NONE'} · SysTitle: {meterObj?.config.profile?.serverSystemTitle || 'MTWN0001'}
                </div>
                <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 6 }}>
                  {[
                    { id: 'NORMAL', zh: '正常递增 (Normal)', en: 'Normal IC' },
                    { id: 'FREEZE_IC', zh: '冻结 IC 不变', en: 'Freeze IC' },
                    { id: 'JUMP_BACK', zh: 'IC 回退不同步', en: 'IC Jump Back' },
                    { id: 'CORRUPT_AUTH', zh: '篡改 GMAC 标签', en: 'Corrupt GMAC Tag' },
                  ].map((mode) => {
                    const active = (snap.icFaultMode || 'NORMAL') === mode.id;
                    return (
                      <button
                        type="button"
                        key={mode.id}
                        className="mt-btn"
                        style={{
                          padding: '5px 8px',
                          fontSize: 'var(--mt-fs-xs)',
                          borderColor: active ? (mode.id === 'NORMAL' ? 'var(--mt-ok)' : 'var(--mt-warn)') : 'var(--mt-border-strong)',
                          background: active ? (mode.id === 'NORMAL' ? 'var(--mt-ok-soft)' : 'var(--mt-warn-soft)') : 'var(--mt-surface)',
                          color: active ? (mode.id === 'NORMAL' ? 'var(--mt-ok)' : 'var(--mt-warn)') : 'var(--mt-text)',
                        }}
                        onClick={() => api.setSimFlags(selectedAddr, { icFaultMode: mode.id }).then((s) => { setSnap(s); notify(`IC Mode: ${mode.id}`); })}
                      >
                        {isZh ? mode.zh : mode.en}
                      </button>
                    );
                  })}
                </div>
              </div>

              <div className="mt-subcard" style={{ padding: 14, display: 'grid', gap: 10 }}>
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
                  <strong style={{ fontSize: 'var(--mt-fs-sm)' }}>{t.otaTitle}</strong>
                  <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-accent)' }}>Status #{snap.imageTransfer?.status ?? 0}</span>
                </div>
                <div style={{ display: 'flex', gap: 6 }}>
                  <input className="mt-input mt-mono" style={{ flex: 1 }} value={otaMissing} onChange={(e) => setOtaMissing(e.target.value)} placeholder={isZh ? '模拟丢块号，如 1,3' : 'Missing blocks, e.g. 1,3'} />
                  <button type="button" className="mt-btn" onClick={() => api.otaConfig(selectedAddr, { enabled: true, missingBlocksCsv: otaMissing }).then(setSnap)}>
                    {t.apply}
                  </button>
                  <button type="button" className="mt-btn mt-btn-danger" onClick={() => api.otaReset(selectedAddr).then(setSnap)}>
                    {t.otaReset}
                  </button>
                </div>
              </div>
            </div>
          </div>
        )}

        {tab === 'profiles' && (
          <div className="mt-animate-in" style={{ display: 'flex', flexDirection: 'column', gap: 14, minHeight: '100%' }}>
            {/* Responsive 24h Load Curve with Y-Axis Scale Labels */}
            <div className="mt-subcard" style={{ padding: 14 }}>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 8, flexWrap: 'wrap', gap: 8 }}>
                <strong style={{ fontSize: 'var(--mt-fs-sm)' }}>{t.curveTitle}</strong>
                <div className="mt-mono" style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-accent)', fontWeight: 600 }}>
                  {hoverHour !== null
                    ? `${String(hoverHour).padStart(2, '0')}:00 → ${curvePts[hoverHour]?.toFixed(2)} kW`
                    : `${t.curvePeak}: ${peakKw.toFixed(2)} kW · ${t.curveNow} ${String(currentHour).padStart(2, '0')}:00`}
                </div>
              </div>

              <svg
                viewBox={`0 0 ${svgW} ${svgH}`}
                preserveAspectRatio="none"
                style={{ width: '100%', height: 170, display: 'block', cursor: 'crosshair' }}
                onMouseMove={(e) => {
                  if (!curvePts.length) return;
                  const rect = e.currentTarget.getBoundingClientRect();
                  const svgX = ((e.clientX - rect.left) / Math.max(1, rect.width)) * svgW;
                  const idx = Math.round(((svgX - padLeft) / plotW) * (curvePts.length - 1));
                  setHoverHour(Math.max(0, Math.min(curvePts.length - 1, idx)));
                }}
                onMouseLeave={() => setHoverHour(null)}
              >
                <defs>
                  <linearGradient id="mtWideCurveGrad" x1="0" y1="0" x2="0" y2="1">
                    <stop offset="0%" stopColor="var(--mt-accent)" stopOpacity="0.22" />
                    <stop offset="100%" stopColor="var(--mt-accent)" stopOpacity="0.01" />
                  </linearGradient>
                </defs>
                {[0, 0.25, 0.5, 0.75, 1].map((ratio) => {
                  const gy = svgH - 24 - ratio * (svgH - 38);
                  return (
                    <g key={ratio}>
                      <line x1={padLeft} y1={gy} x2={svgW - padRight} y2={gy} stroke="var(--mt-border)" strokeDasharray={ratio === 0 ? undefined : '3 3'} />
                      <text x={padLeft - 6} y={gy + 3} textAnchor="end" fontSize="10" fill="var(--mt-text-subtle)" className="mt-mono">
                        {(curveMax * ratio).toFixed(1)}
                      </text>
                    </g>
                  );
                })}
                {curvePts.length > currentHour && (
                  <line x1={xOf(currentHour)} y1={10} x2={xOf(currentHour)} y2={svgH - 24} stroke="var(--mt-ok)" strokeWidth="1.2" strokeDasharray="4 3" />
                )}
                {hoverHour !== null && curvePts[hoverHour] !== undefined && (
                  <line x1={xOf(hoverHour)} y1={10} x2={xOf(hoverHour)} y2={svgH - 24} stroke="var(--mt-accent)" strokeWidth="1.2" strokeDasharray="2 2" />
                )}
                {areaPath && <path d={areaPath} fill="url(#mtWideCurveGrad)" />}
                {linePath && <path d={linePath} fill="none" stroke="var(--mt-accent)" strokeWidth="2.2" strokeLinecap="round" strokeLinejoin="round" />}
                {curvePts.map((v, i) => (
                  <g key={i}>
                    <circle
                      cx={xOf(i)}
                      cy={yOf(v)}
                      r={hoverHour === i ? 5 : i === currentHour ? 3.5 : 2.2}
                      fill={hoverHour === i ? '#ffffff' : i === currentHour ? 'var(--mt-ok)' : 'var(--mt-accent)'}
                      stroke={hoverHour === i ? 'var(--mt-accent)' : 'none'}
                      strokeWidth={hoverHour === i ? 2 : 0}
                    />
                    {i % 4 === 0 && (
                      <text x={xOf(i)} y={svgH - 6} textAnchor="middle" fontSize="10" fill="var(--mt-text-subtle)" className="mt-mono">
                        {String(i).padStart(2, '0')}:00
                      </text>
                    )}
                  </g>
                ))}
              </svg>
            </div>

            {/* Profile Generic History Table */}
            <div className="mt-subcard" style={{ padding: 14, display: 'flex', flexDirection: 'column', gap: 10, flex: 1 }}>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 8 }}>
                <strong style={{ fontSize: 'var(--mt-fs-sm)' }}>{t.profileTableTitle}</strong>
                <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
                  <select className="mt-input" value={profileObis} onChange={(e) => setProfileObis(e.target.value)}>
                    <option value="1.0.99.1.0.255">{isZh ? '1.0.99.1.0.255 · 负荷曲线 1 (15m)' : '1.0.99.1.0.255 · Load Profile 1 (15m)'}</option>
                    <option value="1.0.99.2.0.255">{isZh ? '1.0.99.2.0.255 · 负荷曲线 2 (30m)' : '1.0.99.2.0.255 · Load Profile 2 (30m)'}</option>
                    <option value="0.0.98.2.0.255">{isZh ? '0.0.98.2.0.255 · 日冻结账单' : '0.0.98.2.0.255 · Daily Billing'}</option>
                    <option value="0.0.98.1.0.255">{isZh ? '0.0.98.1.0.255 · 月冻结账单' : '0.0.98.1.0.255 · Monthly Billing'}</option>
                    <option value="0.0.99.98.0.255">{isZh ? '0.0.99.98.0.255 · 标准事件记录簿' : '0.0.99.98.0.255 · Standard Event Log'}</option>
                  </select>
                  <button
                    type="button"
                    className={`mt-btn ${snap.lpGapEnabled ? 'mt-btn-danger' : ''}`}
                    onClick={() => api.setLpGap(selectedAddr, !snap.lpGapEnabled, 2, 5).then(loadAll)}
                  >
                    {snap.lpGapEnabled ? t.gapClose : t.gapInject}
                  </button>
                  <button type="button" className="mt-btn" onClick={() => api.templatesReady(selectedAddr).then(loadAll)}>
                    {t.tplReady}
                  </button>
                </div>
              </div>

              {preview && (
                <div className="mt-scroll" style={{ overflow: 'auto', maxHeight: 'calc(100vh - 440px)', minHeight: 240, border: '1px solid var(--mt-border)', borderRadius: 6 }}>
                  <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: 'var(--mt-fs-xs)' }}>
                    <thead style={{ background: 'var(--mt-surface)', position: 'sticky', top: 0 }}>
                      <tr style={{ textAlign: 'left', color: 'var(--mt-text-muted)' }}>
                        <th style={{ padding: '8px 10px', whiteSpace: 'nowrap', borderBottom: '1px solid var(--mt-border)' }}>{t.colTimestamp}</th>
                        {preview.columns.slice(1).map((c) => {
                          const rawTitle = c.label || c.title || c.obis;
                          const colTitle = isZh ? rawTitle : (COL_LABEL_EN[rawTitle] || rawTitle.replace(/\s*总$/, ' Total'));
                          return (
                            <th key={c.obis} style={{ padding: '8px 10px', whiteSpace: 'nowrap', borderBottom: '1px solid var(--mt-border)' }}>
                              <div>{colTitle}{c.unit ? ` (${c.unit})` : ''}</div>
                              <div className="mt-mono" style={{ fontSize: 'var(--mt-fs-2xs)', fontWeight: 400, color: 'var(--mt-text-subtle)' }}>{c.obis}</div>
                            </th>
                          );
                        })}
                      </tr>
                    </thead>
                    <tbody>
                      {preview.rows.map((r) => (
                        <tr
                          key={r.timestamp}
                          style={{
                            borderTop: '1px solid var(--mt-border)',
                            background: r.missing ? 'var(--mt-warn-soft)' : 'transparent',
                          }}
                        >
                          <td className="mt-mono" style={{ padding: '6px 10px', fontWeight: 600 }}>{r.timestamp}</td>
                          {r.values.map((v, i) => (
                            <td key={i} className="mt-mono" style={{ padding: '6px 10px', color: r.missing ? 'var(--mt-warn)' : 'inherit' }}>
                              {v}
                            </td>
                          ))}
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </div>
          </div>
        )}

        {tab === 'events' && (
          <div className="mt-animate-in" style={{ display: 'grid', gridTemplateColumns: '1.1fr 1fr', gap: 16, alignItems: 'start' }}>
            <div className="mt-subcard" style={{ padding: 14, display: 'grid', gap: 11 }}>
              <strong style={{ fontSize: 'var(--mt-fs-sm)' }}>{t.eventTriggerTitle}</strong>
              <div style={{ display: 'grid', gridTemplateColumns: 'repeat(2, minmax(0, 1fr))', gap: 6 }}>
                {presets.events.map((e) => {
                  const active = evPreset === e.id;
                  return (
                    <button
                      type="button"
                      key={e.id}
                      onClick={() => setEvPreset(e.id)}
                      className="mt-btn"
                      style={{
                        justifyContent: 'space-between',
                        padding: '7px 10px',
                        borderColor: active ? 'var(--mt-accent)' : 'var(--mt-border-strong)',
                        background: active ? 'var(--mt-accent-soft)' : 'var(--mt-surface)',
                        color: active ? 'var(--mt-accent)' : 'var(--mt-text)',
                      }}
                    >
                      <span style={{ overflow: 'hidden', textOverflow: 'ellipsis' }}>{t.events[e.id] || e.label}</span>
                      <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>#{e.code}</span>
                    </button>
                  );
                })}
              </div>

              <div style={{ display: 'grid', gap: 9, paddingTop: 10, borderTop: '1px solid var(--mt-border)' }}>
                <div style={{ display: 'flex', alignItems: 'center', gap: 12, flexWrap: 'wrap' }}>
                  <label style={{ display: 'flex', alignItems: 'center', gap: 5, fontSize: 'var(--mt-fs-xs)', cursor: 'pointer' }}>
                    <input type="checkbox" checked={evLink} onChange={(e) => setEvLink(e.target.checked)} /> {t.linkCond}
                  </label>
                  <label style={{ display: 'flex', alignItems: 'center', gap: 5, fontSize: 'var(--mt-fs-xs)', cursor: 'pointer' }}>
                    <input type="checkbox" checked={evPushNow} onChange={(e) => setEvPushNow(e.target.checked)} /> {t.pushNow}
                  </label>
                </div>
                <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                  <select className="mt-input" style={{ flex: 1 }} value={evPushFmt} onChange={(e) => setEvPushFmt(e.target.value)}>
                    <option value="DATA_NOTIFICATION">DataNotification (0x0F)</option>
                    <option value="EVENT_NOTIFICATION">EventNotification (0xC2)</option>
                  </select>
                  <button
                    type="button"
                    className="mt-btn mt-btn-primary"
                    onClick={() => api.triggerEvent(selectedAddr, {
                      preset: evPreset, linkCondition: evLink, pushNow: evPushNow, pushFormat: evPushFmt,
                    }).then((r) => { notify(`#${r.event.eventCode} (${r.pushed ? t.pushedBadge : 'LOCAL'})`); loadAll(); refreshAll(); })}
                  >
                    <Send size={12.5} /> {t.triggerEvent}
                  </button>
                </div>
              </div>
            </div>

            <div className="mt-subcard" style={{ padding: 14, display: 'grid', gap: 9 }}>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
                <strong style={{ fontSize: 'var(--mt-fs-sm)' }}>{t.eventLogbookTitle} ({events.length})</strong>
                <button
                  type="button"
                  className="mt-btn"
                  disabled={events.length === 0}
                  style={{ padding: '3px 9px', fontSize: 'var(--mt-fs-xs)' }}
                  onClick={() => api.clearEvents(selectedAddr).then(loadAll)}
                >
                  {t.clearEvents}
                </button>
              </div>
              <div className="mt-scroll" style={{ display: 'grid', gap: 6, maxHeight: 'calc(100vh - 340px)', minHeight: 220, overflowY: 'auto' }}>
                {events.length === 0 ? (
                  <div style={{ padding: '44px 16px', textAlign: 'center', color: 'var(--mt-text-subtle)', fontSize: 'var(--mt-fs-xs)' }}>
                    {isZh ? '暂无表内告警事件记录。在左侧选择事件预设并触发后将显示于此。' : 'No event logbook entries yet. Trigger an event on the left to record it here.'}
                  </div>
                ) : (
                  events.map((ev) => (
                    <div
                      key={ev.id}
                      style={{
                        background: 'var(--mt-surface)',
                        border: '1px solid var(--mt-border)',
                        borderRadius: 6,
                        padding: '8px 11px',
                        display: 'flex',
                        justifyContent: 'space-between',
                        alignItems: 'center',
                      }}
                    >
                      <div>
                        <div style={{ fontSize: 'var(--mt-fs-sm)', fontWeight: 600 }}>
                          <span className="mt-mono" style={{ color: 'var(--mt-accent)', marginRight: 6 }}>#{ev.eventCode}</span>
                          {(() => {
                            const matched = presets.events.find((pe) => pe.code === ev.eventCode);
                            return matched ? (t.events[matched.id] || ev.name) : ev.name;
                          })()}
                        </div>
                        <div className="mt-mono" style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)', marginTop: 2 }}>
                          {new Date(ev.timestampMs).toTimeString().slice(0, 8)} · {ev.logbookObis}
                        </div>
                      </div>
                      {ev.pushed && <span className="mt-pill mt-pill-ok">{t.pushedBadge}</span>}
                    </div>
                  ))
                )}
              </div>
            </div>
          </div>
        )}

        {tab === 'commands' && (
          <div className="mt-animate-in mt-subcard" style={{ padding: 14, display: 'grid', gap: 11 }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
              <div>
                <strong style={{ fontSize: 'var(--mt-fs-base)' }}>
                  {isZh ? '主站下行控制与写指令台账 (SET / ACTION)' : 'HES Downlink Command Ledger (SET / ACTION)'}
                </strong>
                <div style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-text-subtle)', marginTop: 2 }}>
                  {isZh
                    ? '自动捕获主站下发的拉合闸、远程对时、预付费 Token、费率激活、曲线配置与 OTA 指令及前后状态变化'
                    : 'Automatically captures HES relay, clock sync, STS token, TOU, capture-object, and OTA commands with before/after diffs'}
                </div>
              </div>
              <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                <div className="mt-segmented">
                  <button
                    type="button"
                    className={`mt-seg-btn ${cmdScope === 'meter' ? 'active' : ''}`}
                    onClick={() => setCmdScope('meter')}
                  >
                    {isZh ? '仅当前表' : 'Selected Meter'}
                  </button>
                  <button
                    type="button"
                    className={`mt-seg-btn ${cmdScope === 'all' ? 'active' : ''}`}
                    onClick={() => setCmdScope('all')}
                  >
                    {isZh ? `全部 (${commands.length})` : `All (${commands.length})`}
                  </button>
                </div>
                <button
                  type="button"
                  className="mt-btn mt-btn-sm"
                  disabled={visibleCommands.length === 0}
                  onClick={() => clearCommands(cmdScope === 'meter' ? selectedAddr : undefined)}
                >
                  {isZh ? '清空台账' : 'Clear'}
                </button>
              </div>
            </div>

            {visibleCommands.length === 0 ? (
              <div style={{ padding: '48px 16px', textAlign: 'center', color: 'var(--mt-text-subtle)', fontSize: 'var(--mt-fs-sm)' }}>
                {isZh
                  ? '暂无主站下行指令记录。使用 HES 或 GXDLMSDirector 下发远程拉合闸、校时、Token 或参数写入后将实时展示于此。'
                  : 'No downlink commands recorded yet. Send Relay, Set Clock, STS Token, or Write commands from HES / GXDLMSDirector to verify here.'}
              </div>
            ) : (
              <div className="mt-scroll" style={{ overflow: 'auto', maxHeight: 'calc(100vh - 340px)', minHeight: 280, border: '1px solid var(--mt-border)', borderRadius: 6 }}>
                <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: 'var(--mt-fs-xs)' }}>
                  <thead style={{ background: 'var(--mt-surface)', position: 'sticky', top: 0 }}>
                    <tr style={{ textAlign: 'left', color: 'var(--mt-text-muted)' }}>
                      <th style={{ padding: '8px 10px', whiteSpace: 'nowrap', borderBottom: '1px solid var(--mt-border)' }}>{isZh ? '时间 / 表号' : 'Time / LDN'}</th>
                      <th style={{ padding: '8px 10px', whiteSpace: 'nowrap', borderBottom: '1px solid var(--mt-border)' }}>{isZh ? '指令类型' : 'Command'}</th>
                      <th style={{ padding: '8px 10px', whiteSpace: 'nowrap', borderBottom: '1px solid var(--mt-border)' }}>OBIS</th>
                      <th style={{ padding: '8px 10px', borderBottom: '1px solid var(--mt-border)' }}>{isZh ? '下发参数' : 'Params'}</th>
                      <th style={{ padding: '8px 10px', whiteSpace: 'nowrap', borderBottom: '1px solid var(--mt-border)' }}>{isZh ? '状态变化 (前 → 后)' : 'State Diff'}</th>
                      <th style={{ padding: '8px 10px', whiteSpace: 'nowrap', borderBottom: '1px solid var(--mt-border)' }}>{isZh ? '结果' : 'Result'}</th>
                    </tr>
                  </thead>
                  <tbody>
                    {visibleCommands.map((cmd) => (
                      <tr key={cmd.id} style={{ borderTop: '1px solid var(--mt-border)' }}>
                        <td className="mt-mono" style={{ padding: '7px 10px', whiteSpace: 'nowrap' }}>
                          <div>{cmd.timeStr}</div>
                          <div style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>{cmd.logicalAddr}</div>
                        </td>
                        <td style={{ padding: '7px 10px' }}>
                          <div style={{ display: 'flex', alignItems: 'center', gap: 5 }}>
                            <span className={`mt-pill ${cmd.commandType === 'ACTION' ? 'mt-pill-accent' : 'mt-pill-neutral'}`} style={{ fontSize: 'var(--mt-fs-2xs)', padding: '0 6px' }}>
                              {cmd.commandType}
                            </span>
                            <strong style={{ fontSize: 'var(--mt-fs-xs)' }}>{isZh ? cmd.labelZh : cmd.labelEn}</strong>
                          </div>
                        </td>
                        <td className="mt-mono" style={{ padding: '7px 10px', whiteSpace: 'nowrap' }}>
                          <span style={{ cursor: 'pointer', color: 'var(--mt-accent)' }} onClick={() => openExplorer(cmd.obis)}>
                            {cmd.obis}
                          </span>
                          <div style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>{cmd.attrOrMethod}</div>
                        </td>
                        <td className="mt-mono" style={{ padding: '7px 10px', maxWidth: 160, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }} title={cmd.params}>
                          {cmd.params || '-'}
                        </td>
                        <td className="mt-mono" style={{ padding: '7px 10px', whiteSpace: 'nowrap', fontSize: 'var(--mt-fs-xs)' }}>
                          <span style={{ color: 'var(--mt-text-subtle)' }}>{cmd.beforeState || '-'}</span>
                          <span style={{ margin: '0 5px', color: 'var(--mt-accent)' }}>→</span>
                          <strong style={{ color: 'var(--mt-text)' }}>{cmd.afterState || '-'}</strong>
                        </td>
                        <td style={{ padding: '7px 10px', whiteSpace: 'nowrap' }}>
                          <span className={`mt-pill ${cmd.status === 'SUCCESS' ? 'mt-pill-ok' : cmd.status === 'TIMEOUT' ? 'mt-pill-warn' : 'mt-pill-err'}`}>
                            {cmd.status}
                          </span>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </div>
        )}

        {tab === 'logs' && (
          <div className="mt-animate-in" style={{ display: 'grid', gridTemplateColumns: 'minmax(0, 1.05fr) minmax(0, 1fr)', gap: 14, alignItems: 'start' }}>
            {/* Left: Overrides + Frame Decoder */}
            <div style={{ display: 'grid', gap: 12, minWidth: 0 }}>
              <div className="mt-subcard" style={{ padding: 12 }}>
                <div style={{ fontSize: 'var(--mt-fs-sm)', fontWeight: 600, marginBottom: 6 }}>{t.activeOverrides}</div>
                {Object.keys(snap.overrides || {}).length === 0 ? (
                  <div style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-text-subtle)' }}>{t.noOverrides}</div>
                ) : (
                  <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
                    {Object.values(snap.overrides).map((ov) => (
                      <span key={ov.obis} className="mt-pill mt-pill-warn">
                        <span className="mt-mono" style={{ cursor: 'pointer' }} onClick={() => openExplorer(ov.obis)}>{ov.obis}</span>
                        <span>= {ov.faultMode !== 'NONE' ? ov.faultMode : ov.value}</span>
                        <Trash2 size={11} style={{ cursor: 'pointer' }} onClick={() => api.removeOverride(selectedAddr, ov.obis).then(setSnap)} />
                      </span>
                    ))}
                  </div>
                )}
              </div>

              <div className="mt-subcard" style={{ padding: 12, display: 'grid', gap: 8 }}>
                <div>
                  <strong style={{ fontSize: 'var(--mt-fs-sm)' }}>{t.decoderTitle}</strong>
                  <div style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-text-subtle)', marginTop: 2 }}>{t.decoderHint}</div>
                </div>
                <textarea
                  className="mt-input mt-mono"
                  rows={3}
                  value={hexIn}
                  onChange={(e) => setHexIn(e.target.value)}
                  placeholder="00 01 00 01 00 01 00 0D C0 01 C1 00 03 01 00 01 08 00 FF 02 00"
                />
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 6, flexWrap: 'wrap' }}>
                  <div style={{ display: 'flex', gap: 6 }}>
                    <button
                      type="button"
                      className="mt-btn"
                      onClick={() => handleDecode('00 01 00 01 00 01 00 0D C0 01 C1 00 03 01 00 01 08 00 FF 02 00')}
                    >
                      {isZh ? '填入示例抄读帧' : 'Sample GetRequest'}
                    </button>
                    <button
                      type="button"
                      className="mt-btn"
                      style={{
                        borderColor: showCipherKeys ? 'var(--mt-accent)' : 'var(--mt-border-strong)',
                        color: showCipherKeys ? 'var(--mt-accent)' : 'var(--mt-text)',
                      }}
                      onClick={() => {
                        if (!showCipherKeys && meterObj?.config.profile) {
                          setDecEk(meterObj.config.profile.blockCipherKey || '');
                          setDecAk(meterObj.config.profile.authenticationKey || '');
                          setDecSysTitle(meterObj.config.profile.serverSystemTitle || '');
                        }
                        setShowCipherKeys((v) => !v);
                      }}
                    >
                      {isZh ? 'HLS-GMAC 密钥解密' : 'Cipher Keys'}
                    </button>
                  </div>
                  <button type="button" className="mt-btn mt-btn-primary" onClick={() => handleDecode()}>
                    {t.decodeBtn}
                  </button>
                </div>

                {showCipherKeys && (
                  <div className="mt-animate-in" style={{ display: 'grid', gridTemplateColumns: '1fr 1fr 0.8fr', gap: 6 }}>
                    <input className="mt-input mt-mono" style={{ fontSize: 'var(--mt-fs-2xs)' }} value={decEk} onChange={(e) => setDecEk(e.target.value)} placeholder="EK (32 hex)" />
                    <input className="mt-input mt-mono" style={{ fontSize: 'var(--mt-fs-2xs)' }} value={decAk} onChange={(e) => setDecAk(e.target.value)} placeholder="AK (32 hex)" />
                    <input className="mt-input mt-mono" style={{ fontSize: 'var(--mt-fs-2xs)' }} value={decSysTitle} onChange={(e) => setDecSysTitle(e.target.value)} placeholder="SysTitle" />
                  </div>
                )}

                {decoded && (
                  <div style={{ background: 'var(--mt-surface)', border: '1px solid var(--mt-border)', borderRadius: 6, padding: 10, fontSize: 'var(--mt-fs-xs)' }}>
                    <div style={{ display: 'flex', justifyContent: 'space-between', marginBottom: 6 }}>
                      <strong style={{ color: decoded.ok ? 'var(--mt-ok)' : 'var(--mt-warn)' }}>{decoded.summary}</strong>
                      <span className="mt-mono" style={{ color: 'var(--mt-text-subtle)' }}>{decoded.frameType}</span>
                    </div>
                    {decoded.obisDetails && decoded.obisDetails.length > 0 && (
                      <div style={{ display: 'flex', gap: 5, flexWrap: 'wrap', marginBottom: 8 }}>
                        {decoded.obisDetails.map((od) => (
                          <button
                            type="button"
                            key={od.obis}
                            onClick={() => openExplorer(od.obis)}
                            className="mt-btn mt-mono"
                            style={{ padding: '2px 7px', fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-accent)', borderColor: 'var(--mt-accent-border)' }}
                          >
                            {od.obis} · {isZh ? od.nameZh : od.nameEn}
                          </button>
                        ))}
                      </div>
                    )}
                    {decoded.xml && (
                      <pre className="mt-mono mt-scroll" style={{ margin: 0, maxHeight: 220, overflow: 'auto', fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-muted)', background: 'var(--mt-surface-2)', padding: 8, borderRadius: 4 }}>
                        {decoded.xml}
                      </pre>
                    )}
                  </div>
                )}
              </div>
            </div>

            {/* Right: Live Packet Capture Stream */}
            <div className="mt-subcard" style={{ padding: 12, display: 'grid', gap: 8, minWidth: 0 }}>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 6, flexWrap: 'wrap' }}>
                <strong style={{ fontSize: 'var(--mt-fs-sm)', whiteSpace: 'nowrap' }}>{t.livePackets} ({meterLogs.length})</strong>
                <div style={{ display: 'flex', gap: 5, alignItems: 'center' }}>
                  <button
                    type="button"
                    className="mt-btn mt-btn-sm"
                    style={{
                      borderColor: logsPaused ? 'var(--mt-warn)' : 'var(--mt-border-strong)',
                      background: logsPaused ? 'var(--mt-warn-soft)' : 'var(--mt-surface)',
                      color: logsPaused ? 'var(--mt-warn)' : 'var(--mt-text)',
                    }}
                    onClick={() => {
                      if (!logsPaused) setFrozenLogs(logs);
                      setLogsPaused((v) => !v);
                    }}
                  >
                    {logsPaused ? <Play size={11.5} /> : <Pause size={11.5} />}
                    <span>{logsPaused ? (isZh ? '恢复' : 'Resume') : (isZh ? '暂停' : 'Pause')}</span>
                  </button>
                  <button type="button" className="mt-btn mt-btn-sm" disabled={meterLogs.length === 0} onClick={clearLogs}>
                    {t.clearLogs}
                  </button>
                </div>
              </div>
              <input
                className="mt-input mt-input-sm"
                style={{ width: '100%' }}
                value={pktFilter}
                onChange={(e) => setPktFilter(e.target.value)}
                placeholder={t.filterPackets}
              />

              <div className="mt-scroll" style={{ display: 'grid', gap: 6, maxHeight: 'calc(100vh - 350px)', minHeight: 320, overflowY: 'auto' }}>
                {meterLogs.length === 0 ? (
                  <div style={{ padding: 28, textAlign: 'center', color: 'var(--mt-text-subtle)', fontSize: 'var(--mt-fs-xs)' }}>
                    {t.noPackets}
                  </div>
                ) : (
                  meterLogs.map((l, idx) => (
                    <div
                      key={l.id || idx}
                      style={{
                        background: 'var(--mt-surface)',
                        border: '1px solid var(--mt-border)',
                        borderRadius: 6,
                        padding: '7px 10px',
                        fontSize: 'var(--mt-fs-xs)',
                      }}
                    >
                      <div style={{ display: 'flex', justifyContent: 'space-between', color: 'var(--mt-text-subtle)' }}>
                        <span className="mt-mono">{l.timeStr} · <strong style={{ color: 'var(--mt-text)' }}>{l.logicalAddr || '-'}</strong></span>
                        <span className={`mt-pill ${l.direction === 'RX' || l.direction === 'DOWN' ? 'mt-pill-ok' : 'mt-pill-accent'}`} style={{ padding: '0 6px', fontSize: 'var(--mt-fs-2xs)' }}>
                          {formatPacketDir(l.direction, isZh)}
                        </span>
                      </div>
                      <div style={{ marginTop: 3 }}>{l.icon} {formatPacketSummary(l.summary, isZh)}</div>
                      {l.hex && (
                        <div
                          className="mt-mono"
                          style={{ marginTop: 4, color: 'var(--mt-accent)', wordBreak: 'break-all', cursor: 'pointer', fontSize: 'var(--mt-fs-2xs)' }}
                          onClick={() => handleDecode(l.hex)}
                        >
                          {l.hex}
                        </div>
                      )}
                    </div>
                  ))
                )}
              </div>
            </div>
          </div>
        )}
      </div>
    </div>
  );
}
