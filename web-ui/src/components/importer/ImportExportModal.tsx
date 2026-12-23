import { useEffect, useState } from 'react';
import { Download, FolderGit2, Save, Trash2, Upload, X } from 'lucide-react';
import { api } from '../../api/client';
import { getMessages } from '../../i18n';
import { useAppStore } from '../../store/useAppStore';
import type { CatalogItem, CsvPreviewResult, WorkspaceProfileMeta } from '../../types';

type ImpTab = 'paste' | 'csv' | 'bundle' | 'catalog';

const SAMPLE_CSV = `logical_addr,name,channel_id,template_id,persona,base_kwh,dcu_addr
400000001,Imported Residential #1,ch-local-listener,STD_NONE,RESIDENTIAL,142.50,
400000002,Imported PLC Sub #1,,STD_LLS,RESIDENTIAL_PV,88.10,DCU-90001`;

export function ImportExportModal() {
  const { lang, importModalOpen, channels, templates, setImportModalOpen, refreshAll, notify, openConfirm } = useAppStore();
  const t = getMessages(lang);
  const isZh = lang === 'zh-CN';

  const [tab, setTab] = useState<ImpTab>('paste');
  const [pasteText, setPasteText] = useState('500000001\n500000002\n500000003');
  const [channelId, setChannelId] = useState('ch-local-listener');
  const [templateId, setTemplateId] = useState('STD_LLS');

  const [csvText, setCsvText] = useState(SAMPLE_CSV);
  const [preview, setPreview] = useState<CsvPreviewResult | null>(null);
  const [bundleMode, setBundleMode] = useState<'MERGE' | 'REPLACE'>('MERGE');
  const [customList, setCustomList] = useState<CatalogItem[]>([]);
  const [catalogJson, setCatalogJson] = useState('');
  const [profiles, setProfiles] = useState<WorkspaceProfileMeta[]>([]);
  const [profileName, setProfileName] = useState('dev-workspace');

  useEffect(() => {
    if (importModalOpen) {
      setChannelId(channels[0]?.config.id || 'ch-local-listener');
      api.customItems().then(setCustomList).catch(() => {});
      api.listWorkspaceProfiles().then(setProfiles).catch(() => {});
    }
  }, [importModalOpen, channels]);

  if (!importModalOpen) return null;

  const close = () => setImportModalOpen(false);

  const handlePasteCommit = async () => {
    try {
      const r = await api.quickPaste({ rawText: pasteText, channelId, templateId, personaMode: 'RANDOM', autoOnline: false });
      notify(`Created ${r.createdCount} meters (skipped ${r.skippedExisting})`);
      await refreshAll();
      close();
    } catch (e: any) {
      notify(e.message);
    }
  };

  const handleCsvPreview = async () => {
    try {
      setPreview(await api.csvPreview(csvText, channelId, templateId));
    } catch (e: any) {
      notify(e.message);
    }
  };

  const handleCsvCommit = async () => {
    try {
      const r = await api.csvCommit(csvText, channelId, templateId);
      notify(`CSV done: +${r.created} / ~${r.updated} / DCU=${r.dcuChildrenBound}`);
      await refreshAll();
      close();
    } catch (e: any) {
      notify(e.message);
    }
  };

  const handleExportBundle = async () => {
    const bundle = await api.exportBundle();
    const blob = new Blob([JSON.stringify(bundle, null, 2)], { type: 'application/json' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `workspace-${new Date().toISOString().slice(0, 10)}.metertwin.json`;
    a.click();
    URL.revokeObjectURL(url);
    notify('Exported .metertwin.json bundle');
  };

  const handleImportBundleFile = async (file?: File) => {
    if (!file) return;
    try {
      const parsed = JSON.parse(await file.text());
      const doImport = async () => {
        const res = await api.importBundle(parsed, bundleMode);
        notify(`Bundle imported (${res.mode}): ${res.metersImported} meters, ${res.dcusImported} DCUs`);
        await refreshAll();
        close();
      };
      if (bundleMode === 'REPLACE') {
        openConfirm({
          title: isZh ? '确认全量覆盖当前沙盘？' : 'Replace Entire Workspace?',
          message: isZh
            ? '全量覆盖 (Replace) 将清空本地 SQLite 中现有的全部通道、电表、集中器与仿真规则，并替换为所选工程包内容。'
            : 'Replace mode will permanently wipe all existing channels, meters, DCUs, and overrides in local SQLite before importing.',
          detail: file.name,
          confirmLabel: isZh ? '确认覆盖导入' : 'Replace Workspace',
          danger: true,
          onConfirm: doImport,
        });
        return;
      }
      await doImport();
    } catch (e: any) {
      notify(e.message);
    }
  };

  const handleImportCatalog = async () => {
    try {
      const arr = JSON.parse(catalogJson);
      const res = await api.batchCustomItems(Array.isArray(arr) ? arr : [arr]);
      notify(`Imported ${res.imported} custom catalog items`);
      setCatalogJson('');
      setCustomList(await api.customItems());
    } catch (e: any) {
      notify(e.message);
    }
  };

  return (
    <div
      style={{ position: 'fixed', inset: 0, background: 'var(--mt-overlay)', zIndex: 65, display: 'grid', placeItems: 'center', padding: 16 }}
      onClick={close}
    >
      <div
        className="mt-card"
        style={{ width: '100%', maxWidth: 740, maxHeight: '85vh', display: 'flex', flexDirection: 'column', overflow: 'hidden', boxShadow: 'var(--mt-shadow-md)' }}
        onClick={(e) => e.stopPropagation()}
      >
        <div style={{ padding: '12px 16px', borderBottom: '1px solid var(--mt-border)', display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
          <strong style={{ fontSize: 15 }}>{t.impTitle}</strong>
          <button className="mt-btn" style={{ padding: 4 }} onClick={close}><X size={15} /></button>
        </div>

        <div style={{ display: 'flex', borderBottom: '1px solid var(--mt-border)', background: 'var(--mt-surface-2)' }}>
          {[
            { id: 'paste', label: t.impPaste },
            { id: 'csv', label: t.impCsv },
            { id: 'bundle', label: t.impBundle },
            { id: 'catalog', label: t.impCatalog },
          ].map((tb) => (
            <button
              key={tb.id}
              onClick={() => setTab(tb.id as ImpTab)}
              style={{
                flex: 1,
                border: 'none',
                borderBottom: tab === tb.id ? '2px solid var(--mt-accent)' : '2px solid transparent',
                background: tab === tb.id ? 'var(--mt-surface)' : 'transparent',
                color: tab === tb.id ? 'var(--mt-accent)' : 'var(--mt-text-muted)',
                padding: '9px 8px',
                fontWeight: 600,
                fontSize: 12,
                cursor: 'pointer',
              }}
            >
              {tb.label}
            </button>
          ))}
        </div>

        <div className="mt-scroll" style={{ padding: 16, overflow: 'auto', display: 'grid', gap: 12 }}>
          {tab === 'paste' && (
            <>
              <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 8 }}>
                <select className="mt-input" value={channelId} onChange={(e) => setChannelId(e.target.value)}>
                  {channels.map((c) => <option key={c.config.id} value={c.config.id}>{c.config.name}</option>)}
                </select>
                <select className="mt-input" value={templateId} onChange={(e) => setTemplateId(e.target.value)}>
                  {templates.map((tp) => <option key={tp.templateId} value={tp.templateId}>{tp.templateId}</option>)}
                </select>
              </div>
              <textarea className="mt-input mt-mono" rows={6} value={pasteText} onChange={(e) => setPasteText(e.target.value)} />
              <div style={{ display: 'flex', justifyContent: 'flex-end' }}>
                <button className="mt-btn mt-btn-primary" onClick={handlePasteCommit}>{t.impCommit}</button>
              </div>
            </>
          )}

          {tab === 'csv' && (
            <>
              <textarea className="mt-input mt-mono" rows={5} value={csvText} onChange={(e) => setCsvText(e.target.value)} />
              <div style={{ display: 'flex', gap: 8, alignItems: 'center' }}>
                <input
                  type="file"
                  accept=".csv,.txt"
                  onChange={async (e) => {
                    const f = e.target.files?.[0];
                    if (f) setCsvText(await f.text());
                  }}
                />
                <div style={{ marginLeft: 'auto', display: 'flex', gap: 6 }}>
                  <button className="mt-btn" onClick={handleCsvPreview}>{t.impPreview}</button>
                  <button className="mt-btn mt-btn-primary" onClick={handleCsvCommit}>{t.impCommit}</button>
                </div>
              </div>
              {preview && (
                <div className="mt-subcard" style={{ padding: 10 }}>
                  <div style={{ display: 'flex', gap: 8, marginBottom: 8 }}>
                    <span className="mt-pill mt-pill-ok">+{preview.toCreate} {isZh ? '新增' : 'Create'}</span>
                    <span className="mt-pill mt-pill-accent">~{preview.toUpdate} {isZh ? '更新' : 'Update'}</span>
                    <span className="mt-pill mt-pill-warn">{preview.dcusAffected} DCU</span>
                  </div>
                  <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: 11.5 }}>
                    <tbody>
                      {preview.rows.map((r) => (
                        <tr key={r.lineNum} style={{ borderTop: '1px solid var(--mt-border)' }}>
                          <td className="mt-mono" style={{ padding: '4px 6px' }}>{r.logicalAddr}</td>
                          <td style={{ padding: '4px 6px' }}>{r.name}</td>
                          <td className="mt-mono" style={{ padding: '4px 6px' }}>{r.dcuAddr || r.channelId}</td>
                          <td style={{ padding: '4px 6px' }}><span className="mt-pill mt-pill-neutral">{r.action}</span></td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </>
          )}

          {tab === 'bundle' && (
            <div style={{ display: 'grid', gap: 12 }}>
              {/* Local Multi-Workspace Profiles */}
              <div className="mt-subcard" style={{ padding: 14, display: 'grid', gap: 10 }}>
                <div style={{ display: 'flex', alignItems: 'center', gap: 7 }}>
                  <FolderGit2 size={15} style={{ color: 'var(--mt-accent)' }} />
                  <strong>{isZh ? '多工作区 / 沙盘快照一键切换' : 'Multi-Workspace Snapshot Switcher'}</strong>
                </div>
                <div style={{ display: 'flex', gap: 7 }}>
                  <input
                    className="mt-input mt-mono"
                    style={{ flex: 1 }}
                    value={profileName}
                    onChange={(e) => setProfileName(e.target.value)}
                    placeholder={isZh ? '输入工作区名称，如 qa-regression' : 'Workspace name (e.g. qa-regression)'}
                  />
                  <button
                    className="mt-btn mt-btn-primary"
                    onClick={async () => {
                      try {
                        await api.saveWorkspaceProfile(profileName);
                        setProfiles(await api.listWorkspaceProfiles());
                        notify(isZh ? `已保存工作区快照「${profileName}」` : `Saved workspace "${profileName}"`);
                      } catch (e: any) {
                        notify(e.message);
                      }
                    }}
                  >
                    <Save size={13} /> {isZh ? '保存当前快照' : 'Save Snapshot'}
                  </button>
                </div>
                {profiles.length > 0 && (
                  <div style={{ display: 'grid', gap: 5 }}>
                    {profiles.map((pf) => (
                      <div
                        key={pf.name}
                        style={{
                          display: 'flex',
                          justifyContent: 'space-between',
                          alignItems: 'center',
                          gap: 8,
                          padding: '7px 10px',
                          borderRadius: 8,
                          background: 'var(--mt-surface)',
                          border: '1px solid var(--mt-border)',
                        }}
                      >
                        <div style={{ minWidth: 0 }}>
                          <div className="mt-mono" style={{ fontWeight: 700, fontSize: 12.5 }}>{pf.name}</div>
                          <div className="mt-mono" style={{ fontSize: 11, color: 'var(--mt-text-subtle)' }}>
                            {pf.updatedAtIso} · {pf.channelCount} ch / {pf.meterCount} meters / {pf.dcuCount} DCUs · {(pf.sizeBytes / 1024).toFixed(1)} KB
                          </div>
                        </div>
                        <div style={{ display: 'flex', gap: 5, flexShrink: 0 }}>
                          <button
                            className="mt-btn mt-btn-connect"
                            style={{ padding: '3px 9px', fontSize: 11.5 }}
                            onClick={() =>
                              openConfirm({
                                title: isZh ? `切换至工作区「${pf.name}」？` : `Switch to Workspace "${pf.name}"?`,
                                message: isZh
                                  ? '切换前会自动将当前沙盘备份到 _auto_before_switch，随后加载目标快照并替换当前 SQLite 数据。'
                                  : 'Current state will be auto-backed up to _auto_before_switch before loading this snapshot.',
                                detail: `${pf.name} (${pf.meterCount} meters, ${pf.dcuCount} DCUs)`,
                                confirmLabel: isZh ? '确认切换' : 'Switch Now',
                                danger: false,
                                onConfirm: async () => {
                                  await api.loadWorkspaceProfile(pf.name);
                                  await refreshAll();
                                  notify(isZh ? `已切换至工作区「${pf.name}」` : `Loaded workspace "${pf.name}"`);
                                  close();
                                },
                              })
                            }
                          >
                            {isZh ? '一键切换' : 'Load'}
                          </button>
                          <button
                            className="mt-btn"
                            style={{ padding: '3px 6px', color: 'var(--mt-text-subtle)' }}
                            onClick={() =>
                              openConfirm({
                                title: isZh ? '删除工作区快照' : 'Delete Workspace Snapshot',
                                message: isZh ? `确认永久删除本地快照文件 ${pf.name}.metertwin.json？` : `Delete snapshot ${pf.name}.metertwin.json?`,
                                confirmLabel: isZh ? '确认删除' : 'Delete',
                                danger: true,
                                onConfirm: async () => {
                                  await api.deleteWorkspaceProfile(pf.name);
                                  setProfiles(await api.listWorkspaceProfiles());
                                },
                              })
                            }
                          >
                            <Trash2 size={12} />
                          </button>
                        </div>
                      </div>
                    ))}
                  </div>
                )}
              </div>

              <div className="mt-subcard" style={{ padding: 14, display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
                <div>
                  <strong>{t.impExportBundle}</strong>
                  <div style={{ fontSize: 11.5, color: 'var(--mt-text-subtle)' }}>channels + meters + dcus + simStates + customCatalog</div>
                </div>
                <button className="mt-btn mt-btn-primary" onClick={handleExportBundle}>
                  <Download size={14} /> {isZh ? '下载 JSON 工程包' : 'Download JSON'}
                </button>
              </div>
              <div className="mt-subcard" style={{ padding: 14, display: 'grid', gap: 10 }}>
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
                  <strong>{t.impImportBundle}</strong>
                  <select className="mt-input" value={bundleMode} onChange={(e) => setBundleMode(e.target.value as any)}>
                    <option value="MERGE">{t.impMerge}</option>
                    <option value="REPLACE">{t.impReplace}</option>
                  </select>
                </div>
                <label className="mt-btn" style={{ justifyContent: 'center', padding: 14, borderStyle: 'dashed', cursor: 'pointer' }}>
                  <Upload size={15} /> {isZh ? '选择本地 .metertwin.json 文件' : 'Choose .metertwin.json'}
                  <input type="file" accept=".json" hidden onChange={(e) => handleImportBundleFile(e.target.files?.[0])} />
                </label>
              </div>
            </div>
          )}

          {tab === 'catalog' && (
            <>
              <textarea
                className="mt-input mt-mono"
                rows={4}
                placeholder='[{"protocol":"DLMS_COSEM","code":"0.0.128.20.1.255","nameZh":"信噪比","nameEn":"SNR","category":"instantaneous","classId":3,"dataType":"long_unsigned"}]'
                value={catalogJson}
                onChange={(e) => setCatalogJson(e.target.value)}
              />
              <div style={{ display: 'flex', justifyContent: 'flex-end' }}>
                <button className="mt-btn mt-btn-primary" onClick={handleImportCatalog}>{t.impCommit}</button>
              </div>
              <div className="mt-subcard" style={{ padding: 10 }}>
                <strong style={{ fontSize: 12 }}>{isZh ? `已导入自定义词条 (${customList.length})` : `Custom Items (${customList.length})`}</strong>
                {customList.map((it) => (
                  <div key={it.protocol + it.code} style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', padding: '5px 0', borderTop: '1px solid var(--mt-border)', fontSize: 12 }}>
                    <span className="mt-mono">{it.protocol} · <strong>{it.code}</strong> — {lang === 'zh-CN' ? it.nameZh : it.nameEn}</span>
                    <button
                      className="mt-btn mt-btn-danger"
                      style={{ padding: '2px 6px' }}
                      onClick={() => api.deleteCustomItem(it.protocol, it.code).then(async () => setCustomList(await api.customItems()))}
                    >
                      <Trash2 size={11} />
                    </button>
                  </div>
                ))}
              </div>
            </>
          )}
        </div>
      </div>
    </div>
  );
}
