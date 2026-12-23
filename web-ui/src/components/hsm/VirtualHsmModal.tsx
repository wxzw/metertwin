import {
  AlertTriangle,
  ArrowLeft,
  ArrowRight,
  CheckCircle2,
  ChevronDown,
  ChevronRight,
  Copy,
  FastForward,
  KeyRound,
  Play,
  Plus,
  RefreshCw,
  Search,
  Send,
  Server,
  ShieldAlert,
  ShieldCheck,
  Shuffle,
  SlidersHorizontal,
  Trash2,
  Zap,
} from 'lucide-react';
import { useEffect, useMemo, useState } from 'react';
import { api } from '../../api/client';
import { useAppStore } from '../../store/useAppStore';
import type { HsmAuditEntry, HsmConfig, HsmDecodeDiagnosis, HsmSupplyKey, MeterView } from '../../types';

type HsmTab = 'workbench' | 'integration' | 'kmf';
type GenOp = 'CREDIT' | 'CLEAR_CREDIT' | 'CLEAR_TAMPER' | 'SET_MAX_POWER' | 'KEY_CHANGE';

interface ApplyDiffResult {
  meterAddr: string;
  token: string;
  message: string;
  beforeBalance: number;
  afterBalance: number;
  beforeRelay: boolean;
  afterRelay: boolean;
  beforeTamper: boolean;
  afterTamper: boolean;
  beforeKrn: number;
  afterKrn: number;
}

const FAULT_MODES: Array<{ id: string; zh: string; en: string; descZh: string; descEn: string }> = [
  { id: 'NORMAL', zh: '正常出码', en: 'Normal', descZh: '标准 IEC 62055-41 正常算码应答', descEn: 'Standard IEC 62055-41 generation' },
  { id: 'TIMEOUT', zh: '超时挂起', en: 'Timeout', descZh: '不回包，测试售电主站订单超时回滚', descEn: 'Withhold reply to test vending timeout rollback' },
  { id: 'UNKNOWN_SGC', zh: '02 未授权 SGC', en: '02 Unknown SGC', descZh: '强制返回 02 错误（供电组密钥缺失）', descEn: 'Force error 02 (unknown SGC)' },
  { id: 'KRN_EXPIRED', zh: '03 密钥过期', en: '03 KRN Expired', descZh: '强制返回 03 错误（密钥版本过期）', descEn: 'Force error 03 (key expired)' },
  { id: 'CORRUPT_CRC', zh: '破坏 CRC 废码', en: 'Corrupt CRC', descZh: '破坏校验位，验证电表验签拒收', descEn: 'Corrupt CRC so meter rejects token' },
  { id: 'DUPLICATE_TID', zh: '锁定重复 TID', en: 'Duplicate TID', descZh: '复用旧 TID，验证电表防重放拦截', descEn: 'Reuse TID to trigger anti-replay' },
];

function formatTokenGroups(raw: string): string {
  const digits = raw.replace(/\D/g, '').slice(0, 20);
  return digits.replace(/(.{4})(?=.)/g, '$1 ');
}

function summarizeOperationZh(op?: string): string {
  switch (op) {
    case 'CREDIT':
    case 'TRANSFER_CREDIT':
      return '购电充值';
    case 'CLEAR_CREDIT':
      return '余额清零';
    case 'CLEAR_TAMPER':
      return '清窃电锁';
    case 'SET_MAX_POWER':
      return '功率限流';
    case 'KEY_CHANGE':
    case 'SET_1ST_DECODER_KEY':
    case 'SET_2ND_DECODER_KEY':
      return '更换密钥';
    default:
      return op || 'STS Token';
  }
}

