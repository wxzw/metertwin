import { Check, Copy, Download, Play, Rocket, X } from 'lucide-react';
import { useState } from 'react';
import { api } from '../../api/client';
import { useAppStore } from '../../store/useAppStore';

export function QuickstartModal({ open, onClose }: { open: boolean; onClose: () => void }) {
  const { lang, channels, meters, selectedAddr, refreshAll, notify } = useAppStore();
  const isZh = lang === 'zh-CN';
  const [copied, setCopied] = useState(false);

  if (!open) return null;

  const inboundCh = channels.find((c) => c.config.mode === 'INBOUND_SERVER');
  const meter = meters.find((m) => m.config.logicalAddr === selectedAddr) || meters[0];
  const port = inboundCh?.boundPort || inboundCh?.config.port || 4059;
  const serverSap = meter?.config.profile?.serverSap ?? 1;
  const auth = meter?.config.profile?.authLevel || 'NONE';
  const llsPwd = meter?.config.profile?.llsPassword || '12345678';
  const addr = meter?.config.logicalAddr || '100000001';

  const summaryText = `Host: 127.0.0.1\nPort: ${port}\nInterface: WRAPPER\nClient SAP: 16\nServer SAP: ${serverSap}\nAuthentication: ${auth}\nPassword: ${llsPwd}\nLogical Addr: ${addr}`;

  const copySummary = async () => {
    await navigator.clipboard.writeText(summaryText);
    setCopied(true);
    notify(isZh ? '连接参数已复制到剪贴板' : 'Connection parameters copied');
    window.setTimeout(() => setCopied(false), 1800);
  };

  const downloadGxc = () => {
    const authNum = auth === 'HLS_GMAC' ? 5 : auth === 'LLS' ? 1 : 0;
    const gxcXml = `<?xml version="1.0" encoding="utf-8"?>
<GXDLMSDevice xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
  <Name>MeterTwin-${addr}</Name>
  <MediaType>Gurux.Net.GXNet</MediaType>
  <MediaSettings>&lt;Port&gt;${port}&lt;/Port&gt;&lt;Host&gt;127.0.0.1&lt;/Host&gt;&lt;Protocol&gt;1&lt;/Protocol&gt;</MediaSettings>
  <InterfaceType>1</InterfaceType>
  <UseLogicalNameReferencing>true</UseLogicalNameReferencing>
  <ClientAddress>16</ClientAddress>
  <PhysicalAddress>${serverSap}</PhysicalAddress>
  <LogicalAddress>0</LogicalAddress>
  <Authentication>${authNum}</Authentication>
  <Password>${auth === 'LLS' ? llsPwd : ''}</Password>
  <WaitTime>10</WaitTime>
</GXDLMSDevice>
`;
    const blob = new Blob([gxcXml], { type: 'application/xml' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `metertwin-${addr}.gxc`;
    a.click();
    URL.revokeObjectURL(url);
    notify(isZh ? `已导出 GXDLMSDirector 工程文件 metertwin-${addr}.gxc` : `Exported metertwin-${addr}.gxc`);
  };

  return (
    <div
      style={{ position: 'fixed', inset: 0, background: 'var(--mt-overlay)', zIndex: 78, display: 'grid', placeItems: 'center', padding: 16 }}
      onClick={onClose}
    >
      <div
        className="mt-card mt-animate-in"
        style={{ width: '100%', maxWidth: 560, padding: 18, boxShadow: 'var(--mt-shadow-md)', display: 'grid', gap: 14 }}
        onClick={(e) => e.stopPropagation()}
      >
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
            <Rocket size={17} style={{ color: 'var(--mt-accent)' }} />
            <strong style={{ fontSize: 15 }}>
              {isZh ? '3 分钟快速接入向导 (GXDLMSDirector / HES)' : '3-Minute Quickstart (GXDLMSDirector / HES)'}
            </strong>
          </div>
          <button className="mt-btn" style={{ padding: 4 }} onClick={onClose}><X size={15} /></button>
        </div>

        <div className="mt-subcard" style={{ padding: 12, display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 10 }}>
          <div>
            <div style={{ fontWeight: 700, fontSize: 13 }}>
              {isZh ? `步骤 1：启动本地 DLMS TCP 监听端口 (${port})` : `Step 1: Start Local DLMS TCP Listener (${port})`}
            </div>
            <div style={{ fontSize: 11.5, color: 'var(--mt-text-subtle)', marginTop: 2 }}>
              {inboundCh?.listening
                ? (isZh ? `监听通道「${inboundCh.config.name}」已在 0.0.0.0:${port} 运行中` : `Channel "${inboundCh.config.name}" is listening on 0.0.0.0:${port}`)
                : (isZh ? '当前监听未启动，点击右侧按钮一键启动' : 'Listener is currently stopped. Click to start.')}
            </div>
          </div>
          {inboundCh && (
            <button
              className={`mt-btn ${inboundCh.listening ? 'mt-btn-ok' : 'mt-btn-primary'}`}
              disabled={inboundCh.listening}
              onClick={() => api.startChannel(inboundCh.config.id!).then(refreshAll)}
            >
              <Play size={12.5} />
              <span>{inboundCh.listening ? (isZh ? '已监听' : 'Listening') : (isZh ? '一键启动' : 'Start')}</span>
            </button>
          )}
        </div>

        <div className="mt-subcard" style={{ padding: 12, display: 'grid', gap: 9 }}>
          <div style={{ fontWeight: 700, fontSize: 13 }}>
            {isZh ? `步骤 2：一键导入 GXDLMSDirector 或配置主站参数 (${addr})` : `Step 2: Connect GXDLMSDirector or HES (${addr})`}
          </div>
          <pre
            className="mt-mono"
            style={{
              margin: 0,
              padding: '9px 11px',
              borderRadius: 8,
              background: 'var(--mt-surface)',
              border: '1px solid var(--mt-border)',
              fontSize: 11.5,
              lineHeight: 1.55,
            }}
          >
            {summaryText}
          </pre>
          <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
            <button className="mt-btn mt-btn-primary" onClick={downloadGxc}>
              <Download size={13.5} />
              <span>{isZh ? '一键导出 .gxc 工程文件' : 'Download .gxc Device File'}</span>
            </button>
            <button className="mt-btn" onClick={copySummary}>
              {copied ? <Check size={13.5} /> : <Copy size={13.5} />}
              <span>{isZh ? '复制连接参数' : 'Copy Parameters'}</span>
            </button>
          </div>
        </div>

        <div className="mt-subcard" style={{ padding: 12, fontSize: 12, color: 'var(--mt-text-muted)', lineHeight: 1.6 }}>
          <strong style={{ color: 'var(--mt-text)', display: 'block', marginBottom: 3 }}>
            {isZh ? '步骤 3：实时验证闭环' : 'Step 3: Live Closed-Loop Verification'}
          </strong>
          {isZh
            ? '连接成功后，在右侧仿真舱切换「指令台账」即可查看主站下发的拉合闸/对时/Token 记录，切换「覆写解码与抓包」可查看实时双向报文流。'
            : 'Once connected, open the "Commands" tab on the right cockpit to inspect incoming SET/ACTION diffs, or "Rules & Packet Lab" for live bidirectional frames.'}
        </div>
      </div>
    </div>
  );
}
