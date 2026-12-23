import { Activity, AlertTriangle, Download, Pin, Radio, RotateCcw, Shield, Wifi, WifiOff, X, Zap } from 'lucide-react';
import { useEffect, useState } from 'react';
import { api } from '../../api/client';
import { useAppStore } from '../../store/useAppStore';
import type { NetworkChaosConfig, NetworkChaosSnapshot } from '../../types';

const PRESETS: Array<{
  id: string;
  zh: string;
  en: string;
  badge: string;
  descZh: string;
  descEn: string;
}> = [
  {
    id: 'IDEAL',
    zh: '理想专线',
    en: 'Ideal Fiber',
    badge: '100%',
    descZh: '停用网络波动，自动恢复全部混沌掉线设备',
    descEn: 'Disable chaos and recover all chaos-dropped devices',
  },
  {
    id: 'URBAN_4G',
    zh: '城网常规 4G',
    en: 'Urban 4G',
    badge: '~95%',
    descZh: '偶发突发硬断 (RST) + 轻度 80ms 抖动',
    descEn: 'Occasional abrupt RST drops + light 80ms jitter',
  },
  {
    id: 'RURAL_WEAK',
    zh: '偏远弱网/地下室',
    en: 'Rural Weak',
    badge: '~80%',
    descZh: '高比例静默黑洞 (僵尸心跳超时) + 350ms 抖动',
    descEn: 'Silent blackhole (zombie heartbeat timeout) + 350ms jitter',
  },
  {
    id: 'CELL_STORM',
    zh: '基站拥塞震荡',
    en: 'Cell Storm',
    badge: '55↔90%',
    descZh: '周期性集体掉线波 + 令牌桶限速爬坡恢复',
    descEn: 'Periodic cell-tower drop waves + token-bucket ramp-up',
  },
  {
    id: 'TARGET_SLA',
    zh: '精准在线率校准',
    en: 'Target SLA',
    badge: 'Target %',
    descZh: '闭环锁定目标在线率 + 稳定换手，专用于对账',
    descEn: 'Closed-loop target online rate + steady churn for audit',
  },
];

