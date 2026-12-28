import React, { useEffect, useRef, useState } from 'react';
import {
  Cloud,
  CloudOff,
  Eye,
  EyeOff,
  Globe,
  Laptop,
  LogOut,
  Mail,
  Monitor,
  Phone,
  RefreshCw,
  ShieldCheck,
  Smartphone,
  UserCheck,
} from 'lucide-react';
import { AccountLoginType, AccountSyncSnapshot, SyncedAccountDevice } from '../types';

interface AccountSyncCardProps {
  snapshot: AccountSyncSnapshot | null;
  onRefreshSnapshot: (snap: AccountSyncSnapshot | null) => void;
  onConnectAccountDeviceRdp: (dev: SyncedAccountDevice) => Promise<void>;
  onConnectAccountDeviceDuo: (dev: SyncedAccountDevice) => void;
  onConnectAccountDeviceLan: (dev: SyncedAccountDevice) => void;
  onPushLocalSettingsNow: () => void;
}

export const AccountSyncCard: React.FC<AccountSyncCardProps> = ({
  snapshot,
  onRefreshSnapshot,
  onConnectAccountDeviceRdp,
  onConnectAccountDeviceDuo,
  onConnectAccountDeviceLan,
  onPushLocalSettingsNow,
}) => {
  const [loginType, setLoginType] = useState<AccountLoginType>('email');
  const [identifier, setIdentifier] = useState('');
  const [syncPassword, setSyncPassword] = useState('');
  const [showPass, setShowPass] = useState(false);
  const idInputRef = useRef<HTMLInputElement | null>(null);
  const passInputRef = useRef<HTMLInputElement | null>(null);
  const submitBtnRef = useRef<HTMLButtonElement | null>(null);
  const [busy, setBusy] = useState(false);
  const [syncing, setSyncing] = useState(false);
  const [error, setError] = useState('');
  const [infoMsg, setInfoMsg] = useState('');
  const [showForm, setShowForm] = useState(false);
  const [connectingKey, setConnectingKey] = useState('');

  useEffect(() => {
    if (snapshot?.signedIn) {
      setShowForm(false);
    }
  }, [snapshot?.signedIn]);

  const handleSignIn = async () => {
    if (!window.duo?.signInAccountSync) return;
    setBusy(true);
    setError('');
    setInfoMsg('');
    try {
      const res = await window.duo.signInAccountSync(loginType, identifier, syncPassword);
      if (!res?.ok) {
        setError(res?.error || 'Không thể đăng nhập tài khoản.');
        return;
      }
      if (res.snapshot) onRefreshSnapshot(res.snapshot);
      onPushLocalSettingsNow();
      setInfoMsg('Đã đăng nhập — đang đồng bộ thiết bị và cài đặt ứng dụng...');
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Lỗi đăng nhập.');
    } finally {
      setBusy(false);
    }
  };

  const handleSignOut = async () => {
    if (!window.duo?.signOutAccountSync) return;
    setBusy(true);
    try {
      const snap = await window.duo.signOutAccountSync();
      onRefreshSnapshot(snap);
      setInfoMsg('');
      setError('');
    } finally {
      setBusy(false);
    }
  };

  const handleSyncNow = async () => {
    if (!window.duo?.triggerAccountSyncNow) return;
    setSyncing(true);
    try {
      onPushLocalSettingsNow();
      const snap = await window.duo.triggerAccountSyncNow();
      if (snap) onRefreshSnapshot(snap);
    } finally {
      setTimeout(() => setSyncing(false), 450);
    }
  };

  const remoteDevices = (snapshot?.devices || []).filter((d) => !d.isSelf);
  const lastSyncLabel = snapshot?.lastSyncedAt
    ? new Date(snapshot.lastSyncedAt).toLocaleTimeString('vi-VN', { hour: '2-digit', minute: '2-digit', second: '2-digit' })
    : '';

  return (
    <div
      style={{
        display: 'flex',
        flexDirection: 'column',
        gap: 10,
      }}
    >
      {/* Top Account Strip */}
      <div
        style={{
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'space-between',
          flexWrap: 'wrap',
          gap: 10,
        }}
      >
        <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
          {snapshot?.signedIn ? (
            <UserCheck size={15} color="#22C55E" />
          ) : (
            <CloudOff size={15} color="var(--ink-muted)" />
          )}
          <span style={{ fontSize: 13.5, fontWeight: 700, color: 'var(--ink-primary)' }}>
            {snapshot?.signedIn
              ? `Tài khoản: ${snapshot.identifier}`
              : 'Đồng bộ tài khoản (Gmail / Số điện thoại)'}
          </span>
          {snapshot?.signedIn ? (
            <span
              style={{
                fontSize: 10.5,
                fontWeight: 700,
                padding: '2px 8px',
                borderRadius: 99,
                background: 'rgba(34, 197, 94, 0.14)',
                color: '#22C55E',
              }}
            >
              {snapshot.brokersConnected > 0 ? 'Đã đồng bộ E2EE' : 'Đang đồng bộ...'}
              {lastSyncLabel ? ` · ${lastSyncLabel}` : ''}
            </span>
          ) : (
            <span
              style={{
                fontSize: 10.5,
                fontWeight: 600,
                padding: '2px 8px',
                borderRadius: 99,
                background: 'rgba(217, 93, 36, 0.12)',
                color: 'var(--accent)',
              }}
            >
              Tùy chọn · Không đăng nhập vẫn dùng LAN / Hotspot / USB
            </span>
          )}
        </div>

        <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
          {snapshot?.signedIn ? (
            <>
              <button
                type="button"
                className="btn-pill btn-light"
                style={{ height: 30, padding: '0 10px', fontSize: 11.5 }}
                disabled={syncing}
                onClick={() => void handleSyncNow()}
              >
                <RefreshCw size={12} />
                <span>{syncing ? 'Đang đồng bộ...' : 'Đồng bộ ngay'}</span>
              </button>
              <button
                type="button"
                className="btn-pill btn-light"
                style={{ height: 30, padding: '0 10px', fontSize: 11.5 }}
                disabled={busy}
                onClick={() => void handleSignOut()}
              >
                <LogOut size={12} />
                <span>Đăng xuất</span>
              </button>
            </>
          ) : (
            <button
              type="button"
              className="btn-pill btn-accent"
              style={{ height: 32, padding: '0 14px', fontSize: 12, fontWeight: 700 }}
              onClick={() => setShowForm((v) => !v)}
            >
              <Cloud size={13} />
              <span>{showForm ? 'Ẩn đăng nhập' : 'Đăng nhập Gmail / SĐT'}</span>
            </button>
          )}
        </div>
      </div>

      {/* Sign-in Form (Only when user clicks to sign in — NEVER blocks LAN / Hotspot / USB!) */}
      {!snapshot?.signedIn && showForm && (
        <div
          style={{
            background: 'var(--bg-canvas)',
            border: '1px solid var(--border-hairline)',
            borderRadius: 14,
            padding: 14,
            display: 'flex',
            flexDirection: 'column',
            gap: 10,
          }}
        >
          <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 8 }}>
            <div className="segmented" style={{ padding: 2 }}>
              <button
                type="button"
                className={loginType === 'email' ? 'active' : ''}
                style={{ padding: '4px 12px', fontSize: 11.5, display: 'inline-flex', alignItems: 'center', gap: 5 }}
                onClick={() => {
                  setLoginType('email');
                  setError('');
                }}
              >
                <Mail size={12} />
                <span>Gmail / Email</span>
              </button>
              <button
                type="button"
                className={loginType === 'phone' ? 'active' : ''}
                style={{ padding: '4px 12px', fontSize: 11.5, display: 'inline-flex', alignItems: 'center', gap: 5 }}
                onClick={() => {
                  setLoginType('phone');
                  setError('');
                }}
              >
                <Phone size={12} />
                <span>Số điện thoại</span>
              </button>
            </div>
            <span style={{ fontSize: 11, color: 'var(--ink-muted)', display: 'inline-flex', alignItems: 'center', gap: 4 }}>
              <ShieldCheck size={12} color="var(--accent)" />
              <span>Mã hóa đầu-cuối AES-256-GCM</span>
            </span>
          </div>

          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(200px, 1fr))', gap: 8 }}>
            <input
              ref={idInputRef}
              className="minimal-input"
              style={{ height: 36, fontSize: 12.5 }}
              value={identifier}
              onChange={(e) => {
                setIdentifier(e.target.value);
                if (error) setError('');
              }}
              onKeyDown={(e) => {
                if (e.key === 'ArrowDown' || e.key === 'Enter') {
                  e.preventDefault();
                  passInputRef.current?.focus();
                }
              }}
              placeholder={loginType === 'email' ? 'tenban@gmail.com' : '0901234567 hoặc +84901234567'}
            />
            <div style={{ position: 'relative', display: 'flex', alignItems: 'center' }}>
              <input
                ref={passInputRef}
                className="minimal-input"
                type={showPass ? 'text' : 'password'}
                style={{ width: '100%', height: 36, fontSize: 12.5, paddingRight: 32 }}
                value={syncPassword}
                onChange={(e) => {
                  setSyncPassword(e.target.value);
                  if (error) setError('');
                }}
                onKeyDown={(e) => {
                  if (e.key === 'ArrowUp') {
                    e.preventDefault();
                    idInputRef.current?.focus();
                  } else if (e.key === 'ArrowDown') {
                    e.preventDefault();
                    submitBtnRef.current?.focus();
                  } else if (e.key === 'Enter' && !busy) {
                    void handleSignIn();
                  }
                }}
                placeholder="Mật khẩu đồng bộ (dùng chung mọi máy)"
              />
              <button
                type="button"
                onClick={() => setShowPass((v) => !v)}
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
                {showPass ? <EyeOff size={14} /> : <Eye size={14} />}
              </button>
            </div>
            <button
              ref={submitBtnRef}
              type="button"
              className="btn-pill btn-accent"
              style={{ height: 36, fontSize: 12.5, fontWeight: 700, justifyContent: 'center' }}
              disabled={busy || !identifier.trim() || syncPassword.trim().length < 4}
              onKeyDown={(e) => {
                if (e.key === 'ArrowUp') {
                  e.preventDefault();
                  passInputRef.current?.focus();
                }
              }}
              onClick={() => void handleSignIn()}
            >
              <Cloud size={13} />
              <span>{busy ? 'Đang đăng nhập...' : 'Đăng nhập & Đồng bộ'}</span>
            </button>
          </div>

          <div style={{ fontSize: 11, color: 'var(--ink-muted)', lineHeight: 1.4 }}>
            Đăng nhập cùng <strong>Gmail / Số điện thoại</strong> và <strong>Mật khẩu đồng bộ</strong> trên các thiết bị để tự động đồng bộ danh sách máy (kết nối 1 chạm qua 4G/RDP/LAN) và toàn bộ cài đặt (Dark mode, ngôn ngữ, chuột KVM, tên thiết bị, máy đã lưu).
          </div>
          {error && <div style={{ fontSize: 11.5, color: '#EF4444', fontWeight: 600 }}>{error}</div>}
        </div>
      )}

      {/* Signed-in Status & Synced Account Devices */}
      {snapshot?.signedIn && (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
          {snapshot.lastError && (
            <div style={{ fontSize: 11.5, color: '#EF4444', fontWeight: 600 }}>{snapshot.lastError}</div>
          )}
          {infoMsg && (
            <div style={{ fontSize: 11.5, color: '#22C55E', fontWeight: 500 }}>{infoMsg}</div>
          )}
          {remoteDevices.length > 0 ? (
            <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(260px, 1fr))', gap: 10 }}>
              {remoteDevices.map((dev) => {
                const isWin = dev.os === 'windows';
                const busyThis = connectingKey === dev.deviceKey;
                return (
                  <div
                    key={dev.deviceKey}
                    style={{
                      background: 'var(--bg-canvas)',
                      border: `1px solid ${dev.online ? 'rgba(34, 197, 94, 0.35)' : 'var(--border-hairline)'}`,
                      borderRadius: 14,
                      padding: '10px 12px',
                      display: 'flex',
                      flexDirection: 'column',
                      gap: 8,
                    }}
                  >
                    <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 6 }}>
                      <div style={{ display: 'flex', alignItems: 'center', gap: 7, minWidth: 0 }}>
                        {isWin ? (
                          <Laptop size={14} color="var(--accent)" style={{ flexShrink: 0 }} />
                        ) : (
                          <Smartphone size={14} color="var(--accent)" style={{ flexShrink: 0 }} />
                        )}
                        <span
                          style={{
                            fontSize: 12.5,
                            fontWeight: 700,
                            color: 'var(--ink-primary)',
                            overflow: 'hidden',
                            textOverflow: 'ellipsis',
                            whiteSpace: 'nowrap',
                          }}
                        >
                          {dev.deviceName}
                        </span>
                      </div>
                      <span
                        style={{
                          fontSize: 10,
                          fontWeight: 700,
                          color: dev.online ? '#22C55E' : 'var(--ink-muted)',
                          whiteSpace: 'nowrap',
                        }}
                      >
                        ● {dev.online ? 'Trực tuyến' : 'Ngoại tuyến'}
                      </span>
                    </div>

                    <div style={{ fontSize: 11, color: 'var(--ink-muted)', fontFamily: 'var(--font-mono)' }}>
                      ID: {dev.deviceId} {dev.lanIp ? `· ${dev.lanIp}` : ''}
                    </div>

                    <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
                      {isWin && dev.rdpEnabled && (
                        <button
                          type="button"
                          className="btn-pill btn-accent"
                          style={{ height: 28, padding: '0 10px', fontSize: 11, fontWeight: 700 }}
                          disabled={busyThis}
                          onClick={async () => {
                            setConnectingKey(dev.deviceKey);
                            try {
                              await onConnectAccountDeviceRdp(dev);
                            } finally {
                              setConnectingKey('');
                            }
                          }}
                        >
                          <Monitor size={11} />
                          <span>{busyThis ? '...' : 'Remote Desktop'}</span>
                        </button>
                      )}
                      {dev.tunnelUrl && dev.internetToken && (
                        <button
                          type="button"
                          className="btn-pill btn-light"
                          style={{ height: 28, padding: '0 10px', fontSize: 11, fontWeight: 600 }}
                          onClick={() => onConnectAccountDeviceDuo(dev)}
                        >
                          <Globe size={11} />
                          <span>DUO 4G</span>
                        </button>
                      )}
                      {dev.lanIp && dev.lanIp !== '127.0.0.1' && (
                        <button
                          type="button"
                          className="btn-pill btn-light"
                          style={{ height: 28, padding: '0 10px', fontSize: 11, fontWeight: 600 }}
                          onClick={() => onConnectAccountDeviceLan(dev)}
                        >
                          <span>LAN</span>
                        </button>
                      )}
                    </div>
                  </div>
                );
              })}
            </div>
          ) : (
            <div style={{ fontSize: 11.5, color: 'var(--ink-muted)' }}>
              Đã đăng nhập <strong>{snapshot.identifier}</strong>. Hãy đăng nhập cùng tài khoản & mật khẩu đồng bộ này trên điện thoại hoặc PC khác để tự hiện thiết bị và đồng bộ cài đặt tức thì.
            </div>
          )}
        </div>
      )}
    </div>
  );
};
