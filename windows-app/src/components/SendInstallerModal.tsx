import React, { useEffect, useState } from 'react';
import {
  Bluetooth,
  Check,
  ChevronDown,
  ChevronRight,
  Copy,
  Globe,
  Laptop,
  QrCode,
  Radio,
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
  HostInfo,
  InstallerSendProgress,
  PeerInfo,
  WifiDirectApSnapshot,
} from '../types';

interface SendInstallerModalProps {
  open: boolean;
  host?: HostInfo | null;
  softAp?: WifiDirectApSnapshot | null;
  peers: PeerInfo[];
  discoveredDevices: DiscoveredAndroidDevice[];
  sendProgress: InstallerSendProgress | null;
  onStartSoftAp?: () => Promise<void>;
  onStopSoftAp?: () => Promise<void>;
  onClose: () => void;
}

export const SendInstallerModal: React.FC<SendInstallerModalProps> = ({
  open,
  host,
  softAp,
  peers,
  discoveredDevices,
  sendProgress,
  onStartSoftAp,
  onStopSoftAp,
  onClose,
}) => {
  const [btDevices, setBtDevices] = useState<BluetoothTarget[]>([]);
  const [scanningBt, setScanningBt] = useState(false);
  const [showWaitingBt, setShowWaitingBt] = useState(false);
  const [softApBusy, setSoftApBusy] = useState(false);
  const [qrOsHint, setQrOsHint] = useState<'auto' | 'android' | 'windows' | 'pwa'>('auto');
  const [qrInfo, setQrInfo] = useState<{ url: string; dataUrl: string }>({ url: '', dataUrl: '' });
  const [methodBanner, setMethodBanner] = useState('');
  const [copied, setCopied] = useState(false);

  const loadQr = async (hint: 'auto' | 'android' | 'windows' | 'pwa') => {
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

  const readyBtDevices = btDevices.filter((b) => b.ready);
  const waitingBtDevices = btDevices.filter((b) => !b.ready);
  const primaryBtTarget =
    readyBtDevices.find((b) => b.deviceType === 'android') ||
    readyBtDevices[0] ||
    btDevices.find((b) => b.deviceType === 'android') ||
    btDevices[0];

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
              void handleSend({
                targetOs: primaryBtTarget?.deviceType === 'windows' ? 'windows' : 'auto',
                method: 'bluetooth_bait',
                targetName: primaryBtTarget?.name || 'Bluetooth thủ công',
                btAddress: primaryBtTarget?.address,
              });
            }}
          >
            <Bluetooth size={13} />
            <span>{primaryBtTarget ? `Đẩy thẳng BT (${primaryBtTarget.name})` : 'Bluetooth thủ công'}</span>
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

            {/* Scanned Bluetooth targets: Ready (Orange) at top + Unavailable collapsed in Gray waiting list */}
            <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
              <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8 }}>
                <div style={{ fontSize: 11, fontWeight: 700, color: '#D95D24', textTransform: 'uppercase' }}>
                  Bluetooth bật & sẵn sàng kết nối ({readyBtDevices.length})
                </div>
                {waitingBtDevices.length > 0 && (
                  <span style={{ fontSize: 10.5, color: '#8E8A82' }}>
                    {waitingBtDevices.length} chưa sẵn sàng
                  </span>
                )}
              </div>
              {readyBtDevices.length === 0 ? (
                <div style={{ padding: 12, borderRadius: 12, background: '#FAF8F5', border: '1px dashed #DCD6CA', fontSize: 12, color: '#7A766E' }}>
                  {scanningBt
                    ? 'Đang kiểm tra các thiết bị Bluetooth sẵn sàng kết nối...'
                    : 'Chưa thấy thiết bị Bluetooth nào đang bật & sẵn sàng kết nối ngay. Hãy bật Bluetooth trên máy nhận, mở danh sách chờ bên dưới hoặc quét QR bên phải.'}
                </div>
              ) : (
                readyBtDevices.map((bt) => {
                  const isWin = bt.deviceType === 'windows';
                  return (
                    <div
                      key={bt.id}
                      data-bt-ready="true"
                      style={{
                        display: 'flex',
                        alignItems: 'center',
                        justifyContent: 'space-between',
                        gap: 10,
                        padding: '9px 11px',
                        borderRadius: 12,
                        background: '#FFF5EF',
                        border: '1.5px solid rgba(217, 93, 36, 0.55)',
                      }}
                    >
                      <div style={{ display: 'flex', alignItems: 'center', gap: 9, minWidth: 0 }}>
                        {isWin ? <Laptop size={15} color="#D95D24" /> : <Smartphone size={15} color="#D95D24" />}
                        <div style={{ minWidth: 0 }}>
                          <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                            <span style={{ width: 7, height: 7, borderRadius: '50%', background: '#D95D24', flexShrink: 0 }} />
                            <span style={{ fontSize: 12.5, fontWeight: 700, color: '#0B0B0B', whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}>
                              {bt.name}
                            </span>
                            <span style={{ fontSize: 9.5, fontWeight: 700, color: '#D95D24', background: 'rgba(217,93,36,0.14)', padding: '1px 6px', borderRadius: 99, flexShrink: 0 }}>
                              Sẵn sàng
                            </span>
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
                            method: 'bluetooth_bait',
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

              {/* Collapsed Waiting List for Unavailable / Offline Bluetooth Devices (Gray) */}
              {waitingBtDevices.length > 0 && (
                <div style={{ marginTop: 4, borderRadius: 12, border: '1px solid #E2DFD8', background: '#F4F3F0', overflow: 'hidden' }}>
                  <button
                    type="button"
                    data-bt-waiting-toggle="true"
                    onClick={() => setShowWaitingBt((v) => !v)}
                    style={{
                      width: '100%',
                      padding: '8px 11px',
                      border: 'none',
                      background: 'transparent',
                      display: 'flex',
                      alignItems: 'center',
                      justifyContent: 'space-between',
                      cursor: 'pointer',
                      color: '#6E6B64',
                      fontSize: 11,
                      fontWeight: 700,
                    }}
                  >
                    <span style={{ display: 'inline-flex', alignItems: 'center', gap: 6 }}>
                      {showWaitingBt ? <ChevronDown size={13} /> : <ChevronRight size={13} />}
                      <span>Danh sách chờ · Không sẵn sàng ({waitingBtDevices.length})</span>
                    </span>
                    <span style={{ fontSize: 10, fontWeight: 600, color: '#8E8A82' }}>
                      {showWaitingBt ? 'Thu gọn' : 'Mở xem'}
                    </span>
                  </button>
                  {showWaitingBt && (
                    <div style={{ display: 'flex', flexDirection: 'column', gap: 6, padding: '0 8px 8px' }}>
                      {waitingBtDevices.map((bt) => {
                        const isWin = bt.deviceType === 'windows';
                        return (
                          <div
                            key={bt.id}
                            data-bt-waiting="true"
                            style={{
                              display: 'flex',
                              alignItems: 'center',
                              justifyContent: 'space-between',
                              gap: 10,
                              padding: '8px 10px',
                              borderRadius: 10,
                              background: '#ECEAE5',
                              border: '1px solid #DCD9D2',
                              opacity: 0.9,
                            }}
                          >
                            <div style={{ display: 'flex', alignItems: 'center', gap: 9, minWidth: 0 }}>
                              {isWin ? <Laptop size={14} color="#7A766E" /> : <Smartphone size={14} color="#7A766E" />}
                              <div style={{ minWidth: 0 }}>
                                <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                                  <span style={{ width: 6, height: 6, borderRadius: '50%', background: '#8E8A82', flexShrink: 0 }} />
                                  <span style={{ fontSize: 12, fontWeight: 600, color: '#5A5751', whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}>
                                    {bt.name}
                                  </span>
                                  <span style={{ fontSize: 9.5, fontWeight: 600, color: '#7A766E', background: '#DFDDD7', padding: '1px 6px', borderRadius: 99, flexShrink: 0 }}>
                                    Không sẵn sàng
                                  </span>
                                </div>
                                <div style={{ fontSize: 10, color: '#8E8A82', fontFamily: 'var(--font-mono)' }}>
                                  {isWin ? 'PC/Laptop (.exe)' : bt.deviceType === 'android' ? 'Phone/Android (.apk)' : 'Bluetooth Device'} · {bt.address}
                                </div>
                              </div>
                            </div>
                            <button
                              type="button"
                              className="btn-pill"
                              style={{ height: 26, padding: '0 10px', fontSize: 10.5, background: '#8E8A82', color: '#FFFFFF', border: 'none' }}
                              onClick={() =>
                                void handleSend({
                                  targetOs: isWin ? 'windows' : 'auto',
                                  method: 'bluetooth_bait',
                                  targetName: bt.name,
                                  btAddress: bt.address,
                                })
                              }
                            >
                              <Send size={10} />
                              <span>Gửi</span>
                            </button>
                          </div>
                        );
                      })}
                    </div>
                  )}
                </div>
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

            <div className="segmented" style={{ padding: 2, flexWrap: 'wrap', justifyContent: 'center' }}>
              {(
                [
                  ['auto', 'Tự động'],
                  ['android', '.APK'],
                  ['windows', '.EXE'],
                  ['pwa', 'PWA (iOS / Linux)'],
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

            {qrOsHint === 'pwa' && (
              <div style={{ width: '100%', padding: '8px 10px', borderRadius: 10, background: '#FFFFFF', border: '1px solid #E4E0D8', fontSize: 10.5, textAlign: 'left', color: '#4E4B46', lineHeight: 1.45 }}>
                <div style={{ fontWeight: 700, color: '#0B0B0B', display: 'flex', alignItems: 'center', gap: 5 }}>
                  <Globe size={12} color="#D95D24" />
                  <span>Tên miền .local (Không cần nhớ IP):</span>
                </div>
                <div style={{ fontFamily: 'var(--font-mono)', color: '#D95D24', marginTop: 2 }}>
                  http://duo.local:{host?.webAliasPort || host?.port || 19840}/app
                </div>
                {host?.webAliasPort && (
                  <div style={{ fontFamily: 'var(--font-mono)', color: '#6E6B64' }}>
                    hoặc http://duo.local:{host.port}/app
                  </div>
                )}
              </div>
            )}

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

            {/* Router-Free / Internet-Free Wi-Fi Direct Legacy AP 2-Step QR Card */}
            {(onStartSoftAp || softAp?.active) && (
              <div style={{ width: '100%', borderTop: '1px solid #E4E0D8', paddingTop: 10, marginTop: 2, display: 'flex', flexDirection: 'column', gap: 8 }}>
                <button
                  type="button"
                  data-softap-toggle="true"
                  className={`btn-pill ${softAp?.active ? 'btn-accent' : 'btn-dark'}`}
                  style={{ height: 30, padding: '0 12px', fontSize: 11, width: '100%' }}
                  disabled={softApBusy || Boolean(softAp?.starting)}
                  onClick={async () => {
                    setSoftApBusy(true);
                    try {
                      if (softAp?.active) await onStopSoftAp?.();
                      else await onStartSoftAp?.();
                    } finally {
                      setSoftApBusy(false);
                    }
                  }}
                >
                  <Radio size={12} />
                  <span>
                    {softApBusy || softAp?.starting
                      ? 'Đang bật Wi-Fi Trực Tiếp...'
                      : softAp?.active
                        ? `Đang phát ${softAp.ssid} (Bấm tắt)`
                        : 'Phát Wi-Fi Trực Tiếp (Không Router/Internet)'}
                  </span>
                </button>

                {softAp?.active && softAp.wifiQrDataUrl && softAp.webQrDataUrl && (
                  <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 8, background: '#FFFFFF', borderRadius: 12, padding: 8, border: '1px solid rgba(217,93,36,0.4)' }}>
                    <div style={{ display: 'flex', flexDirection: 'column', alignItems: 'center', gap: 4 }}>
                      <div style={{ fontSize: 10, fontWeight: 800, color: '#0B0B0B' }}>1. Bắt Wi-Fi</div>
                      <img src={softAp.wifiQrDataUrl} alt="WiFi QR" style={{ width: 96, height: 96 }} />
                      <div style={{ fontSize: 9.5, fontFamily: 'var(--font-mono)', color: '#4E4B46', wordBreak: 'break-all' }}>
                        {softAp.ssid} / {softAp.password}
                      </div>
                    </div>
                    <div style={{ display: 'flex', flexDirection: 'column', alignItems: 'center', gap: 4 }}>
                      <div style={{ fontSize: 10, fontWeight: 800, color: '#D95D24' }}>2. Mở Web App</div>
                      <img src={softAp.webQrDataUrl} alt="PWA Direct QR" style={{ width: 96, height: 96 }} />
                      <div style={{ fontSize: 9.5, fontFamily: 'var(--font-mono)', color: '#D95D24', wordBreak: 'break-all' }}>
                        {softAp.webUrl}
                      </div>
                    </div>
                    <div style={{ gridColumn: '1 / -1', fontSize: 9.5, color: '#6E6B64', lineHeight: 1.35 }}>
                      Nếu iPhone hỏi không có Internet, chọn <strong>Tiếp tục thử Wi-Fi (Keep Trying Wi-Fi)</strong> rồi quét QR số 2.
                    </div>
                  </div>
                )}

                {softAp?.error && (
                  <div style={{ fontSize: 10, color: '#FF3B30' }}>{softAp.error}</div>
                )}
              </div>
            )}
          </div>
        </div>
      </div>
    </div>
  );
};
