import { ArrowUpCircle, CheckCircle2, Download, RefreshCw, Sparkles, X } from 'lucide-react';
import { useEffect, useState } from 'react';
import { useAppStore } from '../../store/useAppStore';

interface PendingUpdate {
  version: string;
  currentVersion: string;
  date?: string;
  body?: string;
  download: (cb?: (event: any) => void) => Promise<void>;
  install: () => Promise<void>;
}

function isTauriDesktop(): boolean {
  return typeof window !== 'undefined' && '__TAURI_INTERNALS__' in window;
}

export function DesktopUpdater() {
  const { lang, notify } = useAppStore();
  const isZh = lang === 'zh-CN';
  const [available, setAvailable] = useState<PendingUpdate | null>(null);
  const [modalOpen, setModalOpen] = useState(false);
  const [checking, setChecking] = useState(false);
  const [installing, setInstalling] = useState(false);
  const [progressPct, setProgressPct] = useState<number | null>(null);
  const [statusText, setStatusText] = useState('');

  const runCheck = async (silent: boolean) => {
    if (!isTauriDesktop() || checking || installing) return;
    setChecking(true);
    try {
      const { check } = await import('@tauri-apps/plugin-updater');
      const update = await check();
      if (update) {
        setAvailable(update as unknown as PendingUpdate);
        if (!silent) setModalOpen(true);
      } else {
        setAvailable(null);
        if (!silent) {
          notify(isZh ? '当前已是最新版本' : 'MeterTwin is up to date');
        }
      }
    } catch (e: any) {
      if (!silent) {
        notify(`${isZh ? '检查更新失败' : 'Update check failed'}: ${e?.message || e}`);
      }
    } finally {
      setChecking(false);
    }
  };

  useEffect(() => {
    if (!isTauriDesktop()) return;
    const timer = window.setTimeout(() => {
      runCheck(true);
    }, 3500);
    return () => window.clearTimeout(timer);
  }, []);

  if (!isTauriDesktop()) return null;

  const handleInstall = async () => {
    if (!available || installing) return;
    setInstalling(true);
    setProgressPct(0);
    setStatusText(isZh ? '正在从 GitHub 下载更新包...' : 'Downloading update from GitHub...');
    try {
      let total = 0;
      let downloaded = 0;
      await available.download((event: any) => {
        if (event?.event === 'Started') {
          total = event.data?.contentLength || 0;
        } else if (event?.event === 'Progress') {
          downloaded += event.data?.chunkLength || 0;
          if (total > 0) {
            setProgressPct(Math.min(99, Math.round((downloaded / total) * 100)));
          }
        } else if (event?.event === 'Finished') {
          setProgressPct(100);
        }
      });

      setStatusText(isZh ? '正在优雅停止后台仿真引擎...' : 'Stopping embedded simulation engine...');
      const { invoke } = await import('@tauri-apps/api/core');
      await invoke('prepare_for_update').catch(() => {});

      setStatusText(isZh ? '正在安装并重启应用...' : 'Installing and restarting...');
      await available.install();
      const { relaunch } = await import('@tauri-apps/plugin-process');
      await relaunch();
    } catch (e: any) {
      setInstalling(false);
      setProgressPct(null);
      setStatusText('');
      notify(`${isZh ? '自动更新失败' : 'Update failed'}: ${e?.message || e}`);
    }
  };

  return (
    <>
      <button
        className="mt-btn"
        onClick={() => (available ? setModalOpen(true) : runCheck(false))}
        disabled={checking}
        title={
          available
            ? isZh
              ? `发现新版本 v${available.version}，点击一键更新`
              : `Update available: v${available.version}`
            : isZh
              ? '检查 GitHub 新版本'
              : 'Check for updates'
        }
        style={{
          padding: '5px 8px',
          fontSize: 12,
          borderColor: available ? 'var(--mt-ok-border)' : 'var(--mt-border-strong)',
          background: available ? 'var(--mt-ok-soft)' : 'var(--mt-surface)',
          color: available ? 'var(--mt-ok)' : 'var(--mt-text)',
        }}
      >
        {checking ? (
          <RefreshCw size={13} className="animate-spin" />
        ) : available ? (
          <ArrowUpCircle size={13} />
        ) : (
          <Sparkles size={13} style={{ color: 'var(--mt-accent)' }} />
        )}
        <span className="mt-mono">
          {available
            ? `v${available.version}`
            : isZh
              ? '更新'
              : 'Update'}
        </span>
      </button>

      {modalOpen && available && (
        <div className="mt-modal-backdrop" onClick={() => !installing && setModalOpen(false)}>
          <div
            className="mt-modal"
            style={{ width: 'min(460px, 92vw)', padding: 18, display: 'grid', gap: 14 }}
            onClick={(e) => e.stopPropagation()}
          >
            <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10 }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 9 }}>
                <div
                  style={{
                    width: 34,
                    height: 34,
                    borderRadius: 9,
                    background: 'var(--mt-ok-soft)',
                    color: 'var(--mt-ok)',
                    display: 'grid',
                    placeItems: 'center',
                  }}
                >
                  <ArrowUpCircle size={18} />
                </div>
                <div>
                  <div style={{ fontWeight: 800, fontSize: 14.5 }}>
                    {isZh ? '发现新版本可一键更新' : 'New Version Available'}
                  </div>
                  <div className="mt-mono" style={{ fontSize: 11.5, color: 'var(--mt-text-subtle)' }}>
                    v{available.currentVersion} → <b style={{ color: 'var(--mt-ok)' }}>v{available.version}</b>
                  </div>
                </div>
              </div>
              {!installing && (
                <button className="mt-btn" style={{ padding: 5 }} onClick={() => setModalOpen(false)}>
                  <X size={14} />
                </button>
              )}
            </div>

            {available.body && (
              <div
                className="mt-subcard mt-scroll"
                style={{
                  padding: '10px 12px',
                  maxHeight: 160,
                  overflowY: 'auto',
                  fontSize: 12,
                  color: 'var(--mt-text-muted)',
                  whiteSpace: 'pre-wrap',
                  lineHeight: 1.55,
                }}
              >
                {available.body}
              </div>
            )}

            <div style={{ fontSize: 11.5, color: 'var(--mt-text-subtle)', display: 'flex', alignItems: 'center', gap: 6 }}>
              <CheckCircle2 size={13} style={{ color: 'var(--mt-ok)', flexShrink: 0 }} />
              <span>
                {isZh
                  ? '本地电表档案、通道配置与 KMF 密钥库将自动完整保留。'
                  : 'Your local meters, channels, and KMF keys will be preserved.'}
              </span>
            </div>

            {installing && (
              <div style={{ display: 'grid', gap: 6 }}>
                <div style={{ display: 'flex', justifyContent: 'space-between', fontSize: 11.5 }}>
                  <span style={{ color: 'var(--mt-text-muted)' }}>{statusText}</span>
                  {progressPct !== null && <span className="mt-mono" style={{ fontWeight: 700 }}>{progressPct}%</span>}
                </div>
                <div style={{ height: 6, borderRadius: 99, background: 'var(--mt-surface-3)', overflow: 'hidden' }}>
                  <div
                    style={{
                      width: `${progressPct ?? 10}%`,
                      height: '100%',
                      background: 'var(--mt-ok)',
                      borderRadius: 99,
                      transition: 'width 0.2s ease',
                    }}
                  />
                </div>
              </div>
            )}

            <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 8 }}>
              <button className="mt-btn" disabled={installing} onClick={() => setModalOpen(false)}>
                {isZh ? '稍后再说' : 'Later'}
              </button>
              <button className="mt-btn mt-btn-ok" disabled={installing} onClick={handleInstall}>
                <Download size={13} />
                <span>{installing ? (isZh ? '更新中...' : 'Updating...') : isZh ? '立即下载并重启更新' : 'Download & Restart'}</span>
              </button>
            </div>
          </div>
        </div>
      )}
    </>
  );
}