export function NetworkChaosModal() {
  const { lang, networkSim, networkSimModalOpen, setNetworkSimModalOpen, setNetworkSim, notify } = useAppStore();
  const isZh = lang === 'zh-CN';
  const [busy, setBusy] = useState(false);
  const [draft, setDraft] = useState<NetworkChaosConfig | null>(null);

  useEffect(() => {
    if (networkSimModalOpen) {
      api.getNetworkSim()
        .then((snap) => {
          setNetworkSim(snap);
          setDraft(snap.config);
        })
        .catch(() => {});
    }
  }, [networkSimModalOpen]);

  useEffect(() => {
    if (networkSim && !draft) {
      setDraft(networkSim.config);
    }
  }, [networkSim]);

  if (!networkSimModalOpen) return null;

  const snap: NetworkChaosSnapshot | null = networkSim;
  const cfg = draft || snap?.config || {
    enabled: false,
    preset: 'IDEAL',
    mode: 'NATURAL',
    disconnectMode: 'ABRUPT_RST',
    targetOnlineRatePct: 85,
    churnRatePerMinPct: 10,
    mtbfSec: 300,
    mttrSec: 30,
    flapProbabilityPct: 3,
    waveEnabled: false,
    waveIntervalSec: 90,
    waveDropRatioPct: 35,
    extraDelayMs: 0,
    packetLossPct: 0,
    reconnectRatePerSec: 15,
    includeDirectMeters: true,
    includeDcus: true,
    includePlcChildren: true,
  };

  const applyPreset = async (id: string) => {
    setBusy(true);
    try {
      const next = await api.applyNetworkSimPreset(id);
      setNetworkSim(next);
      setDraft(next.config);
      notify(isZh ? `已切换网络场景: ${id}` : `Network preset applied: ${id}`);
    } catch (e: any) {
      notify(e.message);
    } finally {
      setBusy(false);
    }
  };

  const saveConfig = async (override?: Partial<NetworkChaosConfig>) => {
    setBusy(true);
    try {
      const payload: NetworkChaosConfig = { ...cfg, ...override, preset: override?.preset ?? 'CUSTOM' };
      const next = await api.updateNetworkSimConfig(payload);
      setNetworkSim(next);
      setDraft(next.config);
      notify(isZh ? '网络波动参数已生效' : 'Network chaos config applied');
    } catch (e: any) {
      notify(e.message);
    } finally {
      setBusy(false);
    }
  };

  const handleResetStats = async () => {
    setBusy(true);
    try {
      const next = await api.resetNetworkSimStats();
      setNetworkSim(next);
      notify(isZh ? 'SLA 对账账本已清零重置' : 'SLA audit ledger reset');
    } catch (e: any) {
      notify(e.message);
    } finally {
      setBusy(false);
    }
  };

  const handleTriggerWave = async () => {
    setBusy(true);
    try {
      const next = await api.triggerNetworkSimWave();
      setNetworkSim(next);
      notify(isZh ? '已触发一次基站拥塞掉线波' : 'Cell-tower congestion wave triggered');
    } catch (e: any) {
      notify(e.message);
    } finally {
      setBusy(false);
    }
  };

  const handleTogglePin = async (addr: string) => {
    try {
      const next = await api.toggleNetworkSimPin(addr);
      setNetworkSim(next);
    } catch (e: any) {
      notify(e.message);
    }
  };

  const trend = snap?.trend || [];
  const activeDevices = Object.values(snap?.activeDevices || {});

  const renderTrendSvg = () => {
    const w = 520;
    const h = 92;
    const padL = 28;
    const padR = 8;
    const padT = 8;
    const padB = 16;
    const plotW = w - padL - padR;
    const plotH = h - padT - padB;
    const pts = trend.length >= 2 ? trend : [
      { tsMs: 0, timeLabel: '--', overallRatePct: snap?.overall.instantOnlineRatePct ?? 100, directRatePct: 100, plcRatePct: 100, targetRatePct: cfg.enabled ? cfg.targetOnlineRatePct : 100 },
      { tsMs: 1, timeLabel: '--', overallRatePct: snap?.overall.instantOnlineRatePct ?? 100, directRatePct: 100, plcRatePct: 100, targetRatePct: cfg.enabled ? cfg.targetOnlineRatePct : 100 },
    ];
    const toX = (i: number) => padL + (i / Math.max(1, pts.length - 1)) * plotW;
    const toY = (pct: number) => padT + plotH * (1 - Math.max(0, Math.min(100, pct)) / 100);
    const poly = pts.map((p, i) => `${toX(i).toFixed(1)},${toY(p.overallRatePct).toFixed(1)}`).join(' ');
    const targetY = toY(cfg.enabled ? cfg.targetOnlineRatePct : 100);

    return (
      <svg viewBox={`0 0 ${w} ${h}`} style={{ width: '100%', height: 92, display: 'block' }}>
        {[0, 50, 100].map((v) => (
          <g key={v}>
            <line x1={padL} y1={toY(v)} x2={w - padR} y2={toY(v)} stroke="var(--mt-border)" strokeDasharray="2 3" />
            <text x={padL - 4} y={toY(v) + 3} fontSize="9" fill="var(--mt-text-subtle)" textAnchor="end">{v}%</text>
          </g>
        ))}
        {cfg.enabled && (
          <line x1={padL} y1={targetY} x2={w - padR} y2={targetY} stroke="var(--mt-warn)" strokeWidth="1.2" strokeDasharray="4 3" />
        )}
        <polyline fill="none" stroke="var(--mt-accent)" strokeWidth="2" points={poly} />
        <text x={w - padR} y={h - 3} fontSize="9" fill="var(--mt-text-subtle)" textAnchor="end">
          {pts[pts.length - 1]?.timeLabel || ''}
        </text>
      </svg>
    );
  };

  const statCard = (title: string, stats?: { total: number; online: number; chaosOffline: number; blackhole: number; manualOffline: number; instantOnlineRatePct: number; slaOnlineRatePct: number }) => (
    <div style={{ background: 'var(--mt-surface-2)', border: '1px solid var(--mt-border)', borderRadius: 10, padding: '9px 11px' }}>
      <div style={{ fontSize: 11, color: 'var(--mt-text-subtle)', fontWeight: 600, display: 'flex', justifyContent: 'space-between' }}>
        <span>{title}</span>
        <span className="mt-mono">{stats ? `${stats.online}/${stats.total}` : '--'}</span>
      </div>
      <div style={{ display: 'flex', alignItems: 'baseline', gap: 8, marginTop: 4 }}>
        <span className="mt-mono" style={{ fontSize: 19, fontWeight: 800, color: (stats?.instantOnlineRatePct ?? 100) < 85 ? 'var(--mt-warn)' : 'var(--mt-ok-bright)' }}>
          {stats ? `${stats.instantOnlineRatePct.toFixed(1)}%` : '--'}
        </span>
        <span className="mt-mono" style={{ fontSize: 11, color: 'var(--mt-text-muted)' }}>
          SLA {stats ? `${stats.slaOnlineRatePct.toFixed(1)}%` : '--'}
        </span>
      </div>
      <div style={{ fontSize: 10.5, color: 'var(--mt-text-subtle)', marginTop: 4, display: 'flex', gap: 8, flexWrap: 'wrap' }}>
        <span>{isZh ? '混沌断线' : 'Drop'}: <b>{stats?.chaosOffline ?? 0}</b></span>
        <span>{isZh ? '黑洞' : 'Hole'}: <b>{stats?.blackhole ?? 0}</b></span>
        <span>{isZh ? '手动离线' : 'Manual'}: <b>{stats?.manualOffline ?? 0}</b></span>
      </div>
    </div>
  );

  return (
    <div className="mt-modal-backdrop" onClick={() => setNetworkSimModalOpen(false)}>
      <div
        className="mt-modal"
        style={{ width: 'min(960px, 95vw)', maxHeight: '90vh', display: 'flex', flexDirection: 'column', overflow: 'hidden' }}
        onClick={(e) => e.stopPropagation()}
      >
        {/* Header */}
        <div style={{ padding: '12px 16px', borderBottom: '1px solid var(--mt-border)', display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10 }}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 9 }}>
            <div style={{ width: 32, height: 32, borderRadius: 9, background: cfg.enabled ? 'var(--mt-warn-soft)' : 'var(--mt-accent-soft)', color: cfg.enabled ? 'var(--mt-warn)' : 'var(--mt-accent)', display: 'grid', placeItems: 'center' }}>
              {cfg.enabled ? <WifiOff size={17} /> : <Wifi size={17} />}
            </div>
            <div>
              <div style={{ fontWeight: 800, fontSize: 14.5 }}>
                {isZh ? '现场网络波动模拟与在线率对账 (Network Chaos & SLA)' : 'Field Network Chaos & SLA Audit'}
              </div>
              <div style={{ fontSize: 11.5, color: 'var(--mt-text-subtle)' }}>
                {isZh
                  ? `已观测 ${snap?.elapsedRealSec ?? 0}s (虚拟 ${snap?.elapsedVirtualSec ?? 0}s) · 拥塞波 ${snap?.waveCount ?? 0} 次 · 豁免 ${snap?.pinnedAddrs.length ?? 0} 台`
                  : `Observed ${snap?.elapsedRealSec ?? 0}s (virtual ${snap?.elapsedVirtualSec ?? 0}s) · Waves ${snap?.waveCount ?? 0} · Pinned ${snap?.pinnedAddrs.length ?? 0}`}
              </div>
            </div>
          </div>
          <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
            <button
              disabled={busy}
              className={`mt-btn ${cfg.enabled ? 'mt-btn-danger' : 'mt-btn-primary'}`}
              style={{ fontSize: 12, padding: '5px 11px' }}
              onClick={() => saveConfig({ enabled: !cfg.enabled, preset: cfg.enabled ? 'IDEAL' : cfg.preset })}
            >
              <Zap size={13} />
              <span>{cfg.enabled ? (isZh ? '停止波动并恢复全网' : 'Stop & Recover All') : (isZh ? '启动网络波动' : 'Enable Chaos')}</span>
            </button>
            <button className="mt-btn" style={{ padding: 6 }} onClick={() => setNetworkSimModalOpen(false)}>
              <X size={15} />
            </button>
          </div>
        </div>

        {/* Scrollable Body */}
        <div className="mt-scroll" style={{ padding: 16, overflowY: 'auto', display: 'flex', flexDirection: 'column', gap: 14 }}>
          {/* KPI Row */}
          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(4, minmax(0, 1fr))', gap: 10 }}>
            {statCard(isZh ? '全网综合在线率' : 'Overall Fleet', snap?.overall)}
            {statCard(isZh ? '直连表 (P2P)' : 'Direct Meters', snap?.direct)}
            {statCard(isZh ? 'DCU 集中器' : 'DCU Gateways', snap?.dcu)}
            {statCard(isZh ? 'PLC 载波从表' : 'PLC Sub-Meters', snap?.plc)}
          </div>

          {/* 5 Presets */}
          <div>
            <div style={{ fontSize: 11.5, fontWeight: 700, color: 'var(--mt-text-muted)', marginBottom: 7 }}>
              {isZh ? '一键现场场景预设' : 'One-Click Field Scenarios'}
            </div>
            <div style={{ display: 'grid', gridTemplateColumns: 'repeat(5, minmax(0, 1fr))', gap: 8 }}>
              {PRESETS.map((p) => {
                const active = cfg.preset === p.id && (p.id === 'IDEAL' ? !cfg.enabled : cfg.enabled);
                return (
                  <button
                    key={p.id}
                    disabled={busy}
                    onClick={() => applyPreset(p.id)}
                    style={{
                      textAlign: 'left',
                      padding: '9px 10px',
                      borderRadius: 10,
                      border: `1.5px solid ${active ? 'var(--mt-accent)' : 'var(--mt-border)'}`,
                      background: active ? 'var(--mt-accent-soft)' : 'var(--mt-surface-2)',
                      cursor: 'pointer',
                      display: 'flex',
                      flexDirection: 'column',
                      gap: 4,
                    }}
                  >
                    <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 4 }}>
                      <span style={{ fontWeight: 700, fontSize: 12, color: 'var(--mt-text)' }}>{isZh ? p.zh : p.en}</span>
                      <span className="mt-mono" style={{ fontSize: 10, padding: '1px 5px', borderRadius: 5, background: 'var(--mt-surface)', color: 'var(--mt-accent)', fontWeight: 700 }}>{p.badge}</span>
                    </div>
                    <div style={{ fontSize: 10.5, color: 'var(--mt-text-subtle)', lineHeight: 1.35 }}>{isZh ? p.descZh : p.descEn}</div>
                  </button>
                );
              })}
            </div>
          </div>

          {/* Trend + Config 2-column */}
          <div style={{ display: 'grid', gridTemplateColumns: '1.15fr 1fr', gap: 12 }}>
            {/* Left: Parameters */}
            <div style={{ background: 'var(--mt-surface-2)', border: '1px solid var(--mt-border)', borderRadius: 10, padding: 12, display: 'flex', flexDirection: 'column', gap: 10 }}>
              <div style={{ fontSize: 12, fontWeight: 700, display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
                <span>{isZh ? '调度引擎与物理断连参数' : 'Chaos Engine & Disconnect Mode'}</span>
                <button disabled={busy} className="mt-btn mt-btn-primary" style={{ padding: '3px 9px', fontSize: 11.5 }} onClick={() => saveConfig()}>
                  {isZh ? '应用参数' : 'Apply'}
                </button>
              </div>

              <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 8 }}>
                <label style={{ fontSize: 11, color: 'var(--mt-text-muted)' }}>
                  {isZh ? '调度模式' : 'Mode'}
                  <select
                    className="mt-input"
                    style={{ width: '100%', marginTop: 3 }}
                    value={cfg.mode}
                    onChange={(e) => setDraft({ ...cfg, mode: e.target.value as any })}
                  >
                    <option value="NATURAL">{isZh ? '自然弱网 (MTBF/MTTR + 闪断)' : 'Natural Weak Net (MTBF/MTTR)'}</option>
                    <option value="TARGET_SLA">{isZh ? '精准靶向在线率 (闭环校准)' : 'Target SLA (Closed-Loop)'}</option>
                  </select>
                </label>

                <label style={{ fontSize: 11, color: 'var(--mt-text-muted)' }}>
                  {isZh ? '物理断连形态' : 'Disconnect Mode'}
                  <select
                    className="mt-input"
                    style={{ width: '100%', marginTop: 3 }}
                    value={cfg.disconnectMode}
                    onChange={(e) => setDraft({ ...cfg, disconnectMode: e.target.value as any })}
                  >
                    <option value="ABRUPT_RST">{isZh ? '突发硬断 (SO_LINGER=0 RST)' : 'Abrupt Drop (RST)'}</option>
                    <option value="SILENT_BLACKHOLE">{isZh ? '静默黑洞 (僵尸连接/心跳超时)' : 'Silent Blackhole (Heartbeat Timeout)'}</option>
                    <option value="GRACEFUL_FIN">{isZh ? '优雅下线 (TCP FIN)' : 'Graceful Close (FIN)'}</option>
                    <option value="MIXED">{isZh ? '混合真实弱网 (RST+黑洞+FIN)' : 'Mixed (RST + Blackhole + FIN)'}</option>
                  </select>
                </label>
              </div>

              {cfg.mode === 'TARGET_SLA' ? (
                <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 8 }}>
                  <label style={{ fontSize: 11, color: 'var(--mt-text-muted)' }}>
                    {isZh ? `目标在线率: ${cfg.targetOnlineRatePct}%` : `Target Online Rate: ${cfg.targetOnlineRatePct}%`}
                    <input
                      type="range"
                      min={0}
                      max={100}
                      step={1}
                      value={cfg.targetOnlineRatePct}
                      onChange={(e) => setDraft({ ...cfg, targetOnlineRatePct: Number(e.target.value) })}
                      style={{ width: '100%', marginTop: 6 }}
                    />
                  </label>
                  <label style={{ fontSize: 11, color: 'var(--mt-text-muted)' }}>
                    {isZh ? '每分钟换手率 (%)' : 'Churn Rate (%/min)'}
                    <input
                      type="number"
                      className="mt-input"
                      style={{ width: '100%', marginTop: 3 }}
                      value={cfg.churnRatePerMinPct}
                      onChange={(e) => setDraft({ ...cfg, churnRatePerMinPct: Number(e.target.value) })}
                    />
                  </label>
                </div>
              ) : (
                <div style={{ display: 'grid', gridTemplateColumns: 'repeat(3, 1fr)', gap: 8 }}>
                  <label style={{ fontSize: 11, color: 'var(--mt-text-muted)' }}>
                    MTBF (s)
                    <input type="number" className="mt-input" style={{ width: '100%', marginTop: 3 }} value={cfg.mtbfSec} onChange={(e) => setDraft({ ...cfg, mtbfSec: Number(e.target.value) })} />
                  </label>
                  <label style={{ fontSize: 11, color: 'var(--mt-text-muted)' }}>
                    MTTR (s)
                    <input type="number" className="mt-input" style={{ width: '100%', marginTop: 3 }} value={cfg.mttrSec} onChange={(e) => setDraft({ ...cfg, mttrSec: Number(e.target.value) })} />
                  </label>
                  <label style={{ fontSize: 11, color: 'var(--mt-text-muted)' }}>
                    {isZh ? '闪断占比 (%)' : 'Flap Share (%)'}
                    <input type="number" className="mt-input" style={{ width: '100%', marginTop: 3 }} value={cfg.flapProbabilityPct} onChange={(e) => setDraft({ ...cfg, flapProbabilityPct: Number(e.target.value) })} />
                  </label>
                </div>
              )}

              <div style={{ display: 'grid', gridTemplateColumns: 'repeat(3, 1fr)', gap: 8 }}>
                <label style={{ fontSize: 11, color: 'var(--mt-text-muted)' }}>
                  {isZh ? 'RTT 抖动 (ms)' : 'RTT Jitter (ms)'}
                  <input type="number" className="mt-input" style={{ width: '100%', marginTop: 3 }} value={cfg.extraDelayMs} onChange={(e) => setDraft({ ...cfg, extraDelayMs: Number(e.target.value) })} />
                </label>
                <label style={{ fontSize: 11, color: 'var(--mt-text-muted)' }}>
                  {isZh ? '下行丢包 (%)' : 'Packet Loss (%)'}
                  <input type="number" step="0.5" className="mt-input" style={{ width: '100%', marginTop: 3 }} value={cfg.packetLossPct} onChange={(e) => setDraft({ ...cfg, packetLossPct: Number(e.target.value) })} />
                </label>
                <label style={{ fontSize: 11, color: 'var(--mt-text-muted)' }}>
                  {isZh ? '重连爬坡 (台/s)' : 'Ramp-up (/s)'}
                  <input type="number" className="mt-input" style={{ width: '100%', marginTop: 3 }} value={cfg.reconnectRatePerSec} onChange={(e) => setDraft({ ...cfg, reconnectRatePerSec: Number(e.target.value) })} />
                </label>
              </div>

              <div style={{ display: 'flex', alignItems: 'center', gap: 14, flexWrap: 'wrap', fontSize: 11.5, paddingTop: 2 }}>
                <label style={{ display: 'inline-flex', alignItems: 'center', gap: 5 }}>
                  <input type="checkbox" checked={cfg.includeDirectMeters} onChange={(e) => setDraft({ ...cfg, includeDirectMeters: e.target.checked })} />
                  <span>{isZh ? '作用于直连表' : 'Direct Meters'}</span>
                </label>
                <label style={{ display: 'inline-flex', alignItems: 'center', gap: 5 }}>
                  <input type="checkbox" checked={cfg.includeDcus} onChange={(e) => setDraft({ ...cfg, includeDcus: e.target.checked })} />
                  <span>{isZh ? '作用于 DCU' : 'DCUs'}</span>
                </label>
                <label style={{ display: 'inline-flex', alignItems: 'center', gap: 5 }}>
                  <input type="checkbox" checked={cfg.includePlcChildren} onChange={(e) => setDraft({ ...cfg, includePlcChildren: e.target.checked })} />
                  <span>{isZh ? '作用于 PLC 从表' : 'PLC Children'}</span>
                </label>
                <label style={{ display: 'inline-flex', alignItems: 'center', gap: 5 }}>
                  <input type="checkbox" checked={cfg.waveEnabled} onChange={(e) => setDraft({ ...cfg, waveEnabled: e.target.checked })} />
                  <span>{isZh ? `周期拥塞波 (${cfg.waveDropRatioPct}%)` : `Waves (${cfg.waveDropRatioPct}%)`}</span>
                </label>
              </div>
            </div>

            {/* Right: Trend + Audit Actions */}
            <div style={{ background: 'var(--mt-surface-2)', border: '1px solid var(--mt-border)', borderRadius: 10, padding: 12, display: 'flex', flexDirection: 'column', justifyContent: 'space-between', gap: 10 }}>
              <div>
                <div style={{ fontSize: 12, fontWeight: 700, display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 6 }}>
                  <span style={{ display: 'inline-flex', alignItems: 'center', gap: 5 }}>
                    <Activity size={13} style={{ color: 'var(--mt-accent)' }} />
                    {isZh ? '全网在线率实时趋势 (蓝:实际 / 橙虚:目标)' : 'Live Online Rate Trend'}
                  </span>
                </div>
                {renderTrendSvg()}
              </div>

              <div style={{ display: 'flex', gap: 7, flexWrap: 'wrap' }}>
                <button disabled={busy} className="mt-btn" style={{ fontSize: 11.5, padding: '5px 9px' }} onClick={handleTriggerWave}>
                  <Radio size={12.5} style={{ color: 'var(--mt-warn)' }} />
                  <span>{isZh ? '立即触发基站掉线波' : 'Trigger Drop Wave'}</span>
                </button>
                <button disabled={busy} className="mt-btn" style={{ fontSize: 11.5, padding: '5px 9px' }} onClick={handleResetStats}>
                  <RotateCcw size={12.5} />
                  <span>{isZh ? '重置 SLA 账本' : 'Reset Ledger'}</span>
                </button>
                <a
                  href={api.networkSimReportCsvUrl()}
                  download="metertwin-sla-report.csv"
                  className="mt-btn mt-btn-ok"
                  style={{ fontSize: 11.5, padding: '5px 10px', textDecoration: 'none', marginLeft: 'auto' }}
                >
                  <Download size={12.5} />
                  <span>{isZh ? '导出逐表对账 CSV' : 'Export SLA CSV'}</span>
                </a>
              </div>
            </div>
          </div>

          {/* Active Affected / Pinned Devices Table */}
          <div style={{ background: 'var(--mt-surface-2)', border: '1px solid var(--mt-border)', borderRadius: 10, padding: 11 }}>
            <div style={{ fontSize: 12, fontWeight: 700, marginBottom: 7, display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
              <span style={{ display: 'inline-flex', alignItems: 'center', gap: 6 }}>
                <AlertTriangle size={13} style={{ color: 'var(--mt-warn)' }} />
                {isZh ? `当前受控波动 / 豁免设备明细 (${activeDevices.length})` : `Affected / Pinned Devices (${activeDevices.length})`}
              </span>
              <span style={{ fontSize: 11, color: 'var(--mt-text-subtle)', fontWeight: 400 }}>
                {isZh ? '提示：可在左侧电表列表点击图钉图标将联调表 Pin 豁免' : 'Tip: Click pin icon in meter list to exempt a debugging meter'}
              </span>
            </div>
            {activeDevices.length === 0 ? (
              <div style={{ fontSize: 11.5, color: 'var(--mt-text-subtle)', padding: '12px 0', textAlign: 'center' }}>
                {isZh ? '当前无处于混沌掉线、黑洞或 Pin 豁免中的设备' : 'No devices currently in chaos drop, blackhole, or pinned state'}
              </div>
            ) : (
              <div className="mt-scroll" style={{ maxHeight: 165, overflowY: 'auto' }}>
                <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: 11.5 }}>
                  <thead>
                    <tr style={{ color: 'var(--mt-text-subtle)', textAlign: 'left', borderBottom: '1px solid var(--mt-border)' }}>
                      <th style={{ padding: '4px 6px' }}>LDN</th>
                      <th style={{ padding: '4px 6px' }}>{isZh ? '类型' : 'Type'}</th>
                      <th style={{ padding: '4px 6px' }}>{isZh ? '状态' : 'Phase'}</th>
                      <th style={{ padding: '4px 6px' }}>{isZh ? '预计恢复' : 'Recover'}</th>
                      <th style={{ padding: '4px 6px' }}>{isZh ? '理论 SLA' : 'SLA %'}</th>
                      <th style={{ padding: '4px 6px' }}>{isZh ? '掉线/闪断' : 'Drops'}</th>
                      <th style={{ padding: '4px 6px', textAlign: 'right' }}>{isZh ? '豁免' : 'Pin'}</th>
                    </tr>
                  </thead>
                  <tbody>
                    {activeDevices.slice(0, 40).map((d) => (
                      <tr key={d.logicalAddr} style={{ borderBottom: '1px solid var(--mt-border)' }}>
                        <td className="mt-mono" style={{ padding: '5px 6px', fontWeight: 700 }}>{d.logicalAddr}</td>
                        <td style={{ padding: '5px 6px', color: 'var(--mt-text-muted)' }}>{d.deviceType}{d.parentDcuAddr ? ` (${d.parentDcuAddr})` : ''}</td>
                        <td style={{ padding: '5px 6px' }}>
                          <span className={`mt-pill ${d.phase === 'CHAOS_BLACKHOLE' ? 'mt-pill-err' : d.phase === 'ONLINE' ? 'mt-pill-ok' : 'mt-pill-warn'}`} style={{ fontSize: 10.5, padding: '1px 6px' }}>
                            {d.phase}
                          </span>
                        </td>
                        <td className="mt-mono" style={{ padding: '5px 6px' }}>{d.recoverInSec > 0 ? `${d.recoverInSec}s` : '—'}</td>
                        <td className="mt-mono" style={{ padding: '5px 6px', fontWeight: 600 }}>{d.slaRatePct.toFixed(1)}%</td>
                        <td className="mt-mono" style={{ padding: '5px 6px' }}>{d.dropCount} / {d.flapCount}</td>
                        <td style={{ padding: '5px 6px', textAlign: 'right' }}>
                          <button
                            className="mt-btn"
                            style={{
                              padding: '2px 7px',
                              fontSize: 10.5,
                              borderColor: d.pinned ? 'var(--mt-accent)' : 'var(--mt-border)',
                              color: d.pinned ? 'var(--mt-accent)' : 'var(--mt-text-muted)',
                            }}
                            onClick={() => handleTogglePin(d.logicalAddr)}
                          >
                            {d.pinned ? <Shield size={11} /> : <Pin size={11} />}
                            <span>{d.pinned ? (isZh ? '已豁免' : 'Pinned') : 'Pin'}</span>
                          </button>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}
