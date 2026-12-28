import React, { useEffect, useRef, useState } from 'react';
import {
  ArrowLeft,
  Check,
  Circle,
  Lock,
  LockOpen,
  Monitor,
  RotateCw,
  Square,
  Volume1,
  Volume2,
  X,
} from 'lucide-react';
import { AndroidVideoReceiver } from '../codecs/videoStreamer';
import { DuoStrings } from '../i18n';
import { PeerInfo } from '../types';
import {
  getNormalizedCanvasCoords,
  handleAndroidKeyboardDown,
  handleAndroidKeyboardUp,
  HoldTimerEntry,
} from '../utils/androidInput';

const HUB_WS = 'ws://127.0.0.1:19840';

interface AndroidScreenCellProps {
  peer: PeerInfo;
  displayIndex: number;
  customName: string;
  locked: boolean;
  showBatteryOverlay: boolean;
  networkSpeedMbps?: number;
  t: DuoStrings;
  onToggleLock: (peerId: string) => void;
  onCloseScreen: (peerId: string) => void;
  onRotateScreen: (peerId: string) => void;
  onSendControl: (msg: Record<string, unknown>) => void;
  onVideoDimensions?: (peerId: string, width: number, height: number) => void;
}

/**
 * Independent Android remote screen cell backed by a dedicated per-peer `/ws/video?role=local&peerId=...`
 * socket and `AndroidVideoReceiver` decoder. Features a permanent top status bar inside the cell with
 * per-screen Lock/Unlock touch toggle and Close (`✕`) button that cleanly triggers grid reflow.
 */
