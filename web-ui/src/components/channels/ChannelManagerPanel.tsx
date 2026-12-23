import { useState } from 'react';
import { Play, Plus, Radio, Square, Trash2 } from 'lucide-react';
import { api } from '../../api/client';
import { getMessages } from '../../i18n';
import { useAppStore } from '../../store/useAppStore';
import { CreateChannelDrawer } from './CreateChannelDrawer';

export function ChannelManagerPanel() {
  const { lang, channels, selectedChannelId, selectChannel, refreshAll, notify, openConfirm } = useAppStore();
  const t = getMessages(lang);
  const isZh = lang === 'zh-CN';
  const [drawerOpen, setDrawerOpen] = useState(false);

  return (
    <div style={{ display: 'flex', flexDirection: 'column', flex: 1, minHeight: 0, overflow: 'hidden', background: 'var(--mt-surface)' }}>
      {/* Liberated Sidebar Header: Title + Single '+ 新建通道' Trigger */}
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
          <Radio size={14} style={{ color: 'var(--mt-accent)' }} />
          <span>{isZh ? '连接通道' : 'Channels'}</span>
          <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-text-subtle)', fontWeight: 500 }}>
            ({channels.length})
          </span>
        </div>
        <button
          type="button"
          className="mt-btn mt-btn-primary"
          style={{ padding: '4px 9px', fontSize: 'var(--mt-fs-xs)' }}
          onClick={() => setDrawerOpen(true)}
        >
          <Plus size={12.5} />
          <span>{isZh ? '新建通道' : 'New Channel'}</span>
        </button>
      </div>

      {/* 100% Dedicated Flat Channel List */}
      <div className="mt-scroll" style={{ flex: 1, minHeight: 0, overflowY: 'auto' }}>
        {channels.length === 0 ? (
          <div style={{ padding: 36, textAlign: 'center', color: 'var(--mt-text-subtle)', fontSize: 'var(--mt-fs-sm)' }}>
            {isZh ? '暂无通信通道，点击右上角「新建通道」创建监听或上行通道。' : 'No transport channels yet.'}
          </div>
        ) : (
          channels.map((c) => {
            const isInbound = c.config.mode === 'INBOUND_SERVER';
            const selected = selectedChannelId === c.config.id;
            return (
              <div
                key={c.config.id}
                onClick={() => selectChannel(c.config.id!)}
                className={`mt-list-row ${selected ? 'is-selected' : ''}`}
              >
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8 }}>
                  <div style={{ display: 'flex', alignItems: 'center', gap: 7, minWidth: 0, flex: 1 }}>
                    <span
                      className={isInbound ? (c.listening ? 'mt-dot-online' : 'mt-dot-offline') : 'mt-dot'}
                      style={!isInbound ? { background: 'var(--mt-accent)' } : undefined}
                    />
                    <span
                      style={{
                        fontWeight: 600,
                        fontSize: 'var(--mt-fs-base)',
                        color: selected ? 'var(--mt-accent)' : 'var(--mt-text)',
                        overflow: 'hidden',
                        textOverflow: 'ellipsis',
                        whiteSpace: 'nowrap',
                      }}
                      title={c.config.name}
                    >
                      {c.config.name}
                    </span>
                  </div>

                  {/* Hover Quick Actions */}
                  <div className="mt-row-hover-actions" style={{ display: 'flex', alignItems: 'center', gap: 2, flexShrink: 0 }} onClick={(e) => e.stopPropagation()}>
                    {isInbound && (
                      <button
                        type="button"
                        className={`mt-icon-btn ${c.listening ? 'danger' : 'ok'}`}
                        title={c.listening ? t.stopListen : t.startListen}
                        onClick={() =>
                          (c.listening ? api.stopChannel(c.config.id!) : api.startChannel(c.config.id!))
                            .then(refreshAll)
                            .catch((e) => notify(e.message))
                        }
                      >
                        {c.listening ? <Square size={11.5} /> : <Play size={11.5} />}
                      </button>
                    )}
                    <button
                      type="button"
                      className="mt-icon-btn danger"
                      title={t.del}
                      onClick={() =>
                        openConfirm({
                          title: isZh ? '确认永久删除通信通道' : 'Delete Transport Channel',
                          message: isZh
                            ? '该通道将从本地 SQLite 数据库永久移除。若该通道下仍挂接有电表或集中器，请先确认影响范围。'
                            : 'This channel will be permanently removed from local SQLite storage.',
                          detail: `${c.config.name} (${c.config.host}:${c.boundPort || c.config.port}) · ${c.meterCount} ${isZh ? '台挂接表' : 'meters'}`,
                          confirmLabel: isZh ? '永久删除通道' : 'Delete Channel',
                          danger: true,
                          onConfirm: async () => {
                            await api.deleteChannel(c.config.id!);
                            await refreshAll();
                            notify(isZh ? `已删除通道「${c.config.name}」` : `Deleted channel "${c.config.name}"`);
                          },
                        })
                      }
                    >
                      <Trash2 size={12} />
                    </button>
                  </div>
                </div>

                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8, marginTop: 4, paddingLeft: 13 }}>
                  <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                    {c.config.host}:{c.boundPort || c.config.port} · {c.config.protocolFamily}
                  </span>
                  <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-2xs)', color: isInbound ? (c.listening ? 'var(--mt-ok)' : 'var(--mt-text-subtle)') : 'var(--mt-accent)', flexShrink: 0 }}>
                    {isInbound
                      ? (c.listening ? `${t.listening} (${c.activeConnections})` : t.stopped)
                      : t.outboundTarget}
                  </span>
                </div>

                <div style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)', marginTop: 2, paddingLeft: 13 }}>
                  {isZh
                    ? `挂接电表 ${c.meterCount} 台 · 在线 ${c.onlineMeterCount} 台`
                    : `${c.meterCount} meters · ${c.onlineMeterCount} online`}
                </div>
              </div>
            );
          })
        )}
      </div>

      <CreateChannelDrawer open={drawerOpen} onClose={() => setDrawerOpen(false)} />
    </div>
  );
}
