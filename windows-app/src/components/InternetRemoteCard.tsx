import React, { useEffect, useState } from 'react';
import {
  Check,
  Copy,
  Eye,
  EyeOff,
  Globe,
  Monitor,
  RefreshCw,
  ShieldCheck,
  Trash2,
} from 'lucide-react';
import { InternetRemoteStatus, WindowsRdpState } from '../types';

interface SavedInternetPeer {
  deviceId: string;
  password: string;
  deviceName?: string;
  savedAt: number;
}

const SAVED_PEERS_KEY = 'duo_saved_internet_peers_v1';

function loadSavedPeers(): SavedInternetPeer[] {
  try {
    const raw = localStorage.getItem(SAVED_PEERS_KEY);
    if (!raw) return [];
    const arr = JSON.parse(raw);
    if (!Array.isArray(arr)) return [];
    return arr.filter((x) => x && typeof x.deviceId === 'string').slice(0, 12);
  } catch {
    return [];
  }
}

function savePeers(list: SavedInternetPeer[], notifyLocal = true): void {
  try {
    localStorage.setItem(SAVED_PEERS_KEY, JSON.stringify(list.slice(0, 12)));
    if (notifyLocal) {
      window.dispatchEvent(new CustomEvent('duo-saved-peers-local-changed'));
    }
  } catch {
    // ignore
  }
}

function formatIdInput(raw: string): string {
  const digits = raw.replace(/[^0-9]/g, '').slice(0, 9);
  if (digits.length <= 3) return digits;
  if (digits.length <= 6) return `${digits.slice(0, 3)} ${digits.slice(3)}`;
  return `${digits.slice(0, 3)} ${digits.slice(3, 6)} ${digits.slice(6)}`;
}

interface InternetRemoteCardProps {
  onConnectInternetPeer: (opts: {
    url: string;
    token: string;
    deviceName: string;
    deviceId: string;
    os?: 'windows' | 'android';
  }) => void;
}

/**
 * Zero-Config Internet / 4G Remote Control Card (matching Haus Connect / AnyDesk UX):
 * - Left panel ("Máy này"): 9-digit Machine ID, rotating password, Copy & Rotate Password,
 *   3 toggles (Allow remote control, Open with Windows, Keep awake), and live green Ready dot.
 * - Right panel ("Điều khiển máy khác"): Target Machine ID + Password + Remember password + Connect,
 *   resolving over encrypted MQTT rendezvous -> Cloudflare Quick Tunnel with ZERO VPS needed.
 */
