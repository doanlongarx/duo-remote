import React, { useEffect, useMemo, useState } from 'react';
import {
  Check,
  FolderOpen,
  Package,
  RefreshCw,
  Search,
  Send,
  Smartphone,
  X,
} from 'lucide-react';
import { InspectedAppPackageInfo, PeerInfo, RemoteAndroidAppItem } from '../types';

interface SendAppModalProps {
  peers: PeerInfo[];
  selectedTargetIds: string[];
  onClose: () => void;
  onSendLocalAppPaths: (filePaths: string[], targetPeerIds: string[]) => void;
}

function fmtSize(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  if (bytes < 1024 * 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  return `${(bytes / (1024 * 1024 * 1024)).toFixed(2)} GB`;
}

export const SendAppModal: React.FC<SendAppModalProps> = ({
  peers,
  selectedTargetIds,
  onClose,
  onSendLocalAppPaths,
}) => {
  const androidPeers = useMemo(() => peers.filter((p) => p.os === 'android'), [peers]);
  const [tab, setTab] = useState<'local' | 'android'>('local');
  const [localPackages, setLocalPackages] = useState<InspectedAppPackageInfo[]>([]);
  const [sourcePeerId, setSourcePeerId] = useState<string>(androidPeers[0]?.peerId || '');
  const [includeSystem, setIncludeSystem] = useState(false);
  const [remoteApps, setRemoteApps] = useState<RemoteAndroidAppItem[]>([]);
  const [loadingRemote, setLoadingRemote] = useState(false);
  const [search, setSearch] = useState('');
  const [selectedPkgs, setSelectedPkgs] = useState<Set<string>>(new Set());
  const [extractFormat, setExtractFormat] = useState<'AUTO' | 'APK' | 'APKS' | 'XAPK' | 'APKM'>('AUTO');
  const [busyText, setBusyText] = useState('');
  const [errorText, setErrorText] = useState('');
  const [showGuide, setShowGuide] = useState(false);

  const effectiveTargets = useMemo(() => {
    if (selectedTargetIds.length > 0) return selectedTargetIds;
    return peers.map((p) => p.peerId);
  }, [peers, selectedTargetIds]);

  const sourcePeer = useMemo(
    () => androidPeers.find((p) => p.peerId === sourcePeerId) || androidPeers[0] || null,
    [androidPeers, sourcePeerId]
  );

  const loadRemoteApps = async (peerObj: PeerInfo | null, incSys: boolean) => {
    if (!peerObj || !window.duo?.listPeerInstalledApps) return;
    setLoadingRemote(true);
    setErrorText('');
    try {
      const res = await window.duo.listPeerInstalledApps(peerObj.remoteIp, peerObj.androidHttpPort || 19843, incSys);
      if (res.ok) {
        setRemoteApps(res.apps || []);
      } else {
        setRemoteApps([]);
        setErrorText(res.error || 'Không tải được danh sách App từ Android');
      }
    } catch (e) {
      setErrorText(e instanceof Error ? e.message : String(e));
    } finally {
      setLoadingRemote(false);
    }
  };

  useEffect(() => {
    if (tab === 'android' && sourcePeer) {
      void loadRemoteApps(sourcePeer, includeSystem);
    }
  }, [tab, sourcePeer?.peerId, includeSystem]);

  const filteredRemote = useMemo(() => {
    const q = search.trim().toLowerCase();
    if (!q) return remoteApps;
    return remoteApps.filter(
      (a) => a.appName.toLowerCase().includes(q) || a.packageName.toLowerCase().includes(q)
    );
  }, [remoteApps, search]);

  const handlePickLocalPackages = async () => {
    if (!window.duo?.pickAndInspectAppPackages) return;
    setErrorText('');
    const picked = await window.duo.pickAndInspectAppPackages();
    if (Array.isArray(picked) && picked.length > 0) {
      setLocalPackages((prev) => {
        const map = new Map(prev.map((x) => [x.filePath, x]));
        for (const item of picked) map.set(item.filePath, item);
        return Array.from(map.values());
      });
    }
  };

  const handleSendLocalNow = () => {
    if (localPackages.length === 0) return;
    if (effectiveTargets.length === 0) {
      setErrorText('Chưa có thiết bị DUO nào đang kết nối để gửi App.');
      return;
    }
    onSendLocalAppPaths(
      localPackages.map((p) => p.filePath),
      effectiveTargets
    );
    onClose();
  };

  const handleExtractFromAndroid = async () => {
    if (!sourcePeer || selectedPkgs.size === 0 || !window.duo?.pullAndSendPeerApp) return;
    const pkgs = Array.from(selectedPkgs);
    // Forward to other connected peers (excluding source Android), or save locally on PC if no other targets
    const relayTargets = effectiveTargets.filter((id) => id !== sourcePeer.peerId);
    setErrorText('');
    try {
      for (let i = 0; i < pkgs.length; i++) {
        const pkg = pkgs[i];
        const appObj = remoteApps.find((a) => a.packageName === pkg);
        setBusyText(`Đang trích xuất (${i + 1}/${pkgs.length}): ${appObj?.appName || pkg}...`);
        const res = await window.duo.pullAndSendPeerApp({
          sourceIp: sourcePeer.remoteIp,
          sourcePort: sourcePeer.androidHttpPort || 19843,
          packageName: pkg,
          format: extractFormat,
          targetPeerIds: relayTargets,
        });
        if (!res.ok) {
          setErrorText(res.error || `Trích xuất ${pkg} thất bại`);
          setBusyText('');
          return;
        }
      }
      setBusyText('');
      onClose();
    } catch (e) {
      setErrorText(e instanceof Error ? e.message : String(e));
      setBusyText('');
    }
  };

  return (
    <div
      style={{
        position: 'fixed',
        inset: 0,
        zIndex: 1400,
        background: 'rgba(11,11,11,0.58)',
        backdropFilter: 'blur(6px)',
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        padding: 18,
      }}
      onClick={() => {
        if (!busyText) onClose();
      }}
    >
      <div
        onClick={(e) => e.stopPropagation()}
        style={{
          width: 'min(680px, 95vw)',
          maxHeight: '86vh',
          background: 'var(--bg-surface)',
          color: 'var(--ink-primary)',
          border: '1px solid var(--border-hairline)',
          borderRadius: 22,
          padding: 20,
          boxShadow: '0 24px 64px rgba(0,0,0,0.34)',
          display: 'flex',
          flexDirection: 'column',
          gap: 12,
        }}
      >
        {/* Header */}
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10 }}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 9 }}>
            <Package size={18} color="var(--accent)" />
            <div>
              <div style={{ fontSize: 15, fontWeight: 700 }}>GỬI ỨNG DỤNG (APP)</div>
              <div style={{ fontSize: 11, color: 'var(--ink-secondary)' }}>
                Hỗ trợ đầy đủ APK · APKS · XAPK · APKM · AAB · Tự mở cài đặt trên máy nhận
              </div>
            </div>
          </div>
          <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
            <button
              type="button"
              className="btn-pill btn-light"
              style={{ height: 28, padding: '0 10px', fontSize: 11 }}
              onClick={() => setShowGuide((v) => !v)}
            >
              {showGuide ? 'Ẩn mô tả định dạng' : '5 định dạng App (?)'}
            </button>
            <button
              type="button"
              className="btn-pill btn-light"
              style={{ width: 30, height: 30, padding: 0, justifyContent: 'center' }}
              disabled={Boolean(busyText)}
              onClick={onClose}
            >
              <X size={14} />
            </button>
          </div>
        </div>

        {showGuide && (
          <div
            style={{
              padding: '9px 12px',
              borderRadius: 12,
              background: 'var(--bg-canvas)',
              border: '1px solid var(--border-hairline)',
              fontSize: 11,
              lineHeight: 1.5,
              color: 'var(--ink-secondary)',
            }}
          >
            <div><strong>• APK:</strong> File cài đặt đơn lẻ (ZIP), cài trực tiếp.</div>
            <div><strong>• APKS / APKM:</strong> Gói nhiều APK chia nhỏ (base + ngôn ngữ/DPI/CPU), DUO nạp đồng bộ qua PackageInstaller.</div>
            <div><strong>• XAPK:</strong> Gộp APK/Split kèm dữ liệu mở rộng OBB (game nặng).</div>
            <div><strong>• AAB:</strong> Gói nhà phát triển nộp Play Store (chưa ký, Android không cài trực tiếp — DUO sẽ kiểm tra & hướng dẫn).</div>
          </div>
        )}

        {/* Tabs */}
        <div className="segmented" style={{ alignSelf: 'flex-start' }}>
          <button className={tab === 'local' ? 'active' : ''} onClick={() => setTab('local')}>
            Bộ cài App trên PC ({localPackages.length})
          </button>
          <button
            className={tab === 'android' ? 'active' : ''}
            onClick={() => setTab('android')}
            disabled={androidPeers.length === 0}
          >
            Trích xuất từ Android ({androidPeers.length})
          </button>
        </div>

        {tab === 'local' ? (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 10, minHeight: 220, overflow: 'hidden' }}>
            <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8 }}>
              <button type="button" className="btn-pill btn-dark" style={{ height: 34, fontSize: 12 }} onClick={() => void handlePickLocalPackages()}>
                <FolderOpen size={14} />
                <span>Chọn file APK / APKS / XAPK / APKM / AAB</span>
              </button>
              {localPackages.length > 0 && (
                <button
                  type="button"
                  className="btn-pill btn-light"
                  style={{ height: 30, fontSize: 11 }}
                  onClick={() => setLocalPackages([])}
                >
                  Xóa danh sách
                </button>
              )}
            </div>

            <div style={{ flex: 1, overflowY: 'auto', display: 'flex', flexDirection: 'column', gap: 6 }}>
              {localPackages.length === 0 ? (
                <div
                  style={{
                    padding: 36,
                    textAlign: 'center',
                    borderRadius: 14,
                    border: '1px dashed var(--border-hairline)',
                    color: 'var(--ink-muted)',
                    fontSize: 12,
                  }}
                >
                  Chọn một hoặc nhiều gói cài đặt (.apk, .apks, .xapk, .apkm, .aab) trên máy tính để kiểm tra & gửi thẳng sang Android.
                </div>
              ) : (
                localPackages.map((pkg) => (
                  <div
                    key={pkg.filePath}
                    style={{
                      display: 'flex',
                      alignItems: 'center',
                      justifyContent: 'space-between',
                      gap: 10,
                      padding: '8px 11px',
                      borderRadius: 12,
                      background: 'var(--bg-canvas)',
                      border: `1px solid ${pkg.installableDirectly ? 'var(--border-hairline)' : 'rgba(217,93,36,0.55)'}`,
                    }}
                  >
                    <div style={{ minWidth: 0, flex: 1 }}>
                      <div style={{ fontSize: 12.5, fontWeight: 700, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                        {pkg.fileName}
                      </div>
                      <div style={{ fontSize: 10.5, color: 'var(--ink-secondary)' }}>
                        {fmtSize(pkg.sizeBytes)} · {pkg.summary}
                      </div>
                    </div>
                    <span
                      style={{
                        padding: '3px 8px',
                        borderRadius: 999,
                        fontSize: 10,
                        fontWeight: 700,
                        fontFamily: 'var(--font-mono)',
                        background: pkg.format === 'AAB' ? 'rgba(220,38,38,0.12)' : 'rgba(217,93,36,0.14)',
                        color: pkg.format === 'AAB' ? '#DC2626' : 'var(--accent)',
                      }}
                    >
                      {pkg.format}
                    </span>
                    <button
                      type="button"
                      className="btn-pill btn-light"
                      style={{ width: 26, height: 26, padding: 0, justifyContent: 'center' }}
                      onClick={() => setLocalPackages((prev) => prev.filter((x) => x.filePath !== pkg.filePath))}
                    >
                      <X size={12} />
                    </button>
                  </div>
                ))
              )}
            </div>
          </div>
        ) : (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 9, flex: 1, minHeight: 260, overflow: 'hidden' }}>
            <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
              <Smartphone size={14} color="var(--accent)" />
              <select
                className="minimal-select"
                style={{ height: 30, fontSize: 11.5 }}
                value={sourcePeer?.peerId || ''}
                onChange={(e) => {
                  setSourcePeerId(e.target.value);
                  setSelectedPkgs(new Set());
                }}
              >
                {androidPeers.map((p) => (
                  <option key={p.peerId} value={p.peerId}>
                    {p.deviceName} ({p.remoteIp})
                  </option>
                ))}
              </select>

              <select
                className="minimal-select"
                style={{ height: 30, fontSize: 11.5 }}
                value={extractFormat}
                onChange={(e) => setExtractFormat(e.target.value as typeof extractFormat)}
              >
                <option value="AUTO">Định dạng: Tự động theo App</option>
                <option value="APK">Ép xuất: APK đơn</option>
                <option value="APKS">Ép xuất: APKS (Split)</option>
                <option value="XAPK">Ép xuất: XAPK (Split + OBB)</option>
                <option value="APKM">Ép xuất: APKM</option>
              </select>

              <button
                type="button"
                className={`btn-pill ${includeSystem ? 'btn-dark' : 'btn-light'}`}
                style={{ height: 30, padding: '0 10px', fontSize: 11 }}
                onClick={() => setIncludeSystem((v) => !v)}
              >
                {includeSystem ? 'Cả hệ thống' : 'App người dùng'}
              </button>

              <button
                type="button"
                className="btn-pill btn-light"
                style={{ height: 30, padding: '0 9px', fontSize: 11 }}
                disabled={loadingRemote}
                onClick={() => void loadRemoteApps(sourcePeer, includeSystem)}
              >
                <RefreshCw size={11} />
                <span>Tải lại</span>
              </button>
            </div>

            <div style={{ position: 'relative', display: 'flex', alignItems: 'center' }}>
              <Search size={13} color="var(--ink-muted)" style={{ position: 'absolute', left: 10 }} />
              <input
                className="minimal-input"
                style={{ width: '100%', paddingLeft: 30 }}
                placeholder={`Tìm ứng dụng trên ${sourcePeer?.deviceName || 'Android'} (${remoteApps.length})...`}
                value={search}
                onChange={(e) => setSearch(e.target.value)}
              />
            </div>

            <div style={{ flex: 1, overflowY: 'auto', display: 'flex', flexDirection: 'column', gap: 5 }}>
              {loadingRemote ? (
                <div style={{ padding: 28, textAlign: 'center', fontSize: 12, color: 'var(--ink-muted)' }}>
                  Đang đọc danh sách ứng dụng trên {sourcePeer?.deviceName}...
                </div>
              ) : filteredRemote.length === 0 ? (
                <div style={{ padding: 28, textAlign: 'center', fontSize: 12, color: 'var(--ink-muted)' }}>
                  Không có ứng dụng nào.
                </div>
              ) : (
                filteredRemote.map((app) => {
                  const checked = selectedPkgs.has(app.packageName);
                  const effFmt = extractFormat === 'AUTO' ? app.recommendedFormat : extractFormat;
                  return (
                    <div
                      key={app.packageName}
                      onClick={() => {
                        setSelectedPkgs((prev) => {
                          const next = new Set(prev);
                          if (next.has(app.packageName)) next.delete(app.packageName);
                          else next.add(app.packageName);
                          return next;
                        });
                      }}
                      style={{
                        display: 'flex',
                        alignItems: 'center',
                        justifyContent: 'space-between',
                        gap: 8,
                        padding: '7px 10px',
                        borderRadius: 11,
                        background: checked ? 'rgba(217,93,36,0.10)' : 'var(--bg-canvas)',
                        border: `1px solid ${checked ? 'var(--accent)' : 'var(--border-hairline)'}`,
                        cursor: 'pointer',
                      }}
                    >
                      <div style={{ display: 'flex', alignItems: 'center', gap: 8, minWidth: 0, flex: 1 }}>
                        <span
                          style={{
                            width: 16,
                            height: 16,
                            borderRadius: 4,
                            background: checked ? 'var(--accent)' : 'var(--bg-surface)',
                            border: checked ? 'none' : '1px solid var(--border-hairline)',
                            color: '#FFFFFF',
                            display: 'inline-flex',
                            alignItems: 'center',
                            justifyContent: 'center',
                            flexShrink: 0,
                          }}
                        >
                          {checked && <Check size={11} strokeWidth={3} />}
                        </span>
                        <div style={{ minWidth: 0 }}>
                          <div style={{ fontSize: 12, fontWeight: 700, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                            {app.appName}
                          </div>
                          <div style={{ fontSize: 10, color: 'var(--ink-secondary)' }}>
                            v{app.versionName} · {fmtSize(app.totalSizeBytes)}
                            {app.splitCount > 0 ? ` · ${app.splitCount + 1} APK` : ''}
                            {app.obbCount > 0 ? ` · ${app.obbCount} OBB` : ''}
                          </div>
                        </div>
                      </div>
                      <span
                        style={{
                          padding: '2px 8px',
                          borderRadius: 999,
                          fontSize: 10,
                          fontWeight: 700,
                          fontFamily: 'var(--font-mono)',
                          background: effFmt === 'XAPK' ? 'rgba(217,93,36,0.16)' : 'var(--bg-surface)',
                          border: '1px solid var(--border-hairline)',
                          color: effFmt === 'XAPK' ? 'var(--accent)' : 'var(--ink-primary)',
                        }}
                      >
                        {effFmt}
                      </span>
                    </div>
                  );
                })
              )}
            </div>
          </div>
        )}

        {busyText && <div style={{ fontSize: 11.5, fontWeight: 600, color: 'var(--accent)' }}>{busyText}</div>}
        {errorText && <div style={{ fontSize: 11.5, fontWeight: 600, color: '#DC2626' }}>{errorText}</div>}

        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8 }}>
          <span style={{ fontSize: 11, color: 'var(--ink-muted)' }}>
            Đích gửi: {effectiveTargets.length} thiết bị DUO
          </span>
          <div style={{ display: 'flex', gap: 8 }}>
            <button type="button" className="btn-pill btn-light" disabled={Boolean(busyText)} onClick={onClose}>
              Hủy
            </button>
            {tab === 'local' ? (
              <button
                type="button"
                className="btn-pill btn-accent"
                disabled={localPackages.length === 0 || Boolean(busyText)}
                onClick={handleSendLocalNow}
              >
                <Send size={13} />
                <span>Gửi {localPackages.length} gói App</span>
              </button>
            ) : (
              <button
                type="button"
                className="btn-pill btn-accent"
                disabled={selectedPkgs.size === 0 || Boolean(busyText)}
                onClick={() => void handleExtractFromAndroid()}
              >
                <Send size={13} />
                <span>Trích xuất & Gửi ({selectedPkgs.size})</span>
              </button>
            )}
          </div>
        </div>
      </div>
    </div>
  );
};
