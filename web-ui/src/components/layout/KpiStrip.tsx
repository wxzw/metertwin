import { Activity, Cpu, Network, Radio, Wifi } from 'lucide-react';
import { getMessages } from '../../i18n';
import { useAppStore } from '../../store/useAppStore';

export function KpiStrip() {
  const { lang, meters, channels, dcus, loadTest, wsConnected, setActiveView } = useAppStore();
  const t = getMessages(lang);
  const isZh = lang === 'zh-CN';

  const onlineMeters = meters.filter((m) => m.runtime.status === 'ONLINE').length;
  const listeningPorts = channels.filter((c) => c.listening).length;
  const childTotal = dcus.reduce((acc, d) => acc + (d.childCount || 0), 0);

  const items = [
    {
      key: 'meters',
      icon: <Cpu size={12} />,
      label: isZh ? '直连电表' : t.kpiTotalMeters,
      value: `${meters.length}`,
      sub: isZh ? `含从表 ${childTotal}` : `+${childTotal} sub`,
      onClick: () => setActiveView('meters'),
    },
    {
      key: 'online',
      icon: <span className={onlineMeters > 0 ? 'mt-dot-online' : 'mt-dot-offline'} />,
      label: isZh ? '在线会话' : t.kpiOnlineMeters,
      value: `${onlineMeters}/${meters.length}`,
      accent: onlineMeters > 0 ? 'var(--mt-ok)' : undefined,
      onClick: () => setActiveView('meters'),
    },
    {
      key: 'channels',
      icon: <Radio size={12} />,
      label: isZh ? '监听端口' : t.kpiListening,
      value: `${listeningPorts}/${channels.length}`,
      accent: listeningPorts > 0 ? 'var(--mt-ok)' : undefined,
      onClick: () => setActiveView('channels'),
    },
    {
      key: 'dcus',
      icon: <Network size={12} />,
      label: isZh ? '虚拟集中器' : t.kpiDcus,
      value: `${dcus.length}`,
      sub: isZh ? `${childTotal} 从表` : `${childTotal} PLC`,
      onClick: () => setActiveView('dcus'),
    },
    {
      key: 'perf',
      icon: <Activity size={12} />,
      label: isZh ? '实时吞吐' : t.kpiPerf,
      value: `${loadTest?.tps ?? 0} TPS`,
      sub: `avg ${loadTest?.avgLatencyMs ?? 0}ms · p95 ${loadTest?.p95LatencyMs ?? 0}ms`,
      accent: loadTest?.enabled ? 'var(--mt-warn)' : undefined,
      onClick: undefined,
    },
  ];

  return (
    <footer
      style={{
        minHeight: 32,
        flexShrink: 0,
        background: 'var(--mt-surface-2)',
        borderTop: '1px solid var(--mt-border)',
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'space-between',
        padding: '4px 12px',
        fontSize: 'var(--mt-fs-xs)',
        color: 'var(--mt-text-muted)',
        userSelect: 'none',
        overflow: 'hidden',
      }}
    >
      <div style={{ display: 'flex', alignItems: 'center', minWidth: 0, overflowX: 'auto' }}>
        {items.map((item, idx) => (
          <div key={item.key} style={{ display: 'flex', alignItems: 'center', flexShrink: 0 }}>
            {idx > 0 && (
              <span
                style={{
                  width: 1,
                  height: 13,
                  background: 'var(--mt-border-strong)',
                  margin: '0 10px',
                  flexShrink: 0,
                }}
              />
            )}
            <button
              type="button"
              onClick={item.onClick}
              disabled={!item.onClick}
              style={{
                display: 'inline-flex',
                alignItems: 'center',
                gap: 6,
                border: 'none',
                background: 'transparent',
                padding: '2px 4px',
                borderRadius: 4,
                color: 'inherit',
                fontSize: 'var(--mt-fs-xs)',
                cursor: item.onClick ? 'pointer' : 'default',
                whiteSpace: 'nowrap',
              }}
            >
              <span style={{ display: 'inline-flex', alignItems: 'center', color: item.accent || 'var(--mt-text-subtle)' }}>
                {item.icon}
              </span>
              <span style={{ color: 'var(--mt-text-subtle)' }}>{item.label}</span>
              <span
                className="mt-mono"
                style={{
                  fontWeight: 600,
                  color: item.accent || 'var(--mt-text)',
                }}
              >
                {item.value}
              </span>
              {item.sub && (
                <span className="mt-mono" style={{ fontSize: 'var(--mt-fs-2xs)', color: 'var(--mt-text-subtle)' }}>
                  ({item.sub})
                </span>
              )}
            </button>
          </div>
        ))}
      </div>

      <div
        className="mt-mono"
        style={{
          display: 'flex',
          alignItems: 'center',
          gap: 6,
          fontSize: 'var(--mt-fs-2xs)',
          color: 'var(--mt-text-subtle)',
          flexShrink: 0,
          marginLeft: 12,
        }}
      >
        <Wifi size={11.5} style={{ color: wsConnected ? 'var(--mt-ok)' : 'var(--mt-err)' }} />
        <span>{wsConnected ? 'WS Connected' : 'WS Disconnected'}</span>
      </div>
    </footer>
  );
}
