import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  Check,
  Eye,
  EyeOff,
  FolderUp,
  Laptop,
  Loader2,
  LogOut,
  Monitor,
  MonitorUp,
  Power,
  RefreshCw,
  Smartphone,
  Speaker,
  Tablet,
  Tv,
  UserCheck,
  Volume2,
  X,
} from 'lucide-react';
import { AccountLoginType, AccountSyncSnapshot } from '../types';
import { SuperDeviceFormFactor, SuperDeviceNode } from '../utils/superDeviceEngine';

interface SuperDeviceViewProps {
  selfName: string;
  devices: SuperDeviceNode[];
  connectingKey: string | null;
  statusHint?: string;
  accountSync: AccountSyncSnapshot | null;
  activeControlLabel?: string;
  onReturnToControl?: () => void;
  onSmartConnect: (node: SuperDeviceNode) => void;
  onExtendScreen: (node: SuperDeviceNode) => void;
  onToggleAudioSpeaker: (node: SuperDeviceNode) => void;
  onSendFileToDevice: (node: SuperDeviceNode) => void;
  onDisconnectDevice: (node: SuperDeviceNode) => void;
  onRefreshScan: () => void;
  onOpenAccountModal: () => void;
}

function renderDeviceIcon(form: SuperDeviceFormFactor, size: number, color: string) {
  switch (form) {
    case 'laptop':
      return <Laptop size={size} strokeWidth={1.7} color={color} />;
    case 'tablet':
      return <Tablet size={size} strokeWidth={1.7} color={color} />;
    case 'tv':
      return <Tv size={size} strokeWidth={1.7} color={color} />;
    case 'speaker':
      return <Speaker size={size} strokeWidth={1.7} color={color} />;
    default:
      return <Smartphone size={size} strokeWidth={1.7} color={color} />;
  }
}