export const AndroidScreenCell: React.FC<AndroidScreenCellProps> = ({
  peer,
  displayIndex,
  customName,
  locked,
  showBatteryOverlay,
  networkSpeedMbps = 0,
  t,
  onToggleLock,
  onCloseScreen,
  onRotateScreen,
  onSendControl,
  onVideoDimensions,
}) => {
  const cellBoxRef = useRef<HTMLDivElement | null>(null);
  const canvasRef = useRef<HTMLCanvasElement | null>(null);
  const rippleElRef = useRef<HTMLDivElement | null>(null);
  const rippleHideTimerRef = useRef<number | null>(null);
  const receiverRef = useRef<AndroidVideoReceiver | null>(null);
  const pointerDownRef = useRef(false);
  const lastMoveTsRef = useRef(0);
  const holdTimersRef = useRef<Map<string, HoldTimerEntry>>(new Map());
  const onSendControlRef = useRef(onSendControl);
  const onVideoDimRef = useRef(onVideoDimensions);

  onSendControlRef.current = onSendControl;
  onVideoDimRef.current = onVideoDimensions;

  const [stats, setStats] = useState<{ w: number; h: number; fps: number }>({ w: 0, h: 0, fps: 0 });
  const [hudCollapsed, setHudCollapsed] = useState(true);
  const [screenPreset, setScreenPreset] = useState<'auto' | '360p' | '480p' | '720p' | '1080p' | '2k' | '4k'>('auto');
  const [showScreenMenu, setShowScreenMenu] = useState(false);
  const [dotOffset, setDotOffset] = useState<{ x: number; y: number }>({ x: 0, y: 0 });

  const SCREEN_PRESETS: Array<{
    id: 'auto' | '360p' | '480p' | '720p' | '1080p' | '2k' | '4k';
    label: string;
    detail: string;
    fps: number;
    bitrateMbps: number;
  }> = [
    { id: 'auto', label: 'Tự động', detail: 'Mặc định', fps: 60, bitrateMbps: 8 },
    { id: '360p', label: '360p', detail: '640×360', fps: 30, bitrateMbps: 2 },
    { id: '480p', label: '480p', detail: '854×480', fps: 30, bitrateMbps: 3 },
    { id: '720p', label: '720p', detail: '1280×720', fps: 60, bitrateMbps: 6 },
    { id: '1080p', label: '1080p', detail: '1920×1080', fps: 60, bitrateMbps: 10 },
    { id: '2k', label: '2K', detail: '2560×1440', fps: 60, bitrateMbps: 14 },
    { id: '4k', label: '4K', detail: '3840×2160', fps: 60, bitrateMbps: 20 },
  ];

  const recommendedPresetId = (() => {
    if (peer.transport === 'usb' || peer.remoteIp === '127.0.0.1') return '2k';
    const bw = networkSpeedMbps > 0.5 ? networkSpeedMbps : peer.estimatedMbps || 0;
    if (bw >= 60 && (peer.rttMs <= 0 || peer.rttMs < 20)) return '2k';
    if (bw >= 18 && (peer.rttMs <= 0 || peer.rttMs < 55)) return '1080p';
    if (bw >= 6 && (peer.rttMs <= 0 || peer.rttMs < 110)) return '720p';
    if (bw >= 2.5) return '480p';
    if (peer.rttMs > 0 && peer.rttMs <= 20) return '2k';
    if (peer.rttMs > 0 && peer.rttMs <= 50) return '1080p';
    if (peer.rttMs > 120) return '480p';
    return '1080p';
  })();

  const applyCellScreenPreset = (presetId: 'auto' | '360p' | '480p' | '720p' | '1080p' | '2k' | '4k') => {
    const preset = SCREEN_PRESETS.find((p) => p.id === presetId) || SCREEN_PRESETS[0];
    setScreenPreset(preset.id);
    setShowScreenMenu(false);
    sendToThisPeer({
      type: 'stream_config',
      direction: 'android_to_win',
      mode: preset.id,
      fps: preset.fps,
      bitrateMbps: preset.bitrateMbps,
    });
  };
  const dotDragRef = useRef<{ sx: number; sy: number; ox: number; oy: number; moved: boolean } | null>(null);
  const [viewTransform, setViewTransform] = useState<{ scale: number; panX: number; panY: number }>({
    scale: 1,
    panX: 0,
    panY: 0,
  });
  const viewTransformRef = useRef(viewTransform);
  viewTransformRef.current = viewTransform;
  const activeLockPointersRef = useRef<Map<number, { x: number; y: number }>>(new Map());
  const pinchStateRef = useRef<{ dist: number; midX: number; midY: number } | null>(null);
  const panDragRef = useRef<{ x: number; y: number } | null>(null);

  // Reset Google-Maps zoom/pan whenever leaving Lock (View-Only) mode
  useEffect(() => {
    if (!locked) {
      setViewTransform({ scale: 1, panX: 0, panY: 0 });
      activeLockPointersRef.current.clear();
      pinchStateRef.current = null;
      panDragRef.current = null;
    }
  }, [locked]);

  const applyViewZoomPan = (nextScaleRaw: number, focalClientX: number, focalClientY: number, deltaPanX = 0, deltaPanY = 0) => {
    const box = cellBoxRef.current;
    if (!box) return;
    const rect = box.getBoundingClientRect();
    const cur = viewTransformRef.current;
    const s1 = Math.max(1, Math.min(5, nextScaleRaw));
    const dx = focalClientX - (rect.left + rect.width / 2);
    const dy = focalClientY - (rect.top + rect.height / 2);
    const ratio = s1 / Math.max(0.01, cur.scale);
    let nextPanX = dx - (dx - cur.panX) * ratio + deltaPanX;
    let nextPanY = dy - (dy - cur.panY) * ratio + deltaPanY;
    const maxPanX = (rect.width * (s1 - 1)) / 2;
    const maxPanY = (rect.height * (s1 - 1)) / 2;
    nextPanX = Math.max(-maxPanX, Math.min(maxPanX, nextPanX));
    nextPanY = Math.max(-maxPanY, Math.min(maxPanY, nextPanY));
    const next = s1 <= 1.01 ? { scale: 1, panX: 0, panY: 0 } : { scale: s1, panX: nextPanX, panY: nextPanY };
    viewTransformRef.current = next;
    setViewTransform(next);
  };

  const sendToThisPeer = (msg: Record<string, unknown>) => {
    onSendControlRef.current({ ...msg, targetPeerId: peer.peerId });
  };

  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas) return;
    const receiver = new AndroidVideoReceiver();
    receiverRef.current = receiver;
    let lastReportedW = 0;
    let lastReportedH = 0;

    receiver.attach(
      canvas,
      (st) => {
        setStats({ w: st.width, h: st.height, fps: st.fps });
        if (st.width > 0 && st.height > 0 && (st.width !== lastReportedW || st.height !== lastReportedH)) {
          lastReportedW = st.width;
          lastReportedH = st.height;
          onVideoDimRef.current?.(peer.peerId, st.width, st.height);
        }
      },
      () => {
        onSendControlRef.current({ type: 'request_keyframe', targetPeerId: peer.peerId });
      }
    );

    let alive = true;
    let ws: WebSocket | null = null;
    let reconnectTimer: number | null = null;
    let gotFirstFrame = false;

    const connectVideo = () => {
      if (!alive) return;
      ws = new WebSocket(`${HUB_WS}/ws/video?role=local&peerId=${encodeURIComponent(peer.peerId)}`);
      ws.binaryType = 'arraybuffer';
      ws.onopen = () => {
        onSendControlRef.current({ type: 'request_keyframe', targetPeerId: peer.peerId });
      };
      ws.onmessage = (ev) => {
        if (ev.data instanceof ArrayBuffer) {
          gotFirstFrame = true;
          receiver.handleBinaryMessage(ev.data);
        }
      };
      ws.onclose = () => {
        if (alive) {
          reconnectTimer = window.setTimeout(connectVideo, 900);
        }
      };
    };

    connectVideo();

    // Zero-Frame Startup Watchdog on Windows controlling ANY Android device:
    const kfWatchdog = window.setTimeout(() => {
      if (alive && !gotFirstFrame) {
        onSendControlRef.current({ type: 'request_keyframe', targetPeerId: peer.peerId });
      }
    }, 2200);
    const restartWatchdog = window.setTimeout(() => {
      if (alive && !gotFirstFrame) {
        onSendControlRef.current({
          type: 'stream_start',
          direction: 'android_to_win',
          mode: 'auto',
          fps: 60,
          bitrateMbps: 10,
          includeAudio: true,
          targetPeerId: peer.peerId,
        });
      }
    }, 4800);

    const timers = holdTimersRef.current;
    return () => {
      alive = false;
      clearTimeout(kfWatchdog);
      clearTimeout(restartWatchdog);
      if (rippleHideTimerRef.current !== null) clearTimeout(rippleHideTimerRef.current);
      if (reconnectTimer !== null) clearTimeout(reconnectTimer);
      try { ws?.close(); } catch { /* ignore */ }
      receiver.destroy();
      receiverRef.current = null;
      for (const entry of timers.values()) {
        clearTimeout(entry.timer);
        if (entry.repeater) clearInterval(entry.repeater);
      }
      timers.clear();
    };
  }, [peer.peerId]);

  // Zero-re-render DOM touch indicator (previously calling setRipple triggered 70Hz full React re-renders during drag!)
  const updateRipple = (ev: React.PointerEvent<HTMLCanvasElement>, dragging: boolean) => {
    const box = cellBoxRef.current;
    const el = rippleElRef.current;
    if (!box || !el) return;
    const sr = box.getBoundingClientRect();
    const x = ev.clientX - sr.left - 12;
    const y = ev.clientY - sr.top - 12;
    if (rippleHideTimerRef.current !== null) {
      clearTimeout(rippleHideTimerRef.current);
      rippleHideTimerRef.current = null;
    }
    el.style.transform = `translate3d(${x}px, ${y}px, 0)`;
    el.style.background = dragging ? 'rgba(217, 93, 36, 0.28)' : 'rgba(217, 93, 36, 0.12)';
    el.style.opacity = '1';
  };

  const fadeRipple = () => {
    if (rippleHideTimerRef.current !== null) clearTimeout(rippleHideTimerRef.current);
    rippleHideTimerRef.current = window.setTimeout(() => {
      rippleHideTimerRef.current = null;
      if (rippleElRef.current) rippleElRef.current.style.opacity = '0';
    }, 180);
  };

  const handlePointerDown = (ev: React.PointerEvent<HTMLCanvasElement>) => {
    if (locked) {
      ev.preventDefault();
      try { ev.currentTarget.setPointerCapture(ev.pointerId); } catch { /* ignore */ }
      activeLockPointersRef.current.set(ev.pointerId, { x: ev.clientX, y: ev.clientY });
      if (activeLockPointersRef.current.size === 2) {
        const pts = Array.from(activeLockPointersRef.current.values());
        pinchStateRef.current = {
          dist: Math.max(1, Math.hypot(pts[1].x - pts[0].x, pts[1].y - pts[0].y)),
          midX: (pts[0].x + pts[1].x) / 2,
          midY: (pts[0].y + pts[1].y) / 2,
        };
        panDragRef.current = null;
      } else if (activeLockPointersRef.current.size === 1) {
        panDragRef.current = { x: ev.clientX, y: ev.clientY };
      }
      return;
    }
    ev.currentTarget.focus();
    const { x, y } = getNormalizedCanvasCoords(canvasRef.current, ev.clientX, ev.clientY);
    if (ev.button === 2) {
      ev.preventDefault();
      sendToThisPeer({ type: 'android_action', action: 'back' });
      return;
    }
    ev.currentTarget.setPointerCapture(ev.pointerId);
    pointerDownRef.current = true;
    updateRipple(ev, true);
    sendToThisPeer({ type: 'touch', action: 'down', pointerId: 0, x, y });
  };

  const handlePointerMove = (ev: React.PointerEvent<HTMLCanvasElement>) => {
    if (locked) {
      if (!activeLockPointersRef.current.has(ev.pointerId)) return;
      activeLockPointersRef.current.set(ev.pointerId, { x: ev.clientX, y: ev.clientY });
      if (activeLockPointersRef.current.size >= 2) {
        const pts = Array.from(activeLockPointersRef.current.values());
        const dist = Math.max(1, Math.hypot(pts[1].x - pts[0].x, pts[1].y - pts[0].y));
        const midX = (pts[0].x + pts[1].x) / 2;
        const midY = (pts[0].y + pts[1].y) / 2;
        const prev = pinchStateRef.current;
        if (prev) {
          const factor = dist / Math.max(1, prev.dist);
          applyViewZoomPan(viewTransformRef.current.scale * factor, midX, midY, midX - prev.midX, midY - prev.midY);
        }
        pinchStateRef.current = { dist, midX, midY };
      } else if (panDragRef.current && viewTransformRef.current.scale > 1.01) {
        const dx = ev.clientX - panDragRef.current.x;
        const dy = ev.clientY - panDragRef.current.y;
        panDragRef.current = { x: ev.clientX, y: ev.clientY };
        applyViewZoomPan(viewTransformRef.current.scale, ev.clientX, ev.clientY, dx, dy);
      }
      return;
    }
    if (!pointerDownRef.current) return;
    const now = performance.now();
    // Over wired USB/Type-C (0ms), stream touch/pointer at 250Hz (4ms); over Wi-Fi use clean 100Hz (10ms)
    const moveIntervalMs = peer.transport === 'usb' ? 4 : 10;
    if (now - lastMoveTsRef.current < moveIntervalMs) return;
    lastMoveTsRef.current = now;
    const { x, y } = getNormalizedCanvasCoords(canvasRef.current, ev.clientX, ev.clientY);
    updateRipple(ev, true);
    sendToThisPeer({ type: 'touch', action: 'move', pointerId: 0, x, y });
  };

  const handlePointerUp = (ev: React.PointerEvent<HTMLCanvasElement>) => {
    if (locked) {
      activeLockPointersRef.current.delete(ev.pointerId);
      try { ev.currentTarget.releasePointerCapture(ev.pointerId); } catch { /* ignore */ }
      if (activeLockPointersRef.current.size < 2) pinchStateRef.current = null;
      if (activeLockPointersRef.current.size === 1) {
        const remaining = Array.from(activeLockPointersRef.current.values())[0];
        panDragRef.current = { x: remaining.x, y: remaining.y };
      } else {
        panDragRef.current = null;
      }
      return;
    }
    if (!pointerDownRef.current) return;
    pointerDownRef.current = false;
    try { ev.currentTarget.releasePointerCapture(ev.pointerId); } catch { /* ignore */ }
    const { x, y } = getNormalizedCanvasCoords(canvasRef.current, ev.clientX, ev.clientY);
    updateRipple(ev, false);
    fadeRipple();
    sendToThisPeer({ type: 'touch', action: 'up', pointerId: 0, x, y });
  };

  const handleWheel = (ev: React.WheelEvent<HTMLCanvasElement>) => {
    if (locked) {
      ev.preventDefault();
      // Smooth Google Maps style wheel zoom centered on cursor
      const zoomFactor = Math.exp(-ev.deltaY * 0.0018);
      applyViewZoomPan(viewTransformRef.current.scale * zoomFactor, ev.clientX, ev.clientY);
      return;
    }
    ev.preventDefault();
    const { x, y } = getNormalizedCanvasCoords(canvasRef.current, ev.clientX, ev.clientY);
    const dx = Math.abs(ev.deltaX) > 2 ? (ev.deltaX > 0 ? -1 : 1) : 0;
    const dy = Math.abs(ev.deltaY) > 2 ? (ev.deltaY > 0 ? -1 : 1) : 0;
    sendToThisPeer({ type: 'mouse_scroll', dx, dy, x, y });
  };

  const handleDoubleClick = (ev: React.MouseEvent<HTMLCanvasElement>) => {
    if (!locked) return;
    ev.preventDefault();
    if (viewTransformRef.current.scale > 1.05) {
      const reset = { scale: 1, panX: 0, panY: 0 };
      viewTransformRef.current = reset;
      setViewTransform(reset);
    } else {
      applyViewZoomPan(2.4, ev.clientX, ev.clientY);
    }
  };

  return (
    <div
      style={{
        position: 'relative',
        display: 'flex',
        flexDirection: 'column',
        width: '100%',
        height: '100%',
        minWidth: 0,
        minHeight: 0,
        background: '#0D0D0D',
        borderRadius: 12,
        border: locked ? '1.5px solid #D95D24' : '1px solid #2A2A2A',
        overflow: 'hidden',
      }}
    >
      {/* Top Status Bar inside every controlled screen (hidden cleanly when orange toggle dot collapses HUD) */}
      {!hudCollapsed && (
      <div
        style={{
          height: 34,
          flexShrink: 0,
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'space-between',
          gap: 6,
          padding: '0 8px 0 38px',
          background: '#161616',
          borderBottom: '1px solid #292929',
          color: '#FFFFFF',
          fontSize: 11,
        }}
      >
        <div style={{ display: 'flex', alignItems: 'center', gap: 6, minWidth: 0, flex: 1 }}>
          <span className="status-dot online" style={{ width: 6, height: 6, flexShrink: 0 }} />
          <span
            style={{
              fontWeight: 700,
              color: '#FFFFFF',
              overflow: 'hidden',
              textOverflow: 'ellipsis',
              whiteSpace: 'nowrap',
            }}
          >
            #{displayIndex} {customName}
          </span>
          {stats.w > 0 && (
            <span style={{ color: '#9E9A92', fontFamily: 'var(--font-mono)', fontSize: 10, whiteSpace: 'nowrap' }}>
              {stats.w}×{stats.h} · {stats.fps}fps
            </span>
          )}
          {peer.rttMs > 0 && (
            <span style={{ color: '#D95D24', fontFamily: 'var(--font-mono)', fontSize: 10, fontWeight: 700, whiteSpace: 'nowrap' }}>
              {peer.rttMs}ms
            </span>
          )}
          {peer.accessibilityEnabled === false && !peer.adbInputFallbackActive && !peer.accessibilitySettingsEnabled && (
            <button
              type="button"
              onClick={() => sendToThisPeer({ type: 'enable_accessibility' })}
              style={{
                border: 'none',
                borderRadius: 99,
                padding: '2px 7px',
                background: '#D95D24',
                color: '#FFFFFF',
                fontSize: 10,
                fontWeight: 700,
                cursor: 'pointer',
                whiteSpace: 'nowrap',
              }}
            >
              Bật chạm
            </button>
          )}
          {peer.accessibilityEnabled === false && peer.adbInputFallbackActive && (
            <span
              title="Trợ năng đã bật — đang điều khiển KVM dự phòng qua ADB"
              style={{
                borderRadius: 99,
                padding: '2px 7px',
                background: 'rgba(217,93,36,0.16)',
                color: '#FF9E6B',
                fontSize: 10,
                fontWeight: 700,
                whiteSpace: 'nowrap',
              }}
            >
              ADB KVM
            </span>
          )}
        </div>

        <div style={{ display: 'flex', alignItems: 'center', gap: 5, flexShrink: 0 }}>
          <span
            title="Giao thức điều khiển đang dùng"
            style={{
              height: 22,
              borderRadius: 99,
              border: '1px solid rgba(217, 93, 36, 0.55)',
              background: 'rgba(217, 93, 36, 0.16)',
              color: '#FF9A66',
              padding: '0 7px',
              fontSize: 9.5,
              fontWeight: 800,
              display: 'inline-flex',
              alignItems: 'center',
              whiteSpace: 'nowrap',
            }}
          >
            DUO
          </span>

          <button
            type="button"
            onClick={() => onToggleLock(peer.peerId)}
            title={locked ? 'Mở khóa điều khiển chạm' : 'Khóa chạm màn hình này (Chỉ xem)'}
            style={{
              width: 24,
              height: 24,
              borderRadius: '50%',
              border: locked ? '1px solid #D95D24' : '1px solid #353535',
              background: locked ? '#D95D24' : '#222222',
              color: '#FFFFFF',
              display: 'inline-flex',
              alignItems: 'center',
              justifyContent: 'center',
              cursor: 'pointer',
              padding: 0,
            }}
          >
            {locked ? <Lock size={11} /> : <LockOpen size={11} />}
          </button>

          <button
            type="button"
            onClick={() => onRotateScreen(peer.peerId)}
            title={t.rotateBtn}
            style={{
              width: 24,
              height: 24,
              borderRadius: '50%',
              border: '1px solid #353535',
              background: '#222222',
              color: '#EAE7E1',
              display: 'inline-flex',
              alignItems: 'center',
              justifyContent: 'center',
              cursor: 'pointer',
              padding: 0,
            }}
          >
            <RotateCw size={11} />
          </button>

          <div style={{ position: 'relative' }}>
            <button
              type="button"
              onClick={(e) => {
                e.stopPropagation();
                setShowScreenMenu((v) => !v);
              }}
              title="Độ phân giải màn hình"
              style={{
                width: 24,
                height: 24,
                borderRadius: '50%',
                border: screenPreset !== 'auto' ? '1px solid #D95D24' : '1px solid #353535',
                background: screenPreset !== 'auto' ? '#D95D24' : '#222222',
                color: '#FFFFFF',
                display: 'inline-flex',
                alignItems: 'center',
                justifyContent: 'center',
                cursor: 'pointer',
                padding: 0,
              }}
            >
              <Monitor size={11} />
            </button>
            {showScreenMenu && (
              <div
                onClick={(e) => e.stopPropagation()}
                style={{
                  position: 'absolute',
                  top: 29,
                  right: 0,
                  zIndex: 60,
                  minWidth: 185,
                  background: '#18181C',
                  border: '1px solid #383842',
                  borderRadius: 12,
                  padding: 5,
                  boxShadow: '0 14px 36px rgba(0,0,0,0.58)',
                  display: 'flex',
                  flexDirection: 'column',
                  gap: 2,
                }}
              >
                {SCREEN_PRESETS.map((opt) => {
                  const active = screenPreset === opt.id;
                  const recommended = recommendedPresetId === opt.id;
                  return (
                    <button
                      key={opt.id}
                      type="button"
                      onClick={() => applyCellScreenPreset(opt.id)}
                      style={{
                        display: 'flex',
                        alignItems: 'center',
                        justifyContent: 'space-between',
                        gap: 8,
                        width: '100%',
                        padding: '6px 10px',
                        borderRadius: 8,
                        border: 'none',
                        background: active ? 'rgba(234, 101, 38, 0.16)' : 'transparent',
                        color: active ? '#FF8B57' : '#F4F2ED',
                        fontSize: 11.5,
                        fontWeight: active || recommended ? 700 : 500,
                        textAlign: 'left',
                        cursor: 'pointer',
                        whiteSpace: 'nowrap',
                      }}
                    >
                      <span style={{ display: 'inline-flex', alignItems: 'center', gap: 6 }}>
                        <span>{opt.label}</span>
                        <span style={{ fontSize: 10, color: '#9C9A96', fontWeight: 400 }}>{opt.detail}</span>
                        {recommended && (
                          <span
                            title="Khuyến nghị theo tốc độ mạng hiện tại"
                            style={{ width: 6, height: 6, borderRadius: '50%', background: '#EA6526', display: 'inline-block' }}
                          />
                        )}
                      </span>
                      {active && <Check size={13} color="#EA6526" />}
                    </button>
                  );
                })}
              </div>
            )}
          </div>

          <button
            type="button"
            onClick={() => onCloseScreen(peer.peerId)}
            title="Đóng màn hình này"
            style={{
              width: 24,
              height: 24,
              borderRadius: '50%',
              border: '1px solid #3A2525',
              background: '#2A1818',
              color: '#FF7B72',
              display: 'inline-flex',
              alignItems: 'center',
              justifyContent: 'center',
              cursor: 'pointer',
              padding: 0,
            }}
          >
            <X size={11} />
          </button>
        </div>
      </div>
      )}

      {/* Independent Draggable Small Orange Circle Toggle (top-left beside FPS; moves to zoom/corner when collapsed) */}
      <button
        type="button"
        title={hudCollapsed ? 'Hiện cụm (FPS · ms · Chỉ xem)' : 'Ẩn cụm (FPS · ms · Chỉ xem) — kéo để di chuyển'}
        onPointerDown={(e) => {
          e.stopPropagation();
          e.currentTarget.setPointerCapture(e.pointerId);
          dotDragRef.current = { sx: e.clientX, sy: e.clientY, ox: dotOffset.x, oy: dotOffset.y, moved: false };
        }}
        onPointerMove={(e) => {
          const st = dotDragRef.current;
          if (!st) return;
          const dx = e.clientX - st.sx;
          const dy = e.clientY - st.sy;
          if (Math.hypot(dx, dy) > 4) st.moved = true;
          if (st.moved) setDotOffset({ x: st.ox + dx, y: st.oy + dy });
        }}
        onPointerUp={(e) => {
          const st = dotDragRef.current;
          dotDragRef.current = null;
          e.stopPropagation();
          if (st && !st.moved) {
            setHudCollapsed((v) => !v);
            setDotOffset({ x: 0, y: 0 });
          }
        }}
        style={{
          position: 'absolute',
          top: hudCollapsed ? 6 : 7,
          right: hudCollapsed ? 6 : undefined,
          left: hudCollapsed ? undefined : 8,
          transform: `translate(${dotOffset.x}px, ${dotOffset.y}px)`,
          width: 20,
          height: 20,
          borderRadius: '50%',
          border: 'none',
          background: 'transparent',
          cursor: 'grab',
          zIndex: 30,
          display: 'inline-flex',
          alignItems: 'center',
          justifyContent: 'center',
          padding: 0,
        }}
      >
        <span
          style={{
            width: 6.5,
            height: 6.5,
            borderRadius: '50%',
            background: hudCollapsed ? '#D95D24' : '#8C8984',
            boxShadow: hudCollapsed
              ? '0 0 0 3px rgba(217, 93, 36, 0.28)'
              : '0 0 0 3px rgba(140, 137, 132, 0.24)',
            transition: 'background 140ms ease, box-shadow 140ms ease',
          }}
        />
      </button>

      {/* Live Video Canvas + Quick Floating Bottom Bar */}
      <div
        ref={cellBoxRef}
        style={{
          flex: 1,
          minHeight: 0,
          position: 'relative',
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'center',
          background: '#090909',
          overflow: 'hidden',
        }}
      >
        <canvas
          ref={canvasRef}
          tabIndex={0}
          onContextMenu={(e) => e.preventDefault()}
          style={{
            width: '100%',
            height: '100%',
            objectFit: 'contain',
            cursor: locked ? (viewTransform.scale > 1.01 ? 'grab' : 'zoom-in') : 'crosshair',
            outline: 'none',
            touchAction: 'none',
            transform: `translate(${viewTransform.panX}px, ${viewTransform.panY}px) scale(${viewTransform.scale})`,
            transformOrigin: 'center center',
            willChange: locked ? 'transform' : undefined,
          }}
          onPointerDown={handlePointerDown}
          onPointerMove={handlePointerMove}
          onPointerUp={handlePointerUp}
          onPointerCancel={handlePointerUp}
          onWheel={handleWheel}
          onDoubleClick={handleDoubleClick}
          onKeyDown={(ev) => {
            if (locked) return;
            handleAndroidKeyboardDown(ev, sendToThisPeer, holdTimersRef.current);
          }}
          onKeyUp={(ev) => {
            if (locked) return;
            handleAndroidKeyboardUp(ev, sendToThisPeer, holdTimersRef.current);
          }}
        />

        {locked && viewTransform.scale > 1.02 && (
          <button
            type="button"
            onClick={() => {
              const reset = { scale: 1, panX: 0, panY: 0 };
              viewTransformRef.current = reset;
              setViewTransform(reset);
            }}
            title="Nhấn để đặt lại thu phóng 1×"
            style={{
              position: 'absolute',
              bottom: 10,
              left: 10,
              zIndex: 25,
              borderRadius: 999,
              border: '1px solid #EA6526',
              background: 'rgba(13, 13, 15, 0.88)',
              color: '#FF8A3D',
              fontSize: 11,
              fontWeight: 700,
              padding: '4px 10px',
              cursor: 'pointer',
            }}
          >
            {viewTransform.scale.toFixed(1)}× · Đặt lại
          </button>
        )}

        {stats.w === 0 && (
          <div
            style={{
              position: 'absolute',
              inset: 0,
              display: 'flex',
              flexDirection: 'column',
              alignItems: 'center',
              justifyContent: 'center',
              gap: 6,
              pointerEvents: 'none',
              color: '#A5A096',
              fontSize: 12,
            }}
          >
            <span style={{ fontWeight: 700, color: '#FFFFFF' }}>{customName}</span>
            <span>Đang khởi tạo luồng video ({peer.screenWidth}×{peer.screenHeight})...</span>
          </div>
        )}

        <div
          ref={rippleElRef}
          style={{
            position: 'absolute',
            left: 0,
            top: 0,
            width: 24,
            height: 24,
            borderRadius: '50%',
            border: '2px solid #D95D24',
            background: 'rgba(217, 93, 36, 0.28)',
            opacity: 0,
            willChange: 'transform, opacity',
            transition: 'opacity 140ms ease',
            pointerEvents: 'none',
            display: locked ? 'none' : 'block',
          }}
        />

        {!locked && (
          <div className="stage-hud-bottom" style={{ bottom: 8, padding: '3px 6px', gap: 4 }}>
            <button className="nav-key-btn" onClick={() => sendToThisPeer({ type: 'android_action', action: 'back' })}>
              <ArrowLeft size={12} />
            </button>
            <button className="nav-key-btn" onClick={() => sendToThisPeer({ type: 'android_action', action: 'home' })}>
              <Circle size={11} />
            </button>
            <button className="nav-key-btn" onClick={() => sendToThisPeer({ type: 'android_action', action: 'recents' })}>
              <Square size={10} />
            </button>
            <button className="nav-key-btn" onClick={() => sendToThisPeer({ type: 'android_action', action: 'volume_down' })}>
              <Volume1 size={12} />
            </button>
            <button className="nav-key-btn" onClick={() => sendToThisPeer({ type: 'android_action', action: 'volume_up' })}>
              <Volume2 size={12} />
            </button>
          </div>
        )}
      </div>
    </div>
  );
};
