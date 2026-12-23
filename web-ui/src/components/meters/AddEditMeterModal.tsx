import { useEffect, useState } from 'react';
import { X } from 'lucide-react';
import { api } from '../../api/client';
import { getMessages } from '../../i18n';
import { useAppStore } from '../../store/useAppStore';

export function AddEditMeterModal() {
  const { lang, meterModalOpen, editingMeter, channels, templates, closeMeterModal, refreshAll, selectMeter, notify } = useAppStore();
  const t = getMessages(lang);
  const isZh = lang === 'zh-CN';

  const [logicalAddr, setLogicalAddr] = useState('');
  const [name, setName] = useState('');
  const [channelId, setChannelId] = useState('');
  const [templateId, setTemplateId] = useState('STD_LLS');
  const [serverSap, setServerSap] = useState(1);
  const [llsPassword, setLlsPassword] = useState('12345678');
  const [autoOnline, setAutoOnline] = useState(false);

  useEffect(() => {
    if (!meterModalOpen) return;
    if (editingMeter) {
      setLogicalAddr(editingMeter.config.logicalAddr);
      setName(editingMeter.config.name || '');
      setChannelId(editingMeter.config.channelId);
      setTemplateId(editingMeter.config.templateId);
      setServerSap(editingMeter.config.profile?.serverSap ?? 1);
      setLlsPassword(editingMeter.config.profile?.llsPassword ?? '');
      setAutoOnline(editingMeter.config.autoOnline);
    } else {
      setLogicalAddr(`1000000${Math.floor(Math.random() * 89 + 10)}`);
      setName('Virtual Meter');
      setChannelId(channels[0]?.config.id || 'ch-local-listener');
      setTemplateId('STD_LLS');
      setServerSap(Math.max(1, channels.length + Math.floor(Math.random() * 10 + 4)));
      setLlsPassword('12345678');
      setAutoOnline(false);
    }
  }, [meterModalOpen, editingMeter, channels]);

  if (!meterModalOpen) return null;

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    try {
      const tpl = templates.find((x) => x.templateId === templateId);
      const profile = { ...(tpl || {}), serverSap: Number(serverSap), llsPassword };
      if (editingMeter) {
        await api.updateMeter(editingMeter.config.id, { name, channelId, templateId, autoOnline, profile });
      } else {
        const res = await api.createMeter({ logicalAddr, name, channelId, templateId, autoOnline, profile });
        selectMeter(res.config.logicalAddr);
      }
      await refreshAll();
      closeMeterModal();
    } catch (err: any) {
      notify(err.message);
    }
  };

  return (
    <div
      style={{ position: 'fixed', inset: 0, background: 'var(--mt-overlay)', zIndex: 60, display: 'grid', placeItems: 'center', padding: 16 }}
      onClick={closeMeterModal}
    >
      <form
        className="mt-card"
        style={{ width: '100%', maxWidth: 460, padding: 18, boxShadow: 'var(--mt-shadow-md)' }}
        onClick={(e) => e.stopPropagation()}
        onSubmit={submit}
      >
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 14 }}>
          <strong style={{ fontSize: 15 }}>{editingMeter ? `${t.edit}: ${editingMeter.config.logicalAddr}` : t.addMeter}</strong>
          <button type="button" className="mt-btn" style={{ padding: 4 }} onClick={closeMeterModal}><X size={15} /></button>
        </div>

        <div style={{ display: 'grid', gap: 10 }}>
          <label style={{ display: 'grid', gap: 4 }}>
            <span style={{ fontSize: 12, color: 'var(--mt-text-muted)' }}>{t.colAddr}</span>
            <input className="mt-input mt-mono" value={logicalAddr} disabled={!!editingMeter} onChange={(e) => setLogicalAddr(e.target.value)} required />
          </label>
          <label style={{ display: 'grid', gap: 4 }}>
            <span style={{ fontSize: 12, color: 'var(--mt-text-muted)' }}>{t.colName}</span>
            <input className="mt-input" value={name} onChange={(e) => setName(e.target.value)} />
          </label>
          <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 10 }}>
            <label style={{ display: 'grid', gap: 4 }}>
              <span style={{ fontSize: 12, color: 'var(--mt-text-muted)' }}>{t.navChannels}</span>
              <select className="mt-input" value={channelId} onChange={(e) => setChannelId(e.target.value)}>
                {channels.map((c) => <option key={c.config.id} value={c.config.id}>{c.config.name}</option>)}
              </select>
            </label>
            <label style={{ display: 'grid', gap: 4 }}>
              <span style={{ fontSize: 12, color: 'var(--mt-text-muted)' }}>{isZh ? '规约模板' : 'Template'}</span>
              <select className="mt-input" value={templateId} onChange={(e) => setTemplateId(e.target.value)}>
                {templates.map((tp) => <option key={tp.templateId} value={tp.templateId}>{tp.templateId}</option>)}
              </select>
            </label>
          </div>
          <div style={{ display: 'grid', gridTemplateColumns: '110px 1fr', gap: 10 }}>
            <label style={{ display: 'grid', gap: 4 }}>
              <span style={{ fontSize: 12, color: 'var(--mt-text-muted)' }}>{isZh ? '服务端 SAP' : 'Server SAP'}</span>
              <input className="mt-input mt-mono" type="number" min={1} max={65535} value={serverSap} onChange={(e) => setServerSap(Number(e.target.value))} />
            </label>
            <label style={{ display: 'grid', gap: 4 }}>
              <span style={{ fontSize: 12, color: 'var(--mt-text-muted)' }}>{isZh ? 'LLS 认证密码' : 'LLS Password'}</span>
              <input className="mt-input mt-mono" value={llsPassword} onChange={(e) => setLlsPassword(e.target.value)} />
            </label>
          </div>
          <label style={{ display: 'flex', alignItems: 'center', gap: 7, fontSize: 12.5, cursor: 'pointer' }}>
            <input type="checkbox" checked={autoOnline} onChange={(e) => setAutoOnline(e.target.checked)} />
            <span>{isZh ? '创建后自动上线（主动 TCP 连接主站）' : 'Auto Online (Outbound TCP)'}</span>
          </label>
        </div>

        <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 8, marginTop: 16 }}>
          <button type="button" className="mt-btn" onClick={closeMeterModal}>{t.cancel}</button>
          <button type="submit" className="mt-btn mt-btn-primary">{t.save}</button>
        </div>
      </form>
    </div>
  );
}