export const SuperDeviceView: React.FC<SuperDeviceViewProps> = ({
  selfName,
  devices,
  connectingKey,
  statusHint = '',
  accountSync,
  activeControlLabel = '',
  onReturnToControl,
  onSmartConnect,
  onExtendScreen,
  onToggleAudioSpeaker,
  onSendFileToDevice,
  onDisconnectDevice,
  onRefreshScan,
  onOpenAccountModal,
}) => {
  const stageRef = useRef<HTMLDivElement | null>(null);
  const [stageSize, setStageSize] = useState({ w: 960, h: 600 });
  const [pulseEpoch, setPulseEpoch] = useState(0);
  const [selectedMenuNode, setSelectedMenuNode] = useState<SuperDeviceNode | null>(null);
  const [draggingKey, setDraggingKey] = useState<string | null>(null);
  const [dragDelta, setDragDelta] = useState<{ x: number; y: number }>({ x: 0, y: 0 });
  const [nearCenter, setNearCenter] = useState(false);

  const dragOriginRef = useRef<{
    key: string;
    startX: number;
    startY: number;
    baseX: number;
    baseY: number;
    moved: boolean;
  } | null>(null);

  useEffect(() => {
    const el = stageRef.current;
    if (!el) return;
    const update = () => {
      const r = el.getBoundingClientRect();
      if (r.width > 0 && r.height > 0) {
        setStageSize({ w: r.width, h: r.height });
      }
    };
    update();
    const ro = new ResizeObserver(update);
    ro.observe(el);
    return () => ro.disconnect();
  }, []);

  const cx = stageSize.w / 2;
  const cy = stageSize.h * 0.56;
  const minDim = Math.min(stageSize.w, stageSize.h);
  const centerRadius = Math.max(46, Math.min(58, minDim * 0.1));
  const orbRadius = Math.max(32, Math.min(39, minDim * 0.068));
  const dockedOrbitR = centerRadius + orbRadius - 6;
  const outerOrbitR = Math.max(158, Math.min(minDim * 0.36, 235));

  const dockedDevices = useMemo(() => devices.filter((d) => d.connected), [devices]);
  const orbitalDevices = useMemo(() => devices.filter((d) => !d.connected), [devices]);

  // Huawei Super Device geometry:
  // - Connected devices magnetically dock onto the lower-left / lower-right rim of the center orb
  // - Available/nearby/synced devices float gracefully in an upper semi-orbital arc around the hub
  const positionedNodes = useMemo(() => {
    const result: Array<{ node: SuperDeviceNode; x: number; y: number; docked: boolean }> = [];

    const dockedAngles = [-215, -325, -185, -355, -245, -295];
    dockedDevices.forEach((node, i) => {
      const deg = dockedAngles[i % dockedAngles.length];
      const rad = (deg * Math.PI) / 180;
      const ringBoost = Math.floor(i / dockedAngles.length) * (orbRadius * 1.7);
      const r = dockedOrbitR + ringBoost;
      result.push({
        node,
        x: cx + Math.cos(rad) * r,
        y: cy + Math.sin(rad) * r,
        docked: true,
      });
    });

    const count = orbitalDevices.length;
    orbitalDevices.forEach((node, i) => {
      let deg: number;
      if (count === 1) {
        deg = -90;
      } else if (count === 2) {
        deg = i === 0 ? -135 : -45;
      } else if (count === 3) {
        deg = [-165, -90, -15][i];
      } else if (count <= 5) {
        const span = 185;
        const start = -90 - span / 2;
        deg = start + (span * i) / (count - 1);
      } else {
        deg = -90 + (360 * i) / count;
      }
      const rad = (deg * Math.PI) / 180;
      const r = count > 6 && i % 2 === 1 ? outerOrbitR + 68 : outerOrbitR;
      result.push({
        node,
        x: cx + Math.cos(rad) * r,
        y: cy + Math.sin(rad) * r,
        docked: false,
      });
    });

    return result;
  }, [cx, cy, dockedDevices, orbitalDevices, dockedOrbitR, outerOrbitR, orbRadius]);

  // Keep open quick-action menu synced with latest device state
  const liveMenuNode = selectedMenuNode
    ? devices.find((d) => d.key === selectedMenuNode.key) || null
    : null;

  const handlePointerDown = (
    e: React.PointerEvent<HTMLDivElement>,
    node: SuperDeviceNode,
    baseX: number,
    baseY: number
  ) => {
    if (e.button === 2) return; // right-click handled by onContextMenu
    e.currentTarget.setPointerCapture(e.pointerId);
    dragOriginRef.current = {
      key: node.key,
      startX: e.clientX,
      startY: e.clientY,
      baseX,
      baseY,
      moved: false,
    };
    setDraggingKey(node.key);
    setDragDelta({ x: 0, y: 0 });
    setNearCenter(false);
  };

  const handlePointerMove = (e: React.PointerEvent<HTMLDivElement>) => {
    const orig = dragOriginRef.current;
    if (!orig) return;
    const dx = e.clientX - orig.startX;
    const dy = e.clientY - orig.startY;
    if (Math.hypot(dx, dy) > 8) {
      orig.moved = true;
    }
    setDragDelta({ x: dx, y: dy });
    const distToCenter = Math.hypot(orig.baseX + dx - cx, orig.baseY + dy - cy);
    setNearCenter(distToCenter <= centerRadius + orbRadius * 0.85);
  };

  const handlePointerUp = (e: React.PointerEvent<HTMLDivElement>, node: SuperDeviceNode) => {
    const orig = dragOriginRef.current;
    if (!orig || orig.key !== node.key) return;
    try {
      e.currentTarget.releasePointerCapture(e.pointerId);
    } catch {
      // ignore
    }
    const dx = e.clientX - orig.startX;
    const dy = e.clientY - orig.startY;
    const distToCenter = Math.hypot(orig.baseX + dx - cx, orig.baseY + dy - cy);
    const snapped = orig.moved && distToCenter <= centerRadius + orbRadius * 0.95;
    const wasTap = !orig.moved;

    dragOriginRef.current = null;
    setDraggingKey(null);
    setDragDelta({ x: 0, y: 0 });
    setNearCenter(false);

    if (snapped || wasTap) {
      setSelectedMenuNode(null);
      onSmartConnect(node);
    }
  };

  const ringRadii = [
    centerRadius + 46,
    outerOrbitR,
    outerOrbitR + 82,
    outerOrbitR + 164,
  ];

  return (
    <div
      ref={stageRef}
      className="duo-super-stage"
      onClick={() => {
        if (selectedMenuNode) setSelectedMenuNode(null);
      }}
    >
      {/* Concentric Huawei-Super-Device-inspired orbital rings in DUO warm terracotta aesthetic */}
      <svg
        className="duo-super-rings"
        width={stageSize.w}
        height={stageSize.h}
        viewBox={`0 0 ${stageSize.w} ${stageSize.h}`}
        aria-hidden="true"
      >
        <defs>
          <radialGradient id="duoOrbitalGlow" cx="50%" cy="50%" r="50%">
            <stop offset="0%" stopColor="#D95D24" stopOpacity="0.20" />
            <stop offset="48%" stopColor="#D95D24" stopOpacity="0.08" />
            <stop offset="100%" stopColor="#D95D24" stopOpacity="0.0" />
          </radialGradient>
        </defs>

        <circle
          cx={cx}
          cy={cy}
          r={ringRadii[3]}
          fill="url(#duoOrbitalGlow)"
        />
        {ringRadii.map((r, idx) => (
          <circle
            key={idx}
            cx={cx}
            cy={cy}
            r={r}
            fill={idx === 0 ? 'rgba(217, 93, 36, 0.08)' : idx === 1 ? 'rgba(217, 93, 36, 0.045)' : 'none'}
            stroke="var(--duo-super-ring)"
            strokeWidth={idx === 0 && nearCenter ? 2 : 1}
            opacity={idx === 0 && nearCenter ? 0.95 : 1 - idx * 0.18}
          />
        ))}
        {/* Subtle decorative orbital dust particles */}
        <circle cx={cx - outerOrbitR * 0.72} cy={cy - outerOrbitR * 0.69} r="4" fill="var(--duo-super-particle)" />
        <circle cx={cx + outerOrbitR * 0.56} cy={cy - outerOrbitR * 0.83} r="5.5" fill="var(--duo-super-particle)" />
      </svg>

      {/* Active control quick-return floating pill (only visible when an active control session is running) */}
      {activeControlLabel && onReturnToControl && (
        <button
          type="button"
          className="duo-super-return-pill"
          onClick={(e) => {
            e.stopPropagation();
            onReturnToControl();
          }}
        >
          <span className="duo-super-live-dot" />
          <span>{activeControlLabel}</span>
          <span className="duo-super-return-cta">Mở màn hình →</span>
        </button>
      )}

      {/* Center Hub Orb: THIS DEVICE */}
      <button
        type="button"
        className={`duo-super-center-orb ${nearCenter ? 'is-magnet' : ''} ${pulseEpoch > 0 ? 'is-pulsing' : ''}`}
        style={{
          left: cx,
          top: cy,
          width: centerRadius * 2,
          height: centerRadius * 2,
        }}
        title="Nhấn để quét lại thiết bị xung quanh"
        onClick={(e) => {
          e.stopPropagation();
          setSelectedMenuNode(null);
          setPulseEpoch((n) => n + 1);
          onRefreshScan();
        }}
      >
        <Laptop size={Math.round(centerRadius * 0.62)} strokeWidth={1.7} color="#FFFFFF" />
      </button>

      {/* Clean center device label */}
      <div
        className="duo-super-center-label"
        style={{ left: cx, top: cy + centerRadius + 14 }}
      >
        {selfName || 'Máy tính này'}
      </div>

      {/* Surrounding Device Orbs (Docked Connected + Outer Orbital Ring) */}
      {positionedNodes.map(({ node, x, y, docked }) => {
        const isDragging = draggingKey === node.key;
        const isConnecting = connectingKey === node.key;
        const drawX = isDragging ? x + dragDelta.x : x;
        const drawY = isDragging ? y + dragDelta.y : y;
        const size = docked ? Math.round(orbRadius * 1.72) : orbRadius * 2;

        return (
          <div
            key={node.key}
            className={`duo-super-node-wrap ${docked ? 'is-docked' : ''} ${isDragging ? 'is-dragging' : ''}`}
            style={{
              left: drawX,
              top: drawY,
              zIndex: isDragging ? 40 : docked ? 22 : 15,
            }}
            onPointerDown={(e) => handlePointerDown(e, node, x, y)}
            onPointerMove={handlePointerMove}
            onPointerUp={(e) => handlePointerUp(e, node)}
            onPointerCancel={() => {
              dragOriginRef.current = null;
              setDraggingKey(null);
              setDragDelta({ x: 0, y: 0 });
              setNearCenter(false);
            }}
            onContextMenu={(e) => {
              e.preventDefault();
              e.stopPropagation();
              setSelectedMenuNode(node);
            }}
          >
            <div
              className={`duo-super-orb ${docked ? 'is-docked' : ''} ${!node.online ? 'is-standby' : ''}`}
              style={{ width: size, height: size }}
              title={`${node.name} · Nhấn hoặc kéo vào tâm để điều khiển · Chuột phải để chọn tác vụ`}
            >
              {isConnecting ? (
                <Loader2
                  size={Math.round(size * 0.38)}
                  className="duo-spin"
                  color={docked ? '#FFFFFF' : 'var(--accent)'}
                />
              ) : (
                renderDeviceIcon(
                  node.formFactor,
                  Math.round(size * 0.42),
                  docked ? '#FFFFFF' : 'var(--ink-primary)'
                )
              )}

              {/* Ultra-subtle availability dot */}
              {!docked && (
                <span
                  className={`duo-super-node-dot ${node.online ? 'online' : ''}`}
                />
              )}
            </div>

            <div className="duo-super-node-name">{node.name}</div>
          </div>
        );
      })}

      {/* Minimalist Floating Action Capsule (only on right-click of a device orb) */}
      {liveMenuNode && (
        <div
          className="duo-super-action-sheet"
          onClick={(e) => e.stopPropagation()}
        >
          <div className="duo-super-action-head">
            <span className="duo-super-action-title">{liveMenuNode.name}</span>
            <span className="duo-super-action-badge">{liveMenuNode.routeBadge}</span>
            <button
              type="button"
              className="duo-super-action-close"
              onClick={() => setSelectedMenuNode(null)}
            >
              <X size={13} />
            </button>
          </div>
          <div className="duo-super-action-row">
            <button
              type="button"
              className="duo-super-act-btn primary"
              onClick={() => {
                setSelectedMenuNode(null);
                onSmartConnect(liveMenuNode);
              }}
            >
              <Monitor size={15} />
              <span>Điều khiển</span>
            </button>
            {liveMenuNode.os === 'android' && (
              <button
                type="button"
                className="duo-super-act-btn"
                onClick={() => {
                  setSelectedMenuNode(null);
                  onExtendScreen(liveMenuNode);
                }}
              >
                <MonitorUp size={15} />
                <span>Màn hình phụ</span>
              </button>
            )}
            {liveMenuNode.connected && liveMenuNode.peer && (
              <button
                type="button"
                className="duo-super-act-btn"
                onClick={() => {
                  setSelectedMenuNode(null);
                  onToggleAudioSpeaker(liveMenuNode);
                }}
              >
                <Volume2 size={15} />
                <span>{liveMenuNode.peer.audioSyncEnabled ? 'Tắt loa' : 'Phát loa'}</span>
              </button>
            )}
            {(liveMenuNode.connected || liveMenuNode.lanIp) && (
              <button
                type="button"
                className="duo-super-act-btn"
                onClick={() => {
                  setSelectedMenuNode(null);
                  onSendFileToDevice(liveMenuNode);
                }}
              >
                <FolderUp size={15} />
                <span>Gửi tệp</span>
              </button>
            )}
            {liveMenuNode.connected && (
              <button
                type="button"
                className="duo-super-act-btn danger"
                onClick={() => {
                  setSelectedMenuNode(null);
                  onDisconnectDevice(liveMenuNode);
                }}
              >
                <Power size={15} />
                <span>Ngắt</span>
              </button>
            )}
          </div>
        </div>
      )}

      {/* Quiet bottom status / single-line Gmail/Phone sign-in prompt */}
      <div className="duo-super-footer">
        {statusHint ? (
          <div className="duo-super-status-pill">
            <Loader2 size={13} className="duo-spin" color="var(--accent)" />
            <span>{statusHint}</span>
          </div>
        ) : !accountSync?.signedIn ? (
          <button
            type="button"
            className="duo-super-account-cta"
            onClick={(e) => {
              e.stopPropagation();
              onOpenAccountModal();
            }}
          >
            <UserCheck size={14} color="var(--accent)" />
            <span>Đăng nhập Gmail hoặc SĐT để tự động đồng bộ mọi thiết bị</span>
          </button>
        ) : devices.length === 0 ? (
          <div className="duo-super-hint">
            Đang tự động tìm thiết bị xung quanh và trong tài khoản {accountSync.identifier}
          </div>
        ) : (
          <div className="duo-super-hint">
            Chạm hoặc kéo thiết bị vào tâm để kết nối · Chuột phải để chọn tác vụ khác
          </div>
        )}
      </div>
    </div>
  );
};

