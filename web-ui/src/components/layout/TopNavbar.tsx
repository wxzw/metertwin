import {
  Activity,
  ChevronDown,
  Cpu,
  DownloadCloud,
  KeyRound,
  Languages,
  Moon,
  Network,
  Radio,
  Rocket,
  Search,
  SlidersHorizontal,
  Sun,
  Wifi,
  WifiOff,
  Zap,
} from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import { getMessages } from '../../i18n';
import { useAppStore } from '../../store/useAppStore';
import { VirtualClockBar } from './VirtualClockBar';
import { QuickstartModal } from './QuickstartModal';
import { DesktopUpdater } from './DesktopUpdater';

export function TopNavbar() {
  const {
    theme,
    fontSize,
    lang,
    activeView,
    wsConnected,
    meters,
    dcus,
    channels,
    loadTest,
    networkSim,
    hsmStatus,
    setActiveView,
    toggleTheme,
    setFontSize,
    toggleLang,
    openExplorer,
    setImportModalOpen,
    setNetworkSimModalOpen,
    toggleLoadTest,
  } = useAppStore();
  const t = getMessages(lang);
  const isZh = lang === 'zh-CN';
  const [quickstartOpen, setQuickstartOpen] = useState(false);
  const [toolsOpen, setToolsOpen] = useState(false);
  const toolsRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (!toolsOpen) return;
    const onDocClick = (e: MouseEvent) => {
      if (toolsRef.current && !toolsRef.current.contains(e.target as Node)) {
        setToolsOpen(false);
      }
    };
    document.addEventListener('mousedown', onDocClick);
    return () => document.removeEventListener('mousedown', onDocClick);
  }, [toolsOpen]);

  const anySimActive = Boolean(networkSim?.config.enabled || loadTest?.enabled);

  const navItem = (
    id: 'meters' | 'dcus' | 'channels' | 'hsm',
    label: string,
    count: string | number,
    icon: React.ReactNode,
    warn?: boolean
  ) => {
    const active = activeView === id;
    return (
      <button
        key={id}
        type="button"
        onClick={() => setActiveView(id)}
        className={`mt-nav-tab ${active ? 'active' : ''}`}
      >
        <span style={{ color: warn ? 'var(--mt-warn)' : active ? 'var(--mt-accent)' : 'var(--mt-text-subtle)', display: 'inline-flex' }}>
          {icon}
        </span>
        <span>{label}</span>
        <span
          className="mt-mono"
          style={{
            fontSize: 'var(--mt-fs-xs)',
            color: warn ? 'var(--mt-warn)' : active ? 'var(--mt-accent)' : 'var(--mt-text-subtle)',
            fontWeight: active ? 700 : 600,
          }}
        >
          {count}
        </span>
      </button>
    );
  };

  return (
    <header
      style={{
        height: 48,
        background: 'var(--mt-surface)',
        borderBottom: '1px solid var(--mt-border)',
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'space-between',
        padding: '0 14px',
        gap: 14,
        flexShrink: 0,
        position: 'relative',
        zIndex: 40,
      }}
    >
      {/* Left: Brand + 4 Lightweight Underline Nav Tabs */}
      <div style={{ display: 'flex', alignItems: 'center', gap: 14, flexShrink: 0 }}>
        <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
          <div
            style={{
              width: 26,
              height: 26,
              borderRadius: 6,
              background: 'var(--mt-accent)',
              display: 'grid',
              placeItems: 'center',
              color: '#fff',
              flexShrink: 0,
            }}
          >
            <Zap size={14} strokeWidth={2.4} />
          </div>
          <span style={{ fontWeight: 700, fontSize: 'var(--mt-fs-md)', letterSpacing: '-0.02em', color: 'var(--mt-text)' }}>
            MeterTwin
          </span>
        </div>

        <span style={{ width: 1, height: 18, background: 'var(--mt-border)' }} />

        <nav style={{ display: 'flex', alignItems: 'center', gap: 2 }}>
          {navItem('meters', t.navMeters, meters.length, <Cpu size={13.5} />)}
          {navItem('dcus', t.navDcus, dcus.length, <Network size={13.5} />)}
          {navItem('channels', t.navChannels, channels.length, <Radio size={13.5} />)}
          {navItem(
            'hsm',
            isZh ? '预付费加密机' : 'Virtual HSM',
            hsmStatus?.tcpRunning ? `:${hsmStatus.boundPort}` : 'OFF',
            <KeyRound size={13.5} />,
            Boolean(hsmStatus?.config?.faultMode && hsmStatus.config.faultMode !== 'NORMAL')
          )}
        </nav>
      </div>

      {/* Center: Adaptive Global Search Trigger */}
      <button
        type="button"
        onClick={() => openExplorer('')}
        style={{
          flex: '1 1 200px',
          maxWidth: 460,
          minWidth: 160,
          height: 28,
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'space-between',
          gap: 8,
          background: 'var(--mt-surface-2)',
          border: '1px solid var(--mt-border-strong)',
          borderRadius: 6,
          padding: '0 8px',
          color: 'var(--mt-text-subtle)',
          fontSize: 'var(--mt-fs-xs)',
          lineHeight: 1,
          cursor: 'pointer',
        }}
      >
        <span style={{ display: 'flex', alignItems: 'center', gap: 6, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
          <Search size={13} style={{ flexShrink: 0, color: 'var(--mt-text-subtle)' }} />
          <span style={{ overflow: 'hidden', textOverflow: 'ellipsis' }}>
            {isZh ? 'OBIS / 报文 Hex / COSEM' : 'Search OBIS / Hex / COSEM'}
          </span>
        </span>
        <kbd
          className="mt-mono"
          style={{
            fontSize: 10,
            padding: '1px 5px',
            borderRadius: 4,
            background: 'var(--mt-surface)',
            border: '1px solid var(--mt-border-strong)',
            color: 'var(--mt-text-muted)',
            flexShrink: 0,
          }}
        >
          Ctrl+K
        </kbd>
      </button>

      {/* Right: Status Indicator, Simulation Tools Popover, Lang/Theme, Clock */}
      <div style={{ display: 'flex', alignItems: 'center', gap: 6, flexShrink: 0 }}>
        {/* WS Live Status Indicator */}
        <div
          title={wsConnected ? (isZh ? '实时事件通道已连接' : 'WebSocket Connected') : (isZh ? '连接已断开' : 'Disconnected')}
          style={{
            display: 'inline-flex',
            alignItems: 'center',
            gap: 5,
            padding: '0 7px',
            height: 28,
            fontSize: 11.5,
            color: wsConnected ? 'var(--mt-text-muted)' : 'var(--mt-err)',
          }}
        >
          <span className={wsConnected ? 'mt-dot-online' : 'mt-dot-err'} />
          <span>{wsConnected ? (isZh ? '实时' : 'Live') : (isZh ? '断开' : 'Off')}</span>
        </div>

        {/* Simulation Tools Dropdown Popover */}
        <div ref={toolsRef} style={{ position: 'relative' }}>
          <button
            type="button"
            className="mt-btn"
            onClick={() => setToolsOpen((v) => !v)}
            style={{
              height: 28,
              padding: '0 9px',
              borderColor: anySimActive ? 'var(--mt-warn-border)' : 'var(--mt-border-strong)',
              background: anySimActive ? 'var(--mt-warn-soft)' : 'var(--mt-surface)',
              color: anySimActive ? 'var(--mt-warn)' : 'var(--mt-text)',
            }}
          >
            <SlidersHorizontal size={12.5} />
            <span>{isZh ? '仿真工具' : 'Tools'}</span>
            {anySimActive && <span className="mt-dot-warn" />}
            <ChevronDown size={12} style={{ opacity: 0.7 }} />
          </button>

          {toolsOpen && (
            <div
              className="mt-popover"
              style={{
                position: 'absolute',
                top: 'calc(100% + 6px)',
                right: 0,
                width: 248,
                padding: 6,
                zIndex: 70,
                display: 'flex',
                flexDirection: 'column',
                gap: 2,
              }}
            >
              <div style={{ padding: '4px 8px 6px', fontSize: 11, fontWeight: 600, color: 'var(--mt-text-subtle)', borderBottom: '1px solid var(--mt-border)', marginBottom: 2 }}>
                {isZh ? '仿真环境与工具' : 'Simulation & Environment'}
              </div>

              <button
                type="button"
                className="mt-btn mt-btn-ghost"
                style={{ justifyContent: 'space-between', width: '100%', padding: '7px 8px' }}
                onClick={() => {
                  setToolsOpen(false);
                  setQuickstartOpen(true);
                }}
              >
                <span style={{ display: 'inline-flex', alignItems: 'center', gap: 7, color: 'var(--mt-text)' }}>
                  <Rocket size={13.5} style={{ color: 'var(--mt-accent)' }} />
                  <span>{isZh ? '快速接入向导 & .gxc' : 'Quickstart & .gxc'}</span>
                </span>
              </button>

              <button
                type="button"
                className="mt-btn mt-btn-ghost"
                style={{ justifyContent: 'space-between', width: '100%', padding: '7px 8px' }}
                onClick={() => {
                  setToolsOpen(false);
                  setImportModalOpen(true);
                }}
              >
                <span style={{ display: 'inline-flex', alignItems: 'center', gap: 7, color: 'var(--mt-text)' }}>
                  <DownloadCloud size={13.5} style={{ color: 'var(--mt-text-muted)' }} />
                  <span>{isZh ? '批量导入导出档案' : 'Import / Export Archive'}</span>
                </span>
              </button>

              <div style={{ height: 1, background: 'var(--mt-border)', margin: '3px 0' }} />

              <button
                type="button"
                className="mt-btn mt-btn-ghost"
                style={{ justifyContent: 'space-between', width: '100%', padding: '7px 8px' }}
                onClick={() => {
                  setToolsOpen(false);
                  setNetworkSimModalOpen(true);
                }}
              >
                <span style={{ display: 'inline-flex', alignItems: 'center', gap: 7, color: 'var(--mt-text)' }}>
                  {networkSim?.config.enabled ? (
                    <WifiOff size={13.5} style={{ color: 'var(--mt-warn)' }} />
                  ) : (
                    <Wifi size={13.5} style={{ color: 'var(--mt-text-muted)' }} />
                  )}
                  <span>{isZh ? '现场弱网波动模拟' : 'Network Chaos Sim'}</span>
                </span>
                <span
                  className="mt-mono"
                  style={{
                    fontSize: 11,
                    color: networkSim?.config.enabled ? 'var(--mt-warn)' : 'var(--mt-text-subtle)',
                    fontWeight: networkSim?.config.enabled ? 600 : 400,
                  }}
                >
                  {networkSim?.config.enabled ? `${networkSim.overall.instantOnlineRatePct.toFixed(0)}%` : 'OFF'}
                </span>
              </button>

              <button
                type="button"
                className="mt-btn mt-btn-ghost"
                style={{ justifyContent: 'space-between', width: '100%', padding: '7px 8px' }}
                onClick={() => {
                  toggleLoadTest();
                }}
              >
                <span style={{ display: 'inline-flex', alignItems: 'center', gap: 7, color: 'var(--mt-text)' }}>
                  <Activity size={13.5} style={{ color: loadTest?.enabled ? 'var(--mt-warn)' : 'var(--mt-text-muted)' }} />
                  <span>{isZh ? '并发抄表压测模式' : 'Load Test Engine'}</span>
                </span>
                <span
                  className="mt-mono"
                  style={{
                    fontSize: 11,
                    color: loadTest?.enabled ? 'var(--mt-warn)' : 'var(--mt-text-subtle)',
                    fontWeight: loadTest?.enabled ? 600 : 400,
                  }}
                >
                  {loadTest?.enabled ? `${loadTest.tps} TPS` : 'OFF'}
                </span>
              </button>
            </div>
          )}
        </div>

        <VirtualClockBar />

        {/* 3-Tier Font Size Switcher (Compact / Normal / Large) */}
        <div
          className="mt-segmented"
          title={isZh ? '调节界面字号（紧凑 / 标准 / 大号）' : 'Adjust UI Font Size (Compact / Normal / Large)'}
        >
          {([
            { id: 'compact' as const, label: 'A-', title: isZh ? '紧凑字号 (13px)' : 'Compact (13px)' },
            { id: 'normal' as const, label: 'A', title: isZh ? '标准字号 (14px)' : 'Standard (14px)' },
            { id: 'large' as const, label: 'A+', title: isZh ? '大号字号 (16px)' : 'Large (16px)' },
          ]).map((item) => (
            <button
              key={item.id}
              type="button"
              className={`mt-seg-btn mt-mono ${fontSize === item.id ? 'active' : ''}`}
              style={{ minWidth: 26, padding: '0 5px', fontSize: 12, lineHeight: 1 }}
              title={item.title}
              onClick={() => setFontSize(item.id)}
            >
              {item.label}
            </button>
          ))}
        </div>

        <DesktopUpdater />

        <button
          type="button"
          className="mt-btn mt-btn-sm mt-btn-ghost"
          onClick={toggleLang}
          style={{ padding: '0 7px' }}
          title="Switch Language / 切换中英文"
        >
          <Languages size={13} />
          <span className="mt-mono" style={{ fontWeight: 600 }}>{isZh ? 'EN' : '中'}</span>
        </button>

        <button
          type="button"
          className="mt-btn mt-btn-sm mt-btn-ghost"
          onClick={toggleTheme}
          style={{ width: 28, padding: 0 }}
          title={theme === 'light' ? t.themeDark : t.themeLight}
        >
          {theme === 'light' ? <Moon size={13.5} /> : <Sun size={13.5} />}
        </button>
      </div>

      <QuickstartModal open={quickstartOpen} onClose={() => setQuickstartOpen(false)} />
    </header>
  );
}
