import { useState } from 'react';
import { Network, Pin, Plus, Power, PowerOff, Radio, Trash2, X } from 'lucide-react';
import { api } from '../../api/client';
import { getMessages } from '../../i18n';
import { useAppStore } from '../../store/useAppStore';

export function DcuTopologyPanel() {
  const {
    lang,
    dcus,
    channels,
    networkSim,
    selectedDcuId,
    selectDcu,
    refreshAll,
    setNetworkSim,
    openConfirm,
    notify,
  } = useAppStore();
  const t = getMessages(lang);
  const isZh = lang === 'zh-CN';

  const [drawerOpen, setDrawerOpen] = useState(false);
  const [form, setForm] = useState({
    logicalAddr: '',
    name: '',
    channelId: channels[0]?.config.id || 'ch-local-listener',
    gatewayMode: 'WRAPPER_E6_E7' as 'WRAPPER_E6_E7' | 'WRAPPER_SAP',
  });

  const handleCreate = async (e: React.FormEvent) => {
    e.preventDefault();
    const addr = form.logicalAddr.trim();
    if (!addr) {
      notify(isZh ? '请输入集中器地址' : 'Please enter DCU logical address');
      return;
    }
    try {
      const created = await api.createDcu({
        logicalAddr: addr,
        name: form.name.trim() || `DCU ${addr}`,
        channelId: form.channelId || channels[0]?.config.id || 'ch-local-listener',
        gatewayMode: form.gatewayMode,
        children: [],
      });
      setDrawerOpen(false);
      setForm({
        logicalAddr: '',
        name: '',
        channelId: channels[0]?.config.id || 'ch-local-listener',
        gatewayMode: 'WRAPPER_E6_E7',
      });
      selectDcu(created.config.id);
      await refreshAll();
      notify(isZh ? `已创建集中器 ${addr}` : `Created DCU ${addr}`);
    } catch (err: any) {
      notify(err.message);
    }
  };

  return (
    <div style={{ display: 'flex', flexDirection: 'column', flex: 1, minHeight: 0, overflow: 'hidden', background: 'var(--mt-surface)' }}>
      {/* Clean Header */}
      <div
        style={{
          padding: '10px 12px',
          borderBottom: '1px solid var(--mt-border)',
          display: 'flex',
          justifyContent: 'space-between',
          alignItems: 'center',
          gap: 8,
          flexShrink: 0,
        }}
      >
        <div style={{ display: 'flex', alignItems: 'center', gap: 7, fontWeight: 600, fontSize: 'var(--mt-fs-base)' }}>
          <Network size={14} style={{ color: 'var(--mt-accent)' }} />
          <span>{isZh ? '虚拟集中器' : 'Virtual DCUs'}</span>
          <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-text-subtle)', fontWeight: 500 }}>
            ({dcus.length})
          </span>
        </div>
        <button
          type="button"
          className="mt-btn mt-btn-primary"
          style={{ padding: '4px 9px', fontSize: 'var(--mt-fs-xs)' }}
          onClick={() => {
            setForm((f) => ({ ...f, channelId: f.channelId || channels[0]?.config.id || 'ch-local-listener' }));
            setDrawerOpen(true);
          }}
        >
          <Plus size={12.5} />
          <span>{t.createDcu}</span>
        </button>
      </div>

      {/* Pure Flat DCU List */}
      <div className="mt-scroll" style={{ flex: 1, minHeight: 0, overflowY: 'auto' }}>
        {dcus.length === 0 ? (
          <div style={{ padding: 36, textAlign: 'center', color: 'var(--mt-text-subtle)', fontSize: 'var(--mt-fs-sm)' }}>{t.noDcus}</div>
        ) : (
          dcus.map((d) => {
            const isOnline = d.runtime?.status === 'ONLINE';
            const selected = selectedDcuId === d.config.id;
            const totalChildren = d.config.children?.length ?? d.childCount;
            const onlineChildren = d.onlineChildCount ?? (d.config.children || []).filter((c) => c.online !== false).length;
            const dcuChaos = networkSim?.activeDevices?.[d.config.logicalAddr];
            const dcuPinned = !!dcuChaos?.pinned || !!networkSim?.pinnedAddrs?.includes(d.config.logicalAddr);
            const dcuBlackhole = dcuChaos?.phase === 'CHAOS_BLACKHOLE';

            return (
              <div
                key={d.config.id}
                onClick={() => selectDcu(d.config.id)}
                className={`mt-list-row ${selected ? 'is-selected' : ''}`}
              >
                <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8 }}>
                  <div style={{ display: 'flex', alignItems: 'center', gap: 7, minWidth: 0, flex: 1 }}>
                    <span className={dcuBlackhole ? 'mt-dot-err' : isOnline ? 'mt-dot-online' : 'mt-dot-offline'} />
                    <span
                      className="mt-mono"
                      style={{
                        fontSize: 'var(--mt-fs-base)',
                        fontWeight: 600,
                        color: selected ? 'var(--mt-accent)' : 'var(--mt-text)',
                        whiteSpace: 'nowrap',
                      }}
                    >
                      {d.config.logicalAddr}
                    </span>
                    <span style={{ fontSize: 'var(--mt-fs-2xs)', color: dcuBlackhole ? 'var(--mt-err)' : isOnline ? 'var(--mt-ok)' : 'var(--mt-text-subtle)', whiteSpace: 'nowrap' }}>
                      {dcuBlackhole ? (isZh ? '黑洞' : 'Blackhole') : isOnline ? t.statusOnline : t.statusOffline}
                    </span>
                    {dcuPinned && <Pin size={10.5} style={{ color: 'var(--mt-accent)', flexShrink: 0 }} />}
                  </div>

                  {/* Hover Actions */}
                  <div className="mt-row-hover-actions" style={{ display: 'flex', alignItems: 'center', gap: 2, flexShrink: 0 }} onClick={(e) => e.stopPropagation()}>
                    {isOnline && (
                      <button type="button" className="mt-icon-btn" title={t.heartbeat} onClick={() => api.dcuHeartbeat(d.config.id).catch((e) => notify(e.message))}>
                        <Radio size={12} />
                      </button>
                    )}
                    <button
                      type="button"
                      className="mt-icon-btn"
                      style={dcuPinned ? { color: 'var(--mt-accent)' } : undefined}
                      title={dcuPinned ? (isZh ? '取消豁免' : 'Unpin') : (isZh ? '弱网豁免' : 'Pin')}
                      onClick={() =>
                        api.toggleNetworkSimPin(d.config.logicalAddr)
                          .then((snap) => {
                            setNetworkSim(snap);
                            notify(dcuPinned ? (isZh ? `已取消 ${d.config.logicalAddr} 豁免` : `Unpinned ${d.config.logicalAddr}`) : (isZh ? `已豁免 ${d.config.logicalAddr}` : `Pinned ${d.config.logicalAddr}`));
                          })
                          .catch((e) => notify(e.message))
                      }
                    >
                      <Pin size={12} />
                    </button>
                    <button
                      type="button"
                      className={`mt-icon-btn ${isOnline ? 'danger' : 'ok'}`}
                      title={isOnline ? t.offline : t.online}
                      onClick={() => (isOnline ? api.dcuOffline(d.config.id) : api.dcuOnline(d.config.id)).then(refreshAll).catch((e) => notify(e.message))}
                    >
                      {isOnline ? <PowerOff size={12} /> : <Power size={12} />}
                    </button>
                    <button
                      type="button"
                      className="mt-icon-btn danger"
                      title={t.del}
                      onClick={() =>
                        openConfirm({
                          title: isZh ? '确认永久删除虚拟集中器' : 'Delete Virtual DCU',
                          message: isZh
                            ? `将从本地 SQLite 永久删除该集中器及其拓扑下的 ${totalChildren} 台从表挂载关系，无法撤销。`
                            : `This DCU and its ${totalChildren} attached PLC sub-meter bindings will be permanently deleted.`,
                          detail: `${d.config.logicalAddr} · ${d.config.name}`,
                          confirmLabel: isZh ? '永久删除集中器' : 'Delete DCU',
                          danger: true,
                          onConfirm: async () => {
                            await api.deleteDcu(d.config.id);
                            await refreshAll();
                            notify(isZh ? `已删除集中器 ${d.config.logicalAddr}` : `Deleted DCU ${d.config.logicalAddr}`);
                          },
                        })
                      }
                    >
                      <Trash2 size={12} />
                    </button>
                  </div>
                </div>

                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8, marginTop: 4, paddingLeft: 13 }}>
                  <span style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-text-muted)', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                    {d.config.name} · <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>{d.config.gatewayMode}</span>
                  </span>
                  <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)', flexShrink: 0 }}>
                    {isZh ? `从表 ${onlineChildren}/${totalChildren}` : `${onlineChildren}/${totalChildren} PLC`}
                  </span>
                </div>
              </div>
            );
          })
        )}
      </div>

      {/* Create DCU Slide-over Drawer */}
      {drawerOpen && (
        <div className="mt-drawer-backdrop" onClick={() => setDrawerOpen(false)}>
          <div className="mt-drawer" onClick={(e) => e.stopPropagation()}>
            <div style={{ padding: '14px 16px', borderBottom: '1px solid var(--mt-border)', display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
              <strong style={{ fontSize: 'var(--mt-fs-md)' }}>{t.createDcu}</strong>
              <button type="button" className="mt-icon-btn" onClick={() => setDrawerOpen(false)}>
                <X size={15} />
              </button>
            </div>
            <form onSubmit={handleCreate} style={{ padding: 16, display: 'flex', flexDirection: 'column', gap: 14, flex: 1 }}>
              <label style={{ display: 'grid', gap: 5 }}>
                <span style={{ fontSize: 'var(--mt-fs-xs)', fontWeight: 500, color: 'var(--mt-text-muted)' }}>{isZh ? '集中器逻辑地址 (LDN)' : 'DCU Logical Address'}</span>
                <input
                  className="mt-input mt-mono"
                  value={form.logicalAddr}
                  onChange={(e) => setForm({ ...form, logicalAddr: e.target.value })}
                  placeholder="DCU-90002"
                  required
                />
              </label>
              <label style={{ display: 'grid', gap: 5 }}>
                <span style={{ fontSize: 'var(--mt-fs-xs)', fontWeight: 500, color: 'var(--mt-text-muted)' }}>{isZh ? '集中器名称' : 'DCU Name'}</span>
                <input
                  className="mt-input"
                  value={form.name}
                  onChange={(e) => setForm({ ...form, name: e.target.value })}
                  placeholder={isZh ? '例如：1号变电站台区集中器' : 'Substation Concentrator'}
                />
              </label>
              <label style={{ display: 'grid', gap: 5 }}>
                <span style={{ fontSize: 'var(--mt-fs-xs)', fontWeight: 500, color: 'var(--mt-text-muted)' }}>{isZh ? '绑定通信通道' : 'Transport Channel'}</span>
                <select
                  className="mt-input"
                  value={form.channelId}
                  onChange={(e) => setForm({ ...form, channelId: e.target.value })}
                >
                  {channels.map((c) => (
                    <option key={c.config.id} value={c.config.id}>{c.config.name} ({c.config.host}:{c.boundPort || c.config.port})</option>
                  ))}
                </select>
              </label>
              <label style={{ display: 'grid', gap: 5 }}>
                <span style={{ fontSize: 'var(--mt-fs-xs)', fontWeight: 500, color: 'var(--mt-text-muted)' }}>{isZh ? 'DLMS 网关透传模式' : 'Gateway Routing Mode'}</span>
                <select
                  className="mt-input"
                  value={form.gatewayMode}
                  onChange={(e) => setForm({ ...form, gatewayMode: e.target.value as any })}
                >
                  <option value="WRAPPER_E6_E7">{isZh ? '0xE6/0xE7 网关透传 (Wrapper Envelope)' : '0xE6/0xE7 Envelope'}</option>
                  <option value="WRAPPER_SAP">{isZh ? 'SAP 地址路由 (Wrapper SAP)' : 'SAP Routing'}</option>
                </select>
              </label>
              <div style={{ marginTop: 'auto', display: 'flex', justifyContent: 'flex-end', gap: 8, paddingTop: 12, borderTop: '1px solid var(--mt-border)' }}>
                <button type="button" className="mt-btn" onClick={() => setDrawerOpen(false)}>{isZh ? '取消' : 'Cancel'}</button>
                <button type="submit" className="mt-btn mt-btn-primary">
                  <Plus size={13} /> {t.createDcu}
                </button>
              </div>
            </form>
          </div>
        </div>
      )}
    </div>
  );
}
