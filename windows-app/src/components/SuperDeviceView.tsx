import React, { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import {
  Check,
  Copy,
  Eye,
  EyeOff,
  FolderUp,
  Keyboard,
  Laptop,
  LayoutGrid,
  Loader2,
  LogOut,
  Monitor,
  MonitorOff,
  MonitorUp,
  Pencil,
  Power,
  RefreshCw,
  Smartphone,
  Speaker,
  Tablet,
  Trash2,
  Tv,
  UserCheck,
  Volume2,
  X,
} from 'lucide-react';
import { AccountLoginType, AccountSyncSnapshot, ProjectMode } from '../types';
import { SuperDeviceFormFactor, SuperDeviceNode } from '../utils/superDeviceEngine';

interface SuperDeviceViewProps {
  selfName: string;
  devices: SuperDeviceNode[];
  connectingKey: string | null;
  bulkBusy?: boolean;
  statusHint?: string;
  accountSync: AccountSyncSnapshot | null;
  activeControlLabel?: string;
  onReturnToControl?: () => void;
  onSmartConnect: (node: SuperDeviceNode) => void;
  onExtendScreen: (node: SuperDeviceNode) => void;
  onProjectMode?: (node: SuperDeviceNode, mode: ProjectMode) => void;
  onOpenDisplayArrangement?: () => void;
  onToggleAudioSpeaker: (node: SuperDeviceNode) => void;
  onSendFileToDevice: (node: SuperDeviceNode) => void;
  onDisconnectDevice: (node: SuperDeviceNode) => void;
  onRenameDevice: (node: SuperDeviceNode, newName: string) => void;
  onRemoveDevice: (node: SuperDeviceNode) => void;
  onToggleAllDevices: () => void;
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

function orbSeedFromKey(key: string): number {
  let h = 0;
  for (let i = 0; i < key.length; i++) {
    h = (h * 31 + key.charCodeAt(i)) >>> 0;
  }
  return h;
}

interface SuperDeviceOrbItemProps {
  node: SuperDeviceNode;
  index: number;
  cx: number;
  cy: number;
  x: number;
  y: number;
  docked: boolean;
  size: number;
  isDragging: boolean;
  isPullingAway?: boolean;
  isConnecting: boolean;
  dragDelta: { x: number; y: number };
  onPointerDown: (e: React.PointerEvent<HTMLDivElement>, node: SuperDeviceNode, baseX: number, baseY: number, docked: boolean) => void;
  onPointerMove: (e: React.PointerEvent<HTMLDivElement>) => void;
  onPointerUp: (e: React.PointerEvent<HTMLDivElement>, node: SuperDeviceNode) => void;
  onPointerCancel: () => void;
  onContextMenu: (e: React.MouseEvent<HTMLDivElement>, node: SuperDeviceNode) => void;
}

const SuperDeviceOrbItem: React.FC<SuperDeviceOrbItemProps> = ({
  node,
  index,
  cx,
  cy,
  x,
  y,
  docked,
  size,
  isDragging,
  isPullingAway = false,
  isConnecting,
  dragDelta,
  onPointerDown,
  onPointerMove,
  onPointerUp,
  onPointerCancel,
  onContextMenu,
}) => {
  const [emerged, setEmerged] = useState(false);
  const [settled, setSettled] = useState(false);

  useEffect(() => {
    let raf1 = 0;
    let raf2 = 0;
    const delayMs = Math.min(index, 10) * 42;
    raf1 = window.requestAnimationFrame(() => {
      raf2 = window.requestAnimationFrame(() => {
        setEmerged(true);
      });
    });
    const timer = window.setTimeout(() => setSettled(true), delayMs + 720);
    return () => {
      window.cancelAnimationFrame(raf1);
      window.cancelAnimationFrame(raf2);
      window.clearTimeout(timer);
    };
    // Run radial burst once on mount (from center Host orb outward to orbital position)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const seed = useMemo(() => orbSeedFromKey(node.key), [node.key]);
  const floatDurationSec = 4.8 + (seed % 19) * 0.1; // 4.8s - 6.6s organic period
  const floatDelaySec = -((seed % 47) * 0.13); // staggered out-of-phase levitation
  const staggerMs = !settled ? Math.min(index, 10) * 42 : 0;

  const drawX = !emerged ? cx : isDragging ? x + dragDelta.x : x;
  const drawY = !emerged ? cy : isDragging ? y + dragDelta.y : y;

  return (
    <div
      className={`duo-super-node-wrap ${docked ? 'is-docked' : ''} ${isDragging ? 'is-dragging' : ''} ${
        !emerged ? 'is-pre-burst' : settled ? 'is-settled' : 'is-bursting'
      }`}
      style={{
        left: drawX,
        top: drawY,
        zIndex: isDragging ? 40 : docked ? 22 : 15,
        transitionDelay: isDragging ? '0ms' : `${staggerMs}ms`,
      }}
      onPointerDown={(e) => onPointerDown(e, node, x, y, docked)}
      onPointerMove={onPointerMove}
      onPointerUp={(e) => onPointerUp(e, node)}
      onPointerCancel={onPointerCancel}
      onContextMenu={(e) => onContextMenu(e, node)}
    >
      <div
        className={`duo-super-float-body ${settled && !isDragging ? 'is-floating' : ''} ${
          docked ? 'is-docked-float' : ''
        }`}
        style={
          {
            animationDuration: `${floatDurationSec.toFixed(2)}s`,
            animationDelay: `${floatDelaySec.toFixed(2)}s`,
          } as React.CSSProperties
        }
      >
        <div
          className={`duo-super-orb ${docked ? 'is-docked' : ''} ${!node.online ? 'is-standby' : ''}`}
          style={{
            width: size,
            height: size,
            borderColor: isPullingAway ? '#EF4444' : undefined,
            boxShadow: isPullingAway ? '0 0 0 5px rgba(239, 68, 68, 0.25), 0 10px 26px rgba(239, 68, 68, 0.35)' : undefined,
            opacity: isPullingAway ? 0.88 : undefined,
          }}
          title={
            docked
              ? `${node.name} · Nhấn để mở · Kéo ra xa Host để ngắt kết nối · Chuột phải chọn tác vụ`
              : `${node.name} · Nhấn hoặc kéo vào tâm để điều khiển · Chuột phải để chọn tác vụ`
          }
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
          {!docked && <span className={`duo-super-node-dot ${node.online ? 'online' : ''}`} />}
        </div>

        <div className="duo-super-node-name">{node.name}</div>
      </div>
    </div>
  );
};

export const SuperDeviceView: React.FC<SuperDeviceViewProps> = ({
  selfName,
  devices,
  connectingKey,
  bulkBusy = false,
  statusHint = '',
  accountSync,
  activeControlLabel = '',
  onReturnToControl,
  onSmartConnect,
  onExtendScreen,
  onProjectMode,
  onOpenDisplayArrangement,
  onToggleAudioSpeaker,
  onSendFileToDevice,
  onDisconnectDevice,
  onRenameDevice,
  onRemoveDevice,
  onToggleAllDevices,
  onRefreshScan: _onRefreshScan,
  onOpenAccountModal,
}) => {
  const stageRef = useRef<HTMLDivElement | null>(null);
  const [stageSize, setStageSize] = useState<{ w: number; h: number } | null>(null);
  const [pulseEpoch, setPulseEpoch] = useState(0);
  const [showOfflineDevices, setShowOfflineDevices] = useState(false);
  const [selectedMenuNode, setSelectedMenuNode] = useState<SuperDeviceNode | null>(null);
  const [hoveredActionTip, setHoveredActionTip] = useState<{ title: string; desc: string } | null>(null);
  const [manageNode, setManageNode] = useState<SuperDeviceNode | null>(null);
  const [renameDraft, setRenameDraft] = useState('');
  const [draggingKey, setDraggingKey] = useState<string | null>(null);
  const [dragDelta, setDragDelta] = useState<{ x: number; y: number }>({ x: 0, y: 0 });
  const [nearCenter, setNearCenter] = useState(false);
  const [pullingAwayKey, setPullingAwayKey] = useState<string | null>(null);

  const longPressTimerRef = useRef<number | null>(null);
  const dragOriginRef = useRef<{
    key: string;
    startX: number;
    startY: number;
    baseX: number;
    baseY: number;
    wasDocked: boolean;
    moved: boolean;
    longPressed: boolean;
  } | null>(null);

  const clearLongPressTimer = () => {
    if (longPressTimerRef.current !== null) {
      window.clearTimeout(longPressTimerRef.current);
      longPressTimerRef.current = null;
    }
  };

  useEffect(() => () => clearLongPressTimer(), []);
  useEffect(() => {
    setHoveredActionTip(null);
  }, [selectedMenuNode?.key]);

  const bindActionTip = (title: string, desc: string) => ({
    onMouseEnter: () => setHoveredActionTip({ title, desc }),
    onMouseLeave: () => setHoveredActionTip((cur) => (cur?.title === title ? null : cur)),
    onFocus: () => setHoveredActionTip({ title, desc }),
    onBlur: () => setHoveredActionTip((cur) => (cur?.title === title ? null : cur)),
  });

  const openManageDialog = (node: SuperDeviceNode) => {
    setSelectedMenuNode(null);
    setManageNode(node);
    setRenameDraft(node.name || '');
  };

  useLayoutEffect(() => {
    const el = stageRef.current;
    if (!el) return;
    const update = () => {
      const r = el.getBoundingClientRect();
      if (r.width > 0 && r.height > 0) {
        setStageSize((prev) =>
          prev && Math.abs(prev.w - r.width) < 0.5 && Math.abs(prev.h - r.height) < 0.5
            ? prev
            : { w: r.width, h: r.height }
        );
      }
    };
    update();
    const ro = new ResizeObserver(update);
    ro.observe(el);
    return () => ro.disconnect();
  }, []);

  const measuredW = stageSize?.w ?? 960;
  const measuredH = stageSize?.h ?? 600;
  const cx = measuredW / 2;
  const cy = measuredH * 0.56;
  const minDim = Math.min(measuredW, measuredH);
  const centerRadius = Math.max(46, Math.min(58, minDim * 0.1));
  const orbRadius = Math.max(32, Math.min(39, minDim * 0.068));
  const dockedOrbitR = centerRadius + orbRadius - 6;
  const outerOrbitR = Math.max(158, Math.min(minDim * 0.36, 235));

  const dockedDevices = useMemo(() => devices.filter((d) => d.connected), [devices]);
  const offlineDevices = useMemo(() => devices.filter((d) => !d.connected && !d.online), [devices]);
  const orbitalDevices = useMemo(
    () => devices.filter((d) => !d.connected && (showOfflineDevices || d.online)),
    [devices, showOfflineDevices]
  );

  // Keep open manage / quick-action menu synced with latest device state
  const liveManageNode = manageNode
    ? devices.find((d) => d.key === manageNode.key) || manageNode
    : null;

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
    baseY: number,
    wasDocked: boolean
  ) => {
    if (e.button === 2) return; // right-click handled by onContextMenu
    e.currentTarget.setPointerCapture(e.pointerId);
    clearLongPressTimer();
    dragOriginRef.current = {
      key: node.key,
      startX: e.clientX,
      startY: e.clientY,
      baseX,
      baseY,
      wasDocked,
      moved: false,
      longPressed: false,
    };
    setDraggingKey(node.key);
    setDragDelta({ x: 0, y: 0 });
    setNearCenter(false);
    setPullingAwayKey(null);
    longPressTimerRef.current = window.setTimeout(() => {
      const cur = dragOriginRef.current;
      if (!cur || cur.key !== node.key || cur.moved) return;
      cur.longPressed = true;
      setDraggingKey(null);
      setDragDelta({ x: 0, y: 0 });
      setNearCenter(false);
      setPullingAwayKey(null);
      openManageDialog(node);
    }, 480);
  };

  const handlePointerMove = (e: React.PointerEvent<HTMLDivElement>) => {
    const orig = dragOriginRef.current;
    if (!orig || orig.longPressed) return;
    const dx = e.clientX - orig.startX;
    const dy = e.clientY - orig.startY;
    if (Math.hypot(dx, dy) > 8) {
      orig.moved = true;
      clearLongPressTimer();
    }
    setDragDelta({ x: dx, y: dy });
    const distToCenter = Math.hypot(orig.baseX + dx - cx, orig.baseY + dy - cy);
    if (orig.wasDocked) {
      const detachThreshold = dockedOrbitR + orbRadius * 1.45;
      setPullingAwayKey(distToCenter >= detachThreshold ? orig.key : null);
      setNearCenter(false);
    } else {
      setPullingAwayKey(null);
      setNearCenter(distToCenter <= centerRadius + orbRadius * 0.85);
    }
  };

  const handlePointerUp = (e: React.PointerEvent<HTMLDivElement>, node: SuperDeviceNode) => {
    clearLongPressTimer();
    const orig = dragOriginRef.current;
    if (!orig || orig.key !== node.key) return;
    try {
      e.currentTarget.releasePointerCapture(e.pointerId);
    } catch {
      // ignore
    }
    const wasLongPress = orig.longPressed;
    const dx = e.clientX - orig.startX;
    const dy = e.clientY - orig.startY;
    const distToCenter = Math.hypot(orig.baseX + dx - cx, orig.baseY + dy - cy);
    const detachThreshold = dockedOrbitR + orbRadius * 1.45;
    const pulledAwayToDisconnect = !wasLongPress && orig.wasDocked && orig.moved && distToCenter >= detachThreshold;
    const snapped = !wasLongPress && !orig.wasDocked && orig.moved && distToCenter <= centerRadius + orbRadius * 0.95;
    const wasTap = !wasLongPress && !orig.moved;

    dragOriginRef.current = null;
    setDraggingKey(null);
    setDragDelta({ x: 0, y: 0 });
    setNearCenter(false);
    setPullingAwayKey(null);

    if (pulledAwayToDisconnect) {
      setSelectedMenuNode(null);
      onDisconnectDevice(node);
    } else if (snapped || wasTap) {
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
        width={measuredW}
        height={measuredH}
        viewBox={`0 0 ${measuredW} ${measuredH}`}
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

      {/* Expanding radar pulse ring when stage opens or Host hub is clicked */}
      {stageSize && (
        <div
          key={`ripple-${pulseEpoch}`}
          className="duo-super-host-ripple"
          style={{
            left: cx,
            top: cy,
            width: centerRadius * 2,
            height: centerRadius * 2,
          }}
        />
      )}

      {/* Center Hub Orb: THIS DEVICE — 1st click connects all secondary devices, 2nd click disconnects all */}
      <button
        type="button"
        className={`duo-super-center-orb ${nearCenter ? 'is-magnet' : ''} ${
          dockedDevices.length > 0 ? 'has-connected' : ''
        }`}
        style={{
          left: cx,
          top: cy,
          width: centerRadius * 2,
          height: centerRadius * 2,
        }}
        title={
          dockedDevices.length > 0
            ? `Đang kết nối ${dockedDevices.length} thiết bị · Nhấn để ngắt kết nối toàn bộ`
            : 'Nhấn để kết nối toàn bộ thiết bị phụ'
        }
        onClick={(e) => {
          e.stopPropagation();
          setSelectedMenuNode(null);
          setPulseEpoch((n) => n + 1);
          onToggleAllDevices();
        }}
      >
        {bulkBusy ? (
          <Loader2 size={Math.round(centerRadius * 0.56)} className="duo-spin" color="#FFFFFF" />
        ) : (
          <Laptop size={Math.round(centerRadius * 0.62)} strokeWidth={1.7} color="#FFFFFF" />
        )}
        {dockedDevices.length > 0 && (
          <span className="duo-super-center-count">{dockedDevices.length}</span>
        )}
      </button>

      {/* Clean center device label */}
      <div
        className="duo-super-center-label"
        style={{ left: cx, top: cy + centerRadius + 14 }}
      >
        {selfName || 'Máy tính này'}
      </div>

      {/* Surrounding Device Orbs (bloom radially outward from Host orb, then float gently) */}
      {stageSize &&
        positionedNodes.map(({ node, x, y, docked }, index) => (
          <SuperDeviceOrbItem
            key={node.key}
            node={node}
            index={index}
            cx={cx}
            cy={cy}
            x={x}
            y={y}
            docked={docked}
            size={docked ? Math.round(orbRadius * 1.72) : orbRadius * 2}
            isDragging={draggingKey === node.key}
            isPullingAway={pullingAwayKey === node.key}
            isConnecting={connectingKey === node.key}
            dragDelta={dragDelta}
            onPointerDown={handlePointerDown}
            onPointerMove={handlePointerMove}
            onPointerUp={handlePointerUp}
            onPointerCancel={() => {
              clearLongPressTimer();
              dragOriginRef.current = null;
              setDraggingKey(null);
              setDragDelta({ x: 0, y: 0 });
              setNearCenter(false);
              setPullingAwayKey(null);
            }}
            onContextMenu={(e, targetNode) => {
              e.preventDefault();
              e.stopPropagation();
              clearLongPressTimer();
              setManageNode(null);
              setSelectedMenuNode(targetNode);
            }}
          />
        ))}

      {/* Minimal bottom-right corner controls: Display Arrangement icon (when connected) + offline devices dot */}
      {dockedDevices.length > 0 && onOpenDisplayArrangement && (
        <button
          type="button"
          className="duo-super-offline-dot-btn"
          style={{
            right: offlineDevices.length > 0 ? 58 : 18,
            color: 'var(--ink-secondary)',
          }}
          title="Sắp xếp màn hình & chế độ hiển thị (Duplicate · Extend · KVM)"
          aria-label="Sắp xếp màn hình"
          onClick={(e) => {
            e.stopPropagation();
            setSelectedMenuNode(null);
            onOpenDisplayArrangement();
          }}
        >
          <LayoutGrid size={14} strokeWidth={2} />
        </button>
      )}
      {offlineDevices.length > 0 && (
        <button
          type="button"
          className={`duo-super-offline-dot-btn ${showOfflineDevices ? 'is-open' : ''}`}
          title={
            showOfflineDevices
              ? `Ẩn ${offlineDevices.length} thiết bị không trực tuyến`
              : `Hiện ${offlineDevices.length} thiết bị không trực tuyến`
          }
          aria-label={
            showOfflineDevices
              ? `Ẩn ${offlineDevices.length} thiết bị không trực tuyến`
              : `Hiện ${offlineDevices.length} thiết bị không trực tuyến`
          }
          onClick={(e) => {
            e.stopPropagation();
            setShowOfflineDevices((prev) => !prev);
          }}
        >
          <span className="duo-super-offline-dot-core" />
        </button>
      )}

      {/* Minimalist Floating Action Capsule (right-click on a device orb — shows #index, IP, route & quick actions) */}
      {liveMenuNode && (
        <div
          className="duo-super-action-sheet"
          onClick={(e) => e.stopPropagation()}
          onMouseLeave={() => setHoveredActionTip(null)}
        >
          {hoveredActionTip && (
            <div className="duo-super-action-tooltip" role="tooltip">
              <span className="duo-super-action-tooltip-title">{hoveredActionTip.title}</span>
              <span className="duo-super-action-tooltip-desc">{hoveredActionTip.desc}</span>
            </div>
          )}
          <div className="duo-super-action-head">
            <div className="duo-super-action-title-wrap">
              <span className="duo-super-action-slot">#{liveMenuNode.displayIndex}</span>
              <span className="duo-super-action-title">{liveMenuNode.name}</span>
            </div>
            <span className="duo-super-action-ip">
              {liveMenuNode.lanIp ||
                liveMenuNode.peer?.remoteIp ||
                liveMenuNode.discovered?.ip ||
                (liveMenuNode.route === 'usb' ? 'USB 0ms' : 'Internet P2P')}
            </span>
            <span className="duo-super-action-badge">{liveMenuNode.routeBadge}</span>
            <button
              type="button"
              className="duo-super-action-close"
              onClick={() => setSelectedMenuNode(null)}
              {...bindActionTip('Đóng bảng công cụ', 'Ẩn thanh thao tác nhanh của thiết bị này.')}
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
              {...bindActionTip(
                'Điều khiển',
                'Mở màn hình điều khiển từ xa thiết bị này. Tự động chọn kết nối nhanh nhất (USB / LAN / RDP / Internet P2P) để thao tác chuột, chạm và bàn phím.'
              )}
            >
              <Monitor size={15} />
              <span>Điều khiển</span>
            </button>
            {liveMenuNode.os === 'android' && (
              <>
                <button
                  type="button"
                  className="duo-super-act-btn"
                  onClick={() => {
                    setSelectedMenuNode(null);
                    if (onProjectMode) onProjectMode(liveMenuNode, 'extend');
                    else onExtendScreen(liveMenuNode);
                  }}
                  {...bindActionTip(
                    'Mở rộng (Extend)',
                    'Biến thiết bị phụ thành màn hình mở rộng độc lập của Windows. Có thể kéo cửa sổ và rê chuột mượt qua mép màn hình.'
                  )}
                >
                  <MonitorUp size={15} />
                  <span>Mở rộng</span>
                </button>
                {onProjectMode && (
                  <>
                    <button
                      type="button"
                      className="duo-super-act-btn"
                      onClick={() => {
                        setSelectedMenuNode(null);
                        onProjectMode(liveMenuNode, 'duplicate');
                      }}
                      {...bindActionTip(
                        'Nhân bản (Duplicate)',
                        'Chiếu song song hình ảnh giống hệt màn hình máy tính lên thiết bị phụ, thuận tiện trình chiếu hoặc xem nội dung chung.'
                      )}
                    >
                      <Copy size={14} />
                      <span>Nhân bản</span>
                    </button>
                    <button
                      type="button"
                      className="duo-super-act-btn"
                      onClick={() => {
                        setSelectedMenuNode(null);
                        onProjectMode(liveMenuNode, 'second_only');
                      }}
                      {...bindActionTip(
                        'Chỉ màn phụ (Second screen only)',
                        'Tắt tối màn hình máy tính chính và chỉ hiển thị hình ảnh Windows sang thiết bị phụ để tiết kiệm pin hoặc bảo vệ riêng tư.'
                      )}
                    >
                      <MonitorOff size={14} />
                      <span>Chỉ màn phụ</span>
                    </button>
                    <button
                      type="button"
                      className="duo-super-act-btn"
                      onClick={() => {
                        setSelectedMenuNode(null);
                        onProjectMode(liveMenuNode, 'kvm');
                      }}
                      {...bindActionTip(
                        'Chế độ KVM (Dùng chung chuột & phím)',
                        'Dùng trực tiếp chuột và bàn phím của máy tính để điều khiển thiết bị phụ bằng cách rê con trỏ vượt qua mép màn hình.'
                      )}
                    >
                      <Keyboard size={14} />
                      <span>KVM</span>
                    </button>
                    {liveMenuNode.peer?.projectMode && liveMenuNode.peer.projectMode !== 'source_only' && (
                      <button
                        type="button"
                        className="duo-super-act-btn"
                        onClick={() => {
                          setSelectedMenuNode(null);
                          onProjectMode(liveMenuNode, 'source_only');
                        }}
                        {...bindActionTip(
                          'Tắt chiếu màn hình',
                          'Dừng chế độ Mở rộng / Nhân bản / Chỉ màn phụ và khôi phục lại hiển thị bình thường trên máy tính chính.'
                        )}
                      >
                        <X size={14} />
                        <span>Tắt chiếu</span>
                      </button>
                    )}
                  </>
                )}
              </>
            )}
            {liveMenuNode.connected && onOpenDisplayArrangement && (
              <button
                type="button"
                className="duo-super-act-btn"
                onClick={() => {
                  setSelectedMenuNode(null);
                  onOpenDisplayArrangement();
                }}
                {...bindActionTip(
                  'Sắp xếp màn hình',
                  'Mở sơ đồ kéo thả để bố trí vị trí trái, phải, trên, dưới của các màn hình mở rộng và KVM khớp với vị trí đặt ngoài thực tế.'
                )}
              >
                <LayoutGrid size={14} />
                <span>Sắp xếp</span>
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
                {...bindActionTip(
                  liveMenuNode.peer.audioSyncEnabled ? 'Tắt loa đồng bộ' : 'Phát loa không gian',
                  liveMenuNode.peer.audioSyncEnabled
                    ? 'Ngừng phát âm thanh đồng bộ All-Sync qua loa của thiết bị này.'
                    : 'Bật loa của thiết bị này vào cụm âm thanh đa loa không gian 2D đồng bộ cùng máy Host.'
                )}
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
                {...bindActionTip(
                  'Gửi tệp tin',
                  'Chọn tệp ảnh, video, tài liệu hoặc APK gửi thẳng sang thiết bị với tốc độ tối đa (hỗ trợ tự nối tiếp khi mất mạng giữa chừng).'
                )}
              >
                <FolderUp size={15} />
                <span>Gửi tệp</span>
              </button>
            )}
            <button
              type="button"
              className="duo-super-act-btn"
              onClick={() => openManageDialog(liveMenuNode)}
              {...bindActionTip(
                'Đổi tên thiết bị',
                'Đặt tên gợi nhớ riêng cho thiết bị (ví dụ: Phòng khách, Máy bảng) để dễ phân biệt khi có nhiều thiết bị cùng hãng.'
              )}
            >
              <Pencil size={14} />
              <span>Đổi tên</span>
            </button>
            {liveMenuNode.connected && (
              <button
                type="button"
                className="duo-super-act-btn danger"
                onClick={() => {
                  setSelectedMenuNode(null);
                  onDisconnectDevice(liveMenuNode);
                }}
                {...bindActionTip(
                  'Ngắt kết nối',
                  'Dừng ngay phiên điều khiển, chiếu màn hình và âm thanh với thiết bị này nhưng vẫn giữ trong danh sách.'
                )}
              >
                <Power size={15} />
                <span>Ngắt</span>
              </button>
            )}
            <button
              type="button"
              className="duo-super-act-btn danger"
              onClick={() => {
                setSelectedMenuNode(null);
                onRemoveDevice(liveMenuNode);
              }}
              {...bindActionTip(
                'Xóa thiết bị',
                'Gỡ thiết bị này khỏi danh sách đã lưu trên DUO. Thiết bị sẽ xuất hiện lại nếu kết nối cùng mạng hoặc đăng nhập lại.'
              )}
            >
              <Trash2 size={14} />
              <span>Xóa</span>
            </button>
          </div>
        </div>
      )}

      {/* Long-press Rename / Delete Device Modal */}
      {liveManageNode && (
        <div
          className="duo-super-manage-backdrop"
          onClick={() => setManageNode(null)}
        >
          <div
            className="duo-super-manage-card"
            onClick={(e) => e.stopPropagation()}
          >
            <div className="duo-super-action-head">
              <div className="duo-super-action-title-wrap">
                <span className="duo-super-action-slot">#{liveManageNode.displayIndex}</span>
                <span className="duo-super-action-title">Quản lý thiết bị</span>
              </div>
              <span className="duo-super-action-ip">
                {liveManageNode.lanIp ||
                  liveManageNode.peer?.remoteIp ||
                  liveManageNode.discovered?.ip ||
                  (liveManageNode.route === 'usb' ? 'USB 0ms' : 'Internet P2P')}
              </span>
              <button
                type="button"
                className="duo-super-action-close"
                onClick={() => setManageNode(null)}
              >
                <X size={13} />
              </button>
            </div>

            <form
              style={{ display: 'flex', flexDirection: 'column', gap: 10 }}
              onSubmit={(e) => {
                e.preventDefault();
                const clean = renameDraft.trim();
                if (clean) {
                  onRenameDevice(liveManageNode, clean);
                  setManageNode(null);
                }
              }}
            >
              <input
                type="text"
                autoFocus
                value={renameDraft}
                onChange={(e) => setRenameDraft(e.target.value)}
                placeholder="Nhập tên thiết bị..."
                className="duo-super-rename-input"
              />
              <div style={{ display: 'flex', gap: 8 }}>
                <button
                  type="submit"
                  className="duo-super-act-btn primary"
                  style={{ flex: 1, justifyContent: 'center' }}
                  disabled={!renameDraft.trim()}
                >
                  <Check size={14} />
                  <span>Đổi tên</span>
                </button>
                <button
                  type="button"
                  className="duo-super-act-btn danger"
                  style={{ flex: 1, justifyContent: 'center' }}
                  onClick={() => {
                    const target = liveManageNode;
                    setManageNode(null);
                    onRemoveDevice(target);
                  }}
                >
                  <Trash2 size={14} />
                  <span>Xóa thiết bị</span>
                </button>
              </div>
            </form>
          </div>
        </div>
      )}

      {/* Quiet bottom status / single-line Gmail/Phone sign-in prompt */}
      <div className="duo-super-footer">
        {pullingAwayKey ? (
          <div className="duo-super-status-pill" style={{ borderColor: 'rgba(239, 68, 68, 0.55)', color: '#EF4444' }}>
            <Power size={13} color="#EF4444" />
            <span>Thả ra để ngắt kết nối thiết bị khỏi Host</span>
          </div>
        ) : statusHint ? (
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
        ) : positionedNodes.length === 0 && offlineDevices.length > 0 ? (
          <div className="duo-super-hint">
            Chưa có thiết bị trực tuyến · Nhấn chấm góc phải dưới để mở {offlineDevices.length} thiết bị ngoại tuyến
          </div>
        ) : (
          <div className="duo-super-hint">
            Nhấn tâm kết nối / ngắt tất cả · Ấn giữ để đổi tên / xóa · Chuột phải xem IP & tác vụ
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
  const identifierRef = useRef<HTMLInputElement | null>(null);
  const passwordRef = useRef<HTMLInputElement | null>(null);
  const submitBtnRef = useRef<HTMLButtonElement | null>(null);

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
              ref={identifierRef}
              className="duo-input"
              type={loginType === 'email' ? 'email' : 'tel'}
              value={identifier}
              onChange={(e) => setIdentifier(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === 'ArrowDown') {
                  e.preventDefault();
                  passwordRef.current?.focus();
                }
              }}
              placeholder={loginType === 'email' ? 'tenban@gmail.com' : '0901 234 567'}
              autoFocus
            />

            <div style={{ position: 'relative' }}>
              <input
                ref={passwordRef}
                className="duo-input"
                type={showPass ? 'text' : 'password'}
                value={syncPassword}
                onChange={(e) => setSyncPassword(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === 'ArrowUp') {
                    e.preventDefault();
                    identifierRef.current?.focus();
                  } else if (e.key === 'ArrowDown') {
                    e.preventDefault();
                    submitBtnRef.current?.focus();
                  }
                }}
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
              ref={submitBtnRef}
              type="submit"
              className="btn-pill btn-accent"
              disabled={busy}
              onKeyDown={(e) => {
                if (e.key === 'ArrowUp') {
                  e.preventDefault();
                  passwordRef.current?.focus();
                }
              }}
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
