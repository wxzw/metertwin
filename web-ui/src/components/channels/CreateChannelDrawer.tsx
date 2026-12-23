import { useState } from 'react';
import { Plus, X } from 'lucide-react';
import { api } from '../../api/client';
import { getMessages } from '../../i18n';
import { useAppStore } from '../../store/useAppStore';
import type { ChannelConfig } from '../../types';

interface Props {
  open: boolean;
  onClose: () => void;
}

export function CreateChannelDrawer({ open, onClose }: Props) {
  const { lang, refreshAll, selectChannel, notify } = useAppStore();
  const t = getMessages(lang);
  const isZh = lang === 'zh-CN';

  const [form, setForm] = useState<ChannelConfig>({
    name: '',
    mode: 'INBOUND_SERVER',
    host: '0.0.0.0',
    port: 4061,
    protocolFamily: 'DLMS_COSEM',
    inboundRouting: 'BY_SERVER_SAP_OR_DEFAULT',
    autoStart: false,
    dialect: {
      framing: 'DLMS_WRAPPER',
      loginType: 'NONE',
      heartbeatType: 'NONE',
      loginTemplate: '',
      heartbeatTemplate: '',
    },
  });

  if (!open) return null;

  const handleSave = async (e: React.FormEvent) => {
    e.preventDefault();
    const payload: ChannelConfig = {
      ...form,
      name: form.name.trim() || `DLMS Port ${form.port}`,
    };
    try {
      const saved = await api.saveChannel(payload);
      await refreshAll();
      if (saved?.config?.id) selectChannel(saved.config.id);
      notify(isZh ? `通道「${payload.name}」已创建` : `Channel "${payload.name}" created`);
      setForm((prev) => ({ ...prev, name: '', port: prev.port + 1 }));
      onClose();
    } catch (err: any) {
      notify(err.message);
    }
  };

  return (
    <div className="mt-drawer-backdrop" onClick={onClose}>
      <div className="mt-drawer" onClick={(e) => e.stopPropagation()}>
        <div style={{ padding: '14px 16px', borderBottom: '1px solid var(--mt-border)', display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
          <strong style={{ fontSize: 'var(--mt-fs-md)' }}>{isZh ? '新建通道' : 'New Channel'}</strong>
          <button type="button" className="mt-icon-btn" onClick={onClose}>
            <X size={15} />
          </button>
        </div>

        <form onSubmit={handleSave} className="mt-scroll" style={{ padding: 16, display: 'flex', flexDirection: 'column', gap: 14, flex: 1, overflowY: 'auto' }}>
          <label style={{ display: 'grid', gap: 5 }}>
            <span style={{ fontSize: 12, fontWeight: 500, color: 'var(--mt-text-muted)' }}>{isZh ? '通道名称' : 'Channel Name'}</span>
            <input
              className="mt-input"
              value={form.name}
              onChange={(e) => setForm({ ...form, name: e.target.value })}
              placeholder={isZh ? '例如：Local DLMS Port 4061' : 'Local DLMS Port 4061'}
              required
            />
          </label>

          <label style={{ display: 'grid', gap: 5 }}>
            <span style={{ fontSize: 12, fontWeight: 500, color: 'var(--mt-text-muted)' }}>{isZh ? '通信模式' : 'Channel Mode'}</span>
            <select
              className="mt-input"
              value={form.mode}
              onChange={(e) => setForm({ ...form, mode: e.target.value as any })}
            >
              <option value="INBOUND_SERVER">{t.modeInbound}</option>
              <option value="OUTBOUND_CLIENT">{t.modeOutbound}</option>
            </select>
          </label>

          <div style={{ display: 'grid', gridTemplateColumns: '1.4fr 1fr', gap: 10 }}>
            <label style={{ display: 'grid', gap: 5 }}>
              <span style={{ fontSize: 12, fontWeight: 500, color: 'var(--mt-text-muted)' }}>
                {form.mode === 'INBOUND_SERVER' ? (isZh ? '监听地址 (Host)' : 'Bind Host') : (isZh ? '目标主站 IP' : 'Target Host')}
              </span>
              <input
                className="mt-input mt-mono"
                value={form.host}
                onChange={(e) => setForm({ ...form, host: e.target.value })}
                placeholder="0.0.0.0"
                required
              />
            </label>
            <label style={{ display: 'grid', gap: 5 }}>
              <span style={{ fontSize: 12, fontWeight: 500, color: 'var(--mt-text-muted)' }}>{isZh ? '端口号 (Port)' : 'Port'}</span>
              <input
                className="mt-input mt-mono"
                type="number"
                value={form.port}
                onChange={(e) => setForm({ ...form, port: Number(e.target.value) })}
                min={1}
                max={65535}
                required
              />
            </label>
          </div>

          <label style={{ display: 'grid', gap: 5 }}>
            <span style={{ fontSize: 12, fontWeight: 500, color: 'var(--mt-text-muted)' }}>{isZh ? '规约协议族' : 'Protocol Family'}</span>
            <select
              className="mt-input"
              value={form.protocolFamily}
              onChange={(e) => setForm({ ...form, protocolFamily: e.target.value as any })}
            >
              <option value="DLMS_COSEM">DLMS / COSEM</option>
              <option value="EDMI_CMD">EDMI Mini-E</option>
              <option value="ANSI_C12">ANSI C12</option>
            </select>
          </label>

          <label style={{ display: 'grid', gap: 5 }}>
            <span style={{ fontSize: 12, fontWeight: 500, color: 'var(--mt-text-muted)' }}>{isZh ? '登录与心跳方言' : 'Login & Heartbeat Dialect'}</span>
            <select
              className="mt-input"
              value={form.dialect?.loginType || 'NONE'}
              onChange={(e) =>
                setForm({
                  ...form,
                  dialect: { ...form.dialect!, loginType: e.target.value as any, heartbeatType: e.target.value as any },
                })
              }
            >
              <option value="NONE">{isZh ? '标准无头 (Standard)' : 'Standard (None)'}</option>
              <option value="DLMS_DATA_NOTIFICATION">{isZh ? 'DLMS DataNotification (0x0F)' : 'DLMS DataNotification'}</option>
              <option value="ASCII_TEMPLATE">{isZh ? 'ASCII 自定义模板' : 'ASCII Template'}</option>
              <option value="CUSTOM_HEX_TEMPLATE">{isZh ? '自定义 Hex 帧模板' : 'Custom Hex Template'}</option>
            </select>
          </label>

          {(form.dialect?.loginType === 'ASCII_TEMPLATE' || form.dialect?.loginType === 'CUSTOM_HEX_TEMPLATE') && (
            <div style={{ display: 'grid', gap: 10, padding: 10, background: 'var(--mt-surface-2)', border: '1px solid var(--mt-border)', borderRadius: 6 }}>
              <label style={{ display: 'grid', gap: 4 }}>
                <span style={{ fontSize: 11.5, color: 'var(--mt-text-muted)' }}>{isZh ? '登录帧模板' : 'Login Frame Template'}</span>
                <input
                  className="mt-input mt-mono"
                  placeholder={form.dialect.loginType === 'ASCII_TEMPLATE' ? 'LOGIN:{ADDR}\\r\\n' : '00 01 00 01 00 01 {ADDR_LEN_HEX} DD {ADDR_HEX}'}
                  value={form.dialect.loginTemplate || ''}
                  onChange={(e) => setForm({ ...form, dialect: { ...form.dialect!, loginTemplate: e.target.value } })}
                />
              </label>
              <label style={{ display: 'grid', gap: 4 }}>
                <span style={{ fontSize: 11.5, color: 'var(--mt-text-muted)' }}>{isZh ? '心跳帧模板' : 'Heartbeat Frame Template'}</span>
                <input
                  className="mt-input mt-mono"
                  placeholder={form.dialect.loginType === 'ASCII_TEMPLATE' ? 'HB:{ADDR}\\r\\n' : '00 01 00 01 00 01 {ADDR_LEN_HEX} DA {ADDR_HEX}'}
                  value={form.dialect.heartbeatTemplate || ''}
                  onChange={(e) => setForm({ ...form, dialect: { ...form.dialect!, heartbeatTemplate: e.target.value } })}
                />
              </label>
            </div>
          )}

          <div style={{ marginTop: 'auto', display: 'flex', justifyContent: 'flex-end', gap: 8, paddingTop: 12, borderTop: '1px solid var(--mt-border)' }}>
            <button type="button" className="mt-btn" onClick={onClose}>{isZh ? '取消' : 'Cancel'}</button>
            <button type="submit" className="mt-btn mt-btn-primary">
              <Plus size={13} /> {isZh ? '创建通道' : 'Create Channel'}
            </button>
          </div>
        </form>
      </div>
    </div>
  );
}