export const InternetRemoteCard: React.FC<InternetRemoteCardProps> = ({
  onConnectInternetPeer,
}) => {
  const [status, setStatus] = useState<InternetRemoteStatus | null>(null);
  const [rdpState, setRdpState] = useState<WindowsRdpState | null>(null);
  const [rdpSettingUp, setRdpSettingUp] = useState(false);
  const [startupEnabled, setStartupEnabled] = useState(false);
  const [copied, setCopied] = useState(false);
  const [rotating, setRotating] = useState(false);
  const [togglingAllow, setTogglingAllow] = useState(false);

  const [targetId, setTargetId] = useState('');
  const [targetPassword, setTargetPassword] = useState('');
  const [showTargetPass, setShowTargetPass] = useState(false);
  const [rememberPassword, setRememberPassword] = useState(true);
  const [connecting, setConnecting] = useState(false);
  const [connectingMode, setConnectingMode] = useState<'rdp' | 'duo' | null>(null);
  const [connectError, setConnectError] = useState('');
  const [connectSuccess, setConnectSuccess] = useState('');
  const [savedPeers, setSavedPeers] = useState<SavedInternetPeer[]>(() => loadSavedPeers());

  useEffect(() => {
    const onRemoteSynced = () => {
      setSavedPeers(loadSavedPeers());
    };
    window.addEventListener('duo-saved-peers-remote-synced', onRemoteSynced);
    return () => window.removeEventListener('duo-saved-peers-remote-synced', onRemoteSynced);
  }, []);

  useEffect(() => {
    let alive = true;
    void window.duo?.getInternetRemoteStatus?.().then((st) => {
      if (alive && st) setStatus(st);
    });
    void window.duo?.getWindowsRdpState?.().then((rst) => {
      if (alive && rst) setRdpState(rst);
    });
    void window.duo?.getStartupEnabled?.().then((res) => {
      if (alive && res) setStartupEnabled(Boolean(res.enabled));
    });
    const unsub = window.duo?.onInternetRemoteStatus?.((st) => {
      if (alive && st) setStatus(st);
    });
    return () => {
      alive = false;
      unsub?.();
    };
  }, []);

  const handleAutoSetupRdp = async () => {
    if (!window.duo?.autoSetupWindowsRdp) return;
    setRdpSettingUp(true);
    setConnectError('');
    try {
      const res = await window.duo.autoSetupWindowsRdp();
      if (res?.state) setRdpState(res.state);
      if (res && !res.ok && res.error) setConnectError(res.error);
    } finally {
      setRdpSettingUp(false);
    }
  };

  const handleCopyCredentials = () => {
    if (!status) return;
    const text = `Mã máy: ${status.formattedDeviceId}\nMật khẩu: ${status.password}`;
    void navigator.clipboard.writeText(text);
    setCopied(true);
    setTimeout(() => setCopied(false), 1800);
  };

  const handleRotatePassword = async () => {
    if (!window.duo?.rotateInternetPassword) return;
    setRotating(true);
    try {
      const next = await window.duo.rotateInternetPassword();
      if (next) setStatus(next);
    } finally {
      setRotating(false);
    }
  };

  const handleToggleAllow = async () => {
    if (!status || !window.duo?.setInternetRemoteEnabled) return;
    setTogglingAllow(true);
    try {
      const next = await window.duo.setInternetRemoteEnabled(!status.enabled);
      if (next) setStatus(next);
    } finally {
      setTogglingAllow(false);
    }
  };

  const handleToggleStartup = async () => {
    if (!window.duo?.setStartupEnabled) return;
    const nextVal = !startupEnabled;
    const res = await window.duo.setStartupEnabled(nextVal);
    if (res) setStartupEnabled(Boolean(res.enabled));
  };

  const handleToggleKeepAwake = async () => {
    if (!status || !window.duo?.setKeepAwakeEnabled) return;
    const next = await window.duo.setKeepAwakeEnabled(!status.keepAwake);
    if (next) setStatus(next);
  };

  const persistRememberedPeer = (idClean: string, passClean: string, deviceName?: string) => {
    const formatted = formatIdInput(idClean);
    if (!rememberPassword) return formatted;
    const nextList: SavedInternetPeer[] = [
      {
        deviceId: formatted,
        password: passClean,
        deviceName: deviceName || formatted,
        savedAt: Date.now(),
      },
      ...savedPeers.filter((p) => p.deviceId.replace(/[^0-9]/g, '') !== idClean),
    ];
    setSavedPeers(nextList);
    savePeers(nextList);
    return formatted;
  };

  const handleConnectRdp = async (overrideId?: string, overridePass?: string) => {
    const idClean = (overrideId ?? targetId).replace(/[^0-9]/g, '');
    const passClean = (overridePass ?? targetPassword).trim();
    if (idClean.length < 6 || !passClean) {
      setConnectError('Vui lòng nhập đầy đủ Mã máy (9 số) và Mật khẩu.');
      return;
    }
    if (!window.duo?.connectWindowsRdpByCode) return;
    setConnecting(true);
    setConnectingMode('rdp');
    setConnectError('');
    setConnectSuccess('');
    try {
      const res = await window.duo.connectWindowsRdpByCode(idClean, passClean);
      if (!res?.ok) {
        setConnectError(res?.error || 'Không thể mở phiên Windows Remote Desktop (RDP).');
        return;
      }
      persistRememberedPeer(idClean, passClean, res.deviceName);
      const modeLabel =
        res.mode === 'direct_vpn'
          ? 'Direct VPN (TCP+UDP)'
          : res.mode === 'direct_lan'
            ? 'Direct LAN (TCP+UDP)'
            : 'Kênh mã hóa 4G/Internet';
      setConnectSuccess(
        `Đã mở Windows Remote Desktop tới ${res.deviceName || idClean} qua ${modeLabel}${res.rdpUser ? ` · User: ${res.rdpUser}` : ''}`
      );
    } catch (err) {
      setConnectError(err instanceof Error ? err.message : 'Lỗi kết nối Remote Desktop.');
    } finally {
      setConnecting(false);
      setConnectingMode(null);
    }
  };

  const handleConnectDuoStream = async (overrideId?: string, overridePass?: string) => {
    const idClean = (overrideId ?? targetId).replace(/[^0-9]/g, '');
    const passClean = (overridePass ?? targetPassword).trim();
    if (idClean.length < 6 || !passClean) {
      setConnectError('Vui lòng nhập đầy đủ Mã máy (9 số) và Mật khẩu.');
      return;
    }
    if (!window.duo?.resolveInternetRemotePeer) return;
    setConnecting(true);
    setConnectingMode('duo');
    setConnectError('');
    setConnectSuccess('');
    try {
      const res = await window.duo.resolveInternetRemotePeer(idClean, passClean);
      if (!res?.ok || !res.url || !res.token) {
        setConnectError(res?.error || 'Không thể kết nối tới máy đích.');
        return;
      }
      const formatted = persistRememberedPeer(idClean, passClean, res.deviceName);
      onConnectInternetPeer({
        url: res.url,
        token: res.token,
        deviceName: res.deviceName || formatted,
        deviceId: formatted,
        os: res.os,
      });
    } catch (err) {
      setConnectError(err instanceof Error ? err.message : 'Lỗi kết nối Internet.');
    } finally {
      setConnecting(false);
      setConnectingMode(null);
    }
  };

  const handleRemoveSaved = (id: string) => {
    const clean = id.replace(/[^0-9]/g, '');
    const next = savedPeers.filter((p) => p.deviceId.replace(/[^0-9]/g, '') !== clean);
    setSavedPeers(next);
    savePeers(next);
  };

  const dotColor =
    status?.ready
      ? '#22C55E'
      : status?.state === 'connecting' || status?.state === 'downloading'
        ? '#D95D24'
        : status?.state === 'error'
          ? '#EF4444'
          : '#71717A';

  const renderSwitch = (checked: boolean, onClick: () => void, label: string, disabled = false) => (
    <button
      type="button"
      disabled={disabled}
      onClick={onClick}
      style={{
        display: 'flex',
        alignItems: 'center',
        gap: 10,
        background: 'transparent',
        border: 'none',
        padding: '2px 0',
        cursor: disabled ? 'not-allowed' : 'pointer',
        color: 'var(--ink-primary)',
        fontSize: 12.5,
        fontWeight: 500,
        textAlign: 'left',
      }}
    >
      <span
        style={{
          width: 36,
          height: 20,
          borderRadius: 99,
          background: checked ? '#D95D24' : 'var(--border-hairline)',
          position: 'relative',
          transition: 'background 150ms ease',
          flexShrink: 0,
        }}
      >
        <span
          style={{
            position: 'absolute',
            top: 2,
            left: checked ? 18 : 2,
            width: 16,
            height: 16,
            borderRadius: '50%',
            background: '#FFFFFF',
            boxShadow: '0 1px 3px rgba(0,0,0,0.3)',
            transition: 'left 150ms ease',
          }}
        />
      </span>
      <span>{label}</span>
    </button>
  );

  return (
    <div
      style={{
        display: 'flex',
        flexDirection: 'column',
        gap: 12,
      }}
    >
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 8 }}>
        <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
          <Globe size={15} color="var(--accent)" />
          <span style={{ fontSize: 13.5, fontWeight: 700, color: 'var(--ink-primary)' }}>
            Windows Remote Desktop (RDP) & Điều khiển qua Internet / 4G
          </span>
          <span
            style={{
              fontSize: 10.5,
              fontWeight: 700,
              padding: '2px 8px',
              borderRadius: 99,
              background: 'rgba(217, 93, 36, 0.14)',
              color: 'var(--accent)',
            }}
          >
            Tự setup · GDI/DirectX/AVC444
          </span>
        </div>
        <div style={{ display: 'flex', alignItems: 'center', gap: 6, fontSize: 11.5, color: 'var(--ink-secondary)' }}>
          <span
            style={{
              width: 8,
              height: 8,
              borderRadius: '50%',
              background: dotColor,
              display: 'inline-block',
              boxShadow: status?.ready ? '0 0 8px rgba(34, 197, 94, 0.65)' : undefined,
            }}
          />
          <span>{status?.statusMessage || 'Đang khởi tạo...'}</span>
        </div>
      </div>

      <div
        style={{
          display: 'grid',
          gridTemplateColumns: 'repeat(auto-fit, minmax(290px, 1fr))',
          gap: 14,
        }}
      >
        {/* LEFT PANEL: Máy này */}
        <div
          style={{
            background: 'var(--bg-canvas)',
            border: '1px solid var(--border-hairline)',
            borderRadius: 16,
            padding: 16,
            display: 'flex',
            flexDirection: 'column',
            gap: 12,
          }}
        >
          <div style={{ fontSize: 14, fontWeight: 700, color: 'var(--ink-primary)' }}>Máy này</div>

          <div style={{ display: 'flex', flexDirection: 'column', gap: 2 }}>
            <span style={{ fontSize: 11, color: 'var(--ink-muted)' }}>Mã máy</span>
            <span
              style={{
                fontSize: 26,
                fontWeight: 700,
                letterSpacing: '0.04em',
                fontFamily: 'var(--font-mono)',
                color: 'var(--ink-primary)',
                lineHeight: 1.15,
              }}
            >
              {status?.formattedDeviceId || '--- --- ---'}
            </span>
          </div>

          <div style={{ display: 'flex', flexDirection: 'column', gap: 2 }}>
            <span style={{ fontSize: 11, color: 'var(--ink-muted)' }}>Mật khẩu</span>
            <span
              style={{
                fontSize: 22,
                fontWeight: 600,
                letterSpacing: '0.03em',
                fontFamily: 'var(--font-mono)',
                color: 'var(--accent)',
                lineHeight: 1.15,
              }}
            >
              {status?.password || '••••••••••'}
            </span>
          </div>

          <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 8 }}>
            <button
              type="button"
              className="btn-pill btn-light"
              style={{ height: 34, fontSize: 12, justifyContent: 'center' }}
              onClick={handleCopyCredentials}
              disabled={!status}
            >
              {copied ? <Check size={13} /> : <Copy size={13} />}
              <span>{copied ? 'Đã sao chép' : 'Sao chép'}</span>
            </button>
            <button
              type="button"
              className="btn-pill btn-light"
              style={{ height: 34, fontSize: 12, justifyContent: 'center' }}
              onClick={() => void handleRotatePassword()}
              disabled={!status || rotating}
            >
              <RefreshCw size={13} />
              <span>{rotating ? 'Đang đổi...' : 'Đổi mật khẩu'}</span>
            </button>
          </div>

          <div style={{ display: 'flex', flexDirection: 'column', gap: 6, marginTop: 2 }}>
            {renderSwitch(
              Boolean(status?.enabled),
              () => void handleToggleAllow(),
              'Cho phép điều khiển máy này',
              togglingAllow
            )}
            {renderSwitch(
              startupEnabled,
              () => void handleToggleStartup(),
              'Mở cùng Windows'
            )}
            {renderSwitch(
              Boolean(status?.keepAwake),
              () => void handleToggleKeepAwake(),
              'Giữ máy không ngủ'
            )}
          </div>

          <div style={{ display: 'flex', flexDirection: 'column', gap: 5, marginTop: 'auto', paddingTop: 4 }}>
            <div style={{ display: 'flex', alignItems: 'center', gap: 7, fontSize: 11.5, color: 'var(--ink-secondary)' }}>
              <span
                style={{
                  width: 8,
                  height: 8,
                  borderRadius: '50%',
                  background: dotColor,
                  flexShrink: 0,
                }}
              />
              <span>{status?.statusMessage || 'Đang khởi tạo kết nối Internet...'}</span>
            </div>
            {rdpState && (
              <div
                style={{
                  display: 'flex',
                  alignItems: 'center',
                  justifyContent: 'space-between',
                  gap: 8,
                  padding: '6px 10px',
                  borderRadius: 10,
                  background: rdpState.enabled && rdpState.listening ? 'rgba(34, 197, 94, 0.10)' : 'rgba(217, 93, 36, 0.10)',
                  border: `1px solid ${rdpState.enabled && rdpState.listening ? 'rgba(34, 197, 94, 0.30)' : 'rgba(217, 93, 36, 0.30)'}`,
                  fontSize: 11,
                }}
              >
                <span style={{ display: 'inline-flex', alignItems: 'center', gap: 5, color: 'var(--ink-primary)', fontWeight: 600 }}>
                  <ShieldCheck size={13} color={rdpState.enabled && rdpState.listening ? '#22C55E' : '#D95D24'} />
                  <span>{rdpState.statusText}</span>
                </span>
                {rdpState.supported && (!(rdpState.enabled && rdpState.listening) || !rdpState.optimized60fps) && (
                  <button
                    type="button"
                    className="btn-pill btn-accent"
                    style={{ height: 24, padding: '0 9px', fontSize: 10.5, whiteSpace: 'nowrap', flexShrink: 0 }}
                    disabled={rdpSettingUp}
                    onClick={() => void handleAutoSetupRdp()}
                  >
                    {rdpSettingUp
                      ? 'Đang tối ưu...'
                      : rdpState.enabled && rdpState.listening
                        ? 'Tối ưu 60fps & P2P'
                        : 'Tự động bật RDP'}
                  </button>
                )}
              </div>
            )}
          </div>
        </div>

        {/* RIGHT PANEL: Điều khiển máy khác */}
        <div
          style={{
            background: 'var(--bg-canvas)',
            border: '1px solid var(--border-hairline)',
            borderRadius: 16,
            padding: 16,
            display: 'flex',
            flexDirection: 'column',
            gap: 10,
          }}
        >
          <div style={{ fontSize: 14, fontWeight: 700, color: 'var(--ink-primary)' }}>Điều khiển máy khác</div>

          <div style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
            <label style={{ fontSize: 11.5, color: 'var(--ink-muted)' }}>Mã máy</label>
            <input
              className="minimal-input"
              style={{ height: 36, fontSize: 14, fontFamily: 'var(--font-mono)', letterSpacing: '0.04em' }}
              value={targetId}
              onChange={(e) => {
                setTargetId(formatIdInput(e.target.value));
                if (connectError) setConnectError('');
              }}
              placeholder="Ví dụ: 699 480 923"
            />
          </div>

          <div style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
            <label style={{ fontSize: 11.5, color: 'var(--ink-muted)' }}>Mật khẩu</label>
            <div style={{ position: 'relative', display: 'flex', alignItems: 'center' }}>
              <input
                className="minimal-input"
                type={showTargetPass ? 'text' : 'password'}
                style={{ width: '100%', height: 36, fontSize: 13.5, fontFamily: 'var(--font-mono)', paddingRight: 34 }}
                value={targetPassword}
                onChange={(e) => {
                  setTargetPassword(e.target.value);
                  if (connectError) setConnectError('');
                }}
                onKeyDown={(e) => {
                  if (e.key === 'Enter' && !connecting) void handleConnectRdp();
                }}
                placeholder="Nhập mật khẩu máy đích"
              />
              <button
                type="button"
                onClick={() => setShowTargetPass((v) => !v)}
                style={{
                  position: 'absolute',
                  right: 8,
                  background: 'transparent',
                  border: 'none',
                  cursor: 'pointer',
                  color: 'var(--ink-muted)',
                  display: 'inline-flex',
                  padding: 2,
                }}
              >
                {showTargetPass ? <EyeOff size={14} /> : <Eye size={14} />}
              </button>
            </div>
          </div>

          <label
            style={{
              display: 'inline-flex',
              alignItems: 'center',
              gap: 7,
              fontSize: 12,
              color: 'var(--ink-primary)',
              cursor: 'pointer',
              userSelect: 'none',
            }}
          >
            <input
              type="checkbox"
              checked={rememberPassword}
              onChange={(e) => setRememberPassword(e.target.checked)}
              style={{ accentColor: '#D95D24', width: 15, height: 15 }}
            />
            <span>Nhớ mật khẩu</span>
          </label>

          <div style={{ display: 'grid', gridTemplateColumns: '1fr auto', gap: 8 }}>
            <button
              type="button"
              className="btn-pill btn-accent"
              style={{ height: 38, fontSize: 12.5, fontWeight: 700, justifyContent: 'center' }}
              disabled={connecting || targetId.replace(/[^0-9]/g, '').length < 6 || !targetPassword.trim()}
              onClick={() => void handleConnectRdp()}
            >
              <Monitor size={14} />
              <span>{connecting && connectingMode === 'rdp' ? 'Đang mở RDP...' : 'Remote Desktop (RDP)'}</span>
            </button>
            <button
              type="button"
              className="btn-pill btn-light"
              style={{ height: 38, padding: '0 12px', fontSize: 12, fontWeight: 600, justifyContent: 'center' }}
              title="Dùng luồng DUO H.264 (không khóa màn hình máy ở nhà, chạy cả Windows Home)"
              disabled={connecting || targetId.replace(/[^0-9]/g, '').length < 6 || !targetPassword.trim()}
              onClick={() => void handleConnectDuoStream()}
            >
              <Globe size={13} />
              <span>{connecting && connectingMode === 'duo' ? '...' : 'DUO H.264'}</span>
            </button>
          </div>

          {connectSuccess && (
            <div style={{ fontSize: 11.5, color: '#22C55E', fontWeight: 600 }}>
              {connectSuccess}
            </div>
          )}

          {connectError && (
            <div style={{ fontSize: 11.5, color: '#EF4444', fontWeight: 500 }}>
              {connectError}
            </div>
          )}

          <div style={{ fontSize: 11.5, color: 'var(--ink-muted)', lineHeight: 1.45 }}>
            Chỉ cần nhập Mã máy & Mật khẩu: DUO tự ưu tiên <strong>Direct TCP+UDP</strong> (LAN/Tailscale/WireGuard), tự mở cầu nối mã hóa qua 4G/Internet nếu khác mạng và bật thẳng Windows Remote Desktop.
          </div>

          {savedPeers.length > 0 && (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 5, marginTop: 2 }}>
              <span style={{ fontSize: 10.5, fontWeight: 600, color: 'var(--ink-muted)' }}>Máy đã lưu:</span>
              <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6 }}>
                {savedPeers.slice(0, 4).map((sp) => (
                  <div
                    key={sp.deviceId}
                    style={{
                      display: 'inline-flex',
                      alignItems: 'center',
                      gap: 5,
                      padding: '4px 8px',
                      borderRadius: 99,
                      border: '1px solid var(--border-hairline)',
                      background: 'var(--bg-surface)',
                      fontSize: 11,
                    }}
                  >
                    <button
                      type="button"
                      onClick={() => {
                        setTargetId(sp.deviceId);
                        setTargetPassword(sp.password);
                        void handleConnectRdp(sp.deviceId, sp.password);
                      }}
                      style={{
                        border: 'none',
                        background: 'transparent',
                        cursor: 'pointer',
                        color: 'var(--ink-primary)',
                        fontWeight: 600,
                        padding: 0,
                        fontSize: 11,
                      }}
                    >
                      {sp.deviceName && sp.deviceName !== sp.deviceId ? `${sp.deviceName} · ` : ''}
                      <span style={{ fontFamily: 'var(--font-mono)' }}>{sp.deviceId}</span>
                    </button>
                    <button
                      type="button"
                      title="Xóa khỏi danh sách đã lưu"
                      onClick={() => handleRemoveSaved(sp.deviceId)}
                      style={{
                        border: 'none',
                        background: 'transparent',
                        cursor: 'pointer',
                        color: 'var(--ink-muted)',
                        display: 'inline-flex',
                        padding: 0,
                      }}
                    >
                      <Trash2 size={11} />
                    </button>
                  </div>
                ))}
              </div>
            </div>
          )}
        </div>
      </div>
    </div>
  );
};
