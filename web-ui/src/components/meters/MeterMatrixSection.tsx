import { useEffect, useMemo, useState } from 'react';
import {
  ArrowUpDown,
  ChevronLeft,
  ChevronRight,
  ChevronsLeft,
  ChevronsRight,
  Filter,
  Layers,
  Pencil,
  Pin,
  Plus,
  Power,
  PowerOff,
  Radio,
  Search,
  Trash2,
} from 'lucide-react';
import { api } from '../../api/client';
import { fmt, getMessages } from '../../i18n';
import { useAppStore } from '../../store/useAppStore';

const PAGE_SIZE_KEY = 'metertwin.meterPageSize';
type SortKey = 'online' | 'addr' | 'energy' | 'power';

export function MeterMatrixSection() {
  const {
    lang,
    channels,
    meters,
    presets,
    networkSim,
    selectedAddr,
    checkedMeterIds,
    selectMeter,
    toggleCheckMeter,
    setCheckedMeterIds,
    setNetworkSim,
    openMeterModal,
    openConfirm,
    refreshAll,
    notify,
  } = useAppStore();
  const t = getMessages(lang);
  const isZh = lang === 'zh-CN';

  const [query, setQuery] = useState('');
  const [filterStatus, setFilterStatus] = useState<'ALL' | 'ONLINE' | 'OFFLINE'>('ALL');
  const [showAdvFilters, setShowAdvFilters] = useState(false);
  const [filterCh, setFilterCh] = useState('ALL');
  const [filterPersona, setFilterPersona] = useState('ALL');
  const [filterCond, setFilterCond] = useState('ALL');
  const [sortBy, setSortBy] = useState<SortKey>('online');
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState<number>(() => {
    const saved = Number(localStorage.getItem(PAGE_SIZE_KEY));
    return [10, 20, 50, 100].includes(saved) ? saved : 20;
  });
  const [busyId, setBusyId] = useState<string | null>(null);

  const [batchPersona, setBatchPersona] = useState('RESIDENTIAL');
  const [batchCond, setBatchCond] = useState('NORMAL');

  const onlineTotal = useMemo(() => meters.filter((m) => m.runtime.status === 'ONLINE').length, [meters]);
  const offlineTotal = meters.length - onlineTotal;

  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase();
    const list = meters.filter((m) => {
      const isOnline = m.runtime.status === 'ONLINE';
      if (filterStatus === 'ONLINE' && !isOnline) return false;
      if (filterStatus === 'OFFLINE' && isOnline) return false;
      if (filterCh !== 'ALL' && m.config.channelId !== filterCh) return false;
      if (filterPersona !== 'ALL' && m.sim?.persona !== filterPersona) return false;
      if (filterCond !== 'ALL' && m.sim?.condition !== filterCond) return false;
      if (q) {
        const hay = `${m.config.logicalAddr} ${m.config.name} ${m.config.templateId}`.toLowerCase();
        if (!hay.includes(q)) return false;
      }
      return true;
    });
    return [...list].sort((a, b) => {
      if (sortBy === 'online') {
        const ao = a.runtime.status === 'ONLINE' ? 1 : 0;
        const bo = b.runtime.status === 'ONLINE' ? 1 : 0;
        if (ao !== bo) return bo - ao;
        return a.config.logicalAddr.localeCompare(b.config.logicalAddr, undefined, { numeric: true });
      }
      if (sortBy === 'energy') {
        return (b.sim?.impActiveTotal ?? 0) - (a.sim?.impActiveTotal ?? 0);
      }
      if (sortBy === 'power') {
        return (b.sim?.activePowerTotal ?? 0) - (a.sim?.activePowerTotal ?? 0);
      }
      return a.config.logicalAddr.localeCompare(b.config.logicalAddr, undefined, { numeric: true });
    });
  }, [meters, query, filterStatus, filterCh, filterPersona, filterCond, sortBy]);

  const totalPages = Math.max(1, Math.ceil(filtered.length / pageSize));
  const safePage = Math.min(page, totalPages);

  useEffect(() => {
    setPage(1);
  }, [query, filterStatus, filterCh, filterPersona, filterCond, sortBy, pageSize]);

  useEffect(() => {
    if (page > totalPages) setPage(totalPages);
  }, [page, totalPages]);

  const paged = useMemo(() => {
    const start = (safePage - 1) * pageSize;
    return filtered.slice(start, start + pageSize);
  }, [filtered, safePage, pageSize]);

  const allPageChecked = paged.length > 0 && paged.every((m) => checkedMeterIds.includes(m.config.id));
  const hasAdvFilter = filterCh !== 'ALL' || filterPersona !== 'ALL' || filterCond !== 'ALL';

  const togglePageAll = () => {
    const pageIds = paged.map((m) => m.config.id);
    if (allPageChecked) {
      setCheckedMeterIds(checkedMeterIds.filter((id) => !pageIds.includes(id)));
    } else {
      setCheckedMeterIds(Array.from(new Set([...checkedMeterIds, ...pageIds])));
    }
  };

  const handleChangePageSize = (next: number) => {
    setPageSize(next);
    localStorage.setItem(PAGE_SIZE_KEY, String(next));
  };

  const handleToggleOnline = async (id: string, currentlyOnline: boolean) => {
    setBusyId(id);
    try {
      if (currentlyOnline) await api.meterOffline(id);
      else await api.meterOnline(id);
      await refreshAll();
    } catch (e: any) {
      notify(e.message);
    } finally {
      setBusyId(null);
    }
  };

  const handleBatchAdd = async () => {
    const chId = filterCh !== 'ALL' ? filterCh : (channels[0]?.config.id || 'ch-local-listener');
    const startNum = 100 + meters.length + 1;
    await api.batchMeters({
      prefix: '10000',
      startNum,
      count: 5,
      padWidth: 4,
      channelId: chId,
      templateId: 'STD_LLS',
      autoOnline: false,
    });
    notify(isZh ? '已批量生成 5 台虚拟电表' : 'Created 5 virtual meters');
    await refreshAll();
  };

  const handleBatchOnline = async () => {
    setBusyId('BATCH');
    for (const id of checkedMeterIds) await api.meterOnline(id).catch(() => {});
    await refreshAll();
    setBusyId(null);
  };

  const handleBatchOffline = async () => {
    setBusyId('BATCH');
    for (const id of checkedMeterIds) await api.meterOffline(id).catch(() => {});
    await refreshAll();
    setBusyId(null);
  };

  return (
    <div style={{ display: 'flex', flexDirection: 'column', overflow: 'hidden', flex: 1, minHeight: 0, background: 'var(--mt-surface)' }}>
      {/* Top Toolbar: Status Filter + Primary Actions */}
      <div
        style={{
          padding: '10px 12px',
          borderBottom: '1px solid var(--mt-border)',
          display: 'flex',
          flexDirection: 'column',
          gap: 8,
          flexShrink: 0,
        }}
      >
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 6 }}>
          <div className="mt-segmented" style={{ flexShrink: 0 }}>
            <button
              type="button"
              className={`mt-seg-btn ${filterStatus === 'ALL' ? 'active' : ''}`}
              onClick={() => setFilterStatus('ALL')}
            >
              <span>{t.statusAll}</span>
              <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>{meters.length}</span>
            </button>
            <button
              type="button"
              className={`mt-seg-btn ${filterStatus === 'ONLINE' ? 'active' : ''}`}
              onClick={() => setFilterStatus('ONLINE')}
            >
              <span className="mt-dot-online" />
              <span>{t.statusOnline}</span>
              <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-ok)' }}>{onlineTotal}</span>
            </button>
            <button
              type="button"
              className={`mt-seg-btn ${filterStatus === 'OFFLINE' ? 'active' : ''}`}
              onClick={() => setFilterStatus('OFFLINE')}
            >
              <span className="mt-dot-offline" />
              <span>{t.statusOffline}</span>
              <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>{offlineTotal}</span>
            </button>
          </div>

          <div style={{ display: 'flex', alignItems: 'center', gap: 5, flexShrink: 0 }}>
            <button type="button" className="mt-btn mt-btn-sm" onClick={handleBatchAdd} title={t.batchCreate}>
              <Layers size={12} />
              <span>{isZh ? '+5' : '+5'}</span>
            </button>
            <button type="button" className="mt-btn mt-btn-sm mt-btn-primary" onClick={() => openMeterModal(null)}>
              <Plus size={12.5} />
              <span>{t.addMeter}</span>
            </button>
          </div>
        </div>

        {/* Search + Sort + Adv Filter */}
        <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
          <label
            style={{ display: 'inline-flex', alignItems: 'center', padding: '0 2px', cursor: 'pointer' }}
            title={isZh ? '全选本页电表' : 'Select all on current page'}
          >
            <input type="checkbox" checked={allPageChecked} onChange={togglePageAll} />
          </label>
          <div style={{ position: 'relative', flex: 1, minWidth: 0 }}>
            <Search size={12.5} style={{ position: 'absolute', left: 8, top: '50%', transform: 'translateY(-50%)', color: 'var(--mt-text-subtle)' }} />
            <input
              className="mt-input mt-input-sm"
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              placeholder={t.searchMeters}
              style={{ paddingLeft: 26, width: '100%' }}
            />
          </div>
          <div style={{ display: 'inline-flex', alignItems: 'center', position: 'relative' }} title={isZh ? '列表排序' : 'Sort meters'}>
            <ArrowUpDown size={11.5} style={{ position: 'absolute', left: 7, pointerEvents: 'none', color: 'var(--mt-text-subtle)' }} />
            <select
              className="mt-input mt-input-sm"
              value={sortBy}
              onChange={(e) => setSortBy(e.target.value as SortKey)}
              style={{ paddingLeft: 22 }}
            >
              <option value="online">{isZh ? '在线优先' : 'Online'}</option>
              <option value="addr">{isZh ? '按表号' : 'LDN'}</option>
              <option value="energy">{isZh ? '按电量' : 'Energy'}</option>
              <option value="power">{isZh ? '按功率' : 'Power'}</option>
            </select>
          </div>
          <button
            type="button"
            className="mt-btn mt-btn-sm"
            onClick={() => setShowAdvFilters(!showAdvFilters)}
            title={t.moreFilters}
            style={{
              padding: '0 8px',
              borderColor: hasAdvFilter || showAdvFilters ? 'var(--mt-accent)' : 'var(--mt-border-strong)',
              background: hasAdvFilter ? 'var(--mt-accent-soft)' : 'var(--mt-surface)',
              color: hasAdvFilter ? 'var(--mt-accent)' : 'var(--mt-text)',
            }}
          >
            <Filter size={12.5} />
          </button>
        </div>

        {showAdvFilters && (
          <div className="mt-animate-in" style={{ display: 'grid', gridTemplateColumns: '1fr 1fr 1fr auto', gap: 6 }}>
            <select className="mt-input" style={{ fontSize: 'var(--mt-fs-xs)', padding: '4px 6px' }} value={filterCh} onChange={(e) => setFilterCh(e.target.value)}>
              <option value="ALL">{t.allChannels}</option>
              {channels.map((c) => (
                <option key={c.config.id} value={c.config.id}>{c.config.name}</option>
              ))}
            </select>
            <select className="mt-input" style={{ fontSize: 'var(--mt-fs-xs)', padding: '4px 6px' }} value={filterPersona} onChange={(e) => setFilterPersona(e.target.value)}>
              <option value="ALL">{t.allPersonas}</option>
              {presets.personas.map((p) => (
                <option key={p.id} value={p.id}>{t.personas[p.id] || p.label}</option>
              ))}
            </select>
            <select className="mt-input" style={{ fontSize: 'var(--mt-fs-xs)', padding: '4px 6px' }} value={filterCond} onChange={(e) => setFilterCond(e.target.value)}>
              <option value="ALL">{t.allConditions}</option>
              {presets.conditions.map((c) => (
                <option key={c.id} value={c.id}>{t.conditions[c.id] || c.label}</option>
              ))}
            </select>
            {hasAdvFilter && (
              <button
                type="button"
                className="mt-btn"
                style={{ fontSize: 'var(--mt-fs-xs)', padding: '4px 8px' }}
                onClick={() => { setFilterCh('ALL'); setFilterPersona('ALL'); setFilterCond('ALL'); }}
              >
                {t.resetFilters}
              </button>
            )}
          </div>
        )}
      </div>

      {/* Batch Action Bar */}
      {checkedMeterIds.length > 0 && (
        <div
          className="mt-animate-in"
          style={{
            padding: '6px 12px',
            background: 'var(--mt-accent-soft)',
            borderBottom: '1px solid var(--mt-accent-border)',
            display: 'flex',
            alignItems: 'center',
            gap: 6,
            flexWrap: 'wrap',
            flexShrink: 0,
          }}
        >
          <strong style={{ color: 'var(--mt-accent)', fontSize: 'var(--mt-fs-xs)' }}>
            {fmt(t.selectedCount, { n: checkedMeterIds.length })}
          </strong>
          {filtered.length > paged.length && checkedMeterIds.length < filtered.length && (
            <button
              type="button"
              className="mt-btn"
              style={{ padding: '2px 7px', fontSize: 'var(--mt-fs-2xs)' }}
              onClick={() => setCheckedMeterIds(filtered.map((m) => m.config.id))}
            >
              {isZh ? `全选 (${filtered.length})` : `All ${filtered.length}`}
            </button>
          )}
          <button type="button" className="mt-btn" style={{ padding: '2px 7px', fontSize: 'var(--mt-fs-2xs)' }} onClick={() => setCheckedMeterIds([])}>
            {isZh ? '取消' : 'Clear'}
          </button>
          <button type="button" className="mt-btn" disabled={busyId === 'BATCH'} style={{ padding: '2px 7px', fontSize: 'var(--mt-fs-2xs)' }} onClick={handleBatchOnline}>
            <Power size={11} /> {t.online}
          </button>
          <button type="button" className="mt-btn" disabled={busyId === 'BATCH'} style={{ padding: '2px 7px', fontSize: 'var(--mt-fs-2xs)' }} onClick={handleBatchOffline}>
            <PowerOff size={11} /> {t.offline}
          </button>
          <select className="mt-input" style={{ padding: '2px 5px', fontSize: 'var(--mt-fs-2xs)' }} value={batchPersona} onChange={(e) => setBatchPersona(e.target.value)}>
            {presets.personas.map((p) => <option key={p.id} value={p.id}>{t.personas[p.id] || p.label}</option>)}
          </select>
          <button
            type="button"
            className="mt-btn"
            style={{ padding: '2px 7px', fontSize: 'var(--mt-fs-2xs)' }}
            onClick={async () => {
              const target = meters.filter((m) => checkedMeterIds.includes(m.config.id));
              await Promise.all(target.map((m) => api.setPersona(m.config.logicalAddr, batchPersona)));
              await refreshAll();
            }}
          >
            {t.applyPersona}
          </button>
          <select className="mt-input" style={{ padding: '2px 5px', fontSize: 'var(--mt-fs-2xs)' }} value={batchCond} onChange={(e) => setBatchCond(e.target.value)}>
            {presets.conditions.map((c) => <option key={c.id} value={c.id}>{t.conditions[c.id] || c.label}</option>)}
          </select>
          <button
            type="button"
            className="mt-btn"
            style={{ padding: '2px 7px', fontSize: 'var(--mt-fs-2xs)' }}
            onClick={async () => {
              const target = meters.filter((m) => checkedMeterIds.includes(m.config.id));
              await Promise.all(target.map((m) => api.setCondition(m.config.logicalAddr, batchCond)));
              await refreshAll();
            }}
          >
            {t.applyCondition}
          </button>
          <button
            type="button"
            className="mt-btn mt-btn-danger"
            style={{ padding: '2px 7px', fontSize: 'var(--mt-fs-2xs)', marginLeft: 'auto' }}
            title={t.deleteSelected}
            onClick={() => {
              const targetMeters = meters.filter((m) => checkedMeterIds.includes(m.config.id));
              const sample = targetMeters.slice(0, 5).map((m) => m.config.logicalAddr).join(', ');
              openConfirm({
                title: isZh ? `确认永久删除 ${checkedMeterIds.length} 台电表档案？` : `Permanently Delete ${checkedMeterIds.length} Meters?`,
                message: isZh
                  ? '删除操作会立即断开连接并从本地 SQLite 数据库永久清除所选档案及其仿真规则，无法撤销。'
                  : 'Selected meters will be disconnected and permanently deleted from local SQLite storage.',
                detail: targetMeters.length > 5 ? `${sample} ... (+${targetMeters.length - 5})` : sample,
                confirmLabel: isZh ? `永久删除 (${checkedMeterIds.length})` : `Delete (${checkedMeterIds.length})`,
                danger: true,
                onConfirm: async () => {
                  for (const id of checkedMeterIds) await api.deleteMeter(id).catch(() => {});
                  setCheckedMeterIds([]);
                  await refreshAll();
                  notify(isZh ? `已永久删除 ${targetMeters.length} 台电表` : `Deleted ${targetMeters.length} meters`);
                },
              });
            }}
          >
            <Trash2 size={11} />
          </button>
        </div>
      )}

      {/* Flat Compact Meter List (No nested cards, no permanent red offline buttons) */}
      <div className="mt-scroll" style={{ flex: 1, overflowY: 'auto' }}>
        {paged.length === 0 ? (
          <div style={{ padding: 36, textAlign: 'center', color: 'var(--mt-text-subtle)', fontSize: 'var(--mt-fs-sm)' }}>{t.emptyMeters}</div>
        ) : (
          paged.map((m) => {
            const selected = m.config.logicalAddr === selectedAddr;
            const isOnline = m.runtime.status === 'ONLINE';
            const isBusy = busyId === m.config.id;
            const condText = t.conditions[m.sim?.condition] || m.sim?.conditionLabel || '';
            const abnormal = m.sim?.condition && m.sim.condition !== 'NORMAL';
            const chaosInfo = networkSim?.activeDevices?.[m.config.logicalAddr];
            const isPinned = !!chaosInfo?.pinned || !!networkSim?.pinnedAddrs?.includes(m.config.logicalAddr);
            const isBlackhole = chaosInfo?.phase === 'CHAOS_BLACKHOLE';
            const isChaosDrop = chaosInfo?.phase === 'CHAOS_OFFLINE' || chaosInfo?.phase === 'FLAPPING';

            const statusDotClass = isBlackhole ? 'mt-dot-err' : isOnline ? 'mt-dot-online' : 'mt-dot-offline';
            const statusText = isBlackhole
              ? (isZh ? `黑洞${chaosInfo?.recoverInSec ? ` ${chaosInfo.recoverInSec}s` : ''}` : `Blackhole`)
              : isChaosDrop && chaosInfo?.recoverInSec
                ? (isZh ? `弱网 ${chaosInfo.recoverInSec}s` : `Chaos ${chaosInfo.recoverInSec}s`)
                : (isOnline ? t.statusOnline : t.statusOffline);

            return (
              <div
                key={m.config.id}
                onClick={() => selectMeter(m.config.logicalAddr)}
                className={`mt-list-row ${selected ? 'is-selected' : ''}`}
              >
                {/* Row Line 1: Checkbox + 6px Dot + LDN + Status Text + Hover Actions */}
                <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8 }}>
                  <div style={{ display: 'flex', alignItems: 'center', gap: 7, minWidth: 0, flex: 1 }}>
                    <input
                      type="checkbox"
                      checked={checkedMeterIds.includes(m.config.id)}
                      onClick={(e) => e.stopPropagation()}
                      onChange={() => toggleCheckMeter(m.config.id)}
                      style={{ flexShrink: 0 }}
                    />
                    <span className={statusDotClass} title={statusText} />
                    <span
                      className="mt-mono"
                      style={{
                        fontWeight: 600,
                        fontSize: 'var(--mt-fs-base)',
                        color: selected ? 'var(--mt-accent)' : 'var(--mt-text)',
                        whiteSpace: 'nowrap',
                        flexShrink: 0,
                      }}
                    >
                      {m.config.logicalAddr}
                    </span>
                    <span
                      style={{
                        fontSize: 'var(--mt-fs-2xs)',
                        color: isBlackhole ? 'var(--mt-err)' : isOnline ? 'var(--mt-ok)' : 'var(--mt-text-subtle)',
                        whiteSpace: 'nowrap',
                        flexShrink: 0,
                      }}
                    >
                      {statusText}
                    </span>
                    {isPinned && (
                      <Pin size={10.5} style={{ color: 'var(--mt-accent)', flexShrink: 0 }} />
                    )}
                    <span
                      className="mt-mono"
                      style={{
                        fontSize: 'var(--mt-fs-2xs)',
                        color: 'var(--mt-text-subtle)',
                        overflow: 'hidden',
                        textOverflow: 'ellipsis',
                        whiteSpace: 'nowrap',
                      }}
                    >
                      {m.config.templateId}
                    </span>
                  </div>

                  {/* Hover-revealed Lightweight Icon Actions (prevents accidental offline/delete clicks) */}
                  <div
                    className="mt-row-hover-actions"
                    style={{ display: 'flex', alignItems: 'center', gap: 2, flexShrink: 0 }}
                    onClick={(e) => e.stopPropagation()}
                  >
                    {isOnline && (
                      <button
                        type="button"
                        className="mt-icon-btn"
                        title={t.heartbeat}
                        onClick={() => api.meterHeartbeat(m.config.id).catch((e) => notify(e.message))}
                      >
                        <Radio size={12} />
                      </button>
                    )}
                    <button
                      type="button"
                      className="mt-icon-btn"
                      style={isPinned ? { color: 'var(--mt-accent)' } : undefined}
                      title={isPinned ? (isZh ? '取消弱网豁免' : 'Unpin') : (isZh ? '豁免弱网掉线' : 'Pin from chaos')}
                      onClick={() =>
                        api.toggleNetworkSimPin(m.config.logicalAddr)
                          .then((snap) => {
                            setNetworkSim(snap);
                            notify(isPinned
                              ? (isZh ? `已取消 ${m.config.logicalAddr} 的弱网豁免` : `Unpinned ${m.config.logicalAddr}`)
                              : (isZh ? `已豁免 ${m.config.logicalAddr}（联调保护中）` : `Pinned ${m.config.logicalAddr} from chaos`));
                          })
                          .catch((e) => notify(e.message))
                      }
                    >
                      <Pin size={12} />
                    </button>
                    <button
                      type="button"
                      className="mt-icon-btn"
                      title={t.edit}
                      onClick={() => openMeterModal(m)}
                    >
                      <Pencil size={12} />
                    </button>
                    <button
                      type="button"
                      disabled={isBusy}
                      className={`mt-icon-btn ${isOnline ? 'danger' : 'ok'}`}
                      title={isOnline ? t.offline : t.online}
                      onClick={() => handleToggleOnline(m.config.id, isOnline)}
                    >
                      {isOnline ? <PowerOff size={12} /> : <Power size={12} />}
                    </button>
                    <button
                      type="button"
                      className="mt-icon-btn danger"
                      title={t.del}
                      onClick={() =>
                        openConfirm({
                          title: isZh ? '确认永久删除电表档案' : 'Delete Meter Archive',
                          message: isZh
                            ? '该电表将立即断开连接并从本地 SQLite 数据库中永久删除，且无法恢复。'
                            : 'This meter will be disconnected and permanently removed from local SQLite storage.',
                          detail: `${m.config.logicalAddr} · ${m.config.name}`,
                          confirmLabel: isZh ? '永久删除' : 'Delete Permanently',
                          danger: true,
                          onConfirm: async () => {
                            await api.deleteMeter(m.config.id);
                            setCheckedMeterIds(checkedMeterIds.filter((id) => id !== m.config.id));
                            await refreshAll();
                            notify(isZh ? `已删除电表 ${m.config.logicalAddr}` : `Deleted meter ${m.config.logicalAddr}`);
                          },
                        })
                      }
                    >
                      <Trash2 size={12} />
                    </button>
                  </div>
                </div>

                {/* Row Line 2: Name + Abnormal Indicator | Energy + Power + Relay Dot */}
                <div
                  style={{
                    display: 'flex',
                    alignItems: 'center',
                    justifyContent: 'space-between',
                    gap: 8,
                    marginTop: 4,
                    paddingLeft: 20,
                  }}
                >
                  <div style={{ display: 'flex', alignItems: 'center', gap: 6, minWidth: 0, flex: 1 }}>
                    <span
                      style={{
                        fontSize: 'var(--mt-fs-xs)',
                        color: 'var(--mt-text-muted)',
                        overflow: 'hidden',
                        textOverflow: 'ellipsis',
                        whiteSpace: 'nowrap',
                      }}
                      title={m.config.name}
                    >
                      {m.config.name || (isZh ? '未命名电表' : 'Unnamed')}
                    </span>
                    {abnormal && (
                      <span style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-warn)', whiteSpace: 'nowrap', flexShrink: 0 }}>
                        · {condText}
                      </span>
                    )}
                    {m.sim?.activeItemFaultCount > 0 && (
                      <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-err)', whiteSpace: 'nowrap', flexShrink: 0 }}>
                        · ⚠{m.sim.activeItemFaultCount}
                      </span>
                    )}
                  </div>

                  <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexShrink: 0 }}>
                    <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-text)' }}>
                      {m.sim?.impActiveTotal?.toFixed(2) ?? '0.00'} <span style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>kWh</span>
                    </span>
                    <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-text-muted)' }}>
                      {m.sim?.activePowerTotal?.toFixed(2) ?? '0.00'} kW
                    </span>
                    <button
                      type="button"
                      onClick={(e) => {
                        e.stopPropagation();
                        api.meterState(m.config.id, { relayClosed: !m.runtime.relayClosed }).then(refreshAll);
                      }}
                      title={isZh ? '点击切换继电器拉合闸' : 'Click to toggle relay'}
                      style={{
                        display: 'inline-flex',
                        alignItems: 'center',
                        gap: 4,
                        border: 'none',
                        background: 'transparent',
                        padding: '1px 2px',
                        cursor: 'pointer',
                        fontSize: 'var(--mt-fs-2xs)',
                        color: m.runtime.relayClosed ? 'var(--mt-text-muted)' : 'var(--mt-warn)',
                      }}
                    >
                      <span className={m.runtime.relayClosed ? 'mt-dot-online' : 'mt-dot-warn'} />
                      <span>{m.runtime.relayClosed ? t.relayClosed : t.relayOpen}</span>
                    </button>
                  </div>
                </div>
              </div>
            );
          })
        )}
      </div>

      {/* Pagination Footer */}
      <div
        style={{
          padding: '6px 12px',
          borderTop: '1px solid var(--mt-border)',
          background: 'var(--mt-surface-2)',
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'space-between',
          gap: 8,
          fontSize: 'var(--mt-fs-xs)',
          color: 'var(--mt-text-muted)',
          flexShrink: 0,
        }}
      >
        <span className="mt-mono">
          {isZh ? `共 ${filtered.length} 台 · ${safePage}/${totalPages}` : `${filtered.length} · ${safePage}/${totalPages}`}
        </span>
        <div style={{ display: 'flex', alignItems: 'center', gap: 3 }}>
          <select
            className="mt-input mt-input-xs mt-mono"
            value={pageSize}
            onChange={(e) => handleChangePageSize(Number(e.target.value))}
          >
            {[10, 20, 50, 100].map((sz) => (
              <option key={sz} value={sz}>
                {isZh ? `${sz}条/页` : `${sz}/pg`}
              </option>
            ))}
          </select>
          <button type="button" className="mt-icon-btn" disabled={safePage <= 1} onClick={() => setPage(1)} title={isZh ? '首页' : 'First'}>
            <ChevronsLeft size={13} />
          </button>
          <button type="button" className="mt-icon-btn" disabled={safePage <= 1} onClick={() => setPage((p) => Math.max(1, p - 1))} title={isZh ? '上一页' : 'Prev'}>
            <ChevronLeft size={13} />
          </button>
          <button type="button" className="mt-icon-btn" disabled={safePage >= totalPages} onClick={() => setPage((p) => Math.min(totalPages, p + 1))} title={isZh ? '下一页' : 'Next'}>
            <ChevronRight size={13} />
          </button>
          <button type="button" className="mt-icon-btn" disabled={safePage >= totalPages} onClick={() => setPage(totalPages)} title={isZh ? '末页' : 'Last'}>
            <ChevronsRight size={13} />
          </button>
        </div>
      </div>
    </div>
  );
}
