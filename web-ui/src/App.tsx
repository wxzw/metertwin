import { useEffect, useRef, useState } from 'react';
import { TopNavbar } from './components/layout/TopNavbar';
import { KpiStrip } from './components/layout/KpiStrip';
import { MeterMatrixSection } from './components/meters/MeterMatrixSection';
import { AddEditMeterModal } from './components/meters/AddEditMeterModal';
import { DcuTopologyPanel } from './components/dcu/DcuTopologyPanel';
import { DcuDetailPanel } from './components/dcu/DcuDetailPanel';
import { ChannelManagerPanel } from './components/channels/ChannelManagerPanel';
import { ChannelDetailPanel } from './components/channels/ChannelDetailPanel';
import { DigitalTwinDrawer } from './components/twin/DigitalTwinDrawer';
import { ProtocolExplorerModal } from './components/explorer/ProtocolExplorerModal';
import { ImportExportModal } from './components/importer/ImportExportModal';
import { ConfirmModal } from './components/common/ConfirmModal';
import { VirtualHsmWorkbench } from './components/hsm/VirtualHsmModal';
import { NetworkChaosModal } from './components/network/NetworkChaosModal';
import { useAppStore } from './store/useAppStore';

const LEFT_WIDTH_KEY = 'metertwin.leftPaneWidth';

function getDefaultLeftWidth(): number {
  const saved = Number(localStorage.getItem(LEFT_WIDTH_KEY));
  if (saved >= 320 && saved <= 760) return saved;
  if (typeof window !== 'undefined' && window.innerWidth >= 1920) return 520;
  return 420;
}

export default function App() {
  const {
    activeView,
    toast,
    init,
    openExplorer,
    closeExplorer,
    setImportModalOpen,
    setNetworkSimModalOpen,
    setHsmModalOpen,
    closeMeterModal,
    closeConfirm,
  } = useAppStore();

  const [leftWidth, setLeftWidth] = useState<number>(getDefaultLeftWidth);
  const [dragging, setDragging] = useState(false);
  const containerRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const cleanup = init();
    const onKey = (e: KeyboardEvent) => {
      if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'k') {
        e.preventDefault();
        openExplorer('');
      } else if (e.key === 'Escape') {
        closeExplorer();
        setImportModalOpen(false);
        setNetworkSimModalOpen(false);
        setHsmModalOpen(false);
        closeMeterModal();
        closeConfirm();
      }
    };
    window.addEventListener('keydown', onKey);
    return () => {
      cleanup();
      window.removeEventListener('keydown', onKey);
    };
  }, []);

  useEffect(() => {
    if (!dragging) return;
    const onMove = (e: MouseEvent) => {
      if (!containerRef.current) return;
      const rect = containerRef.current.getBoundingClientRect();
      const maxAllowed = Math.min(760, rect.width - 520);
      const clamped = Math.max(320, Math.min(maxAllowed, e.clientX - rect.left));
      setLeftWidth(clamped);
      localStorage.setItem(LEFT_WIDTH_KEY, String(Math.round(clamped)));
    };
    const onUp = () => setDragging(false);
    window.addEventListener('mousemove', onMove);
    window.addEventListener('mouseup', onUp);
    return () => {
      window.removeEventListener('mousemove', onMove);
      window.removeEventListener('mouseup', onUp);
    };
  }, [dragging]);

  return (
    <div style={{ display: 'flex', flexDirection: 'column', height: '100vh', overflow: 'hidden', background: 'var(--mt-bg)' }}>
      <TopNavbar />

      {activeView === 'hsm' ? (
        <main
          style={{
            flex: 1,
            minHeight: 0,
            display: 'flex',
            overflow: 'hidden',
            background: 'var(--mt-bg)',
          }}
        >
          <VirtualHsmWorkbench />
        </main>
      ) : (
        <main
          ref={containerRef}
          style={{
            flex: 1,
            minHeight: 0,
            display: 'flex',
            overflow: 'hidden',
            background: 'var(--mt-surface)',
          }}
        >
          {/* Flush Left Master List Pane */}
          <section
            style={{
              width: leftWidth,
              flexShrink: 0,
              display: 'flex',
              flexDirection: 'column',
              minWidth: 320,
              minHeight: 0,
              overflow: 'hidden',
              background: 'var(--mt-surface)',
            }}
          >
            {activeView === 'meters' && <MeterMatrixSection />}
            {activeView === 'dcus' && <DcuTopologyPanel />}
            {activeView === 'channels' && <ChannelManagerPanel />}
          </section>

          {/* 1px Hairline Split Resizer */}
          <div
            className={`mt-resizer ${dragging ? 'dragging' : ''}`}
            onMouseDown={() => setDragging(true)}
            title="Drag to resize panels"
          />

          {/* Right Detail Workspace — Strictly Decoupled per Domain */}
          <section
            style={{
              flex: 1,
              minWidth: 0,
              minHeight: 0,
              display: 'flex',
              flexDirection: 'column',
              overflow: 'hidden',
              background: 'var(--mt-bg)',
            }}
          >
            {activeView === 'meters' && <DigitalTwinDrawer />}
            {activeView === 'dcus' && <DcuDetailPanel />}
            {activeView === 'channels' && <ChannelDetailPanel />}
          </section>
        </main>
      )}

      {/* 32px IDE-style Compact Status Bar */}
      <KpiStrip />

      <ProtocolExplorerModal />
      <ImportExportModal />
      <NetworkChaosModal />
      <AddEditMeterModal />
      <ConfirmModal />

      {toast && (
        <div
          className="mt-animate-in"
          style={{
            position: 'fixed',
            bottom: 42,
            left: '50%',
            transform: 'translateX(-50%)',
            background: '#18181b',
            color: '#f4f4f5',
            border: '1px solid var(--mt-border-strong)',
            borderRadius: 6,
            padding: '7px 14px',
            fontSize: 12,
            fontWeight: 500,
            boxShadow: 'var(--mt-shadow-md)',
            zIndex: 90,
          }}
        >
          {toast}
        </div>
      )}
    </div>
  );
}
