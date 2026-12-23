import { useEffect, useRef, useState } from 'react';
import { Clock, FastForward, Pause, Play, RotateCcw } from 'lucide-react';
import { api } from '../../api/client';
import { useAppStore } from '../../store/useAppStore';

const SPEEDS = [1, 60, 600, 3600];

export function VirtualClockBar() {
  const { lang, clock, setClockState, refreshAll, notify } = useAppStore();
  const isZh = lang === 'zh-CN';
  const [open, setOpen] = useState(false);
  const [busy, setBusy] = useState(false);
  const wrapRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (!open) return;
    const onDocClick = (e: MouseEvent) => {
      if (wrapRef.current && !wrapRef.current.contains(e.target as Node)) {
        setOpen(false);
      }
    };
    document.addEventListener('mousedown', onDocClick);
    return () => document.removeEventListener('mousedown', onDocClick);
  }, [open]);

  const isAccelerated = clock ? clock.speedMultiplier !== 1 || clock.paused || Math.abs(clock.offsetFromRealSec) > 5 : false;
  const shortTime = clock?.virtualTimeIso?.slice(11) || '--:--:--';

  const applyConfig = async (patch: { speedMultiplier?: number; paused?: boolean }) => {
    setBusy(true);
    try {
      const next = await api.configClock(patch);
      setClockState(next);
      await refreshAll();
    } catch (e: any) {
      notify(e.message);
    } finally {
      setBusy(false);
    }
  };

  const applyJump = async (preset: string, label: string) => {
    setBusy(true);
    try {
      const next = await api.jumpClock(preset);
      setClockState(next);
      await refreshAll();
      notify(isZh ? `虚拟时钟已切换：${label}` : `Virtual clock: ${label}`);
    } catch (e: any) {
      notify(e.message);
    } finally {
      setBusy(false);
    }
  };

  return (
    <div ref={wrapRef} style={{ position: 'relative' }}>
      <button
        type="button"
        className="mt-btn mt-btn-sm"
        onClick={() => setOpen((v) => !v)}
        title={isZh ? '虚拟电网时钟（时间加速与跨日/跨月跳变）' : 'Virtual Grid Clock (Time-Travel & Speed)'}
        style={{
          padding: '0 8px',
          borderColor: isAccelerated ? 'var(--mt-warn-border)' : 'var(--mt-border-strong)',
          background: isAccelerated ? 'var(--mt-warn-soft)' : 'var(--mt-surface)',
          color: isAccelerated ? 'var(--mt-warn)' : 'var(--mt-text)',
        }}
      >
        {clock?.paused ? <Pause size={12} /> : isAccelerated ? <FastForward size={12} /> : <Clock size={12} style={{ color: 'var(--mt-text-subtle)' }} />}
        <span className="mt-mono" style={{ fontSize: 12, fontWeight: 600, lineHeight: 1 }}>{shortTime}</span>
        {clock && clock.speedMultiplier !== 1 && (
          <span className="mt-mono" style={{ fontSize: 11, fontWeight: 700, lineHeight: 1 }}>
            {clock.speedMultiplier}x
          </span>
        )}
      </button>

      {open && (
        <div
          className="mt-popover"
          style={{
            position: 'absolute',
            top: 'calc(100% + 6px)',
            right: 0,
            width: 320,
            padding: 12,
            zIndex: 75,
            display: 'grid',
            gap: 10,
          }}
        >
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
            <strong style={{ fontSize: 12.5 }}>{isZh ? '虚拟电网时钟与时间跳变' : 'Virtual Grid Clock & Time-Travel'}</strong>
            <button
              type="button"
              className="mt-btn"
              disabled={busy}
              style={{ padding: '2px 7px', fontSize: 11 }}
              onClick={() => applyJump('RESET_NOW', isZh ? '系统实时 1x' : 'System Now (1x)')}
            >
              <RotateCcw size={11} /> {isZh ? '恢复实时' : 'Reset'}
            </button>
          </div>

          <div
            style={{
              background: 'var(--mt-surface-2)',
              border: '1px solid var(--mt-border)',
              borderLeft: '3px solid var(--mt-accent)',
              borderRadius: 6,
              padding: '8px 10px',
              display: 'flex',
              justifyContent: 'space-between',
              alignItems: 'center',
              gap: 8,
            }}
          >
            <div>
              <div style={{ fontSize: 10.5, color: 'var(--mt-text-subtle)' }}>
                {isZh ? '全局仿真时间 (Clock & 冻结曲线同步)' : 'Global Virtual Time (Clock & Profiles)'}
              </div>
              <div className="mt-mono" style={{ fontSize: 15, fontWeight: 700, color: 'var(--mt-text)', marginTop: 2 }}>
                {clock?.virtualTimeIso || '--'}
              </div>
            </div>
            <button
              type="button"
              className="mt-btn"
              disabled={busy}
              style={{ padding: '4px 8px', fontSize: 11.5 }}
              onClick={() => applyConfig({ paused: !clock?.paused })}
            >
              {clock?.paused ? <Play size={11.5} /> : <Pause size={11.5} />}
              <span>{clock?.paused ? (isZh ? '继续' : 'Resume') : (isZh ? '暂停' : 'Pause')}</span>
            </button>
          </div>

          <div>
            <div style={{ fontSize: 11, color: 'var(--mt-text-subtle)', marginBottom: 4 }}>
              {isZh ? '时间流速倍速（电量走字同步加速）' : 'Simulation Speed Multiplier'}
            </div>
            <div className="mt-segmented" style={{ width: '100%', display: 'grid', gridTemplateColumns: 'repeat(4, 1fr)' }}>
              {SPEEDS.map((sp) => (
                <button
                  type="button"
                  key={sp}
                  disabled={busy}
                  className={`mt-seg-btn mt-mono ${clock?.speedMultiplier === sp ? 'active' : ''}`}
                  onClick={() => applyConfig({ speedMultiplier: sp, paused: false })}
                >
                  {sp}x
                </button>
              ))}
            </div>
          </div>

          <div>
            <div style={{ fontSize: 11, color: 'var(--mt-text-subtle)', marginBottom: 5 }}>
              {isZh ? '一键测试场景跳变' : 'One-Click Billing / TOU Jumps'}
            </div>
            <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 6 }}>
              <button
                type="button"
                className="mt-btn"
                disabled={busy}
                style={{ fontSize: 11.5, padding: '5px 8px' }}
                onClick={() => applyJump('BEFORE_MIDNIGHT', isZh ? '跨日前 23:59:50' : '23:59:50 Midnight')}
              >
                {isZh ? '跨日冻结 23:59:50' : 'Midnight 23:59:50'}
              </button>
              <button
                type="button"
                className="mt-btn"
                disabled={busy}
                style={{ fontSize: 11.5, padding: '5px 8px' }}
                onClick={() => applyJump('BEFORE_MONTH_END', isZh ? '月末 23:59:50' : 'Month-End 23:59:50')}
              >
                {isZh ? '跨月冻结 23:59:50' : 'Month-End 23:59:50'}
              </button>
              <button
                type="button"
                className="mt-btn"
                disabled={busy}
                style={{ fontSize: 11.5, padding: '5px 8px' }}
                onClick={() => applyJump('TOU_PEAK', isZh ? '峰时费率 19:59:50' : 'TOU Peak 19:59:50')}
              >
                {isZh ? '峰时切换 19:59:50' : 'TOU Peak 19:59:50'}
              </button>
              <div style={{ display: 'flex', gap: 4 }}>
                <button type="button" className="mt-btn mt-mono" disabled={busy} style={{ flex: 1, fontSize: 11, padding: '5px 4px' }} onClick={() => applyJump('PLUS_1H', '+1h')}>
                  +1h
                </button>
                <button type="button" className="mt-btn mt-mono" disabled={busy} style={{ flex: 1, fontSize: 11, padding: '5px 4px' }} onClick={() => applyJump('PLUS_1D', '+1d')}>
                  +1d
                </button>
                <button type="button" className="mt-btn mt-mono" disabled={busy} style={{ flex: 1, fontSize: 11, padding: '5px 4px' }} onClick={() => applyJump('PLUS_30D', '+30d')}>
                  +30d
                </button>
              </div>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
