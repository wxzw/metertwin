import { useEffect, useMemo, useState } from 'react';
import {
  ChevronLeft,
  ChevronRight,
  ExternalLink,
  Network,
  Pin,
  Plus,
  Power,
  PowerOff,
  Radio,
  Search,
  Trash2,
  Zap,
} from 'lucide-react';
import { api } from '../../api/client';
import { getMessages } from '../../i18n';
import { useAppStore } from '../../store/useAppStore';

export function DcuDetailPanel() {
  const {
    lang,
    dcus,
    channels,
    networkSim,
    selectedDcuId,
    selectMeter,
    setActiveView,
    setNetworkSim,
    openConfirm,
    refreshAll,
    notify,
  } = useAppStore();
  const t = getMessages(lang);
  const isZh = lang === 'zh-CN';

  const dcu = useMemo(() => dcus.find((d) => d.config.id === selectedDcuId) || null, [dcus, selectedDcuId]);
  const boundChannel = useMemo(
    () => channels.find((c) => c.config.id === dcu?.config.channelId) || null,
    [channels, dcu]
  );

  const [childAddr, setChildAddr] = useState('');
  const [childModel, setChildModel] = useState('');
  const [childQuery, setChildQuery] = useState('');
  const [childStatusFilter, setChildStatusFilter] = useState<'ALL' | 'ONLINE' | 'OFFLINE'>('ALL');
  const [childPage, setChildPage] = useState(1);
  const [childPageSize, setChildPageSize] = useState(15);
  const [checkedChildAddrs, setCheckedChildAddrs] = useState<string[]>([]);
  const [busyKey, setBusyKey] = useState<string | null>(null);

  useEffect(() => {
    setChildQuery('');
    setChildStatusFilter('ALL');
    setChildPage(1);
    setCheckedChildAddrs([]);
  }, [selectedDcuId]);

  useEffect(() => {
    setChildPage(1);
  }, [childQuery, childStatusFilter, childPageSize]);

  const filteredChildren = useMemo(() => {
    if (!dcu) return [];
    const q = childQuery.trim().toLowerCase();
    return (dcu.config.children || []).filter((ch) => {
      const chOnline = ch.online !== false;
      if (childStatusFilter === 'ONLINE' && !chOnline) return false;
      if (childStatusFilter === 'OFFLINE' && chOnline) return false;
      if (q) {
        const hay = `${ch.meterAddr} ${ch.modelName || ''} ${ch.routeKey || ''}`.toLowerCase();
        if (!hay.includes(q)) return false;
      }
      return true;
    });
  }, [dcu, childQuery, childStatusFilter]);

  const childTotalPages = Math.max(1, Math.ceil(filteredChildren.length / childPageSize));
  const safeChildPage = Math.min(childPage, childTotalPages);
  const pagedChildren = useMemo(() => {
    const start = (safeChildPage - 1) * childPageSize;
    return filteredChildren.slice(start, start + childPageSize);
  }, [filteredChildren, safeChildPage, childPageSize]);

  if (!dcu) {
    return (
      <div style={{ flex: 1, display: 'grid', placeItems: 'center', color: 'var(--mt-text-subtle)', background: 'var(--mt-surface)', padding: 32 }}>
        <div style={{ textAlign: 'center', maxWidth: 340 }}>
          <Network size={32} style={{ opacity: 0.35, margin: '0 auto 10px' }} />
          <div style={{ fontSize: 'var(--mt-fs-base)' }}>
            {isZh ? '请在左侧选择一台虚拟集中器以查看拓扑与下挂载波从表清单。' : 'Select a virtual DCU on the left to inspect its topology and PLC sub-meters.'}
          </div>
        </div>
      </div>
    );
  }

  const isOnline = dcu.runtime?.status === 'ONLINE';
  const totalChildren = dcu.config.children?.length ?? dcu.childCount;
  const onlineChildren = dcu.onlineChildCount ?? (dcu.config.children || []).filter((c) => c.online !== false).length;
  const offlineChildren = totalChildren - onlineChildren;
  const onlineRate = totalChildren > 0 ? ((onlineChildren / totalChildren) * 100).toFixed(1) : '0.0';
  const allChildPageChecked = pagedChildren.length > 0 && pagedChildren.every((ch) => checkedChildAddrs.includes(ch.meterAddr));

  const toggleChildPageAll = () => {
    const addrs = pagedChildren.map((c) => c.meterAddr);
    if (allChildPageChecked) {
      setCheckedChildAddrs(checkedChildAddrs.filter((a) => !addrs.includes(a)));
    } else {
      setCheckedChildAddrs(Array.from(new Set([...checkedChildAddrs, ...addrs])));
    }
  };

  const toggleChildCheck = (addr: string) => {
    setCheckedChildAddrs((prev) => (prev.includes(addr) ? prev.filter((a) => a !== addr) : [...prev, addr]));
  };

  const handleSetChildrenOnline = async (addrs: string[] | null, online: boolean) => {
    setBusyKey(`child:${online ? 'on' : 'off'}`);
    try {
      await api.setDcuChildrenStatus(dcu.config.id, addrs, online);
      await refreshAll();
      notify(
        isZh
          ? `已将 ${addrs ? `${addrs.length} 台` : '全部'} PLC 从表设为${online ? '载波在线' : '载波离线'}`
          : `Set ${addrs ? addrs.length : 'all'} PLC sub-meters ${online ? 'online' : 'offline'}`
      );
    } catch (e: any) {
      notify(e.message);
    } finally {
      setBusyKey(null);
    }
  };

  const handleFeederStorm = async (powerDown: boolean) => {
    setBusyKey(`storm:${powerDown ? 'down' : 'up'}`);
    try {
      const res = await api.triggerDcuStorm(dcu.config.id, { powerDown, ratioPercent: 100, pushNow: true });
      await refreshAll();
      notify(
        isZh
          ? `${powerDown ? '台区停电风暴' : '台区复电恢复'}：影响 ${res.affectedCount} 台从表，推送告警 ${res.pushedCount} 条`
          : `${powerDown ? 'Feeder Outage Storm' : 'Feeder Restored'}: ${res.affectedCount} sub-meters, ${res.pushedCount} pushes`
      );
    } catch (e: any) {
      notify(e.message);
    } finally {
      setBusyKey(null);
    }
  };

  const handleAttachChild = async (e: React.FormEvent) => {
    e.preventDefault();
    const addr = childAddr.trim();
    if (!addr) {
      notify(isZh ? '请输入从表表号' : 'Please enter sub-meter address');
      return;
    }
    try {
      await api.addDcuChild(dcu.config.id, {
        meterAddr: addr,
        routeKey: addr,
        modelName: childModel.trim() || 'PLC Sub-Meter',
      });
      setChildAddr('');
      setChildModel('');
      await refreshAll();
      notify(isZh ? `已挂载载波从表 ${addr}` : `Attached PLC sub-meter ${addr}`);
    } catch (err: any) {
      notify(err.message);
    }
  };

  return (
    <div style={{ display: 'flex', flexDirection: 'column', flex: 1, minHeight: 0, overflow: 'hidden', background: 'var(--mt-surface)' }}>
      {/* DCU Dedicated Header + Overview Strip */}
      <div style={{ padding: '12px 16px 12px', borderBottom: '1px solid var(--mt-border)', flexShrink: 0 }}>
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 10, flexWrap: 'wrap' }}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 8, minWidth: 0, flexWrap: 'wrap' }}>
            <span className={isOnline ? 'mt-dot-online' : 'mt-dot-offline'} />
            <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-lg)', fontWeight: 700, color: 'var(--mt-text)' }}>
              {dcu.config.logicalAddr}
            </span>
            <span style={{ fontSize: 'var(--mt-fs-base)', color: 'var(--mt-text-muted)', fontWeight: 500 }}>{dcu.config.name}</span>
            <span style={{ fontSize: 'var(--mt-fs-xs)', color: isOnline ? 'var(--mt-ok)' : 'var(--mt-text-subtle)' }}>
              · {isOnline ? t.statusOnline : t.statusOffline}
            </span>
          </div>

          <div style={{ display: 'flex', alignItems: 'center', gap: 6, flexWrap: 'wrap' }}>
            {isOnline && (
              <button type="button" className="mt-btn" style={{ height: 28 }} onClick={() => api.dcuHeartbeat(dcu.config.id).catch((e) => notify(e.message))}>
                <Radio size={12.5} /> {t.heartbeat}
              </button>
            )}
            <button
              type="button"
              className="mt-btn"
              disabled={!!busyKey}
              style={{ height: 28, color: 'var(--mt-warn)', borderColor: 'var(--mt-warn-border)' }}
              onClick={() => handleFeederStorm(true)}
            >
              <Zap size={12.5} /> {isZh ? '台区停电风暴' : 'Outage Storm'}
            </button>
            <button
              type="button"
              className="mt-btn"
              disabled={!!busyKey}
              style={{ height: 28 }}
              onClick={() => handleFeederStorm(false)}
            >
              <Power size={12.5} /> {isZh ? '台区复电' : 'Power Up'}
            </button>
            <button
              type="button"
              className={`mt-btn ${isOnline ? 'mt-btn-danger' : 'mt-btn-ok'}`}
              style={{ height: 28 }}
              onClick={() => (isOnline ? api.dcuOffline(dcu.config.id) : api.dcuOnline(dcu.config.id)).then(refreshAll).catch((e) => notify(e.message))}
            >
              {isOnline ? <PowerOff size={12.5} /> : <Power size={12.5} />}
              <span>{isOnline ? t.goOffline : t.goOnline}</span>
            </button>
          </div>
        </div>

        {/* Overview Strip */}
        <div
          style={{
            marginTop: 10,
            background: 'var(--mt-surface-2)',
            border: '1px solid var(--mt-border)',
            borderLeft: '3px solid var(--mt-accent)',
            borderRadius: 6,
            padding: '10px 14px',
            display: 'grid',
            gridTemplateColumns: 'repeat(4, minmax(0, 1fr))',
            gap: 14,
          }}
        >
          <div>
            <div style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>{isZh ? '载波从表在线' : 'PLC Sub-Meters'}</div>
            <div className="mt-mono" style={{ fontSize: 'var(--mt-fs-xl)', fontWeight: 700, color: 'var(--mt-text)', marginTop: 2 }}>
              {onlineChildren} <span style={{ fontSize: 'var(--mt-fs-xs)', fontWeight: 500, color: 'var(--mt-text-subtle)' }}>/ {totalChildren}</span>
            </div>
          </div>
          <div style={{ borderLeft: '1px solid var(--mt-border)', paddingLeft: 12 }}>
            <div style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>{isZh ? '台区抄读在线率' : 'Carrier Online Rate'}</div>
            <div className="mt-mono" style={{ fontSize: 'var(--mt-fs-xl)', fontWeight: 700, color: 'var(--mt-ok)', marginTop: 2 }}>
              {onlineRate}%
            </div>
          </div>
          <div style={{ borderLeft: '1px solid var(--mt-border)', paddingLeft: 12 }}>
            <div style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>{isZh ? '网关透传协议' : 'Gateway Mode'}</div>
            <div className="mt-mono" style={{ fontSize: 'var(--mt-fs-base)', fontWeight: 600, color: 'var(--mt-text)', marginTop: 5 }}>
              {dcu.config.gatewayMode}
            </div>
          </div>
          <div style={{ borderLeft: '1px solid var(--mt-border)', paddingLeft: 12 }}>
            <div style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>{isZh ? '上行通信通道' : 'Uplink Channel'}</div>
            <div className="mt-mono" style={{ fontSize: 'var(--mt-fs-sm)', fontWeight: 600, color: 'var(--mt-text)', marginTop: 5, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
              {boundChannel ? `${boundChannel.config.name} (:${boundChannel.boundPort || boundChannel.config.port})` : dcu.config.channelId}
            </div>
          </div>
        </div>
      </div>

      {/* Sub-Meter Management Toolbar + Quick Attach Form */}
      <div style={{ padding: '10px 16px', borderBottom: '1px solid var(--mt-border)', display: 'flex', flexDirection: 'column', gap: 10, flexShrink: 0 }}>
        {/* Inline Attach Sub-Meter Form with Clear Labels */}
        <form onSubmit={handleAttachChild} style={{ display: 'flex', alignItems: 'flex-end', gap: 8, flexWrap: 'wrap' }}>
          <label style={{ display: 'grid', gap: 3, minWidth: 180 }}>
            <span style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>{isZh ? '新增从表表号 (LDN)' : 'New Sub-Meter LDN'}</span>
            <input
              className="mt-input mt-mono"
              style={{ height: 28 }}
              value={childAddr}
              onChange={(e) => setChildAddr(e.target.value)}
              placeholder="200000010"
            />
          </label>
          <label style={{ display: 'grid', gap: 3, minWidth: 180 }}>
            <span style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>{isZh ? '表计型号 / 备注' : 'Model / Label'}</span>
            <input
              className="mt-input"
              style={{ height: 28 }}
              value={childModel}
              onChange={(e) => setChildModel(e.target.value)}
              placeholder="PLC Sub-Meter"
            />
          </label>
          <button type="submit" className="mt-btn mt-btn-primary" style={{ height: 28 }}>
            <Plus size={12.5} /> {t.attachChild}
          </button>

          <div style={{ marginLeft: 'auto', display: 'flex', alignItems: 'center', gap: 6 }}>
            <button
              type="button"
              className="mt-btn"
              disabled={!!busyKey || onlineChildren === totalChildren}
              style={{ height: 28 }}
              onClick={() => handleSetChildrenOnline(null, true)}
            >
              {isZh ? '全部载波上线' : 'All Online'}
            </button>
            <button
              type="button"
              className="mt-btn"
              disabled={!!busyKey || offlineChildren === totalChildren}
              style={{ height: 28 }}
              onClick={() => handleSetChildrenOnline(null, false)}
            >
              {isZh ? '全部载波下线' : 'All Offline'}
            </button>
          </div>
        </form>

        {/* Filter & Search Row */}
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10, flexWrap: 'wrap' }}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 8, flex: 1, minWidth: 260 }}>
            <div className="mt-segmented">
              <button type="button" className={`mt-seg-btn ${childStatusFilter === 'ALL' ? 'active' : ''}`} onClick={() => setChildStatusFilter('ALL')}>
                {t.statusAll} <span className="mt-mono">{totalChildren}</span>
              </button>
              <button type="button" className={`mt-seg-btn ${childStatusFilter === 'ONLINE' ? 'active' : ''}`} onClick={() => setChildStatusFilter('ONLINE')}>
                <span className="mt-dot-online" /> {t.statusOnline} <span className="mt-mono">{onlineChildren}</span>
              </button>
              <button type="button" className={`mt-seg-btn ${childStatusFilter === 'OFFLINE' ? 'active' : ''}`} onClick={() => setChildStatusFilter('OFFLINE')}>
                <span className="mt-dot-offline" /> {t.statusOffline} <span className="mt-mono">{offlineChildren}</span>
              </button>
            </div>

            <div style={{ position: 'relative', flex: 1, maxWidth: 320 }}>
              <Search size={12.5} style={{ position: 'absolute', left: 8, top: '50%', transform: 'translateY(-50%)', color: 'var(--mt-text-subtle)' }} />
              <input
                className="mt-input mt-input-sm"
                style={{ width: '100%', paddingLeft: 26 }}
                value={childQuery}
                onChange={(e) => setChildQuery(e.target.value)}
                placeholder={isZh ? '搜索从表表号 / 型号 / 路由键...' : 'Search sub-meter...'}
              />
            </div>
          </div>

          {checkedChildAddrs.length > 0 && (
            <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
              <span style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-accent)', fontWeight: 600 }}>
                {isZh ? `已选 ${checkedChildAddrs.length} 台` : `${checkedChildAddrs.length} selected`}
              </span>
              <button type="button" className="mt-btn" style={{ height: 26, fontSize: 'var(--mt-fs-xs)' }} onClick={() => handleSetChildrenOnline(checkedChildAddrs, true)}>
                {isZh ? '批量上线' : 'Online'}
              </button>
              <button type="button" className="mt-btn" style={{ height: 26, fontSize: 'var(--mt-fs-xs)' }} onClick={() => handleSetChildrenOnline(checkedChildAddrs, false)}>
                {isZh ? '批量下线' : 'Offline'}
              </button>
              <button
                type="button"
                className="mt-btn mt-btn-danger"
                style={{ height: 26, fontSize: 'var(--mt-fs-xs)' }}
                onClick={() =>
                  openConfirm({
                    title: isZh ? `确认批量移除 ${checkedChildAddrs.length} 台从表？` : `Remove ${checkedChildAddrs.length} Sub-Meters?`,
                    message: isZh
                      ? `将从集中器 ${dcu.config.logicalAddr} 中永久移除所选的 ${checkedChildAddrs.length} 台 PLC 从表。`
                      : `Selected sub-meters will be permanently removed from DCU ${dcu.config.logicalAddr}.`,
                    detail: checkedChildAddrs.slice(0, 6).join(', '),
                    confirmLabel: isZh ? '确认移除' : 'Remove',
                    danger: true,
                    onConfirm: async () => {
                      await api.batchRemoveDcuChildren(dcu.config.id, checkedChildAddrs);
                      setCheckedChildAddrs([]);
                      await refreshAll();
                    },
                  })
                }
              >
                <Trash2 size={11.5} /> {isZh ? '移除' : 'Remove'}
              </button>
            </div>
          )}
        </div>
      </div>

      {/* PLC Sub-Meter Inventory Table */}
      <div className="mt-scroll" style={{ flex: 1, overflow: 'auto' }}>
        {pagedChildren.length === 0 ? (
          <div style={{ padding: 44, textAlign: 'center', color: 'var(--mt-text-subtle)', fontSize: 'var(--mt-fs-sm)' }}>
            {totalChildren === 0
              ? (isZh ? '该集中器尚未挂载任何载波从表，请在上方输入表号挂载。' : 'No PLC sub-meters attached yet.')
              : (isZh ? '没有匹配的 PLC 从表。' : 'No matching sub-meters.')}
          </div>
        ) : (
          <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: 'var(--mt-fs-sm)' }}>
            <thead style={{ background: 'var(--mt-surface-2)', position: 'sticky', top: 0, zIndex: 5 }}>
              <tr style={{ textAlign: 'left', color: 'var(--mt-text-subtle)', fontSize: 'var(--mt-fs-xs)' }}>
                <th style={{ padding: '8px 12px', width: 34, borderBottom: '1px solid var(--mt-border)' }}>
                  <input type="checkbox" checked={allChildPageChecked} onChange={toggleChildPageAll} />
                </th>
                <th style={{ padding: '8px 10px', borderBottom: '1px solid var(--mt-border)' }}>{isZh ? '从表表号 (LDN)' : 'Sub-Meter LDN'}</th>
                <th style={{ padding: '8px 10px', borderBottom: '1px solid var(--mt-border)' }}>{isZh ? '型号 / 描述' : 'Model'}</th>
                <th style={{ padding: '8px 10px', borderBottom: '1px solid var(--mt-border)' }}>{isZh ? '路由键' : 'Route Key'}</th>
                <th style={{ padding: '8px 10px', borderBottom: '1px solid var(--mt-border)' }}>{isZh ? '载波状态' : 'Carrier Status'}</th>
                <th style={{ padding: '8px 12px', textAlign: 'right', borderBottom: '1px solid var(--mt-border)' }}>{isZh ? '操作' : 'Actions'}</th>
              </tr>
            </thead>
            <tbody>
              {pagedChildren.map((ch) => {
                const childChaos = networkSim?.activeDevices?.[ch.meterAddr];
                const childChaosDropped = childChaos?.phase === 'CHAOS_OFFLINE' || childChaos?.phase === 'FLAPPING';
                const childPinned = !!childChaos?.pinned || !!networkSim?.pinnedAddrs?.includes(ch.meterAddr);
                const chOnline = ch.online !== false && !childChaosDropped;
                return (
                  <tr key={ch.meterAddr} style={{ borderBottom: '1px solid var(--mt-border)' }}>
                    <td style={{ padding: '8px 12px' }}>
                      <input type="checkbox" checked={checkedChildAddrs.includes(ch.meterAddr)} onChange={() => toggleChildCheck(ch.meterAddr)} />
                    </td>
                    <td className="mt-mono" style={{ padding: '8px 10px', fontWeight: 600, color: 'var(--mt-text)' }}>
                      {ch.meterAddr}
                      {childPinned && <Pin size={10.5} style={{ display: 'inline', marginLeft: 5, color: 'var(--mt-accent)' }} />}
                    </td>
                    <td style={{ padding: '8px 10px', color: 'var(--mt-text-muted)' }}>{ch.modelName || 'PLC Sub-Meter'}</td>
                    <td className="mt-mono" style={{ padding: '8px 10px', color: 'var(--mt-text-subtle)' }}>{ch.routeKey || ch.meterAddr}</td>
                    <td style={{ padding: '8px 10px' }}>
                      <span style={{ display: 'inline-flex', alignItems: 'center', gap: 5, fontSize: 'var(--mt-fs-xs)', color: chOnline ? 'var(--mt-ok)' : 'var(--mt-text-subtle)' }}>
                        <span className={chOnline ? 'mt-dot-online' : 'mt-dot-offline'} />
                        {childChaosDropped && childChaos?.recoverInSec
                          ? (isZh ? `弱网 ${childChaos.recoverInSec}s` : `Chaos ${childChaos.recoverInSec}s`)
                          : chOnline ? t.statusOnline : t.statusOffline}
                      </span>
                    </td>
                    <td style={{ padding: '8px 12px', textAlign: 'right' }}>
                      <div style={{ display: 'inline-flex', alignItems: 'center', gap: 5 }}>
                        <button
                          type="button"
                          className="mt-btn mt-btn-xs"
                          onClick={() => {
                            selectMeter(ch.meterAddr);
                            setActiveView('meters');
                          }}
                        >
                          <ExternalLink size={11} />
                          <span>{isZh ? '查看表盘' : 'Inspect'}</span>
                        </button>
                        <button
                          type="button"
                          className="mt-btn mt-btn-xs"
                          disabled={!!busyKey}
                          onClick={() => handleSetChildrenOnline([ch.meterAddr], !chOnline)}
                        >
                          {chOnline ? t.offline : t.online}
                        </button>
                        <button
                          type="button"
                          className="mt-icon-btn"
                          style={childPinned ? { color: 'var(--mt-accent)' } : undefined}
                          title={childPinned ? (isZh ? '取消豁免' : 'Unpin') : (isZh ? '弱网豁免' : 'Pin')}
                          onClick={() =>
                            api.toggleNetworkSimPin(ch.meterAddr)
                              .then((snap) => {
                                setNetworkSim(snap);
                                notify(childPinned ? (isZh ? `已取消 ${ch.meterAddr} 豁免` : `Unpinned`) : (isZh ? `已豁免 ${ch.meterAddr}` : `Pinned`));
                              })
                              .catch((e) => notify(e.message))
                          }
                        >
                          <Pin size={12} />
                        </button>
                        <button
                          type="button"
                          className="mt-icon-btn danger"
                          title={t.del}
                          onClick={() =>
                            openConfirm({
                              title: isZh ? '确认移除 PLC 从表' : 'Remove PLC Sub-Meter',
                              message: isZh
                                ? `将从集中器 ${dcu.config.logicalAddr} 下永久移除从表 ${ch.meterAddr}。`
                                : `Sub-meter ${ch.meterAddr} will be removed from DCU ${dcu.config.logicalAddr}.`,
                              confirmLabel: isZh ? '确认移除' : 'Remove',
                              danger: true,
                              onConfirm: async () => {
                                await api.removeDcuChild(dcu.config.id, ch.meterAddr);
                                setCheckedChildAddrs((prev) => prev.filter((a) => a !== ch.meterAddr));
                                await refreshAll();
                              },
                            })
                          }
                        >
                          <Trash2 size={12} />
                        </button>
                      </div>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        )}
      </div>

      {/* Table Pagination */}
      <div
        style={{
          padding: '6px 14px',
          borderTop: '1px solid var(--mt-border)',
          background: 'var(--mt-surface-2)',
          display: 'flex',
          justifyContent: 'space-between',
          alignItems: 'center',
          fontSize: 'var(--mt-fs-xs)',
          color: 'var(--mt-text-muted)',
          flexShrink: 0,
        }}
      >
        <span className="mt-mono">
          {isZh ? `共 ${filteredChildren.length} 台从表 · 第 ${safeChildPage}/${childTotalPages} 页` : `${filteredChildren.length} sub-meters · ${safeChildPage}/${childTotalPages}`}
        </span>
        <div style={{ display: 'flex', alignItems: 'center', gap: 4 }}>
          <select
            className="mt-input mt-input-xs mt-mono"
            value={childPageSize}
            onChange={(e) => setChildPageSize(Number(e.target.value))}
          >
            {[10, 15, 30, 50].map((sz) => (
              <option key={sz} value={sz}>{isZh ? `${sz}条/页` : `${sz}/pg`}</option>
            ))}
          </select>
          <button type="button" className="mt-icon-btn" disabled={safeChildPage <= 1} onClick={() => setChildPage((p) => Math.max(1, p - 1))}>
            <ChevronLeft size={13} />
          </button>
          <button type="button" className="mt-icon-btn" disabled={safeChildPage >= childTotalPages} onClick={() => setChildPage((p) => Math.min(childTotalPages, p + 1))}>
            <ChevronRight size={13} />
          </button>
        </div>
      </div>
    </div>
  );
}
