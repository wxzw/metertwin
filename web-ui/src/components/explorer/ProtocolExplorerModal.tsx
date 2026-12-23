import { useEffect, useState } from 'react';
import { BookOpen, Check, Copy, Search, Sparkles, Wrench, X } from 'lucide-react';
import { api } from '../../api/client';
import { getMessages } from '../../i18n';
import { useAppStore } from '../../store/useAppStore';
import type { CatalogItem, CosemClassSpec, ExplorerSearchResponse, ProtocolFamily } from '../../types';

export function ProtocolExplorerModal() {
  const { lang, explorerOpen, explorerInitialQuery, selectedAddr, closeExplorer, notify, refreshAll } = useAppStore();
  const t = getMessages(lang);

  const [protocol, setProtocol] = useState<ProtocolFamily | 'ALL'>('ALL');
  const [category, setCategory] = useState('all');
  const [query, setQuery] = useState('');
  const [res, setRes] = useState<ExplorerSearchResponse | null>(null);
  const [selected, setSelected] = useState<CatalogItem | null>(null);
  const [classSpec, setClassSpec] = useState<CosemClassSpec | null>(null);

  const [overrideVal, setOverrideVal] = useState('');
  const [overrideFault, setOverrideFault] = useState<any>('NONE');
  const [copiedKey, setCopiedKey] = useState('');

  useEffect(() => {
    if (explorerOpen) {
      setQuery(explorerInitialQuery || '');
    }
  }, [explorerOpen, explorerInitialQuery]);

  useEffect(() => {
    if (!explorerOpen) return;
    const timer = window.setTimeout(async () => {
      try {
        const data = await api.explorerSearch(protocol, query, category, selectedAddr || undefined);
        setRes(data);
        if (data.items.length > 0) {
          setSelected((prev) =>
            prev && data.items.some((i) => i.code === prev.code && i.protocol === prev.protocol)
              ? prev
              : data.items[0]
          );
        } else {
          setSelected(null);
        }
      } catch (e: any) {
        notify(e.message);
      }
    }, 120);
    return () => window.clearTimeout(timer);
  }, [explorerOpen, protocol, category, query, selectedAddr]);

  useEffect(() => {
    if (!selected?.classId || selected.protocol !== 'DLMS_COSEM') {
      setClassSpec(null);
      return;
    }
    api.cosemClass(selected.classId).then(setClassSpec).catch(() => setClassSpec(null));
    setOverrideVal(selected.defaultValue || '');
    setOverrideFault('NONE');
  }, [selected]);

  if (!explorerOpen) return null;

  const copyFrame = async (kind: 'wrapper' | 'pdu') => {
    const code = selected?.code || res?.codeBreakdown?.normalizedCode;
    const pf = selected?.protocol || res?.codeBreakdown?.protocol || 'DLMS_COSEM';
    if (!code) return;
    try {
      const built = await api.buildRequest({
        protocol: pf,
        code,
        classId: selected?.classId,
        attrIndex: selected?.defaultAttr,
        meterAddr: selectedAddr || undefined,
      });
      const text = kind === 'wrapper' ? built.wrapperHex : built.pduHex;
      await navigator.clipboard.writeText(text);
      setCopiedKey(kind);
      notify(`${t.copied}: ${text.slice(0, 32)}...`);
      window.setTimeout(() => setCopiedKey(''), 1800);
    } catch (e: any) {
      notify(e.message);
    }
  };

  const applyTakeover = async () => {
    const obis = selected?.code || res?.codeBreakdown?.normalizedCode;
    if (!obis || !selectedAddr) return;
    await api.upsertOverride(selectedAddr, {
      obis,
      value: overrideVal,
      lockValue: overrideFault === 'NONE' || !!overrideVal,
      faultMode: overrideFault,
    });
    notify(`Applied takeover on ${selectedAddr} → ${obis}`);
    const refreshed = await api.explorerSearch(protocol, query, category, selectedAddr);
    setRes(refreshed);
    refreshAll();
  };

  const liveInfo = selected ? res?.liveValues?.[selected.code] : undefined;

  return (
    <div
      style={{
        position: 'fixed',
        inset: 0,
        background: 'var(--mt-overlay)',
        zIndex: 70,
        display: 'flex',
        alignItems: 'flex-start',
        justifyContent: 'center',
        padding: '44px 16px 24px',
      }}
      onClick={closeExplorer}
    >
      <div
        className="mt-card"
        style={{
          width: '100%',
          maxWidth: 1020,
          maxHeight: '84vh',
          display: 'flex',
          flexDirection: 'column',
          overflow: 'hidden',
          boxShadow: 'var(--mt-shadow-md)',
        }}
        onClick={(e) => e.stopPropagation()}
      >
        {/* Header & Search */}
        <div style={{ padding: '12px 16px', borderBottom: '1px solid var(--mt-border)', display: 'grid', gap: 10 }}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
            <BookOpen size={17} style={{ color: 'var(--mt-accent)' }} />
            <div style={{ position: 'relative', flex: 1 }}>
              <Search size={15} style={{ position: 'absolute', left: 11, top: '50%', transform: 'translateY(-50%)', color: 'var(--mt-text-subtle)' }} />
              <input
                autoFocus
                className="mt-input mt-mono"
                style={{ width: '100%', padding: '8px 12px 8px 34px', fontSize: 13.5 }}
                value={query}
                onChange={(e) => setQuery(e.target.value)}
                placeholder="1.0.1.8.0.255 | 01 00 01 08 00 FF | 1-0:1.8.0*255 | class 70 | ST-023 | F059 | voltage"
              />
            </div>
            <button className="mt-btn" style={{ padding: 6 }} onClick={closeExplorer}><X size={16} /></button>
          </div>

          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
            <div style={{ display: 'flex', gap: 5 }}>
              {(['ALL', 'DLMS_COSEM', 'EDMI_CMD', 'ANSI_C12'] as const).map((pf) => (
                <button
                  key={pf}
                  className="mt-btn"
                  style={{
                    padding: '3px 9px',
                    fontSize: 11.5,
                    borderColor: protocol === pf ? 'var(--mt-accent)' : 'var(--mt-border)',
                    background: protocol === pf ? 'var(--mt-accent-soft)' : 'transparent',
                    color: protocol === pf ? 'var(--mt-accent)' : 'var(--mt-text-muted)',
                  }}
                  onClick={() => setProtocol(pf)}
                >
                  {pf === 'ALL' ? t.explorerAll : pf}
                </button>
              ))}
            </div>

            <div style={{ display: 'flex', gap: 4, flexWrap: 'wrap' }}>
              {[
                { id: 'all', zh: '全部', en: 'all' },
                { id: 'energy', zh: '电能量', en: 'energy' },
                { id: 'instantaneous', zh: '瞬时量', en: 'instantaneous' },
                { id: 'demand', zh: '最大需量', en: 'demand' },
                { id: 'profile', zh: '负荷曲线', en: 'profile' },
                { id: 'event', zh: '告警事件', en: 'event' },
                { id: 'control', zh: '拉合闸控制', en: 'control' },
                { id: 'prepay', zh: '预付费', en: 'prepay' },
                { id: 'firmware', zh: '固件升级', en: 'firmware' },
                { id: 'security', zh: '安全密钥', en: 'security' },
              ].map((cat) => (
                <button
                  key={cat.id}
                  className={`mt-pill ${category === cat.id ? 'mt-pill-accent' : 'mt-pill-neutral'}`}
                  style={{ border: 'none', cursor: 'pointer' }}
                  onClick={() => setCategory(cat.id)}
                >
                  {lang === 'zh-CN' ? cat.zh : cat.en}
                </button>
              ))}
            </div>
          </div>

          {res?.hexRecognizedAs && (
            <div style={{ display: 'flex', alignItems: 'center', gap: 6, background: 'var(--mt-ok-soft)', color: 'var(--mt-ok)', padding: '5px 10px', borderRadius: 7, fontSize: 12 }}>
              <Sparkles size={13} />
              <span>{t.hexRecognized}: <strong className="mt-mono">{res.hexRecognizedAs}</strong></span>
            </div>
          )}

          {res?.codeBreakdown && (
            <div className="mt-subcard" style={{ padding: '9px 12px' }}>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 6, flexWrap: 'wrap', gap: 6 }}>
                <div>
                  <strong className="mt-mono">{res.codeBreakdown.normalizedCode}</strong>
                  <span className="mt-mono" style={{ marginLeft: 8, fontSize: 11.5, color: 'var(--mt-text-subtle)' }}>{res.codeBreakdown.hexCode}</span>
                  <span style={{ marginLeft: 8, fontSize: 12, color: 'var(--mt-text-muted)' }}>
                    {lang === 'zh-CN' ? res.codeBreakdown.summaryZh : res.codeBreakdown.summaryEn}
                  </span>
                </div>
                <span className={`mt-pill ${res.codeBreakdown.vendorSpecific ? 'mt-pill-warn' : 'mt-pill-ok'}`}>
                  {res.codeBreakdown.vendorSpecific ? t.vendorRange : t.stdRange}
                </span>
              </div>
              <div style={{ display: 'grid', gridTemplateColumns: `repeat(${res.codeBreakdown.segments.length}, minmax(0, 1fr))`, gap: 6 }}>
                {res.codeBreakdown.segments.map((seg) => (
                  <div key={seg.key} style={{ background: 'var(--mt-surface)', border: '1px solid var(--mt-border)', borderRadius: 6, padding: '5px 7px' }}>
                    <div style={{ fontSize: 10, color: 'var(--mt-text-subtle)' }}>{lang === 'zh-CN' ? seg.labelZh : seg.labelEn}</div>
                    <div className="mt-mono" style={{ fontSize: 13.5, fontWeight: 700, color: 'var(--mt-accent)' }}>{seg.rawValue}</div>
                    <div style={{ fontSize: 10.5, color: 'var(--mt-text-muted)', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                      {lang === 'zh-CN' ? seg.meaningZh : seg.meaningEn}
                    </div>
                  </div>
                ))}
              </div>
            </div>
          )}
        </div>

        {/* Split Results + Inspector */}
        <div style={{ display: 'grid', gridTemplateColumns: '1.1fr 1fr', flex: 1, minHeight: 0, overflow: 'hidden' }}>
          <div className="mt-scroll" style={{ overflow: 'auto', borderRight: '1px solid var(--mt-border)' }}>
            {!res?.items.length ? (
              <div style={{ padding: 24, textAlign: 'center', color: 'var(--mt-text-subtle)' }}>{t.noCatalogMatch}</div>
            ) : (
              res.items.map((it) => {
                const isSel = selected?.code === it.code && selected?.protocol === it.protocol;
                return (
                  <div
                    key={it.protocol + ':' + it.code}
                    onClick={() => setSelected(it)}
                    style={{
                      padding: '9px 14px',
                      borderBottom: '1px solid var(--mt-border)',
                      background: isSel ? 'var(--mt-accent-soft)' : 'transparent',
                      cursor: 'pointer',
                    }}
                  >
                    <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
                      <span className="mt-mono" style={{ fontWeight: 700, color: isSel ? 'var(--mt-accent)' : 'var(--mt-text)' }}>{it.code}</span>
                      <div style={{ display: 'flex', gap: 4 }}>
                        <span className="mt-pill mt-pill-neutral">{it.protocol}</span>
                        {it.classId && <span className="mt-pill mt-pill-accent">IC-{it.classId}</span>}
                        {it.source === 'CUSTOM' && <span className="mt-pill mt-pill-warn">CUSTOM</span>}
                      </div>
                    </div>
                    <div style={{ fontSize: 12.5, marginTop: 2 }}>{lang === 'zh-CN' ? it.nameZh : it.nameEn}</div>
                    <div className="mt-mono" style={{ fontSize: 11, color: 'var(--mt-text-subtle)', marginTop: 1 }}>
                      {it.hexCode} · {it.dataType} {it.unitSymbol ? `(${it.unitSymbol})` : ''}
                    </div>
                  </div>
                );
              })
            )}
          </div>

          <div className="mt-scroll" style={{ overflow: 'auto', padding: 14, display: 'flex', flexDirection: 'column', gap: 11 }}>
            {selected && (
              <>
                <div>
                  <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start' }}>
                    <div>
                      <div className="mt-mono" style={{ fontSize: 16, fontWeight: 800, color: 'var(--mt-accent)' }}>{selected.code}</div>
                      <div style={{ fontSize: 13.5, fontWeight: 600, marginTop: 2 }}>{lang === 'zh-CN' ? selected.nameZh : selected.nameEn}</div>
                    </div>
                    <span className="mt-pill mt-pill-neutral">{selected.source}</span>
                  </div>
                  <div className="mt-mono" style={{ display: 'flex', flexWrap: 'wrap', gap: '4px 10px', fontSize: 11.5, color: 'var(--mt-text-subtle)', marginTop: 5 }}>
                    <span style={{ whiteSpace: 'nowrap' }}>Hex: {selected.hexCode}</span>
                    <span style={{ whiteSpace: 'nowrap' }}>Std: {selected.standardCode || '-'}</span>
                    <span style={{ whiteSpace: 'nowrap' }}>Scaler: {selected.scaler ?? '-'}</span>
                    <span style={{ whiteSpace: 'nowrap' }}>Unit: {selected.unitCode ?? '-'} {selected.unitSymbol || ''}</span>
                  </div>
                </div>

                {selectedAddr && (
                  <div className="mt-subcard" style={{ padding: 10 }}>
                    <div style={{ fontSize: 11.5, color: 'var(--mt-text-subtle)' }}>{t.currentMeterVal} ({selectedAddr})</div>
                    <div className="mt-mono" style={{ fontSize: 16, fontWeight: 700, marginTop: 2 }}>
                      {liveInfo?.displayValue ?? selected.defaultValue ?? '-'}
                      {liveInfo?.overridden && <span className="mt-pill mt-pill-warn" style={{ marginLeft: 8 }}>{lang === 'zh-CN' ? '已覆写' : 'OVERRIDDEN'}</span>}
                    </div>
                  </div>
                )}

                <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
                  <button className="mt-btn mt-btn-primary" onClick={() => copyFrame('wrapper')}>
                    {copiedKey === 'wrapper' ? <Check size={13} /> : <Copy size={13} />}
                    {t.copyWrapperHex}
                  </button>
                  <button className="mt-btn" onClick={() => copyFrame('pdu')}>
                    {copiedKey === 'pdu' ? <Check size={13} /> : <Copy size={13} />}
                    {t.copyPduHex}
                  </button>
                </div>

                {selectedAddr && selected.protocol === 'DLMS_COSEM' && (
                  <div className="mt-subcard" style={{ padding: 10, display: 'grid', gap: 7 }}>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 6, fontWeight: 600, fontSize: 12 }}>
                      <Wrench size={13} style={{ color: 'var(--mt-accent)' }} />
                      <span>{t.takeoverTitle}</span>
                    </div>
                    <div style={{ display: 'flex', gap: 6 }}>
                      <input className="mt-input mt-mono" style={{ width: 95 }} value={overrideVal} onChange={(e) => setOverrideVal(e.target.value)} placeholder="Value" />
                      <select className="mt-input" style={{ flex: 1 }} value={overrideFault} onChange={(e) => setOverrideFault(e.target.value)}>
                        <option value="NONE">{t.faultNone}</option>
                        <option value="ACCESS_DENIED">{t.faultAccess}</option>
                        <option value="OBJECT_UNDEFINED">{t.faultUndef}</option>
                        <option value="HARDWARE_FAULT">{t.faultHw}</option>
                        <option value="TIMEOUT">{t.faultTimeout}</option>
                      </select>
                      <button className="mt-btn mt-btn-ok" onClick={applyTakeover}>{t.apply}</button>
                    </div>
                  </div>
                )}

                {classSpec && (
                  <div className="mt-subcard" style={{ padding: 10 }}>
                    <div style={{ fontWeight: 700, fontSize: 12, marginBottom: 4 }}>
                      {t.cosemStruct}: Class {classSpec.classId} · {classSpec.name} ({classSpec.guruxClass})
                    </div>
                    <div style={{ fontSize: 11.5, color: 'var(--mt-text-muted)', marginBottom: 8 }}>
                      {lang === 'zh-CN' ? classSpec.descZh : classSpec.descEn}
                    </div>
                    <div style={{ fontSize: 11, fontWeight: 600, color: 'var(--mt-text-subtle)', marginBottom: 4 }}>{t.attrs}</div>
                    <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: 11 }}>
                      <tbody>
                        {classSpec.attributes.map((a) => (
                          <tr key={a.index} style={{ borderTop: '1px solid var(--mt-border)' }}>
                            <td className="mt-mono" style={{ padding: '4px 4px', width: 28 }}>#{a.index}</td>
                            <td className="mt-mono" style={{ padding: '4px 4px', fontWeight: 600 }}>{a.name}</td>
                            <td className="mt-mono" style={{ padding: '4px 4px', color: 'var(--mt-text-subtle)' }}>{a.type}</td>
                            <td style={{ padding: '4px 4px', textAlign: 'right' }}><span className="mt-pill mt-pill-neutral">{a.access}</span></td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                    {classSpec.methods.length > 0 && (
                      <>
                        <div style={{ fontSize: 11, fontWeight: 600, color: 'var(--mt-text-subtle)', margin: '8px 0 4px' }}>{t.methods}</div>
                        {classSpec.methods.map((m) => (
                          <div key={m.index} style={{ fontSize: 11.5, padding: '3px 0', borderTop: '1px solid var(--mt-border)' }}>
                            <span className="mt-mono" style={{ color: 'var(--mt-accent)', fontWeight: 600 }}>M{m.index} {m.name}</span>
                            <span style={{ marginLeft: 8, color: 'var(--mt-text-muted)' }}>{lang === 'zh-CN' ? m.descZh : m.descEn}</span>
                          </div>
                        ))}
                      </>
                    )}
                  </div>
                )}
              </>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}
