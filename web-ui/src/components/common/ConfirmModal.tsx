import { useState } from 'react';
import { AlertTriangle, X } from 'lucide-react';
import { getMessages } from '../../i18n';
import { useAppStore } from '../../store/useAppStore';

export function ConfirmModal() {
  const { lang, confirmDialog, closeConfirm, notify } = useAppStore();
  const t = getMessages(lang);
  const isZh = lang === 'zh-CN';
  const [busy, setBusy] = useState(false);

  if (!confirmDialog) return null;

  const handleConfirm = async () => {
    setBusy(true);
    try {
      await confirmDialog.onConfirm();
      closeConfirm();
    } catch (e: any) {
      notify(e?.message || (isZh ? '操作失败' : 'Action failed'));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div
      style={{
        position: 'fixed',
        inset: 0,
        background: 'var(--mt-overlay)',
        zIndex: 85,
        display: 'grid',
        placeItems: 'center',
        padding: 16,
      }}
      onClick={() => !busy && closeConfirm()}
    >
      <div
        className="mt-card mt-animate-in"
        style={{
          width: '100%',
          maxWidth: 420,
          padding: 18,
          boxShadow: 'var(--mt-shadow-md)',
          borderColor: confirmDialog.danger ? 'color-mix(in srgb, var(--mt-err) 45%, var(--mt-border))' : 'var(--mt-border)',
        }}
        onClick={(e) => e.stopPropagation()}
      >
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', gap: 10 }}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 9 }}>
            <div
              style={{
                width: 32,
                height: 32,
                borderRadius: 9,
                display: 'grid',
                placeItems: 'center',
                flexShrink: 0,
                background: confirmDialog.danger ? 'var(--mt-err-soft)' : 'var(--mt-warn-soft)',
                color: confirmDialog.danger ? 'var(--mt-err)' : 'var(--mt-warn)',
              }}
            >
              <AlertTriangle size={16} />
            </div>
            <strong style={{ fontSize: 14.5, lineHeight: 1.3 }}>{confirmDialog.title}</strong>
          </div>
          <button className="mt-btn" style={{ padding: 4 }} disabled={busy} onClick={closeConfirm}>
            <X size={14} />
          </button>
        </div>

        <p style={{ margin: '12px 0 0', fontSize: 12.5, lineHeight: 1.55, color: 'var(--mt-text-muted)' }}>
          {confirmDialog.message}
        </p>

        {confirmDialog.detail && (
          <div
            className="mt-mono"
            style={{
              marginTop: 10,
              padding: '8px 10px',
              borderRadius: 8,
              background: 'var(--mt-surface-2)',
              border: '1px solid var(--mt-border)',
              fontSize: 11.5,
              color: 'var(--mt-text)',
              wordBreak: 'break-all',
            }}
          >
            {confirmDialog.detail}
          </div>
        )}

        <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 8, marginTop: 16 }}>
          <button className="mt-btn" disabled={busy} onClick={closeConfirm}>
            {t.cancel}
          </button>
          <button
            className={`mt-btn ${confirmDialog.danger ? 'mt-btn-danger' : 'mt-btn-primary'}`}
            disabled={busy}
            onClick={handleConfirm}
          >
            {busy ? (isZh ? '处理中...' : 'Processing...') : confirmDialog.confirmLabel || (isZh ? '确认删除' : 'Confirm Delete')}
          </button>
        </div>
      </div>
    </div>
  );
}
