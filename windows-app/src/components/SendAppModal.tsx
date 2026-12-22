import React, { useEffect, useMemo, useState } from 'react';
import {
  Check,
  Download,
  FolderOpen,
  Laptop,
  Loader2,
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

const RemoteAppIcon: React.FC<{
  ip: string;
  port: number;
  packageName: string;
  appName: string;
}> = ({ ip, port, packageName, appName }) => {
  const [failed, setFailed] = useState(false);
  const src = `http://${ip}:${port}/api/apps/icon?pkg=${encodeURIComponent(packageName)}`;

  useEffect(() => {
    setFailed(false);
  }, [src]);

  return (
    <span
      style={{
        width: 28,
        height: 28,
        borderRadius: 7,
        background: 'var(--bg-surface)',
        border: '1px solid var(--border-hairline)',
        display: 'inline-flex',
        alignItems: 'center',
        justifyContent: 'center',
        overflow: 'hidden',
        flexShrink: 0,
      }}
    >
      {failed ? (
        <Package size={14} color="var(--accent)" />
      ) : (
        <img
          src={src}
          alt={appName}
          width={26}
          height={26}
          loading="lazy"
          decoding="async"
          onError={() => setFailed(true)}
          style={{ width: 26, height: 26, objectFit: 'cover', borderRadius: 6, display: 'block' }}
        />
      )}
    </span>
  );
};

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
  const [successText, setSuccessText] = useState('');
  const [errorText, setErrorText] = useState('');
  const [showGuide, setShowGuide] = useState(false);
  const [showTargetPicker, setShowTargetPicker] = useState(false);
  const [chosenTargetPeerIds, setChosenTargetPeerIds] = useState<Set<string>>(new Set());
  const [includePcDownload, setIncludePcDownload] = useState(false);

  const effectiveTargets = useMemo(() => {
    if (selectedTargetIds.length > 0) return selectedTargetIds;
    return peers.map((p) => p.peerId);
  }, [peers, selectedTargetIds]);

  const sourcePeer = useMemo(
    () => androidPeers.find((p) => p.peerId === sourcePeerId) || androidPeers[0] || null,
    [androidPeers, sourcePeerId]
  );

  const candidateForwardPeers = useMemo(
    () => peers.filter((p) => p.peerId !== sourcePeer?.peerId),
    [peers, sourcePeer?.peerId]
  );

  const loadRemoteApps = async (peerObj: PeerInfo | null, incSys: boolean) => {
    if (!peerObj || !window.duo?.listPeerInstalledApps) return;
    setLoadingRemote(true);
    setErrorText('');
    setSuccessText('');
    try {
      const res = await window.duo.listPeerInstalledApps(peerObj.remoteIp, peerObj.meshProxyPort || 19843, incSys);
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

  const executeExtract = async (targetPeerIds: string[], saveOnlyPc: boolean) => {
    if (!sourcePeer || selectedPkgs.size === 0 || !window.duo?.pullAndSendPeerApp) return;
    const pkgs = Array.from(selectedPkgs);
    setErrorText('');
    setSuccessText('');
    setShowTargetPicker(false);
    const savedNames: string[] = [];
    try {
      for (let i = 0; i < pkgs.length; i++) {
        const pkg = pkgs[i];
        const appObj = remoteApps.find((a) => a.packageName === pkg);
        const actionLabel = saveOnlyPc ? 'Đang tải xuống PC' : 'Đang trích xuất & gửi';
        setBusyText(`${actionLabel} (${i + 1}/${pkgs.length}): ${appObj?.appName || pkg}...`);
        const res = await window.duo.pullAndSendPeerApp({
          sourceIp: sourcePeer.remoteIp,
          sourcePort: sourcePeer.meshProxyPort || 19843,
          packageName: pkg,
          format: extractFormat,
          targetPeerIds: saveOnlyPc ? [] : targetPeerIds,
        });
        if (!res.ok) {
          setErrorText(res.error || `Trích xuất ${pkg} thất bại`);
          setBusyText('');
          return;
        }
        if (res.fileName) savedNames.push(res.fileName);
      }
      setBusyText('');
      if (saveOnlyPc) {
        setSuccessText(`Đã tải ${savedNames.length} app xuống thư mục Downloads/DUO: ${savedNames.join(', ')}`);
      } else {
        const extraPc = includePcDownload ? ' và lưu tại Downloads/DUO' : '';
        setSuccessText(`Đã trích xuất & gửi ${savedNames.length} app tới ${targetPeerIds.length} thiết bị${extraPc}.`);
      }
    } catch (e) {
      setErrorText(e instanceof Error ? e.message : String(e));
      setBusyText('');
    }
  };

  const handleOpenSendTargetPicker = () => {
    if (!sourcePeer || selectedPkgs.size === 0) return;
    const preselected = effectiveTargets.filter((id) => id !== sourcePeer.peerId);
    setChosenTargetPeerIds(new Set(preselected));
    setIncludePcDownload(false);
    setErrorText('');
    setShowTargetPicker(true);
  };

  const handleConfirmSendTargets = () => {
    const targets = Array.from(chosenTargetPeerIds);
    if (targets.length === 0 && !includePcDownload) {
      setErrorText('Vui lòng tích chọn ít nhất 1 thiết bị nhận hoặc chọn tải xuống PC.');
      return;
    }
    void executeExtract(targets, targets.length === 0 && includePcDownload);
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
          position: 'relative',
          width: 'min(700px, 95vw)',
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
          overflow: 'hidden',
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

        {/* Tabs + Orange Loading Spinner next to "Trích xuất từ Android" */}
        <div style={{ display: 'flex', alignItems: 'center', gap: 10, flexWrap: 'wrap' }}>
          <div className="segmented">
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
          {tab === 'android' && loadingRemote && (
            <Loader2
              size={18}
              color="#EA6526"
              className="duo-spin"
              aria-label="Đang tải danh sách ứng dụng..."
            />
          )}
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
                <RefreshCw size={11} className={loadingRemote ? 'duo-spin' : undefined} />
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
                <div style={{ padding: 28, textAlign: 'center', fontSize: 12, color: 'var(--ink-muted)', display: 'flex', alignItems: 'center', justifyContent: 'center', gap: 8 }}>
                  <Loader2 size={15} color="#EA6526" className="duo-spin" />
                  <span>Đang đọc danh sách ứng dụng trên {sourcePeer?.deviceName}...</span>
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
                        {sourcePeer && (
                          <RemoteAppIcon
                            ip={sourcePeer.remoteIp}
                            port={sourcePeer.meshProxyPort || 19843}
                            packageName={app.packageName}
                            appName={app.appName}
                          />
                        )}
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

        {busyText && (
          <div style={{ display: 'flex', alignItems: 'center', gap: 7, fontSize: 11.5, fontWeight: 600, color: 'var(--accent)' }}>
            <Loader2 size={14} color="#EA6526" className="duo-spin" />
            <span>{busyText}</span>
          </div>
        )}
        {successText && (
          <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10, fontSize: 11.5, fontWeight: 600, color: '#16A34A', background: 'rgba(22,163,74,0.10)', border: '1px solid rgba(22,163,74,0.35)', borderRadius: 10, padding: '7px 10px' }}>
            <span style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>{successText}</span>
            <button
              type="button"
              className="btn-pill btn-light"
              style={{ height: 24, padding: '0 9px', fontSize: 10.5, flexShrink: 0 }}
              onClick={() => void window.duo?.openDownloadsFolder?.()}
            >
              <FolderOpen size={11} />
              <span>Mở thư mục</span>
            </button>
          </div>
        )}
        {errorText && <div style={{ fontSize: 11.5, fontWeight: 600, color: '#DC2626' }}>{errorText}</div>}

        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
          <span style={{ fontSize: 11, color: 'var(--ink-muted)' }}>
            {tab === 'android'
              ? `Đã chọn ${selectedPkgs.size} ứng dụng từ ${sourcePeer?.deviceName || 'Android'}`
              : `Đích gửi: ${effectiveTargets.length} thiết bị DUO`}
          </span>
          <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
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
              <>
                <button
                  type="button"
                  className="btn-pill btn-light"
                  disabled={selectedPkgs.size === 0 || Boolean(busyText)}
                  onClick={() => void executeExtract([], true)}
                  title="Chỉ tải tệp cài đặt xuống thư mục Downloads/DUO trên PC"
                >
                  <Download size={13} />
                  <span>Tải xuống PC ({selectedPkgs.size})</span>
                </button>
                <button
                  type="button"
                  className="btn-pill btn-accent"
                  disabled={selectedPkgs.size === 0 || Boolean(busyText)}
                  onClick={handleOpenSendTargetPicker}
                >
                  <Send size={13} />
                  <span>Trích xuất & Gửi ({selectedPkgs.size})</span>
                </button>
              </>
            )}
          </div>
        </div>

        {/* Confirm Target Devices Dialog ("Trích xuất & Gửi") */}
        {showTargetPicker && (
          <div
            style={{
              position: 'absolute',
              inset: 0,
              zIndex: 20,
              background: 'rgba(11,11,11,0.62)',
              backdropFilter: 'blur(4px)',
              display: 'flex',
              alignItems: 'center',
              justifyContent: 'center',
              padding: 18,
            }}
            onClick={() => setShowTargetPicker(false)}
          >
            <div
              onClick={(e) => e.stopPropagation()}
              style={{
                width: 'min(440px, 100%)',
                background: 'var(--bg-surface)',
                color: 'var(--ink-primary)',
                border: '1px solid var(--border-hairline)',
                borderRadius: 18,
                padding: 18,
                boxShadow: '0 20px 56px rgba(0,0,0,0.4)',
                display: 'flex',
                flexDirection: 'column',
                gap: 12,
              }}
            >
              <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8 }}>
                <div>
                  <div style={{ fontSize: 13.5, fontWeight: 700 }}>Chọn thiết bị nhận ({selectedPkgs.size} ứng dụng)</div>
                  <div style={{ fontSize: 11, color: 'var(--ink-secondary)' }}>
                    Tích chọn các thiết bị bạn muốn gửi rồi bấm Đồng ý.
                  </div>
                </div>
                <button
                  type="button"
                  className="btn-pill btn-light"
                  style={{ width: 26, height: 26, padding: 0, justifyContent: 'center' }}
                  onClick={() => setShowTargetPicker(false)}
                >
                  <X size={12} />
                </button>
              </div>

              <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
                <span style={{ fontSize: 10.5, fontWeight: 700, color: 'var(--ink-muted)', textTransform: 'uppercase' }}>
                  Danh sách đích ({chosenTargetPeerIds.size + (includePcDownload ? 1 : 0)} đã chọn)
                </span>
                {candidateForwardPeers.length > 0 && (
                  <button
                    type="button"
                    className="btn-pill btn-light"
                    style={{ height: 24, padding: '0 9px', fontSize: 10.5 }}
                    onClick={() => {
                      const allSelected = candidateForwardPeers.every((p) => chosenTargetPeerIds.has(p.peerId));
                      if (allSelected) {
                        setChosenTargetPeerIds(new Set());
                      } else {
                        setChosenTargetPeerIds(new Set(candidateForwardPeers.map((p) => p.peerId)));
                      }
                    }}
                  >
                    {candidateForwardPeers.every((p) => chosenTargetPeerIds.has(p.peerId)) ? 'Bỏ chọn hết' : 'Chọn tất cả'}
                  </button>
                )}
              </div>

              <div style={{ display: 'flex', flexDirection: 'column', gap: 6, maxHeight: 240, overflowY: 'auto' }}>
                {/* Option: save locally on PC */}
                <div
                  onClick={() => setIncludePcDownload((v) => !v)}
                  style={{
                    display: 'flex',
                    alignItems: 'center',
                    gap: 9,
                    padding: '8px 11px',
                    borderRadius: 11,
                    background: includePcDownload ? 'rgba(217,93,36,0.12)' : 'var(--bg-canvas)',
                    border: `1px solid ${includePcDownload ? 'var(--accent)' : 'var(--border-hairline)'}`,
                    cursor: 'pointer',
                  }}
                >
                  <span
                    style={{
                      width: 16,
                      height: 16,
                      borderRadius: 4,
                      background: includePcDownload ? 'var(--accent)' : 'var(--bg-surface)',
                      border: includePcDownload ? 'none' : '1px solid var(--border-hairline)',
                      color: '#FFFFFF',
                      display: 'inline-flex',
                      alignItems: 'center',
                      justifyContent: 'center',
                      flexShrink: 0,
                    }}
                  >
                    {includePcDownload && <Check size={11} strokeWidth={3} />}
                  </span>
                  <Laptop size={14} color="var(--accent)" />
                  <div style={{ minWidth: 0, flex: 1 }}>
                    <div style={{ fontSize: 12, fontWeight: 700 }}>PC này (Tải xuống Downloads/DUO)</div>
                    <div style={{ fontSize: 10, color: 'var(--ink-secondary)' }}>Lưu trực tiếp bộ cài trên máy tính</div>
                  </div>
                </div>

                {candidateForwardPeers.length === 0 ? (
                  <div style={{ padding: '12px 10px', textAlign: 'center', fontSize: 11.5, color: 'var(--ink-muted)' }}>
                    Không có thiết bị khác đang kết nối (chỉ có thể tải xuống PC).
                  </div>
                ) : (
                  candidateForwardPeers.map((p) => {
                    const isPicked = chosenTargetPeerIds.has(p.peerId);
                    return (
                      <div
                        key={p.peerId}
                        onClick={() => {
                          setChosenTargetPeerIds((prev) => {
                            const next = new Set(prev);
                            if (next.has(p.peerId)) next.delete(p.peerId);
                            else next.add(p.peerId);
                            return next;
                          });
                        }}
                        style={{
                          display: 'flex',
                          alignItems: 'center',
                          gap: 9,
                          padding: '8px 11px',
                          borderRadius: 11,
                          background: isPicked ? 'rgba(217,93,36,0.12)' : 'var(--bg-canvas)',
                          border: `1px solid ${isPicked ? 'var(--accent)' : 'var(--border-hairline)'}`,
                          cursor: 'pointer',
                        }}
                      >
                        <span
                          style={{
                            width: 16,
                            height: 16,
                            borderRadius: 4,
                            background: isPicked ? 'var(--accent)' : 'var(--bg-surface)',
                            border: isPicked ? 'none' : '1px solid var(--border-hairline)',
                            color: '#FFFFFF',
                            display: 'inline-flex',
                            alignItems: 'center',
                            justifyContent: 'center',
                            flexShrink: 0,
                          }}
                        >
                          {isPicked && <Check size={11} strokeWidth={3} />}
                        </span>
                        {p.os === 'windows' ? (
                          <Laptop size={14} color="var(--accent)" />
                        ) : (
                          <Smartphone size={14} color="var(--accent)" />
                        )}
                        <div style={{ minWidth: 0, flex: 1 }}>
                          <div style={{ fontSize: 12, fontWeight: 700, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                            {p.deviceName}
                          </div>
                          <div style={{ fontSize: 10, color: 'var(--ink-secondary)' }}>
                            {p.os === 'windows' ? 'Windows PC' : 'Android'} · {p.remoteIp}
                          </div>
                        </div>
                      </div>
                    );
                  })
                )}
              </div>

              <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 8 }}>
                <button
                  type="button"
                  className="btn-pill btn-light"
                  onClick={() => setShowTargetPicker(false)}
                >
                  Hủy
                </button>
                <button
                  type="button"
                  className="btn-pill btn-accent"
                  disabled={chosenTargetPeerIds.size === 0 && !includePcDownload}
                  onClick={handleConfirmSendTargets}
                >
                  <Send size={13} />
                  <span>
                    Đồng ý ({chosenTargetPeerIds.size > 0 ? `Gửi ${chosenTargetPeerIds.size} máy` : 'Tải PC'})
                  </span>
                </button>
              </div>
            </div>
          </div>
        )}
      </div>
    </div>
  );
};
