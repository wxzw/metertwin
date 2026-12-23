import { useMemo, useState } from 'react';
import { ExternalLink, Pause, Play, Radio, Square, Trash2 } from 'lucide-react';
import { api } from '../../api/client';
import { getMessages } from '../../i18n';
import { useAppStore } from '../../store/useAppStore';

export function ChannelDetailPanel() {
  const {
    lang,
    channels,
    meters,
    logs,
    selectedChannelId,
    selectMeter,
    setActiveView,
    clearLogs,
    refreshAll,
    openConfirm,
    notify,
  } = useAppStore();
  const t = getMessages(lang);
  const isZh = lang === 'zh-CN';

  const [logsPaused, setLogsPaused] = useState(false);
  const [frozenLogs, setFrozenLogs] = useState(logs);
  const [logQuery, setLogQuery] = useState('');

  const channel = useMemo(
    () => channels.find((c) => c.config.id === selectedChannelId) || null,
    [channels, selectedChannelId]
  );

  const attachedMeters = useMemo(() => {
    if (!channel) return [];
    return meters.filter((m) => m.config.channelId === channel.config.id);
  }, [meters, channel]);

  const channelLogs = useMemo(() => {
    if (!channel) return [];
    const src = logsPaused ? frozenLogs : logs;
    const meterAddrs = new Set(attachedMeters.map((m) => m.config.logicalAddr));
    const portStr = String(channel.boundPort || channel.config.port);
    const q = logQuery.trim().toLowerCase();
    const matched = src.filter((l) => {
      const belongs =
        (l.logicalAddr && meterAddrs.has(l.logicalAddr)) ||
        (l.summary && (l.summary.includes(portStr) || l.summary.includes(channel.config.name)));
      if (!belongs) return false;
      if (!q) return true;
      return `${l.logicalAddr || ''} ${l.summary || ''} ${l.hex || ''}`.toLowerCase().includes(q);
    });
    return matched.slice(0, 100);
  }, [channel, logs, frozenLogs, logsPaused, attachedMeters, logQuery]);

  if (!channel) {
    return (
      <div style={{ flex: 1, display: 'grid', placeItems: 'center', color: 'var(--mt-text-subtle)', background: 'var(--mt-surface)', padding: 32 }}>
        <div style={{ textAlign: 'center', maxWidth: 340 }}>
          <Radio size={32} style={{ opacity: 0.35, margin: '0 auto 10px' }} />
          <div style={{ fontSize: 'var(--mt-fs-base)' }}>
            {isZh ? '请在左侧选择一条通信通道以查看配置详情、活跃连接与实时报文日志。' : 'Select a transport channel on the left to inspect its configuration, sockets, and live traffic.'}
          </div>
        </div>
      </div>
    );
  }

  const isInbound = channel.config.mode === 'INBOUND_SERVER';

  return (
    <div style={{ display: 'flex', flexDirection: 'column', flex: 1, minHeight: 0, overflow: 'hidden', background: 'var(--mt-surface)' }}>
      {/* Channel Dedicated Header + Overview Strip */}
      <div style={{ padding: '12px 16px 12px', borderBottom: '1px solid var(--mt-border)', flexShrink: 0 }}>
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 10, flexWrap: 'wrap' }}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 8, minWidth: 0, flexWrap: 'wrap' }}>
            <span
              className={isInbound ? (channel.listening ? 'mt-dot-online' : 'mt-dot-offline') : 'mt-dot'}
              style={!isInbound ? { background: 'var(--mt-accent)' } : undefined}
            />
            <span style={{ fontSize: 'var(--mt-fs-lg)', fontWeight: 700, color: 'var(--mt-text)' }}>{channel.config.name}</span>
            <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-xs)', color: 'var(--mt-text-muted)' }}>
              {channel.config.host}:{channel.boundPort || channel.config.port}
            </span>
            <span style={{ fontSize: 'var(--mt-fs-xs)', color: isInbound ? (channel.listening ? 'var(--mt-ok)' : 'var(--mt-text-subtle)') : 'var(--mt-accent)' }}>
              · {isInbound ? (channel.listening ? t.listening : t.stopped) : t.outboundTarget}
            </span>
          </div>

          <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
            {isInbound && (
              <button
                type="button"
                className={`mt-btn ${channel.listening ? 'mt-btn-danger' : 'mt-btn-primary'}`}
                style={{ height: 28 }}
                onClick={() =>
                  (channel.listening ? api.stopChannel(channel.config.id!) : api.startChannel(channel.config.id!))
                    .then(refreshAll)
                    .catch((e) => notify(e.message))
                }
              >
                {channel.listening ? <Square size={11.5} /> : <Play size={11.5} />}
                <span>{channel.listening ? t.stopListen : t.startListen}</span>
              </button>
            )}
            <button
              type="button"
              className="mt-btn mt-btn-danger"
              style={{ height: 28 }}
              onClick={() =>
                openConfirm({
                  title: isZh ? '确认永久删除通信通道' : 'Delete Transport Channel',
                  message: isZh
                    ? '该通道将从本地 SQLite 数据库永久移除。若该通道下仍挂接有电表或集中器，请先确认影响范围。'
                    : 'This channel will be permanently removed from local SQLite storage.',
                  detail: `${channel.config.name} (${channel.config.host}:${channel.boundPort || channel.config.port})`,
                  confirmLabel: isZh ? '永久删除通道' : 'Delete Channel',
                  danger: true,
                  onConfirm: async () => {
                    await api.deleteChannel(channel.config.id!);
                    await refreshAll();
                    notify(isZh ? `已删除通道「${channel.config.name}」` : `Deleted channel "${channel.config.name}"`);
                  },
                })
              }
            >
              <Trash2 size={12} />
              <span>{t.del}</span>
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
            <div style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>{isZh ? '通信模式' : 'Transport Mode'}</div>
            <div style={{ fontSize: 'var(--mt-fs-base)', fontWeight: 600, color: 'var(--mt-text)', marginTop: 4 }}>
              {isInbound ? t.modeInbound : t.modeOutbound}
            </div>
          </div>
          <div style={{ borderLeft: '1px solid var(--mt-border)', paddingLeft: 12 }}>
            <div style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>{isZh ? '活跃 Socket 连接' : 'Active Sockets'}</div>
            <div className="mt-mono" style={{ fontSize: 'var(--mt-fs-xl)', fontWeight: 700, color: channel.activeConnections > 0 ? 'var(--mt-ok)' : 'var(--mt-text)', marginTop: 2 }}>
              {channel.activeConnections}
            </div>
          </div>
          <div style={{ borderLeft: '1px solid var(--mt-border)', paddingLeft: 12 }}>
            <div style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>{isZh ? '挂接电表 (在线/总)' : 'Attached Meters'}</div>
            <div className="mt-mono" style={{ fontSize: 'var(--mt-fs-xl)', fontWeight: 700, color: 'var(--mt-text)', marginTop: 2 }}>
              {channel.onlineMeterCount} <span style={{ fontSize: 'var(--mt-fs-xs)', fontWeight: 500, color: 'var(--mt-text-subtle)' }}>/ {channel.meterCount}</span>
            </div>
          </div>
          <div style={{ borderLeft: '1px solid var(--mt-border)', paddingLeft: 12 }}>
            <div style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>{isZh ? '协议族 / 方言' : 'Protocol / Dialect'}</div>
            <div className="mt-mono" style={{ fontSize: 'var(--mt-fs-xs)', fontWeight: 600, color: 'var(--mt-text)', marginTop: 4, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
              {channel.config.protocolFamily} · {channel.config.dialect?.loginType || 'NONE'}
            </div>
          </div>
        </div>
      </div>

      {/* Main Content: Left (Config + Active/Attached Sessions) | Right (Channel Live Logs) */}
      <div style={{ flex: 1, minHeight: 0, display: 'grid', gridTemplateColumns: 'minmax(0, 1.15fr) minmax(0, 1fr)', overflow: 'hidden' }}>
        {/* Left Pane: Config Details + Attached Meters / Active Sessions Table */}
        <div className="mt-scroll" style={{ overflowY: 'auto', padding: 16, borderRight: '1px solid var(--mt-border)', display: 'flex', flexDirection: 'column', gap: 16 }}>
          {/* Protocol & Transport Config Summary */}
          <div>
            <div style={{ fontSize: 'var(--mt-fs-xs)', fontWeight: 600, color: 'var(--mt-text-muted)', marginBottom: 8 }}>
              {isZh ? '通道传输与规约配置' : 'Channel Configuration'}
            </div>
            <div
              style={{
                display: 'grid',
                gridTemplateColumns: 'repeat(2, minmax(0, 1fr))',
                gap: 8,
                padding: 12,
                background: 'var(--mt-surface-2)',
                border: '1px solid var(--mt-border)',
                borderRadius: 6,
                fontSize: 'var(--mt-fs-xs)',
              }}
            >
              <div>
                <div style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>{isZh ? '绑定/目标 Endpoint' : 'Endpoint'}</div>
                <div className="mt-mono" style={{ fontWeight: 600, marginTop: 2 }}>{channel.config.host}:{channel.boundPort || channel.config.port}</div>
              </div>
              <div>
                <div style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>{isZh ? '帧封装 (Framing)' : 'Framing'}</div>
                <div className="mt-mono" style={{ fontWeight: 600, marginTop: 2 }}>{channel.config.dialect?.framing || 'DLMS_WRAPPER'}</div>
              </div>
              <div>
                <div style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>{isZh ? '入站路由策略' : 'Inbound Routing'}</div>
                <div className="mt-mono" style={{ fontWeight: 500, marginTop: 2 }}>{channel.config.inboundRouting || 'BY_SERVER_SAP_OR_DEFAULT'}</div>
              </div>
              <div>
                <div style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>{isZh ? '登录 / 心跳方言' : 'Login / Heartbeat'}</div>
                <div className="mt-mono" style={{ fontWeight: 500, marginTop: 2 }}>
                  {channel.config.dialect?.loginType || 'NONE'} / {channel.config.dialect?.heartbeatType || 'NONE'}
                </div>
              </div>
            </div>
          </div>

          {/* Attached Meters / Active Sessions Table */}
          <div style={{ display: 'flex', flexDirection: 'column', gap: 8, flex: 1 }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
              <span style={{ fontSize: 'var(--mt-fs-xs)', fontWeight: 600, color: 'var(--mt-text-muted)' }}>
                {isZh ? `挂接电表与会话状态 (${attachedMeters.length})` : `Attached Meters & Sessions (${attachedMeters.length})`}
              </span>
            </div>

            {attachedMeters.length === 0 ? (
              <div style={{ padding: 28, textAlign: 'center', color: 'var(--mt-text-subtle)', fontSize: 'var(--mt-fs-xs)', border: '1px solid var(--mt-border)', borderRadius: 6 }}>
                {isZh ? '当前通道下尚未挂接直连电表。' : 'No direct meters attached to this channel.'}
              </div>
            ) : (
              <div style={{ border: '1px solid var(--mt-border)', borderRadius: 6, overflow: 'hidden' }}>
                <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: 'var(--mt-fs-xs)' }}>
                  <thead style={{ background: 'var(--mt-surface-2)' }}>
                    <tr style={{ textAlign: 'left', color: 'var(--mt-text-subtle)', fontSize: 'var(--mt-fs-2xs)' }}>
                      <th style={{ padding: '7px 10px', borderBottom: '1px solid var(--mt-border)' }}>{isZh ? '逻辑表号 (LDN)' : 'Meter LDN'}</th>
                      <th style={{ padding: '7px 10px', borderBottom: '1px solid var(--mt-border)' }}>{isZh ? '名称' : 'Name'}</th>
                      <th style={{ padding: '7px 10px', borderBottom: '1px solid var(--mt-border)' }}>{isZh ? '模板' : 'Template'}</th>
                      <th style={{ padding: '7px 10px', borderBottom: '1px solid var(--mt-border)' }}>{isZh ? '会话状态' : 'Session'}</th>
                      <th style={{ padding: '7px 10px', textAlign: 'right', borderBottom: '1px solid var(--mt-border)' }}>{isZh ? '操作' : 'Action'}</th>
                    </tr>
                  </thead>
                  <tbody>
                    {attachedMeters.map((m) => {
                      const online = m.runtime.status === 'ONLINE';
                      return (
                        <tr key={m.config.id} style={{ borderTop: '1px solid var(--mt-border)' }}>
                          <td className="mt-mono" style={{ padding: '7px 10px', fontWeight: 600 }}>{m.config.logicalAddr}</td>
                          <td style={{ padding: '7px 10px', color: 'var(--mt-text-muted)', maxWidth: 160, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                            {m.config.name || '-'}
                          </td>
                          <td className="mt-mono" style={{ padding: '7px 10px', color: 'var(--mt-text-subtle)', fontSize: 'var(--mt-fs-2xs)' }}>{m.config.templateId}</td>
                          <td style={{ padding: '7px 10px' }}>
                            <span style={{ display: 'inline-flex', alignItems: 'center', gap: 5, color: online ? 'var(--mt-ok)' : 'var(--mt-text-subtle)' }}>
                              <span className={online ? 'mt-dot-online' : 'mt-dot-offline'} />
                              {online ? t.statusOnline : t.statusOffline}
                            </span>
                          </td>
                          <td style={{ padding: '7px 10px', textAlign: 'right' }}>
                            <button
                              type="button"
                              className="mt-btn mt-btn-xs"
                              onClick={() => {
                                selectMeter(m.config.logicalAddr);
                                setActiveView('meters');
                              }}
                            >
                              <ExternalLink size={11} /> {isZh ? '表盘' : 'View'}
                            </button>
                          </td>
                        </tr>
                      );
                    })}
                  </tbody>
                </table>
              </div>
            )}
          </div>
        </div>

        {/* Right Pane: Live Channel Traffic & Status Logs */}
        <div style={{ display: 'flex', flexDirection: 'column', minHeight: 0, overflow: 'hidden', padding: 16, gap: 10 }}>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8, flexShrink: 0 }}>
            <strong style={{ fontSize: 'var(--mt-fs-sm)' }}>
              {isZh ? `通道实时报文与状态日志 (${channelLogs.length})` : `Channel Live Logs (${channelLogs.length})`}
            </strong>
            <div style={{ display: 'flex', gap: 5 }}>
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
              <button type="button" className="mt-btn mt-btn-sm" disabled={channelLogs.length === 0} onClick={clearLogs}>
                {t.clearLogs}
              </button>
            </div>
          </div>

          <input
            className="mt-input mt-input-sm"
            style={{ width: '100%', height: 28, fontSize: 'var(--mt-fs-xs)', flexShrink: 0 }}
            value={logQuery}
            onChange={(e) => setLogQuery(e.target.value)}
            placeholder={isZh ? '过滤表号、摘要或报文 Hex...' : 'Filter by LDN, summary, or hex...'}
          />

          <div className="mt-scroll" style={{ flex: 1, overflowY: 'auto', display: 'flex', flexDirection: 'column', gap: 6 }}>
            {channelLogs.length === 0 ? (
              <div style={{ padding: 36, textAlign: 'center', color: 'var(--mt-text-subtle)', fontSize: 'var(--mt-fs-xs)' }}>
                {isZh ? '当前通道暂无通信报文记录。启动监听并连接主站或触发心跳后将实时滚动展示。' : 'No traffic captured on this channel yet.'}
              </div>
            ) : (
              channelLogs.map((l, idx) => (
                <div
                  key={l.id || idx}
                  style={{
                    background: 'var(--mt-surface-2)',
                    border: '1px solid var(--mt-border)',
                    borderRadius: 6,
                    padding: '7px 10px',
                    fontSize: 'var(--mt-fs-xs)',
                  }}
                >
                  <div style={{ display: 'flex', justifyContent: 'space-between', color: 'var(--mt-text-subtle)' }}>
                    <span className="mt-mono">{l.timeStr} · <strong style={{ color: 'var(--mt-text)' }}>{l.logicalAddr || '-'}</strong></span>
                    <span className={`mt-pill ${l.direction === 'RX' || l.direction === 'DOWN' ? 'mt-pill-ok' : 'mt-pill-accent'}`} style={{ padding: '0 6px', fontSize: 'var(--mt-fs-2xs)' }}>
                      {l.direction}
                    </span>
                  </div>
                  <div style={{ marginTop: 3, color: 'var(--mt-text)' }}>{l.icon} {l.summary}</div>
                  {l.hex && (
                    <div className="mt-mono" style={{ marginTop: 4, color: 'var(--mt-accent)', wordBreak: 'break-all', fontSize: 'var(--mt-fs-2xs)' }}>
                      {l.hex}
                    </div>
                  )}
                </div>
              ))
            )}
          </div>
        </div>
      </div>
    </div>
  );
}