interface MinimalAccountModalProps {
  open: boolean;
  accountSync: AccountSyncSnapshot | null;
  onSyncChange: (snap: AccountSyncSnapshot) => void;
  onClose: () => void;
}

export const MinimalAccountModal: React.FC<MinimalAccountModalProps> = ({
  open,
  accountSync,
  onSyncChange,
  onClose,
}) => {
  const [loginType, setLoginType] = useState<AccountLoginType>('email');
  const [identifier, setIdentifier] = useState('');
  const [syncPassword, setSyncPassword] = useState('');
  const [showPass, setShowPass] = useState(false);
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState('');

  if (!open) return null;

  const handleSignIn = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!window.duo?.signInAccountSync) return;
    setBusy(true);
    setErr('');
    try {
      const res = await window.duo.signInAccountSync(loginType, identifier.trim(), syncPassword);
      if (res?.snapshot) onSyncChange(res.snapshot);
      if (!res?.ok) {
        setErr(res?.error || 'Không thể đăng nhập đồng bộ.');
      } else {
        setSyncPassword('');
        onClose();
      }
    } finally {
      setBusy(false);
    }
  };

  return (
    <div
      style={{
        position: 'fixed',
        inset: 0,
        zIndex: 130,
        background: 'rgba(11, 11, 13, 0.48)',
        backdropFilter: 'blur(10px)',
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        padding: 20,
      }}
      onClick={onClose}
    >
      <div
        style={{
          width: 400,
          maxWidth: '92vw',
          background: 'var(--bg-surface)',
          border: '1px solid var(--border-hairline)',
          borderRadius: 24,
          padding: 24,
          boxShadow: '0 24px 64px rgba(0,0,0,0.28)',
          display: 'flex',
          flexDirection: 'column',
          gap: 14,
        }}
        onClick={(e) => e.stopPropagation()}
      >
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
          <div style={{ fontSize: 16, fontWeight: 700, color: 'var(--ink-primary)' }}>
            {accountSync?.signedIn ? 'Tài khoản DUO' : 'Đăng nhập đồng bộ'}
          </div>
          <button type="button" className="win-btn" onClick={onClose}>
            <X size={15} />
          </button>
        </div>

        {accountSync?.signedIn ? (
          <>
            <div
              style={{
                padding: '14px 16px',
                borderRadius: 16,
                background: 'var(--bg-canvas)',
                border: '1px solid var(--border-hairline)',
                display: 'flex',
                alignItems: 'center',
                gap: 12,
              }}
            >
              <div
                style={{
                  width: 38,
                  height: 38,
                  borderRadius: '50%',
                  background: 'var(--accent)',
                  color: '#FFFFFF',
                  display: 'flex',
                  alignItems: 'center',
                  justifyContent: 'center',
                  flexShrink: 0,
                }}
              >
                <Check size={18} />
              </div>
              <div style={{ minWidth: 0, flex: 1 }}>
                <div
                  style={{
                    fontSize: 13.5,
                    fontWeight: 700,
                    color: 'var(--ink-primary)',
                    overflow: 'hidden',
                    textOverflow: 'ellipsis',
                    whiteSpace: 'nowrap',
                  }}
                >
                  {accountSync.identifier}
                </div>
                <div style={{ fontSize: 11.5, color: 'var(--ink-secondary)', marginTop: 2 }}>
                  Tự động đồng bộ thiết bị & kết nối mượt nhất
                </div>
              </div>
            </div>
            <div style={{ display: 'flex', gap: 8 }}>
              <button
                type="button"
                className="btn-pill btn-light"
                style={{ flex: 1, height: 38, justifyContent: 'center' }}
                onClick={async () => {
                  const snap = await window.duo?.triggerAccountSyncNow?.();
                  if (snap) onSyncChange(snap);
                }}
              >
                <RefreshCw size={14} />
                <span>Đồng bộ ngay</span>
              </button>
              <button
                type="button"
                className="btn-pill btn-light"
                style={{ flex: 1, height: 38, justifyContent: 'center', color: 'var(--accent)' }}
                onClick={async () => {
                  const snap = await window.duo?.signOutAccountSync?.();
                  if (snap) onSyncChange(snap);
                  onClose();
                }}
              >
                <LogOut size={14} />
                <span>Đăng xuất</span>
              </button>
            </div>
          </>
        ) : (
          <form onSubmit={(e) => void handleSignIn(e)} style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
            <div style={{ fontSize: 12.5, color: 'var(--ink-secondary)', lineHeight: 1.5 }}>
              Đăng nhập cùng Gmail hoặc Số điện thoại trên các thiết bị để chạm là kết nối — ở nhà hay qua 4G.
            </div>

            <div
              style={{
                display: 'grid',
                gridTemplateColumns: '1fr 1fr',
                gap: 6,
                padding: 4,
                borderRadius: 999,
                background: 'var(--bg-canvas)',
                border: '1px solid var(--border-hairline)',
              }}
            >
              {(
                [
                  ['email', 'Gmail / Email'],
                  ['phone', 'Số điện thoại'],
                ] as const
              ).map(([id, label]) => (
                <button
                  key={id}
                  type="button"
                  onClick={() => {
                    setLoginType(id);
                    setErr('');
                  }}
                  style={{
                    height: 32,
                    borderRadius: 999,
                    border: 'none',
                    cursor: 'pointer',
                    fontSize: 12,
                    fontWeight: 600,
                    background: loginType === id ? 'var(--accent)' : 'transparent',
                    color: loginType === id ? '#FFFFFF' : 'var(--ink-secondary)',
                  }}
                >
                  {label}
                </button>
              ))}
            </div>

            <input
              className="duo-input"
              type={loginType === 'email' ? 'email' : 'tel'}
              value={identifier}
              onChange={(e) => setIdentifier(e.target.value)}
              placeholder={loginType === 'email' ? 'tenban@gmail.com' : '0901 234 567'}
              autoFocus
            />

            <div style={{ position: 'relative' }}>
              <input
                className="duo-input"
                type={showPass ? 'text' : 'password'}
                value={syncPassword}
                onChange={(e) => setSyncPassword(e.target.value)}
                placeholder="Mật khẩu đồng bộ (dùng chung các máy)"
                style={{ width: '100%', paddingRight: 38 }}
              />
              <button
                type="button"
                onClick={() => setShowPass((v) => !v)}
                style={{
                  position: 'absolute',
                  right: 10,
                  top: '50%',
                  transform: 'translateY(-50%)',
                  background: 'none',
                  border: 'none',
                  cursor: 'pointer',
                  color: 'var(--ink-muted)',
                  display: 'flex',
                }}
              >
                {showPass ? <EyeOff size={15} /> : <Eye size={15} />}
              </button>
            </div>

            {err && (
              <div style={{ fontSize: 12, color: '#EF4444', fontWeight: 500 }}>{err}</div>
            )}

            <button
              type="submit"
              className="btn-pill btn-accent"
              disabled={busy}
              style={{ height: 40, justifyContent: 'center', fontWeight: 700 }}
            >
              {busy ? 'Đang đồng bộ...' : 'Đăng nhập & Đồng bộ'}
            </button>
          </form>
        )}
      </div>
    </div>
  );
};
