import React, { useEffect, useState } from 'react';
import {
  Bluetooth,
  Check,
  Copy,
  Laptop,
  QrCode,
  RefreshCw,
  Send,
  Share2,
  Smartphone,
  Wifi,
  X,
} from 'lucide-react';
import {
  BluetoothTarget,
  DiscoveredAndroidDevice,
  InstallerSendProgress,
  PeerInfo,
} from '../types';

interface SendInstallerModalProps {
  open: boolean;
  peers: PeerInfo[];
  discoveredDevices: DiscoveredAndroidDevice[];
  sendProgress: InstallerSendProgress | null;
  onClose: () => void;
}

export const SendInstallerModal: React.FC<SendInstallerModalProps> = ({
  open,
  peers,
  discoveredDevices,
  sendProgress,
  onClose,
}) => {
  const [btDevices, setBtDevices] = useState<BluetoothTarget[]>([]);
  const [scanningBt, setScanningBt] = useState(false);
  const [qrOsHint, setQrOsHint] = useState<'auto' | 'android' | 'windows'>('auto');
  const [qrInfo, setQrInfo] = useState<{ url: string; dataUrl: string }>({ url: '', dataUrl: '' });
  const [methodBanner, setMethodBanner] = useState('');
  const [copied, setCopied] = useState(false);

  const loadQr = async (hint: 'auto' | 'android' | 'windows') => {
    const res = await window.duo?.getInstallerQr(hint);
    if (res) setQrInfo(res);
  };

  const scanBt = async () => {
    setScanningBt(true);
    try {
      const cached = await window.duo?.getCachedBluetoothDevices();
      if (Array.isArray(cached) && cached.length > 0) setBtDevices(cached);
      const list = await window.duo?.scanBluetoothDevices();
      if (Array.isArray(list)) setBtDevices(list);
    } finally {
      setScanningBt(false);
    }
  };

  useEffect(() => {
    if (!open) return;
    void loadQr(qrOsHint);
    void scanBt();
  }, [open]);

  useEffect(() => {
    if (open) void loadQr(qrOsHint);
  }, [qrOsHint, open]);

  if (!open) return null;

  const handleSend = async (opts: {
    targetOs: 'android' | 'windows' | 'auto';
    method: 'auto' | 'nearby' | 'quickshare' | 'bluetooth_bait' | 'duo_lan';
    targetIp?: string;
    targetPort?: number;
    peerId?: string;
    targetName?: string;
    btAddress?: string;
  }) => {
    const res = await window.duo?.sendInstallerSmart(opts);
    if (res) {
      setMethodBanner(res.message);
    }
  };

  const mergedLanTargets = [
    ...peers.map((p) => ({
      id: p.peerId,
      name: p.deviceName,
      ip: p.remoteIp,
      port: p.os === 'android' ? p.meshProxyPort || 19843 : 19840,
      os: p.os,
      online: true,
    })),
    ...discoveredDevices
      .filter((d) => d.online && !peers.some((p) => p.remoteIp === d.ip || p.peerId === d.id))
      .map((d) => ({
        id: d.id,
        name: d.name,
        ip: d.ip,
        port: d.port || (d.os === 'android' ? 19843 : 19840),
        os: d.os,
        online: d.online,
      })),
  ];

  return (
    <div
      style={{
        position: 'fixed',
        inset: 0,
        zIndex: 1200,
        background: 'rgba(11, 11, 11, 0.56)',
        backdropFilter: 'blur(6px)',
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        padding: 20,
      }}
      onClick={onClose}
    >
      <div
        style={{
          width: 'min(820px, 100%)',
          maxHeight: '88vh',
          overflowY: 'auto',
          background: '#FFFFFF',
          borderRadius: 24,
          border: '1px solid #E2DDD4',
          boxShadow: '0 26px 70px rgba(0,0,0,0.28)',
          padding: 22,
          display: 'flex',
          flexDirection: 'column',
          gap: 16,
        }}
        onClick={(e) => e.stopPropagation()}
      >
        {/* Header */}
        <div style={{ display: 'flex', alignItems: 'flex-start', justifyContent: 'space-between', gap: 12 }}>
          <div>
            <div style={{ fontSize: 11, fontWeight: 700, letterSpacing: '0.09em', color: '#D95D24', textTransform: 'uppercase' }}>
              CHIA SẺ BỘ CÀI ĐẶT DUO · ĐA PHƯƠNG THỨC
            </div>
            <h3 style={{ margin: '4px 0 0', fontSize: 19, fontWeight: 800, color: '#0B0B0B' }}>
              Gửi DUO tới máy Windows / Android mới
            </h3>
            <p style={{ margin: '4px 0 0', fontSize: 12, color: '#6E6B64', lineHeight: 1.45 }}>
              Win→Win: <strong>Nearby Sharing</strong> · Chéo HĐH / Dự phòng: <strong>Bluetooth mồi (install.html &lt; 1KB)</strong> + <strong>LAN HTTP</strong> (tự chọn .apk / .exe theo User-Agent) hoặc quét <strong>QR</strong>.
            </p>
          </div>
          <button
            type="button"
            onClick={onClose}
            style={{
              width: 30,
              height: 30,
              borderRadius: '50%',
              border: '1px solid #E2DDD4',
              background: '#F6F4F0',
              color: '#0B0B0B',
              display: 'inline-flex',
              alignItems: 'center',
              justifyContent: 'center',
              cursor: 'pointer',
              flexShrink: 0,
            }}
          >
            <X size={15} />
          </button>
        </div>

        {/* Live Method Toast + Progress Bar */}
        {(methodBanner || sendProgress?.message || (sendProgress && sendProgress.active)) && (
          <div
            style={{
              padding: '10px 14px',
              borderRadius: 14,
              background: '#FFF4EE',
              border: '1px solid rgba(217, 93, 36, 0.45)',
              display: 'flex',
              flexDirection: 'column',
              gap: 6,
            }}
          >
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8 }}>
              <span style={{ fontSize: 12.5, fontWeight: 700, color: '#0B0B0B' }}>
                {sendProgress?.message || methodBanner}
              </span>
              {sendProgress && sendProgress.percent > 0 && (
                <span style={{ fontSize: 12.5, fontWeight: 800, color: '#D95D24', fontFamily: 'var(--font-mono)' }}>
                  {sendProgress.percent}%
                </span>
              )}
            </div>
            {sendProgress && (sendProgress.active || sendProgress.completed) && (
              <div style={{ height: 5, borderRadius: 99, background: '#E6DFD5', overflow: 'hidden' }}>
                <div
                  style={{
                    width: `${Math.max(4, sendProgress.percent)}%`,
                    height: '100%',
                    background: '#D95D24',
                    transition: 'width 150ms ease',
                  }}
                />
              </div>
            )}
          </div>
        )}

        {/* Quick 1-click OS & Bluetooth Controls */}
        <div style={{ display: 'flex', flexWrap: 'wrap', gap: 8 }}>
          <button
            type="button"
            className="btn-pill btn-dark"
            style={{ height: 34, padding: '0 14px', fontSize: 12 }}
            onClick={() => void handleSend({ targetOs: 'windows', method: 'nearby', targetName: 'Windows PC lân cận' })}
          >
            <Share2 size={13} />
            <span>Nearby Sharing (Windows → Windows)</span>
          </button>
          <button
            type="button"
            className="btn-pill btn-accent"
            style={{ height: 34, padding: '0 14px', fontSize: 12 }}
            onClick={() => {
              const firstPhone = btDevices.find((b) => b.deviceType === 'android') || btDevices[0];
              void handleSend({
                targetOs: firstPhone?.deviceType === 'windows' ? 'windows' : 'auto',
                method: 'bluetooth_bait',
                targetName: firstPhone?.name || 'Bluetooth thủ công',
                btAddress: firstPhone?.address,
              });
            }}
          >
            <Bluetooth size={13} />
            <span>{btDevices.length > 0 ? `Đẩy thẳng BT (${(btDevices.find((b) => b.deviceType === 'android') || btDevices[0]).name})` : 'Bluetooth thủ công'}</span>
          </button>
          <button
            type="button"
            className="btn-pill btn-light"
            style={{ height: 34, padding: '0 14px', fontSize: 12 }}
            disabled={scanningBt}
            onClick={() => void scanBt()}
          >
            <RefreshCw size={13} />
            <span>{scanningBt ? 'Đang quét Bluetooth...' : 'Quét lại Bluetooth & LAN'}</span>
          </button>
        </div>

        {/* Two-column body: Target Devices Left + Instant QR Fallback Right */}
        <div style={{ display: 'grid', gridTemplateColumns: 'minmax(0, 1.35fr) minmax(240px, 0.9fr)', gap: 16 }}>
          <div style={{ display: 'flex', flexDirection: 'column', gap: 10, maxHeight: 340, overflowY: 'auto' }}>
            {/* DUO LAN targets */}
            {mergedLanTargets.length > 0 && (
              <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
                <div style={{ fontSize: 11, fontWeight: 700, color: '#6E6B64', textTransform: 'uppercase' }}>
                  Thiết bị khả dụng trên LAN ({mergedLanTargets.length})
                </div>
                {mergedLanTargets.map((d) => (
                  <div
                    key={d.id}
                    style={{
                      display: 'flex',
                      alignItems: 'center',
                      justifyContent: 'space-between',
                      gap: 10,
                      padding: '9px 11px',
                      borderRadius: 12,
                      background: '#FAF8F5',
                      border: '1px solid #E4E0D8',
                    }}
                  >
                    <div style={{ display: 'flex', alignItems: 'center', gap: 9, minWidth: 0 }}>
                      {d.os === 'windows' ? <Laptop size={15} color="#0B0B0B" /> : <Smartphone size={15} color="#D95D24" />}
                      <div style={{ minWidth: 0 }}>
                        <div style={{ fontSize: 12.5, fontWeight: 700, color: '#0B0B0B', whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}>
                          {d.name}
                        </div>
                        <div style={{ fontSize: 10.5, color: '#6E6B64', fontFamily: 'var(--font-mono)' }}>
                          {d.os === 'windows' ? 'Windows (.exe)' : 'Android (.apk)'} · {d.ip}
                        </div>
                      </div>
                    </div>
                    <button
                      type="button"
                      className="btn-pill btn-dark"
                      style={{ height: 28, padding: '0 11px', fontSize: 11 }}
                      onClick={() =>
                        void handleSend({
                          targetOs: d.os,
                          method: 'duo_lan',
                          targetIp: d.ip,
                          targetPort: d.port,
                          peerId: d.id,
                          targetName: d.name,
                        })
                      }
                    >
                      <Wifi size={11} />
                      <span>Gửi LAN</span>
                    </button>
                  </div>
                ))}
              </div>
            )}

            {/* Scanned Bluetooth targets with Class of Device classification */}
            <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
              <div style={{ fontSize: 11, fontWeight: 700, color: '#6E6B64', textTransform: 'uppercase' }}>
                Thiết bị Bluetooth lân cận ({btDevices.length})
              </div>
              {btDevices.length === 0 ? (
                <div style={{ padding: 14, borderRadius: 12, background: '#FAF8F5', border: '1px dashed #DCD6CA', fontSize: 12, color: '#7A766E' }}>
                  {scanningBt
                    ? 'Đang tìm thiết bị Bluetooth xung quanh...'
                    : 'Chưa phát hiện thiết bị Bluetooth hoặc Bluetooth đang tắt. Bạn vẫn có thể dùng nút Nearby Sharing / Quét QR bên phải.'}
                </div>
              ) : (
                btDevices.map((bt) => {
                  const isWin = bt.deviceType === 'windows';
                  return (
                    <div
                      key={bt.id}
                      style={{
                        display: 'flex',
                        alignItems: 'center',
                        justifyContent: 'space-between',
                        gap: 10,
                        padding: '9px 11px',
                        borderRadius: 12,
                        background: '#FAF8F5',
                        border: '1px solid #E4E0D8',
                      }}
                    >
                      <div style={{ display: 'flex', alignItems: 'center', gap: 9, minWidth: 0 }}>
                        {isWin ? <Laptop size={15} color="#0B0B0B" /> : <Smartphone size={15} color="#D95D24" />}
                        <div style={{ minWidth: 0 }}>
                          <div style={{ fontSize: 12.5, fontWeight: 700, color: '#0B0B0B', whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}>
                            {bt.name}
                          </div>
                          <div style={{ fontSize: 10.5, color: '#6E6B64', fontFamily: 'var(--font-mono)' }}>
                            {isWin ? 'PC/Laptop (.exe)' : bt.deviceType === 'android' ? 'Phone/Android (.apk)' : 'Bluetooth Device'} · {bt.address}
                          </div>
                        </div>
                      </div>
                      <button
                        type="button"
                        className="btn-pill btn-accent"
                        style={{ height: 28, padding: '0 11px', fontSize: 11 }}
                        onClick={() =>
                          void handleSend({
                            targetOs: isWin ? 'windows' : 'auto',
                            method: isWin ? 'bluetooth_bait' : 'bluetooth_bait',
                            targetName: bt.name,
                            btAddress: bt.address,
                          })
                        }
                      >
                        <Send size={11} />
                        <span>Gửi</span>
                      </button>
                    </div>
                  );
                })
              )}
            </div>
          </div>

          {/* Instant QR Code & Direct LAN HTTP URL Card */}
          <div
            style={{
              background: '#FAF8F5',
              borderRadius: 18,
              border: '1px solid #E4E0D8',
              padding: 16,
              display: 'flex',
              flexDirection: 'column',
              alignItems: 'center',
              gap: 10,
              textAlign: 'center',
            }}
          >
            <div style={{ display: 'flex', alignItems: 'center', gap: 6, fontSize: 12, fontWeight: 700, color: '#0B0B0B' }}>
              <QrCode size={14} color="#D95D24" />
              <span>Quét QR tải qua LAN (Tốc độ tối đa)</span>
            </div>

            <div className="segmented" style={{ padding: 2 }}>
              {(
                [
                  ['auto', 'Tự động'],
                  ['android', '.APK'],
                  ['windows', '.EXE'],
                ] as const
              ).map(([k, label]) => (
                <button
                  key={k}
                  type="button"
                  className={qrOsHint === k ? 'active' : ''}
                  style={{ padding: '4px 9px', fontSize: 10.5 }}
                  onClick={() => setQrOsHint(k)}
                >
                  {label}
                </button>
              ))}
            </div>

            {qrInfo.dataUrl && (
              <div style={{ background: '#FFFFFF', padding: 10, borderRadius: 14, border: '1px solid #E4E0D8' }}>
                <img src={qrInfo.dataUrl} alt="DUO Installer QR" style={{ width: 164, height: 164, display: 'block' }} />
              </div>
            )}

            <div style={{ fontSize: 10.5, fontFamily: 'var(--font-mono)', color: '#4E4B46', wordBreak: 'break-all' }}>
              {qrInfo.url}
            </div>

            <button
              type="button"
              className="btn-pill btn-light"
              style={{ height: 30, padding: '0 12px', fontSize: 11 }}
              onClick={() => {
                if (qrInfo.url) {
                  void navigator.clipboard.writeText(qrInfo.url);
                  setCopied(true);
                  setTimeout(() => setCopied(false), 1800);
                }
              }}
            >
              {copied ? <Check size={12} color="#34C759" /> : <Copy size={12} />}
              <span>{copied ? 'Đã sao chép link' : 'Sao chép link LAN'}</span>
            </button>
          </div>
        </div>
      </div>
    </div>
  );
};