export function VirtualHsmWorkbench() {
  const {
    lang,
    meters,
    selectedAddr,
    hsmStatus,
    hsmAudits,
    setActiveView,
    selectMeter,
    setHsmStatus,
    setClockState,
    refreshAll,
    notify,
  } = useAppStore();
  const isZh = lang === 'zh-CN';

  const [tab, setTab] = useState<HsmTab>('workbench');
  const [busy, setBusy] = useState(false);

  // Target meter selection
  const [targetMeterAddr, setTargetMeterAddr] = useState('');
  const [showAdvancedKeyParams, setShowAdvancedKeyParams] = useState(false);
  const [showAdvancedNet, setShowAdvancedNet] = useState(false);

  // Paste & Verify (from external Vending / HES) state
  const [pasteToken, setPasteToken] = useState('');
  const [diagnosis, setDiagnosis] = useState<HsmDecodeDiagnosis | null>(null);
  const [applyDiff, setApplyDiff] = useState<ApplyDiffResult | null>(null);

  // Local Quick Generator state
  const [op, setOp] = useState<GenOp>('CREDIT');
  const [sgc, setSgc] = useState('999999');
  const [ti, setTi] = useState(1);
  const [krn, setKrn] = useState(1);
  const [kt, setKt] = useState(2);
  const [units, setUnits] = useState(100);
  const [maxPowerKw, setMaxPowerKw] = useState(10);
  const [newSgc, setNewSgc] = useState('999999');
  const [newTi, setNewTi] = useState(1);
  const [newKrn, setNewKrn] = useState(2);
  const [newKt, setNewKt] = useState(2);
  const [rolloverTid, setRolloverTid] = useState(true);
  const [outToken1, setOutToken1] = useState('');
  const [outToken2, setOutToken2] = useState('');
  const [outMeta, setOutMeta] = useState('');

  // External Vending/HES integration config & audit & KMF keys
  const [cfgDraft, setCfgDraft] = useState<HsmConfig | null>(null);
  const [auditList, setAuditList] = useState<HsmAuditEntry[]>([]);
  const [keys, setKeys] = useState<HsmSupplyKey[]>([]);
  const [newKeySgc, setNewKeySgc] = useState('888888');
  const [newKeyKrn, setNewKeyKrn] = useState(1);
  const [newKeyHex, setNewKeyHex] = useState('');
  const [newKeyRemark, setNewKeyRemark] = useState('');

  // Sort prepaid meters first for effortless selection
  const sortedMeters = useMemo(() => {
    return [...meters].sort((a, b) => {
      const ap = a.sim?.prepay?.prepayEnabled ? 1 : 0;
      const bp = b.sim?.prepay?.prepayEnabled ? 1 : 0;
      if (ap !== bp) return bp - ap;
      return a.config.logicalAddr.localeCompare(b.config.logicalAddr);
    });
  }, [meters]);

  const activeMeter: MeterView | undefined = useMemo(
    () => meters.find((m) => m.config.logicalAddr === targetMeterAddr),
    [meters, targetMeterAddr]
  );

  const syncFromMeterAddr = (addr: string) => {
    setTargetMeterAddr(addr);
    const m = meters.find((x) => x.config.logicalAddr === addr);
    const p = m?.sim?.prepay;
    if (p) {
      setSgc(p.sgc || '999999');
      setTi(p.tariffIndex || 1);
      setKrn(p.keyRevision || 1);
      setKt(p.keyType ?? 2);
      setNewSgc(p.sgc || '999999');
      setNewTi(p.tariffIndex || 1);
      setNewKrn((p.keyRevision || 1) === 1 ? 2 : 1);
      setNewKt(2);
    }
  };

  const reloadHsmData = async () => {
    try {
      const [st, kl, al] = await Promise.all([
        api.hsmStatus(),
        api.hsmListKeys(),
        api.hsmAuditLogs(undefined, 80),
      ]);
      setHsmStatus(st);
      setCfgDraft(st.config);
      setKeys(kl);
      setAuditList(al);
    } catch (e: any) {
      notify(e.message || 'Failed to load HSM status');
    }
  };

  useEffect(() => {
    reloadHsmData();
  }, []);

  useEffect(() => {
    if (!targetMeterAddr && sortedMeters.length > 0) {
      const preferred =
        (selectedAddr && sortedMeters.find((m) => m.config.logicalAddr === selectedAddr)?.config.logicalAddr) ||
        sortedMeters[0].config.logicalAddr;
      syncFromMeterAddr(preferred);
    }
  }, [sortedMeters, selectedAddr, targetMeterAddr]);

  const mergedAudits = useMemo(() => {
    const map = new Map<number, HsmAuditEntry>();
    for (const e of hsmAudits) map.set(e.id, e);
    for (const e of auditList) if (!map.has(e.id)) map.set(e.id, e);
    return Array.from(map.values())
      .sort((a, b) => (b.tsMs || 0) - (a.tsMs || 0))
      .slice(0, 60);
  }, [hsmAudits, auditList]);

  const copyText = (txt: string, label?: string) => {
    navigator.clipboard?.writeText(txt);
    notify(label ? `${isZh ? '已复制' : 'Copied'}: ${label}` : isZh ? '已复制到剪贴板' : 'Copied to clipboard');
  };

  const captureMeterBefore = () => {
    const p = activeMeter?.sim?.prepay;
    return {
      balance: p?.balanceCurrency ?? 0,
      relay: activeMeter?.runtime?.relayClosed ?? true,
      tamper: p?.tamperLatched ?? false,
      krn: p?.keyRevision ?? krn,
    };
  };

  const handleDecodePaste = async () => {
    const cleaned = pasteToken.replace(/\D/g, '');
    if (cleaned.length !== 20) {
      notify(isZh ? '请先输入完整的 20 位数字 Token' : 'Please enter a 20-digit STS token');
      return;
    }
    setBusy(true);
    try {
      const res = await api.hsmDecodeToken({
        drn: targetMeterAddr || undefined,
        meterAddr: targetMeterAddr || undefined,
        token: cleaned,
      });
      setDiagnosis(res);
    } catch (e: any) {
      notify(e.message);
    } finally {
      setBusy(false);
    }
  };

  const handleApplyPastedToken = async (overrideToken?: string) => {
    const raw = (overrideToken ?? pasteToken).replace(/\D/g, '');
    if (!targetMeterAddr) {
      notify(isZh ? '请先选择目标预付费电表' : 'Select a target meter first');
      return;
    }
    if (raw.length !== 20) {
      notify(isZh ? '请输入完整的 20 位数字 Token' : 'Enter a 20-digit token');
      return;
    }
    const before = captureMeterBefore();
    setBusy(true);
    try {
      // Decode first so user sees human-readable breakdown alongside execution
      const diag = await api.hsmDecodeToken({ drn: targetMeterAddr, meterAddr: targetMeterAddr, token: raw }).catch(() => null);
      if (diag) setDiagnosis(diag);

      const res = await api.applyToken(targetMeterAddr, raw);
      await Promise.all([refreshAll(), reloadHsmData()]);
      const refreshed = useAppStore.getState().meters.find((m) => m.config.logicalAddr === targetMeterAddr);
      const afterSnap = res.snapshot;
      setApplyDiff({
        meterAddr: targetMeterAddr,
        token: formatTokenGroups(raw),
        message: res.message,
        beforeBalance: before.balance,
        afterBalance: afterSnap?.prepay?.balanceCurrency ?? refreshed?.sim?.prepay?.balanceCurrency ?? before.balance,
        beforeRelay: before.relay,
        afterRelay: refreshed?.runtime?.relayClosed ?? before.relay,
        beforeTamper: before.tamper,
        afterTamper: afterSnap?.prepay?.tamperLatched ?? refreshed?.sim?.prepay?.tamperLatched ?? before.tamper,
        beforeKrn: before.krn,
        afterKrn: afterSnap?.prepay?.keyRevision ?? refreshed?.sim?.prepay?.keyRevision ?? before.krn,
      });
      notify(res.message || (isZh ? 'Token 已成功下发至电表' : 'Token applied to meter'));
    } catch (e: any) {
      notify(e.message);
    } finally {
      setBusy(false);
    }
  };

  const handleGenerate = async (applyToMeter: boolean) => {
    if (!targetMeterAddr) {
      notify(isZh ? '请先选择目标电表' : 'Please select a target meter');
      return;
    }
    const before = captureMeterBefore();
    setBusy(true);
    setOutToken1('');
    setOutToken2('');
    setOutMeta('');
    try {
      let t1 = '';
      let t2 = '';
      let meta = '';
      let applySnap: any = null;
      let applyMsg = '';

      if (op === 'CREDIT') {
        const res = await api.hsmGenerateCredit({
          drn: targetMeterAddr,
          meterAddr: applyToMeter ? targetMeterAddr : undefined,
          sgc,
          ti,
          krn,
          kt,
          amountUnits: units,
          syncApplyToVirtualMeter: applyToMeter,
        });
        t1 = res.tokenFormatted || res.token;
        meta = `购电 +${units} kWh · TID ${res.tid}`;
        applyMsg = res.appliedMeterMessage || (isZh ? '购电 Token 已生成' : 'Credit token generated');
      } else if (op === 'KEY_CHANGE') {
        const res = await api.hsmGenerateKeyChange({
          drn: targetMeterAddr,
          meterAddr: applyToMeter ? targetMeterAddr : undefined,
          oldSgc: sgc,
          oldTi: ti,
          oldKrn: krn,
          oldKt: kt,
          newSgc,
          newTi,
          newKrn,
          newKt,
          rolloverTid,
          syncApplyToVirtualMeter: applyToMeter,
        });
        t1 = res.kct1Formatted || res.kct1;
        t2 = res.kct2Formatted || res.kct2;
        meta = `KCT1 + KCT2 · SGC ${sgc}/KRN ${krn} → ${newSgc}/KRN ${newKrn}`;
        applyMsg = res.appliedMeterMessage || (isZh ? '换密钥 Token 对已生成' : 'Key change pair generated');
      } else {
        const res = await api.hsmGenerateManagement({
          drn: targetMeterAddr,
          meterAddr: applyToMeter ? targetMeterAddr : undefined,
          action: op,
          sgc,
          ti,
          krn,
          kt,
          paramValue: op === 'SET_MAX_POWER' ? maxPowerKw : 0,
          syncApplyToVirtualMeter: applyToMeter,
        });
        t1 = res.tokenFormatted || res.token;
        meta = `${summarizeOperationZh(op)} · TID ${res.tid}`;
        applyMsg = res.appliedMeterMessage || (isZh ? '重置 Token 已生成' : 'Management token generated');
      }

      setOutToken1(t1);
      setOutToken2(t2);
      setOutMeta(meta);

      await Promise.all([refreshAll(), reloadHsmData()]);

      if (applyToMeter) {
        const refreshed = useAppStore.getState().meters.find((m) => m.config.logicalAddr === targetMeterAddr);
        const afterPrepay = applySnap?.prepay ?? refreshed?.sim?.prepay;
        const afterRelay = refreshed?.runtime?.relayClosed ?? before.relay;
        setApplyDiff({
          meterAddr: targetMeterAddr,
          token: t2 ? `${t1} + ${t2}` : t1,
          message: applyMsg,
          beforeBalance: before.balance,
          afterBalance: afterPrepay?.balanceCurrency ?? before.balance,
          beforeRelay: before.relay,
          afterRelay,
          beforeTamper: before.tamper,
          afterTamper: afterPrepay?.tamperLatched ?? before.tamper,
          beforeKrn: before.krn,
          afterKrn: afterPrepay?.keyRevision ?? before.krn,
        });
      }
      notify(applyMsg);
    } catch (e: any) {
      notify(e.message);
    } finally {
      setBusy(false);
    }
  };

  const handleSaveConfig = async (patch?: Partial<HsmConfig>) => {
    if (!cfgDraft && !patch) return;
    setBusy(true);
    try {
      const next = { ...(cfgDraft || hsmStatus?.config || {}), ...(patch || {}) };
      const st = await api.hsmUpdateConfig(next);
      setHsmStatus(st);
      setCfgDraft(st.config);
      notify(isZh ? '加密机配置已生效' : 'HSM configuration updated');
    } catch (e: any) {
      notify(e.message);
    } finally {
      setBusy(false);
    }
  };

  const handleQuickJumpDay = async () => {
    setBusy(true);
    try {
      const clk = await api.jumpClock('+1d');
      setClockState(clk);
      await refreshAll();
      notify(isZh ? '虚拟时钟已快进 +1 天，请观察右侧电表耗电与余额变化' : 'Virtual clock jumped +1 day');
    } catch (e: any) {
      notify(e.message);
    } finally {
      setBusy(false);
    }
  };

  const handleRandomKey = async () => {
    try {
      const r = await api.hsmRandomKey();
      setNewKeyHex(r.vendingKeyHex);
    } catch (e: any) {
      notify(e.message);
    }
  };

  const handleAddKey = async () => {
    if (!newKeySgc.trim() || newKeyHex.trim().length !== 16) {
      notify(isZh ? '请填写 6 位 SGC 与 16 位 Hex 密钥' : 'Enter 6-digit SGC and 16-char Hex key');
      return;
    }
    setBusy(true);
    try {
      await api.hsmUpsertKey({
        sgc: newKeySgc.trim(),
        krn: newKeyKrn,
        vendingKeyHex: newKeyHex.trim().toUpperCase(),
        eaCode: 7,
        baseDateYear: 2014,
        status: 'ACTIVE',
        remark: newKeyRemark.trim() || undefined,
      });
      setNewKeyRemark('');
      await reloadHsmData();
      notify(isZh ? 'KMF 密钥已保存' : 'KMF key saved');
    } catch (e: any) {
      notify(e.message);
    } finally {
      setBusy(false);
    }
  };

  const handleDeleteKey = async (id: string) => {
    setBusy(true);
    try {
      await api.hsmDeleteKey(id);
      await reloadHsmData();
      notify(isZh ? '已删除密钥' : 'Key deleted');
    } catch (e: any) {
      notify(e.message);
    } finally {
      setBusy(false);
    }
  };

  const cfg = cfgDraft || hsmStatus?.config;
  const tcpUp = Boolean(hsmStatus?.tcpRunning);
  const faultActive = Boolean(cfg && cfg.faultMode !== 'NORMAL');
  const activePrepay = activeMeter?.sim?.prepay;
  const activeRelay = activeMeter?.runtime?.relayClosed ?? true;
  const activeOnline = activeMeter?.runtime?.status === 'ONLINE';
  const defaultKey = keys.find((k) => k.sgc === '999999' && k.krn === 1) || keys[0];

  return (
    <div style={{ flex: 1, minHeight: 0, display: 'flex', flexDirection: 'column', overflow: 'hidden', background: 'var(--mt-bg)' }}>
      {/* Top Workbench Bar (Full-bleed border, centered max-w-7xl inner) */}
      <div style={{ background: 'var(--mt-surface)', borderBottom: '1px solid var(--mt-border)', flexShrink: 0 }}>
        <div
          style={{
            maxWidth: 1280,
            width: '100%',
            margin: '0 auto',
            padding: '10px 16px',
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
            gap: 12,
            flexWrap: 'wrap',
          }}
        >
          <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
            <KeyRound size={16} style={{ color: faultActive ? 'var(--mt-warn)' : 'var(--mt-accent)', flexShrink: 0 }} />
            <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
              <strong style={{ fontSize: 'var(--mt-fs-md)', color: 'var(--mt-text)' }}>
                {isZh ? '预付费 STS 加密机工作台' : 'Prepaid STS HSM Workbench'}
              </strong>
              <span style={{ display: 'inline-flex', alignItems: 'center', gap: 5, fontSize: 'var(--mt-fs-xs)', color: tcpUp ? 'var(--mt-ok)' : 'var(--mt-err)' }} className="mt-mono">
                <span className={tcpUp ? 'mt-dot-online' : 'mt-dot-err'} />
                {tcpUp ? `TCP :${hsmStatus?.boundPort}` : 'STOPPED'}
              </span>
              {faultActive && (
                <button
                  type="button"
                  className="mt-pill mt-pill-warn"
                  style={{ fontSize: 'var(--mt-fs-2xs)', cursor: 'pointer', display: 'inline-flex', alignItems: 'center', gap: 4 }}
                  onClick={() => handleSaveConfig({ faultMode: 'NORMAL' })}
                  title={isZh ? '点击一键恢复正常出码模式' : 'Click to restore NORMAL mode'}
                >
                  <AlertTriangle size={11} />
                  <span>{isZh ? `故障模式: ${cfg?.faultMode} (恢复)` : `FAULT: ${cfg?.faultMode} (Reset)`}</span>
                </button>
              )}
            </div>
          </div>

          <div className="mt-segmented">
            {[
              { id: 'workbench' as HsmTab, zh: 'Token 闭环测试', en: 'Token Testbed' },
              { id: 'integration' as HsmTab, zh: '主站对接与故障注入', en: 'Integration & Faults' },
              { id: 'kmf' as HsmTab, zh: `KMF 密钥库 (${keys.length})`, en: `KMF Keys (${keys.length})` },
            ].map((item) => (
              <button
                type="button"
                key={item.id}
                onClick={() => setTab(item.id)}
                className={`mt-seg-btn ${tab === item.id ? 'active' : ''}`}
                style={{ padding: '0 10px' }}
              >
                {isZh ? item.zh : item.en}
              </button>
            ))}
          </div>

          <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
            <button type="button" className="mt-btn mt-btn-sm" onClick={() => Promise.all([reloadHsmData(), refreshAll()])}>
              <RefreshCw size={12.5} />
              <span>{isZh ? '刷新' : 'Refresh'}</span>
            </button>
            <button type="button" className="mt-btn mt-btn-sm" onClick={() => setActiveView('meters')}>
              <ArrowLeft size={12.5} />
              <span>{isZh ? '返回电表沙盘' : 'Back to Meters'}</span>
            </button>
          </div>
        </div>
      </div>

      {/* Centered max-w-7xl 7:5 Split Workspace (No ultrawide over-stretching, aligned heights) */}
      <div
        style={{
          flex: 1,
          minHeight: 0,
          maxWidth: 1280,
          width: '100%',
          margin: '0 auto',
          padding: 16,
          display: 'grid',
          gridTemplateColumns: 'minmax(0, 7fr) minmax(340px, 5fr)',
          gap: 16,
          overflow: 'hidden',
        }}
      >
        {/* LEFT PANE (7fr) */}
        <div
          className="mt-card mt-scroll"
          style={{
            minHeight: 0,
            overflowY: 'auto',
            display: 'flex',
            flexDirection: 'column',
          }}
        >
          {tab === 'workbench' && (
            <div style={{ display: 'flex', flexDirection: 'column' }}>
              {/* Section 1: Target Virtual Meter */}
              <div style={{ padding: '14px 16px', display: 'grid', gap: 8 }}>
                <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8, flexWrap: 'wrap' }}>
                  <strong style={{ fontSize: 'var(--mt-fs-base)', color: 'var(--mt-text)' }}>
                    {isZh ? '1. 目标虚拟电表' : '1. Target Virtual Meter'}
                  </strong>
                  <span style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-text-subtle)' }}>
                    {isZh ? '已自动同步表内 SGC / KRN / TI 参数' : 'Synced SGC / KRN / TI from meter'}
                  </span>
                </div>
                <select
                  className="mt-input mt-mono"
                  style={{ width: '100%', maxWidth: 520, height: 32, fontWeight: 600 }}
                  value={targetMeterAddr}
                  onChange={(e) => {
                    syncFromMeterAddr(e.target.value);
                    setDiagnosis(null);
                    setApplyDiff(null);
                  }}
                >
                  {sortedMeters.map((m) => {
                    const p = m.sim?.prepay;
                    const relay = m.runtime?.relayClosed ?? true;
                    const tag = p?.prepayEnabled
                      ? `${relay ? '合闸' : '跳闸'} · ¥${(p.balanceCurrency ?? 0).toFixed(2)}`
                      : isZh ? '后付费' : 'Postpaid';
                    const namePart = m.config.name?.trim() ? ` · ${m.config.name.trim()}` : '';
                    return (
                      <option key={m.config.id} value={m.config.logicalAddr}>
                        {m.config.logicalAddr}{namePart} — {tag}
                      </option>
                    );
                  })}
                </select>

                {/* Execution Diff Banner */}
                {applyDiff && (
                  <div
                    className="mt-animate-in"
                    style={{
                      marginTop: 4,
                      padding: '10px 12px',
                      borderRadius: 6,
                      border: '1px solid var(--mt-ok-border)',
                      background: 'var(--mt-ok-soft)',
                      display: 'grid',
                      gap: 6,
                    }}
                  >
                    <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8 }}>
                      <div style={{ display: 'flex', alignItems: 'center', gap: 6, fontWeight: 600, fontSize: 'var(--mt-fs-sm)', color: 'var(--mt-ok)' }}>
                        <CheckCircle2 size={14} />
                        <span>{isZh ? '虚拟电表已执行 Token' : 'Token Executed'}</span>
                        <span className="mt-mono">({applyDiff.meterAddr})</span>
                      </div>
                      <button type="button" className="mt-btn" style={{ padding: '2px 8px', fontSize: 'var(--mt-fs-2xs)' }} onClick={() => setApplyDiff(null)}>
                        {isZh ? '收起' : 'Dismiss'}
                      </button>
                    </div>
                    <div style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-text)' }}>{applyDiff.message}</div>
                    <div style={{ display: 'flex', gap: 14, flexWrap: 'wrap', fontSize: 'var(--mt-fs-xs)' }}>
                      <span className="mt-mono" style={{ display: 'inline-flex', alignItems: 'center', gap: 5 }}>
                        <b>{isZh ? '余额' : 'Balance'}:</b> ¥{applyDiff.beforeBalance.toFixed(2)} <ArrowRight size={11} /> <b style={{ color: 'var(--mt-ok)' }}>¥{applyDiff.afterBalance.toFixed(2)}</b>
                      </span>
                      <span className="mt-mono" style={{ display: 'inline-flex', alignItems: 'center', gap: 5 }}>
                        <b>{isZh ? '继电器' : 'Relay'}:</b> {applyDiff.beforeRelay ? '合闸' : '跳闸'} <ArrowRight size={11} /> <b style={{ color: applyDiff.afterRelay ? 'var(--mt-ok)' : 'var(--mt-err)' }}>{applyDiff.afterRelay ? '合闸供电' : '跳闸断电'}</b>
                      </span>
                      {applyDiff.beforeKrn !== applyDiff.afterKrn && (
                        <span className="mt-mono" style={{ display: 'inline-flex', alignItems: 'center', gap: 5 }}>
                          <b>KRN:</b> {applyDiff.beforeKrn} <ArrowRight size={11} /> <b>{applyDiff.afterKrn}</b>
                        </span>
                      )}
                      {applyDiff.beforeTamper !== applyDiff.afterTamper && (
                        <span className="mt-mono" style={{ display: 'inline-flex', alignItems: 'center', gap: 5 }}>
                          <b>{isZh ? '窃电锁' : 'Tamper'}:</b> {applyDiff.beforeTamper ? '锁定' : '正常'} <ArrowRight size={11} /> <b>{applyDiff.afterTamper ? '锁定' : '已清除'}</b>
                        </span>
                      )}
                    </div>
                  </div>
                )}
              </div>

              {/* Section 2: Token Verify & Apply (1px divider, max-w-md token input snug with buttons) */}
              <div style={{ padding: '14px 16px', borderTop: '1px solid var(--mt-border)', display: 'grid', gap: 10 }}>
                <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8 }}>
                  <strong style={{ fontSize: 'var(--mt-fs-base)', color: 'var(--mt-text)' }}>
                    {isZh ? '2. Token 验签与充入' : '2. Verify & Apply STS Token'}
                  </strong>
                  {pasteToken && (
                    <button type="button" className="mt-btn" style={{ padding: '2px 8px', fontSize: 'var(--mt-fs-2xs)' }} onClick={() => { setPasteToken(''); setDiagnosis(null); }}>
                      {isZh ? '清空' : 'Clear'}
                    </button>
                  )}
                </div>
                <div style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-text-subtle)' }}>
                  {isZh
                    ? '粘贴外部售电主站或下方生成的 20 位数字 Token，验签 CRC/密钥并直接充入目标虚拟电表。'
                    : 'Paste a 20-digit STS token to verify CRC/key and apply directly to the selected virtual meter.'}
                </div>
                <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap', alignItems: 'center' }}>
                  <input
                    className="mt-input mt-mono"
                    style={{ width: '100%', maxWidth: 360, height: 34, fontSize: 'var(--mt-fs-md)', fontWeight: 600, letterSpacing: '0.05em', padding: '0 10px' }}
                    value={pasteToken}
                    onChange={(e) => setPasteToken(formatTokenGroups(e.target.value))}
                    placeholder="1637 5379 6904 2759 0813"
                  />
                  <button type="button" className="mt-btn" disabled={busy} onClick={handleDecodePaste} style={{ height: 34, padding: '0 12px' }}>
                    <Search size={13} />
                    <span>{isZh ? '仅验签解析' : 'Decode'}</span>
                  </button>
                  <button type="button" className="mt-btn mt-btn-primary" disabled={busy} onClick={() => handleApplyPastedToken()} style={{ height: 34, padding: '0 14px' }}>
                    <Send size={13} />
                    <span>{isZh ? '验签并充入电表' : 'Verify & Apply'}</span>
                  </button>
                </div>

                {diagnosis && (
                  <div
                    style={{
                      padding: '9px 12px',
                      borderRadius: 6,
                      border: `1px solid ${diagnosis.valid ? 'var(--mt-ok-border)' : 'var(--mt-err-border)'}`,
                      background: diagnosis.valid ? 'var(--mt-ok-soft)' : 'var(--mt-err-soft)',
                      display: 'grid',
                      gap: 5,
                    }}
                  >
                    <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 6 }}>
                      <div style={{ display: 'flex', alignItems: 'center', gap: 6, fontWeight: 600, fontSize: 'var(--mt-fs-sm)', color: diagnosis.valid ? 'var(--mt-ok)' : 'var(--mt-err)' }}>
                        {diagnosis.valid ? <ShieldCheck size={14} /> : <ShieldAlert size={14} />}
                        <span>
                          {diagnosis.valid
                            ? isZh
                              ? `验签通过 · ${diagnosis.decoded?.typeLabel || summarizeOperationZh(diagnosis.decoded?.tokenType)}${diagnosis.decoded?.transferUnits ? ` (${diagnosis.decoded.transferUnits})` : ''}`
                              : `CRC Valid · ${diagnosis.decoded?.tokenType}`
                            : isZh
                              ? '验签未通过（密钥不匹配或 CRC 校验失败）'
                              : 'CRC / Key Verification Failed'}
                        </span>
                      </div>
                      {diagnosis.decoded?.matchedSgc && (
                        <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-muted)' }}>
                          SGC {diagnosis.decoded.matchedSgc} · KRN {diagnosis.decoded.matchedKrn} · TID {diagnosis.decoded.tid ?? '-'}
                        </span>
                      )}
                    </div>
                    <div style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-text-muted)' }}>{diagnosis.diagnosis}</div>
                  </div>
                )}
              </div>

              {/* Section 3: Local Quick Generator (Neutral Segmented Control -> Zero color clash with primary button) */}
              <div style={{ padding: '14px 16px', borderTop: '1px solid var(--mt-border)', display: 'grid', gap: 12 }}>
                <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8, flexWrap: 'wrap' }}>
                  <div>
                    <strong style={{ fontSize: 'var(--mt-fs-base)', color: 'var(--mt-text)' }}>
                      {isZh ? '3. 本地模拟算码' : '3. Local Quick Token Generator'}
                    </strong>
                    <div style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-text-subtle)', marginTop: 2 }}>
                      {isZh ? '直接用内置虚拟加密机算出 IEC 62055-41 合规 Token 并下发测试' : 'Generate IEC 62055-41 tokens directly and verify meter response'}
                    </div>
                  </div>
                  <button
                    type="button"
                    className="mt-btn"
                    style={{ padding: '4px 9px', fontSize: 'var(--mt-fs-xs)' }}
                    onClick={() => setShowAdvancedKeyParams((v) => !v)}
                  >
                    <SlidersHorizontal size={12} />
                    <span>{isZh ? '自定义密钥参数' : 'Key Params'}</span>
                    {showAdvancedKeyParams ? <ChevronDown size={12} /> : <ChevronRight size={12} />}
                  </button>
                </div>

                {/* Neutral Gray Segmented Control for Operation Type */}
                <div className="mt-segmented mt-segmented-md" style={{ width: 'fit-content', height: 'auto', flexWrap: 'wrap' }}>
                  {[
                    { id: 'CREDIT' as GenOp, zh: '购电充值', en: 'Credit' },
                    { id: 'CLEAR_CREDIT' as GenOp, zh: '余额清零', en: 'Clear Credit' },
                    { id: 'CLEAR_TAMPER' as GenOp, zh: '清窃电锁', en: 'Clear Tamper' },
                    { id: 'SET_MAX_POWER' as GenOp, zh: '功率限流', en: 'Max Power' },
                    { id: 'KEY_CHANGE' as GenOp, zh: '更换密钥 (KCT1&2)', en: 'Key Change' },
                  ].map((item) => (
                    <button
                      type="button"
                      key={item.id}
                      className={`mt-seg-btn ${op === item.id ? 'active' : ''}`}
                      onClick={() => setOp(item.id)}
                    >
                      {isZh ? item.zh : item.en}
                    </button>
                  ))}
                </div>

                {showAdvancedKeyParams && (
                  <div className="mt-subcard" style={{ padding: 10, display: 'grid', gridTemplateColumns: 'repeat(4, minmax(0, 1fr))', gap: 8 }}>
                    <label style={{ display: 'grid', gap: 4, fontSize: 'var(--mt-fs-2xs)' }}>
                      <span style={{ color: 'var(--mt-text-subtle)' }}>SGC (6位供电组)</span>
                      <input className="mt-input mt-mono" value={sgc} onChange={(e) => setSgc(e.target.value)} />
                    </label>
                    <label style={{ display: 'grid', gap: 4, fontSize: 'var(--mt-fs-2xs)' }}>
                      <span style={{ color: 'var(--mt-text-subtle)' }}>费率索引 TI</span>
                      <input className="mt-input mt-mono" type="number" min={1} max={99} value={ti} onChange={(e) => setTi(Number(e.target.value))} />
                    </label>
                    <label style={{ display: 'grid', gap: 4, fontSize: 'var(--mt-fs-2xs)' }}>
                      <span style={{ color: 'var(--mt-text-subtle)' }}>密钥版本 KRN</span>
                      <input className="mt-input mt-mono" type="number" min={1} max={9} value={krn} onChange={(e) => setKrn(Number(e.target.value))} />
                    </label>
                    <label style={{ display: 'grid', gap: 4, fontSize: 'var(--mt-fs-2xs)' }}>
                      <span style={{ color: 'var(--mt-text-subtle)' }}>密钥类型 KT</span>
                      <select className="mt-input mt-mono" value={kt} onChange={(e) => setKt(Number(e.target.value))}>
                        <option value={2}>2 - DUTK (正式)</option>
                        <option value={1}>1 - DDTK (出厂)</option>
                        <option value={0}>0 - DITK (初始化)</option>
                      </select>
                    </label>
                  </div>
                )}

                {op === 'CREDIT' && (
                  <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                    <span style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-text-muted)' }}>{isZh ? '充值电量 (kWh):' : 'Credit (kWh):'}</span>
                    <input
                      className="mt-input mt-mono"
                      type="number"
                      step="1"
                      min={0.1}
                      style={{ width: 108, fontWeight: 600 }}
                      value={units}
                      onChange={(e) => setUnits(Number(e.target.value))}
                    />
                    {[20, 50, 100, 500].map((v) => (
                      <button type="button" key={v} className="mt-btn mt-mono" style={{ padding: '0 9px', fontSize: 'var(--mt-fs-xs)' }} onClick={() => setUnits(v)}>
                        +{v} kWh
                      </button>
                    ))}
                  </div>
                )}

                {op === 'SET_MAX_POWER' && (
                  <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                    <span style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-text-muted)' }}>{isZh ? '最大功率限值 (kW):' : 'Max Power Limit (kW):'}</span>
                    <input
                      className="mt-input mt-mono"
                      type="number"
                      step="0.5"
                      min={0.5}
                      style={{ width: 108, fontWeight: 600 }}
                      value={maxPowerKw}
                      onChange={(e) => setMaxPowerKw(Number(e.target.value))}
                    />
                    {[3, 5, 10, 20].map((v) => (
                      <button type="button" key={v} className="mt-btn mt-mono" style={{ padding: '0 9px', fontSize: 'var(--mt-fs-xs)' }} onClick={() => setMaxPowerKw(v)}>
                        {v} kW
                      </button>
                    ))}
                  </div>
                )}

                {op === 'KEY_CHANGE' && (
                  <div className="mt-subcard" style={{ padding: 10, display: 'grid', gap: 8 }}>
                    <div style={{ fontSize: 'var(--mt-fs-xs)', fontWeight: 600 }}>{isZh ? '目标新密钥参数（自动生成 KCT1 + KCT2 两段 Token）' : 'Target New Key Parameters'}</div>
                    <div style={{ display: 'grid', gridTemplateColumns: 'repeat(4, minmax(0, 1fr))', gap: 8 }}>
                      <label style={{ display: 'grid', gap: 3, fontSize: 'var(--mt-fs-2xs)' }}>
                        <span style={{ color: 'var(--mt-text-subtle)' }}>新 SGC</span>
                        <input className="mt-input mt-mono" value={newSgc} onChange={(e) => setNewSgc(e.target.value)} />
                      </label>
                      <label style={{ display: 'grid', gap: 3, fontSize: 'var(--mt-fs-2xs)' }}>
                        <span style={{ color: 'var(--mt-text-subtle)' }}>新 TI</span>
                        <input className="mt-input mt-mono" type="number" min={1} max={99} value={newTi} onChange={(e) => setNewTi(Number(e.target.value))} />
                      </label>
                      <label style={{ display: 'grid', gap: 3, fontSize: 'var(--mt-fs-2xs)' }}>
                        <span style={{ color: 'var(--mt-text-subtle)' }}>新 KRN</span>
                        <input className="mt-input mt-mono" type="number" min={1} max={9} value={newKrn} onChange={(e) => setNewKrn(Number(e.target.value))} />
                      </label>
                      <label style={{ display: 'grid', gap: 3, fontSize: 'var(--mt-fs-2xs)' }}>
                        <span style={{ color: 'var(--mt-text-subtle)' }}>新 KT</span>
                        <select className="mt-input mt-mono" value={newKt} onChange={(e) => setNewKt(Number(e.target.value))}>
                          <option value={2}>2 - DUTK</option>
                          <option value={1}>1 - DDTK</option>
                        </select>
                      </label>
                    </div>
                    <label style={{ display: 'inline-flex', alignItems: 'center', gap: 6, fontSize: 'var(--mt-fs-xs)', cursor: 'pointer' }}>
                      <input type="checkbox" checked={rolloverTid} onChange={(e) => setRolloverTid(e.target.checked)} />
                      <span>{isZh ? '同时清空表内历史 TID 记录（TID Rollover）' : 'Enable TID Rollover (RO=1)'}</span>
                    </label>
                  </div>
                )}

                {(op === 'CLEAR_CREDIT' || op === 'CLEAR_TAMPER') && (
                  <div style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-text-subtle)' }}>
                    {op === 'CLEAR_CREDIT'
                      ? isZh ? '将生成 Class 2 余额清零 Token，下发后虚拟电表余额归零并按规则跳闸断电。' : 'Generates Class 2 Clear Credit token.'
                      : isZh ? '将生成 Class 2 清窃电锁 Token，下发后解除电表开盖/窃电锁定状态。' : 'Generates Class 2 Clear Tamper token.'}
                  </div>
                )}

                <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
                  <button type="button" className="mt-btn mt-btn-primary" disabled={busy} onClick={() => handleGenerate(true)} style={{ height: 34, padding: '0 16px' }}>
                    <Send size={13} />
                    <span>{isZh ? `生成并下发至 ${targetMeterAddr || '电表'}` : `Generate & Apply to ${targetMeterAddr}`}</span>
                  </button>
                  <button type="button" className="mt-btn" disabled={busy} onClick={() => handleGenerate(false)} style={{ height: 34, padding: '0 14px' }}>
                    <Play size={13} />
                    <span>{isZh ? '仅生成 Token' : 'Generate Only'}</span>
                  </button>
                </div>

                {outToken1 && (
                  <div className="mt-subcard" style={{ padding: '10px 12px', display: 'grid', gap: 6 }}>
                    <div style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-text-subtle)' }}>{outMeta}</div>
                    <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8, flexWrap: 'wrap' }}>
                      <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-lg)', fontWeight: 700, letterSpacing: '0.06em', color: 'var(--mt-accent)' }}>
                        {outToken1}
                      </span>
                      <div style={{ display: 'flex', gap: 6 }}>
                        <button type="button" className="mt-btn" style={{ padding: '3px 9px', fontSize: 'var(--mt-fs-xs)' }} onClick={() => copyText(outToken1.replace(/\s+/g, ''), 'Token')}>
                          <Copy size={12} /> {isZh ? '复制' : 'Copy'}
                        </button>
                        <button
                          type="button"
                          className="mt-btn"
                          style={{ padding: '3px 9px', fontSize: 'var(--mt-fs-xs)' }}
                          onClick={() => {
                            setPasteToken(formatTokenGroups(outToken1));
                            notify(isZh ? '已填入上方验签框' : 'Filled into decoder');
                          }}
                        >
                          <Search size={12} /> {isZh ? '填入验签框' : 'Send to Decoder'}
                        </button>
                      </div>
                    </div>
                    {outToken2 && (
                      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8, flexWrap: 'wrap', paddingTop: 6, borderTop: '1px dashed var(--mt-border)' }}>
                        <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-lg)', fontWeight: 700, letterSpacing: '0.06em', color: 'var(--mt-accent)' }}>
                          {outToken2}
                        </span>
                        <button type="button" className="mt-btn" style={{ padding: '3px 9px', fontSize: 'var(--mt-fs-xs)' }} onClick={() => copyText(outToken2.replace(/\s+/g, ''), 'KCT2')}>
                          <Copy size={12} /> {isZh ? '复制 KCT2' : 'Copy KCT2'}
                        </button>
                      </div>
                    )}
                  </div>
                )}
              </div>
            </div>
          )}

          {tab === 'integration' && (
            <div style={{ display: 'flex', flexDirection: 'column' }}>
              <div style={{ padding: '14px 16px', display: 'grid', gap: 12 }}>
                <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8, flexWrap: 'wrap' }}>
                  <div>
                    <strong style={{ fontSize: 'var(--mt-fs-base)', display: 'flex', alignItems: 'center', gap: 6 }}>
                      <Server size={14} style={{ color: 'var(--mt-accent)' }} />
                      <span>{isZh ? '售电主站 (HES / Vending) 加密机对接参数' : 'Vending / HES HSM Connection Quick-Copy'}</span>
                    </strong>
                    <div style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-text-subtle)', marginTop: 2 }}>
                      {isZh ? '点击任意参数即可复制，填入外部主站「加密机配置」与「KMF 映射」即可对接' : 'Click any parameter to copy into your Vending/HES HSM setup'}
                    </div>
                  </div>
                  <div style={{ display: 'flex', gap: 6 }}>
                    <button
                      type="button"
                      className={`mt-btn ${tcpUp ? 'mt-btn-danger' : 'mt-btn-primary'}`}
                      disabled={busy}
                      onClick={() => handleSaveConfig({ tcpEnabled: !tcpUp })}
                    >
                      {tcpUp ? (isZh ? '停止 TCP 监听' : 'Stop TCP') : (isZh ? '启动 TCP 监听' : 'Start TCP')}
                    </button>
                    <button type="button" className="mt-btn" onClick={() => setShowAdvancedNet((v) => !v)}>
                      <SlidersHorizontal size={12} /> {isZh ? '高级协议设置' : 'Advanced'}
                    </button>
                  </div>
                </div>

                <div style={{ display: 'grid', gridTemplateColumns: 'repeat(2, minmax(0, 1fr))', gap: 8 }}>
                  {[
                    { label: isZh ? 'TCP 加密机地址 (Host:Port)' : 'HSM TCP Endpoint', val: `127.0.0.1:${hsmStatus?.boundPort || cfg?.tcpPort || 9060}` },
                    { label: isZh ? '默认供电组 SGC / KRN' : 'Default SGC / KRN', val: `${defaultKey?.sgc || '999999'} / KRN ${defaultKey?.krn || 1}` },
                    { label: isZh ? '默认 KMF 售电密钥 (Vending Key)' : 'Default Vending Key', val: defaultKey?.vendingKeyHex || 'A73B92C4E516D807' },
                    { label: isZh ? '加密算法与派生标准' : 'Crypto Profile', val: 'EA=07 (DES) · DKGA=02 · Base=2014-01-01' },
                  ].map((item) => (
                    <div
                      key={item.label}
                      className="mt-subcard mt-subcard-hover"
                      style={{ padding: '9px 11px', cursor: 'pointer', display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8 }}
                      onClick={() => copyText(item.val, item.label)}
                      title={isZh ? '点击复制' : 'Click to copy'}
                    >
                      <div style={{ minWidth: 0 }}>
                        <div style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>{item.label}</div>
                        <div className="mt-mono" style={{ fontSize: 'var(--mt-fs-sm)', fontWeight: 600, marginTop: 2, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                          {item.val}
                        </div>
                      </div>
                      <Copy size={12.5} style={{ color: 'var(--mt-text-subtle)', flexShrink: 0 }} />
                    </div>
                  ))}
                </div>

                {showAdvancedNet && cfg && (
                  <div className="mt-subcard" style={{ padding: 12, display: 'grid', gap: 10 }}>
                    <div style={{ display: 'grid', gridTemplateColumns: '1fr 100px 1.5fr auto', gap: 8, alignItems: 'end' }}>
                      <label style={{ display: 'grid', gap: 4, fontSize: 'var(--mt-fs-2xs)' }}>
                        <span style={{ color: 'var(--mt-text-subtle)' }}>Bind Host</span>
                        <input className="mt-input mt-mono" value={cfg.tcpHost} onChange={(e) => setCfgDraft({ ...cfg, tcpHost: e.target.value })} />
                      </label>
                      <label style={{ display: 'grid', gap: 4, fontSize: 'var(--mt-fs-2xs)' }}>
                        <span style={{ color: 'var(--mt-text-subtle)' }}>TCP Port</span>
                        <input className="mt-input mt-mono" type="number" value={cfg.tcpPort} onChange={(e) => setCfgDraft({ ...cfg, tcpPort: Number(e.target.value) })} />
                      </label>
                      <label style={{ display: 'grid', gap: 4, fontSize: 'var(--mt-fs-2xs)' }}>
                        <span style={{ color: 'var(--mt-text-subtle)' }}>{isZh ? '物理帧封装模式' : 'Framing Mode'}</span>
                        <select className="mt-input" value={cfg.framingMode} onChange={(e) => setCfgDraft({ ...cfg, framingMode: e.target.value as any })}>
                          <option value="AUTO">AUTO (自适应识别 CRLF / STX-ETX-LRC / 2B长度头)</option>
                          <option value="CRLF">CRLF (\r\n 文本行)</option>
                          <option value="STX_ETX_LRC">STX + Payload + ETX + LRC</option>
                          <option value="LEN_PREFIX_2B">2-Byte Big-Endian Length Prefix</option>
                        </select>
                      </label>
                      <button type="button" className="mt-btn mt-btn-primary" disabled={busy} onClick={() => handleSaveConfig()}>
                        {isZh ? '保存' : 'Apply'}
                      </button>
                    </div>
                    <div className="mt-mono" style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)', lineHeight: 1.5 }}>
                      <div>• Prism/STS600 TCP: SM? | TR,09900000010,999999,01,1,2,0,100.0 | CM,09900000010,999999,01,1,2,CLEAR_CREDIT,0</div>
                      <div>• HTTP REST: POST http://127.0.0.1:8090/api/hsm/v1/tokens/credit | /management | /key-change</div>
                    </div>
                  </div>
                )}
              </div>

              <div style={{ padding: '14px 16px', borderTop: '1px solid var(--mt-border)', display: 'grid', gap: 10 }}>
                <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
                  <div>
                    <strong style={{ fontSize: 'var(--mt-fs-base)' }}>{isZh ? '异常与故障注入（点击即时生效）' : 'Fault Injection (Instant)'}</strong>
                    <div style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-text-subtle)', marginTop: 2 }}>
                      {isZh ? '模拟加密机超时、密钥报错、废码或重放攻击，测试主站异常处理与电表拦截能力' : 'Simulate HSM timeouts, key errors, bad CRC, or replay attacks'}
                    </div>
                  </div>
                  {faultActive && (
                    <button type="button" className="mt-btn" onClick={() => handleSaveConfig({ faultMode: 'NORMAL' })}>
                      {isZh ? '一键恢复正常' : 'Restore Normal'}
                    </button>
                  )}
                </div>
                <div style={{ display: 'grid', gridTemplateColumns: 'repeat(3, minmax(0, 1fr))', gap: 8, alignItems: 'stretch' }}>
                  {FAULT_MODES.map((fm) => {
                    const active = (cfg?.faultMode || 'NORMAL') === fm.id;
                    const isWarn = fm.id !== 'NORMAL';
                    return (
                      <button
                        type="button"
                        key={fm.id}
                        disabled={busy}
                        onClick={() => handleSaveConfig({ faultMode: fm.id as any })}
                        className="mt-subcard mt-subcard-hover"
                        style={{
                          textAlign: 'left',
                          padding: '9px 11px',
                          cursor: 'pointer',
                          display: 'flex',
                          flexDirection: 'column',
                          justifyContent: 'flex-start',
                          borderColor: active ? (isWarn ? 'var(--mt-warn)' : 'var(--mt-ok)') : 'var(--mt-border)',
                          background: active ? (isWarn ? 'var(--mt-warn-soft)' : 'var(--mt-ok-soft)') : 'var(--mt-surface-2)',
                        }}
                      >
                        <div style={{ fontSize: 'var(--mt-fs-xs)', fontWeight: 600, color: active ? (isWarn ? 'var(--mt-warn)' : 'var(--mt-ok)') : 'var(--mt-text)' }}>
                          {isZh ? fm.zh : fm.en}
                        </div>
                        <div style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)', marginTop: 3, lineHeight: 1.4 }}>
                          {isZh ? fm.descZh : fm.descEn}
                        </div>
                      </button>
                    );
                  })}
                </div>
              </div>
            </div>
          )}

          {tab === 'kmf' && (
            <div style={{ padding: '14px 16px', display: 'grid', gap: 12 }}>
              <div>
                <strong style={{ fontSize: 'var(--mt-fs-base)' }}>{isZh ? 'KMF 供电组密钥库 (SGC + KRN)' : 'KMF Supply Group Key Store'}</strong>
                <div style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-text-subtle)', marginTop: 2 }}>
                  {isZh ? '虚拟加密机与虚拟电表共用此密钥库做 DKGA02 一表一密派生，需与外部售电主站保持一致' : 'Shared between Virtual HSM and meters for DKGA02 key derivation'}
                </div>
              </div>

              <div className="mt-subcard" style={{ padding: 10, display: 'flex', flexWrap: 'wrap', gap: 8, alignItems: 'end' }}>
                <label style={{ display: 'grid', gap: 3, fontSize: 'var(--mt-fs-2xs)', width: 96 }}>
                  <span style={{ color: 'var(--mt-text-subtle)' }}>SGC (6位)</span>
                  <input className="mt-input mt-mono" value={newKeySgc} onChange={(e) => setNewKeySgc(e.target.value)} />
                </label>
                <label style={{ display: 'grid', gap: 3, fontSize: 'var(--mt-fs-2xs)', width: 64 }}>
                  <span style={{ color: 'var(--mt-text-subtle)' }}>KRN</span>
                  <input className="mt-input mt-mono" type="number" min={1} max={9} value={newKeyKrn} onChange={(e) => setNewKeyKrn(Number(e.target.value))} />
                </label>
                <label style={{ display: 'grid', gap: 3, fontSize: 'var(--mt-fs-2xs)', width: 210 }}>
                  <span style={{ color: 'var(--mt-text-subtle)' }}>Vending Key (16位 Hex)</span>
                  <input className="mt-input mt-mono" value={newKeyHex} onChange={(e) => setNewKeyHex(e.target.value.toUpperCase())} placeholder="A73B92C4E516D807" />
                </label>
                <label style={{ display: 'grid', gap: 3, fontSize: 'var(--mt-fs-2xs)', width: 140 }}>
                  <span style={{ color: 'var(--mt-text-subtle)' }}>{isZh ? '备注' : 'Remark'}</span>
                  <input className="mt-input" value={newKeyRemark} onChange={(e) => setNewKeyRemark(e.target.value)} placeholder={isZh ? '测试供电组' : 'Remark'} />
                </label>
                <button type="button" className="mt-btn" onClick={handleRandomKey} title={isZh ? '随机生成 16 位密钥' : 'Random key'}>
                  <Shuffle size={12.5} />
                </button>
                <button type="button" className="mt-btn mt-btn-primary" disabled={busy} onClick={handleAddKey}>
                  <Plus size={12.5} /> {isZh ? '保存' : 'Save'}
                </button>
              </div>

              <div style={{ border: '1px solid var(--mt-border)', borderRadius: 6, overflow: 'hidden' }}>
                {keys.map((k, idx) => (
                  <div
                    key={k.id}
                    style={{
                      padding: '9px 12px',
                      display: 'flex',
                      alignItems: 'center',
                      justifyContent: 'space-between',
                      gap: 10,
                      borderTop: idx > 0 ? '1px solid var(--mt-border)' : 'none',
                      background: 'var(--mt-surface)',
                    }}
                  >
                    <div style={{ display: 'flex', alignItems: 'center', gap: 10, flexWrap: 'wrap' }}>
                      <span className="mt-mono" style={{ fontWeight: 600, color: 'var(--mt-accent)' }}>SGC {k.sgc}</span>
                      <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-text-muted)' }}>KRN {k.krn}</span>
                      <span className="mt-mono" style={{ fontWeight: 600, fontSize: 'var(--mt-fs-sm)' }}>{k.vendingKeyHex}</span>
                      {k.remark && <span style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-text-subtle)' }}>{k.remark}</span>}
                    </div>
                    <div style={{ display: 'flex', gap: 4 }}>
                      <button type="button" className="mt-icon-btn" title={isZh ? '复制密钥' : 'Copy'} onClick={() => copyText(k.vendingKeyHex, `SGC ${k.sgc}`)}>
                        <Copy size={12} />
                      </button>
                      <button type="button" className="mt-icon-btn danger" title={isZh ? '删除密钥' : 'Delete'} onClick={() => k.id && handleDeleteKey(k.id)}>
                        <Trash2 size={12} />
                      </button>
                    </div>
                  </div>
                ))}
              </div>
            </div>
          )}
        </div>

        {/* RIGHT PANE (5fr): Live Meter Prepaid Summary + Full-Height Scrollable Audit Stream */}
        <div
          className="mt-card"
          style={{
            minHeight: 0,
            height: '100%',
            display: 'flex',
            flexDirection: 'column',
            overflow: 'hidden',
          }}
        >
          {/* Top: Live Meter Prepaid Summary */}
          <div style={{ padding: '12px 14px', borderBottom: '1px solid var(--mt-border)', display: 'grid', gap: 10, flexShrink: 0 }}>
            <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8 }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 7, minWidth: 0 }}>
                <Zap size={14} style={{ color: 'var(--mt-accent)', flexShrink: 0 }} />
                <strong className="mt-mono" style={{ fontSize: 'var(--mt-fs-sm)', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                  {activeMeter ? `${activeMeter.config.logicalAddr}${activeMeter.config.name ? ` · ${activeMeter.config.name}` : ''}` : isZh ? '未选中电表' : 'No Meter'}
                </strong>
              </div>
              {activeMeter && (
                <span style={{ display: 'inline-flex', alignItems: 'center', gap: 5, fontSize: 'var(--mt-fs-xs)', color: activeOnline ? 'var(--mt-ok)' : 'var(--mt-text-subtle)', flexShrink: 0 }}>
                  <span className={activeOnline ? 'mt-dot-online' : 'mt-dot-offline'} />
                  {activeOnline ? (isZh ? '在线' : 'Online') : (isZh ? '离线' : 'Offline')}
                </span>
              )}
            </div>

            {activeMeter ? (
              <>
                <div
                  style={{
                    background: 'var(--mt-surface-2)',
                    border: '1px solid var(--mt-border)',
                    borderLeft: '3px solid var(--mt-accent)',
                    borderRadius: 6,
                    padding: '9px 12px',
                    display: 'grid',
                    gridTemplateColumns: '1fr 1fr',
                    gap: 10,
                  }}
                >
                  <div>
                    <div style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>{isZh ? '表内预付费余额' : 'Prepaid Balance'}</div>
                    <div
                      className="mt-mono"
                      style={{
                        fontSize: 'var(--mt-fs-xl)',
                        fontWeight: 700,
                        marginTop: 2,
                        color: (activePrepay?.balanceCurrency ?? 0) <= 0 ? 'var(--mt-err)' : (activePrepay?.balanceCurrency ?? 0) <= (activePrepay?.lowBalanceThreshold ?? 20) ? 'var(--mt-warn)' : 'var(--mt-ok)',
                      }}
                    >
                      ¥{(activePrepay?.balanceCurrency ?? 0).toFixed(2)}
                    </div>
                  </div>
                  <div style={{ borderLeft: '1px solid var(--mt-border)', paddingLeft: 10 }}>
                    <div style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>{isZh ? '继电器与安全态' : 'Relay & Tamper'}</div>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 6, marginTop: 6, flexWrap: 'wrap' }}>
                      <span style={{ display: 'inline-flex', alignItems: 'center', gap: 5, fontSize: 'var(--mt-fs-xs)', fontWeight: 600, color: activeRelay ? 'var(--mt-ok)' : 'var(--mt-err)' }}>
                        <span className={activeRelay ? 'mt-dot-online' : 'mt-dot-err'} />
                        {activeRelay ? (isZh ? '合闸供电' : 'Closed') : (isZh ? '已跳闸' : 'Tripped')}
                      </span>
                      {activePrepay?.tamperLatched && (
                        <span className="mt-pill mt-pill-warn" style={{ fontSize: 'var(--mt-fs-2xs)' }}>
                          {isZh ? '窃电锁定' : 'Tamper'}
                        </span>
                      )}
                    </div>
                  </div>
                </div>

                <div className="mt-mono" style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)', display: 'flex', gap: 8, flexWrap: 'wrap' }}>
                  <span>SGC {activePrepay?.sgc || '999999'}</span>
                  <span>·</span>
                  <span>KRN {activePrepay?.keyRevision || 1}</span>
                  <span>·</span>
                  <span>TI {activePrepay?.tariffIndex || 1}</span>
                  <span>·</span>
                  <span>KT {activePrepay?.keyType ?? 2}</span>
                  <span>·</span>
                  <span>P {(activeMeter.sim?.activePowerTotal ?? 0).toFixed(2)} kW</span>
                </div>

                <div style={{ display: 'flex', gap: 6 }}>
                  <button
                    type="button"
                    className="mt-btn"
                    style={{ flex: 1, fontSize: 'var(--mt-fs-xs)', padding: '5px 8px' }}
                    disabled={busy}
                    onClick={handleQuickJumpDay}
                    title={isZh ? '快进虚拟时间 1 天，加速模拟耗电扣费与欠费跳闸' : 'Jump virtual clock +1 day'}
                  >
                    <FastForward size={12} style={{ color: 'var(--mt-accent)' }} />
                    <span>{isZh ? '快进 +1天 (测耗电)' : 'Jump +1 Day'}</span>
                  </button>
                  <button
                    type="button"
                    className="mt-btn"
                    style={{ fontSize: 'var(--mt-fs-xs)', padding: '5px 10px' }}
                    onClick={() => {
                      selectMeter(activeMeter.config.logicalAddr);
                      setActiveView('meters');
                    }}
                  >
                    {isZh ? '去表盘查看' : 'Open Meter'}
                  </button>
                </div>
              </>
            ) : (
              <div style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-text-subtle)' }}>{isZh ? '请在左侧选择一块虚拟电表' : 'Select a meter on the left'}</div>
            )}
          </div>

          {/* Bottom: Aligned Full-Height Scrollable Audit Stream */}
          <div style={{ flex: 1, minHeight: 0, display: 'flex', flexDirection: 'column', overflow: 'hidden' }}>
            <div style={{ padding: '9px 14px', borderBottom: '1px solid var(--mt-border)', background: 'var(--mt-surface-2)', display: 'flex', alignItems: 'center', justifyContent: 'space-between', flexShrink: 0 }}>
              <span style={{ fontWeight: 600, fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-text-muted)' }}>
                {isZh ? `实时调用流水 (${mergedAudits.length})` : `Live Audit Stream (${mergedAudits.length})`}
              </span>
              <button
                type="button"
                className="mt-btn"
                disabled={mergedAudits.length === 0}
                style={{ padding: '2px 8px', fontSize: 'var(--mt-fs-2xs)' }}
                onClick={async () => {
                  await api.hsmClearAuditLogs();
                  setAuditList([]);
                  notify(isZh ? '已清空流水' : 'Audit logs cleared');
                }}
              >
                <Trash2 size={11} /> {isZh ? '清空' : 'Clear'}
              </button>
            </div>

            <div className="mt-scroll" style={{ flex: 1, minHeight: 0, overflowY: 'auto', padding: '8px 12px', display: 'flex', flexDirection: 'column', gap: 6 }}>
              {mergedAudits.length === 0 ? (
                <div style={{ padding: '32px 12px', textAlign: 'center', fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-text-subtle)', lineHeight: 1.6 }}>
                  {isZh ? '暂无调用流水。在左侧算码或由外部售电主站发起请求后，将实时记录于此。' : 'No audit entries yet.'}
                </div>
              ) : (
                mergedAudits.map((row) => {
                  const ok = row.resultCode === '0' || row.resultCode === 'OK' || row.resultCode === '00';
                  const firstToken = (row.tokensOut || '').split(/[,\s/]+/).map((s) => s.replace(/\D/g, '')).find((s) => s.length === 20) || '';
                  const hasToken = firstToken.length === 20;
                  return (
                    <div
                      key={row.id}
                      style={{
                        padding: '8px 10px',
                        borderRadius: 6,
                        background: 'var(--mt-surface-2)',
                        border: '1px solid var(--mt-border)',
                        borderLeft: `3px solid ${ok ? 'var(--mt-ok)' : 'var(--mt-err)'}`,
                        display: 'grid',
                        gap: 5,
                      }}
                    >
                      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 6, fontSize: 'var(--mt-fs-2xs)' }}>
                        <div style={{ display: 'flex', alignItems: 'center', gap: 6, flexWrap: 'wrap' }}>
                          <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>{row.source}</span>
                          <strong style={{ fontSize: 'var(--mt-fs-xs)' }}>{summarizeOperationZh(row.cmdType)}</strong>
                          {row.drn && <span className="mt-mono" style={{ color: 'var(--mt-text-subtle)' }}>{row.drn}</span>}
                        </div>
                        <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>
                          {row.timeStr || ''}
                        </span>
                      </div>
                      {hasToken ? (
                        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 6, flexWrap: 'wrap' }}>
                          <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-xs)', fontWeight: 600, color: 'var(--mt-accent)' }}>
                            {formatTokenGroups(firstToken)}
                          </span>
                          <div style={{ display: 'flex', gap: 4 }}>
                            <button type="button" className="mt-icon-btn" title={isZh ? '复制' : 'Copy'} onClick={() => copyText(firstToken, 'Token')}>
                              <Copy size={11} />
                            </button>
                            <button
                              type="button"
                              className="mt-btn"
                              style={{ padding: '2px 7px', fontSize: 'var(--mt-fs-2xs)' }}
                              disabled={busy}
                              onClick={() => handleApplyPastedToken(firstToken)}
                            >
                              <Send size={10} /> {isZh ? '充入当前表' : 'Apply'}
                            </button>
                          </div>
                        </div>
                      ) : (
                        <div style={{ fontSize: 'var(--mt-fs-2xs)', color: ok ? 'var(--mt-text-muted)' : 'var(--mt-err)' }}>
                          {row.reqSummary} ({row.resultCode})
                        </div>
                      )}
                    </div>
                  );
                })
              )}
            </div>
          </div>
        </div>
      </div>
    </div>
  );
}

export const VirtualHsmModal = VirtualHsmWorkbench;
