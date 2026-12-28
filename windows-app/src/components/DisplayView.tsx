import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  ArrowLeftRight,
  Battery,
  BatteryCharging,
  Check,
  Download,
  ExternalLink,
  LayoutGrid,
  Lock,
  LockOpen,
  Maximize2,
  Minimize2,
  Monitor,
  Play,
  RotateCw,
  SlidersHorizontal,
  Square,
  Unplug,
  Volume2,
  VolumeX,
  Zap,
} from 'lucide-react';
import { RemotePcSession } from '../codecs/remotePcClient';
import { DuoStrings } from '../i18n';
import {
  DisplayNode,
  DisplaySource,
  HostInfo,
  MeshMode,
  MeshSnapshot,
  PeerInfo,
  ProjectMode,
  ResolutionMode,
  StreamDirection,
  StreamSettings,
  StreamTelemetry,
  VddStatusSnapshot,
} from '../types';
import { computeOptimalMultiGrid } from '../utils/androidInput';
import { AndroidScreenCell } from './AndroidScreenCell';
import { AndroidScreenPickerModal } from './AndroidScreenPickerModal';
import { DeviceVolumePanel, PeerVolumeMap } from './DeviceVolumePanel';
import { DisplayArrangementPanel } from './DisplayArrangementPanel';
import { MeshModeBar } from './MeshModeBar';

interface DisplayViewProps {
  t: DuoStrings;
  host: HostInfo | null;
  peer: PeerInfo | null;
  peers: PeerInfo[];
  projectMode: ProjectMode;
  showBatteryOverlay: boolean;
  onToggleBatteryOverlay: (enabled: boolean) => void;
  vddStatus: VddStatusSnapshot | null;
  displayNodes: DisplayNode[];
  installingVdd: boolean;
  vddAlert: string;
  remotePcSession: RemotePcSession | null;
  onOpenProjectDrawer: () => void;
  onQuickProjectMode: (mode: ProjectMode, targetPeer?: PeerInfo | null) => void;
  onApplyDisplayLayout: (nodes: DisplayNode[]) => Promise<void>;
  onRenameDisplayAlias: (deviceId: string, customName: string) => Promise<void>;
  onIdentifyDisplays: () => Promise<void>;
  onSetDeviceProjectMode: (deviceId: string, mode: ProjectMode) => Promise<void>;
  onSetDeviceMinFps?: (deviceId: string, minFps: number) => Promise<void>;
  onExtendAllPeers: () => Promise<void>;
  onKvmAllPeers: () => Promise<void>;
  kvmFocusedDeviceId?: string;
  loadingDevices?: Record<string, string>;
  onFocusKvmPeer?: (peerId: string | null) => Promise<void>;
  mesh?: MeshSnapshot | null;
  onSetMeshMode?: (mode: MeshMode) => void;
  onInstallVdd: (count?: number) => void;
  onOpenWinDisplaySettings: () => void;
  onWakePeer: (peerId: string) => void;
  onSelectPeer: (peerId: string) => void;
  onAssignExtended: (peer: PeerInfo, mode: 'mirror' | 'extend') => void;
  onRotateControlled: () => void;
  displays: DisplaySource[];
  selectedDisplayId: string;
  onSelectDisplay: (id: string) => void;
  direction: StreamDirection;
  controlledPeerIds: string[];
  onStartMultiAndroid: (peerIds: string[]) => void;
  onCloseAndroidScreen: (peerId: string) => void;
  onChangeDirection: (d: StreamDirection) => void;
  settings: StreamSettings;
  onUpdateSettings: (next: StreamSettings, applyLive?: boolean) => void;
  telemetry: StreamTelemetry;
  onStartStream: (dir?: StreamDirection) => void;
  onStopStream: () => void;
  onSendControl: (msg: Record<string, unknown>) => void;
  onSendRemotePcControl: (msg: Record<string, unknown>) => void;
  onRemotePcProjectMode: (mode: ProjectMode) => void;
  onDisconnectRemotePc: () => void;
  networkSpeedMbps?: number;
  onSwitchRemoteToRdp?: () => void;
  sourceWinVolume: number;
  sourceWinMuted: boolean;
  peerVolumes: PeerVolumeMap;
  syncAllVolumes: boolean;
  onToggleSyncAllVolumes: (sync: boolean) => void;
  onSetSourceWinVolume: (pct: number) => void;
  onToggleSourceWinMute: () => void;
  onSetPeerVolume: (peerId: string, pct: number) => void;
  onTogglePeerMute: (peerId: string) => void;
  onSetAllVolumes: (pct: number) => void;
  onToggleAllMute: (muted: boolean) => void;
  canvasRef: React.RefObject<HTMLCanvasElement | null>;
  minimalOverlayMode?: boolean;
  onMinimizeOverlay?: () => void;
}

export const DisplayView: React.FC<DisplayViewProps> = ({
  t,
  host,
  peer,
  peers,
  projectMode,
  showBatteryOverlay,
  onToggleBatteryOverlay,
  vddStatus,
  displayNodes,
  installingVdd,
  vddAlert,
  remotePcSession,
  onOpenProjectDrawer,
  onQuickProjectMode,
  onApplyDisplayLayout,
  onRenameDisplayAlias,
  onIdentifyDisplays,
  onSetDeviceProjectMode,
  onSetDeviceMinFps,
  onExtendAllPeers,
  onKvmAllPeers,
  kvmFocusedDeviceId,
  loadingDevices,
  onFocusKvmPeer,
  mesh,
  onSetMeshMode,
  onInstallVdd,
  onOpenWinDisplaySettings,
  onWakePeer,
  onSelectPeer,
  onRotateControlled,
  displays,
  selectedDisplayId,
  onSelectDisplay,
  direction,
  controlledPeerIds,
  onStartMultiAndroid,
  onCloseAndroidScreen,
  onChangeDirection,
  settings,
  onUpdateSettings,
  telemetry,
  onStartStream,
  onStopStream,
  onSendControl,
  onSendRemotePcControl,
  onRemotePcProjectMode,
  onDisconnectRemotePc,
  networkSpeedMbps = 0,
  onSwitchRemoteToRdp,
  sourceWinVolume,
  sourceWinMuted,
  peerVolumes,
  syncAllVolumes,
  onToggleSyncAllVolumes,
  onSetSourceWinVolume,
  onToggleSourceWinMute,
  onSetPeerVolume,
  onTogglePeerMute,
  onSetAllVolumes,
  onToggleAllMute,
  canvasRef,
  minimalOverlayMode = false,
  onMinimizeOverlay,
}) => {
  const stageRef = useRef<HTMLDivElement | null>(null);
  const pointerDownRef = useRef(false);
  const activeMouseBtnRef = useRef<'left' | 'right' | 'middle'>('left');
  const lastMoveTsRef = useRef(0);
  const [isFullscreen, setIsFullscreen] = useState(false);
  const [showAdvanced, setShowAdvanced] = useState(false);
  const [showArrangement, setShowArrangement] = useState(true);
  const [showScreenPicker, setShowScreenPicker] = useState(false);
  const [lockedScreens, setLockedScreens] = useState<Record<string, boolean>>({});
  const [liveDims, setLiveDims] = useState<Record<string, { w: number; h: number }>>({});
  const [stageSize, setStageSize] = useState<{ w: number; h: number }>({ w: 1280, h: 720 });
  const [selectedArrangeId, setSelectedArrangeId] = useState('windows-host');
  const [viewOnlyLocked, setViewOnlyLocked] = useState(false);
  const [remoteScreenPreset, setRemoteScreenPreset] = useState<'auto' | '360p' | '480p' | '720p' | '1080p' | '2k' | '4k'>('auto');
  const [showRemoteScreenMenu, setShowRemoteScreenMenu] = useState(false);
  const [showRemoteProtocolMenu, setShowRemoteProtocolMenu] = useState(false);

  const REMOTE_SCREEN_PRESETS: Array<{
    id: 'auto' | '360p' | '480p' | '720p' | '1080p' | '2k' | '4k';
    label: string;
    detail: string;
    fps: number;
    bitrateMbps: number;
  }> = [
    { id: 'auto', label: 'Tự động', detail: 'Mặc định', fps: 60, bitrateMbps: 10 },
    { id: '360p', label: '360p', detail: '640×360', fps: 30, bitrateMbps: 2 },
    { id: '480p', label: '480p', detail: '854×480', fps: 30, bitrateMbps: 3 },
    { id: '720p', label: '720p', detail: '1280×720', fps: 60, bitrateMbps: 6 },
    { id: '1080p', label: '1080p', detail: '1920×1080', fps: 60, bitrateMbps: 10 },
    { id: '2k', label: '2K', detail: '2560×1440', fps: 60, bitrateMbps: 14 },
    { id: '4k', label: '4K', detail: '3840×2160', fps: 60, bitrateMbps: 20 },
  ];

  const recommendedRemotePresetId = useMemo(() => {
    const rtt = remotePcSession?.rttMs || 0;
    if (networkSpeedMbps >= 60 && (rtt <= 0 || rtt < 20)) return '2k';
    if (networkSpeedMbps >= 18 && (rtt <= 0 || rtt < 55)) return '1080p';
    if (networkSpeedMbps >= 6 && (rtt <= 0 || rtt < 110)) return '720p';
    if (networkSpeedMbps >= 2.5) return '480p';
    if (rtt > 0 && rtt <= 18) return '2k';
    if (rtt > 0 && rtt <= 48) return '1080p';
    if (rtt > 110) return '720p';
    return '1080p';
  }, [networkSpeedMbps, remotePcSession?.rttMs]);

  const applyRemoteScreenPreset = (presetId: 'auto' | '360p' | '480p' | '720p' | '1080p' | '2k' | '4k') => {
    const preset = REMOTE_SCREEN_PRESETS.find((p) => p.id === presetId) || REMOTE_SCREEN_PRESETS[0];
    setRemoteScreenPreset(preset.id);
    setShowRemoteScreenMenu(false);
    onSendRemotePcControl({
      type: 'stream_config',
      mode: preset.id,
      fps: preset.fps,
      bitrateMbps: preset.bitrateMbps,
    });
  };
  const [lockedViewTransform, setLockedViewTransform] = useState<{ scale: number; panX: number; panY: number }>({
    scale: 1,
    panX: 0,
    panY: 0,
  });
  const lockedViewRef = useRef(lockedViewTransform);
  lockedViewRef.current = lockedViewTransform;
  const lockPointersRef = useRef<Map<number, { x: number; y: number }>>(new Map());
  const lockPinchRef = useRef<{ dist: number; midX: number; midY: number } | null>(null);
  const lockPanRef = useRef<{ x: number; y: number } | null>(null);

  useEffect(() => {
    if (!viewOnlyLocked) {
      setLockedViewTransform({ scale: 1, panX: 0, panY: 0 });
      lockPointersRef.current.clear();
      lockPinchRef.current = null;
      lockPanRef.current = null;
    }
  }, [viewOnlyLocked]);

  const applyLockedZoomPan = (nextScaleRaw: number, focalX: number, focalY: number, dPanX = 0, dPanY = 0) => {
    const stage = stageRef.current;
    if (!stage) return;
    const rect = stage.getBoundingClientRect();
    const cur = lockedViewRef.current;
    const s1 = Math.max(1, Math.min(5, nextScaleRaw));
    const dx = focalX - (rect.left + rect.width / 2);
    const dy = focalY - (rect.top + rect.height / 2);
    const ratio = s1 / Math.max(0.01, cur.scale);
    let nextPanX = dx - (dx - cur.panX) * ratio + dPanX;
    let nextPanY = dy - (dy - cur.panY) * ratio + dPanY;
    const maxPanX = (rect.width * (s1 - 1)) / 2;
    const maxPanY = (rect.height * (s1 - 1)) / 2;
    nextPanX = Math.max(-maxPanX, Math.min(maxPanX, nextPanX));
    nextPanY = Math.max(-maxPanY, Math.min(maxPanY, nextPanY));
    const next = s1 <= 1.01 ? { scale: 1, panX: 0, panY: 0 } : { scale: s1, panX: nextPanX, panY: nextPanY };
    lockedViewRef.current = next;
    setLockedViewTransform(next);
  };
  const [localBatteryPct, setLocalBatteryPct] = useState<number | null>(null);
  const [localBatteryCharging, setLocalBatteryCharging] = useState(false);

  useEffect(() => {
    const navAny = navigator as Navigator & {
      getBattery?: () => Promise<{
        level: number;
        charging: boolean;
        addEventListener: (ev: string, cb: () => void) => void;
        removeEventListener: (ev: string, cb: () => void) => void;
      }>;
    };
    let cleanup: (() => void) | undefined;
    navAny
      .getBattery?.()
      .then((bat) => {
        const update = () => {
          setLocalBatteryPct(Math.round((bat.level || 0) * 100));
          setLocalBatteryCharging(Boolean(bat.charging));
        };
        update();
        bat.addEventListener('levelchange', update);
        bat.addEventListener('chargingchange', update);
        cleanup = () => {
          bat.removeEventListener('levelchange', update);
          bat.removeEventListener('chargingchange', update);
        };
      })
      .catch(() => undefined);
    return () => cleanup?.();
  }, []);

  const sendToPeer = (msg: Record<string, unknown>) => {
    onSendControl(peer?.peerId ? { ...msg, targetPeerId: peer.peerId } : msg);
  };

  useEffect(() => {
    const onFs = () => setIsFullscreen(Boolean(document.fullscreenElement));
    document.addEventListener('fullscreenchange', onFs);
    return () => document.removeEventListener('fullscreenchange', onFs);
  }, []);

  useEffect(() => {
    const el = stageRef.current;
    if (!el) return;
    const ro = new ResizeObserver((entries) => {
      const r = entries[0]?.contentRect;
      if (r && r.width > 80 && r.height > 80) {
        setStageSize({ w: r.width, h: r.height });
      }
    });
    ro.observe(el);
    return () => ro.disconnect();
  }, []);

  const toggleFullscreen = () => {
    if (!stageRef.current) return;
    if (document.fullscreenElement) void document.exitFullscreen();
    else void stageRef.current.requestFullscreen();
  };

  const getNormalizedCoords = (ev: React.PointerEvent<HTMLCanvasElement> | React.WheelEvent<HTMLCanvasElement>) => {
    const el = canvasRef.current;
    if (!el) return { x: 0.5, y: 0.5 };
    const rect = el.getBoundingClientRect();
    let contentLeft = rect.left;
    let contentTop = rect.top;
    let contentW = Math.max(1, rect.width);
    let contentH = Math.max(1, rect.height);

    if (el.width > 0 && el.height > 0 && rect.width > 0 && rect.height > 0) {
      const srcAspect = el.width / el.height;
      const boxAspect = rect.width / rect.height;
      if (boxAspect > srcAspect) {
        contentW = rect.height * srcAspect;
        contentLeft = rect.left + (rect.width - contentW) / 2;
      } else {
        contentH = rect.width / srcAspect;
        contentTop = rect.top + (rect.height - contentH) / 2;
      }
    }

    const x = Math.max(0, Math.min(1, (ev.clientX - contentLeft) / Math.max(1, contentW)));
    const y = Math.max(0, Math.min(1, (ev.clientY - contentTop) / Math.max(1, contentH)));
    return { x, y };
  };

  const controlledPeers = useMemo(
    () =>
      controlledPeerIds
        .map((id) => peers.find((p) => p.peerId === id))
        .filter((p): p is PeerInfo => Boolean(p)),
    [controlledPeerIds, peers]
  );

  const selectedPeerNode = peer ? displayNodes.find((n) => n.deviceId === peer.peerId) : undefined;
  const effectivePeerMode: ProjectMode = selectedPeerNode?.mode || peer?.projectMode || projectMode;
  const isControllingRemotePc = Boolean(remotePcSession?.connected);
  const isControllingAndroid =
    !isControllingRemotePc &&
    ((telemetry.active && direction === 'android_to_win' && telemetry.direction === 'android_to_win') ||
      controlledPeers.length > 0);
  const isCastingWindows =
    !isControllingRemotePc &&
    !isControllingAndroid &&
    direction === 'win_to_android' &&
    (telemetry.active ||
      Boolean(peer) ||
      effectivePeerMode === 'extend' ||
      effectivePeerMode === 'duplicate' ||
      effectivePeerMode === 'second_only' ||
      effectivePeerMode === 'kvm');
  const hasRealMultiDisplay = Boolean(vddStatus && (vddStatus.driverInstalled || vddStatus.osDisplayCount >= 2));

  const gridLayout = useMemo(() => {
    const aspects = controlledPeers.map((p) => {
      const ld = liveDims[p.peerId];
      const w = ld?.w || p.screenWidth || 1080;
      const h = ld?.h || p.screenHeight || 1920;
      return w / Math.max(1, h);
    });
    return computeOptimalMultiGrid(stageSize.w - 16, stageSize.h - 16, aspects);
  }, [controlledPeers, liveDims, stageSize]);

  const mapButton = (btn: number): 'left' | 'right' | 'middle' =>
    btn === 2 ? 'right' : btn === 1 ? 'middle' : 'left';

  const handlePointerDown = (ev: React.PointerEvent<HTMLCanvasElement>) => {
    if (!isControllingRemotePc) return;
    if (viewOnlyLocked) {
      ev.preventDefault();
      try { ev.currentTarget.setPointerCapture(ev.pointerId); } catch { /* ignore */ }
      lockPointersRef.current.set(ev.pointerId, { x: ev.clientX, y: ev.clientY });
      if (lockPointersRef.current.size === 2) {
        const pts = Array.from(lockPointersRef.current.values());
        lockPinchRef.current = {
          dist: Math.max(1, Math.hypot(pts[1].x - pts[0].x, pts[1].y - pts[0].y)),
          midX: (pts[0].x + pts[1].x) / 2,
          midY: (pts[0].y + pts[1].y) / 2,
        };
        lockPanRef.current = null;
      } else if (lockPointersRef.current.size === 1) {
        lockPanRef.current = { x: ev.clientX, y: ev.clientY };
      }
      return;
    }
    ev.currentTarget.focus();
    const { x, y } = getNormalizedCoords(ev);
    ev.preventDefault();
    ev.currentTarget.setPointerCapture(ev.pointerId);
    const b = mapButton(ev.button);
    activeMouseBtnRef.current = b;
    pointerDownRef.current = true;
    onSendRemotePcControl({ type: 'mouse_button', button: b, action: 'down', x, y });
  };

  const handlePointerMove = (ev: React.PointerEvent<HTMLCanvasElement>) => {
    if (!isControllingRemotePc) return;
    if (viewOnlyLocked) {
      if (!lockPointersRef.current.has(ev.pointerId)) return;
      lockPointersRef.current.set(ev.pointerId, { x: ev.clientX, y: ev.clientY });
      if (lockPointersRef.current.size >= 2) {
        const pts = Array.from(lockPointersRef.current.values());
        const dist = Math.max(1, Math.hypot(pts[1].x - pts[0].x, pts[1].y - pts[0].y));
        const midX = (pts[0].x + pts[1].x) / 2;
        const midY = (pts[0].y + pts[1].y) / 2;
        const prev = lockPinchRef.current;
        if (prev) {
          applyLockedZoomPan(
            lockedViewRef.current.scale * (dist / Math.max(1, prev.dist)),
            midX,
            midY,
            midX - prev.midX,
            midY - prev.midY
          );
        }
        lockPinchRef.current = { dist, midX, midY };
      } else if (lockPanRef.current && lockedViewRef.current.scale > 1.01) {
        const dx = ev.clientX - lockPanRef.current.x;
        const dy = ev.clientY - lockPanRef.current.y;
        lockPanRef.current = { x: ev.clientX, y: ev.clientY };
        applyLockedZoomPan(lockedViewRef.current.scale, ev.clientX, ev.clientY, dx, dy);
      }
      return;
    }
    const now = performance.now();
    if (now - lastMoveTsRef.current < 10) return;
    lastMoveTsRef.current = now;
    const { x, y } = getNormalizedCoords(ev);
    onSendRemotePcControl({ type: 'mouse_move', x, y });
  };

  const handlePointerUp = (ev: React.PointerEvent<HTMLCanvasElement>) => {
    if (viewOnlyLocked) {
      lockPointersRef.current.delete(ev.pointerId);
      try { ev.currentTarget.releasePointerCapture(ev.pointerId); } catch { /* ignore */ }
      if (lockPointersRef.current.size < 2) lockPinchRef.current = null;
      if (lockPointersRef.current.size === 1) {
        const remaining = Array.from(lockPointersRef.current.values())[0];
        lockPanRef.current = { x: remaining.x, y: remaining.y };
      } else {
        lockPanRef.current = null;
      }
      return;
    }
    if (!pointerDownRef.current) return;
    pointerDownRef.current = false;
    try { ev.currentTarget.releasePointerCapture(ev.pointerId); } catch { /* ignore */ }
    if (!isControllingRemotePc) return;
    const { x, y } = getNormalizedCoords(ev);
    onSendRemotePcControl({ type: 'mouse_button', button: activeMouseBtnRef.current, action: 'up', x, y });
  };

  const handleWheel = (ev: React.WheelEvent<HTMLCanvasElement>) => {
    if (!isControllingRemotePc) return;
    if (viewOnlyLocked) {
      ev.preventDefault();
      const zoomFactor = Math.exp(-ev.deltaY * 0.0018);
      applyLockedZoomPan(lockedViewRef.current.scale * zoomFactor, ev.clientX, ev.clientY);
      return;
    }
    ev.preventDefault();
    const { x, y } = getNormalizedCoords(ev);
    const dx = Math.abs(ev.deltaX) > 2 ? (ev.deltaX > 0 ? -1 : 1) : 0;
    const dy = Math.abs(ev.deltaY) > 2 ? (ev.deltaY > 0 ? -1 : 1) : 0;
    onSendRemotePcControl({ type: 'mouse_scroll', dx: dx * 2, dy: dy * 2, x, y });
  };

  const handleDoubleClick = (ev: React.MouseEvent<HTMLCanvasElement>) => {
    if (!isControllingRemotePc || !viewOnlyLocked) return;
    ev.preventDefault();
    if (lockedViewRef.current.scale > 1.05) {
      const reset = { scale: 1, panX: 0, panY: 0 };
      lockedViewRef.current = reset;
      setLockedViewTransform(reset);
    } else {
      applyLockedZoomPan(2.4, ev.clientX, ev.clientY);
    }
  };

  const handleKeyDown = (ev: React.KeyboardEvent<HTMLCanvasElement>) => {
    if (!isControllingRemotePc || viewOnlyLocked) return;
    ev.preventDefault();
    if (ev.ctrlKey && !ev.altKey && !ev.metaKey && ev.key.toLowerCase() === 'v') {
      const readClip = window.duo?.readClipboardText;
      if (readClip) {
        void readClip()
          .then((clipText) => {
            if (clipText) {
              onSendRemotePcControl({ type: 'clipboard_sync', text: clipText, origin: 'windows-host', ts: Date.now() });
            }
            onSendRemotePcControl({
              type: 'key',
              action: 'press',
              code: ev.code,
              key: ev.key,
              ctrl: true,
              text: clipText || '',
            });
          })
          .catch(() => {
            onSendRemotePcControl({ type: 'key', action: 'press', code: ev.code, key: ev.key, ctrl: true });
          });
        return;
      }
    }
    if (ev.key.length === 1 && !ev.ctrlKey && !ev.altKey && !ev.metaKey) {
      onSendRemotePcControl({ type: 'text', text: ev.key });
    } else {
      onSendRemotePcControl({
        type: 'key',
        action: 'press',
        code: ev.code,
        key: ev.key,
        ctrl: ev.ctrlKey,
        alt: ev.altKey,
        shift: ev.shiftKey,
        meta: ev.metaKey,
      });
    }
  };

  const openAndroidControlPicker = () => {
    const androidPeers = peers.filter((p) => p.os === 'android');
    if (androidPeers.length > 0) {
      setShowScreenPicker(true);
    } else {
      onChangeDirection('android_to_win');
    }
  };

  const handleSwitchDirectionInstant = (nextDir: StreamDirection) => {
    if (nextDir === 'android_to_win') {
      openAndroidControlPicker();
      return;
    }
    onChangeDirection(nextDir);
    if (peer) {
      setTimeout(() => onStartStream(nextDir), 30);
    }
  };

  return (
    <div
      className="display-layout"
      style={
        minimalOverlayMode
          ? {
              height: '100%',
              gap: 0,
              padding: 0,
              background: '#0D0D0D',
            }
          : undefined
      }
    >
      {/* Ultra-Clean Minimal Top Bar (hidden in Minimalist inline overlay inside Thiết bị) */}
      {!minimalOverlayMode && (
      <div className="control-strip" style={{ position: 'relative' }}>
        <div className="control-group">
          {isControllingRemotePc && remotePcSession ? (
            <>
              <div className="status-pill" style={{ background: '#0B0B0B', color: '#FFFFFF', borderColor: '#0B0B0B' }}>
                <span className="status-dot online" />
                <span>
                  {remotePcSession.hostOs === 'android' ? 'Android Host → PC' : 'PC ↔ PC'} · {remotePcSession.hostName}
                </span>
                {remotePcSession.rttMs > 0 && <span style={{ color: '#D95D24' }}>{remotePcSession.rttMs}ms</span>}
              </div>
              <button
                className={`btn-pill ${remotePcSession.projectMode !== 'source_only' ? 'btn-accent' : 'btn-light'}`}
                style={{ height: 34, padding: '0 13px', fontSize: 12 }}
                onClick={onOpenProjectDrawer}
              >
                <Monitor size={13} />
                <span>{t.projectBtn} (Win+P)</span>
              </button>
            </>
          ) : (
            <>
              <div className="segmented">
                <button
                  className={direction === 'android_to_win' ? 'active' : ''}
                  onClick={() => handleSwitchDirectionInstant('android_to_win')}
                >
                  {t.controlAndroid}
                </button>
                <button
                  className={direction === 'win_to_android' ? 'active' : ''}
                  onClick={() => handleSwitchDirectionInstant('win_to_android')}
                >
                  {t.shareWindows}
                </button>
              </div>

              {peers.length > 1 && peer && (
                <select
                  className="minimal-select"
                  value={peer.peerId}
                  onChange={(e) => onSelectPeer(e.target.value)}
                >
                  {peers.map((p) => (
                    <option key={p.peerId} value={p.peerId}>
                      #{p.displaySlot} · {p.deviceName}
                    </option>
                  ))}
                </select>
              )}

              {peer && (
                <button
                  className={`btn-pill ${projectMode !== 'source_only' ? 'btn-accent' : 'btn-light'}`}
                  style={{ height: 34, padding: '0 13px', fontSize: 12 }}
                  onClick={onOpenProjectDrawer}
                >
                  <Monitor size={13} />
                  <span>{t.projectBtn} (Win+P)</span>
                </button>
              )}

              <button
                className={`btn-pill ${showArrangement ? 'btn-dark' : 'btn-light'}`}
                style={{ height: 34, padding: '0 12px', fontSize: 11.5 }}
                onClick={() => setShowArrangement((v) => !v)}
                title="Sắp xếp đa màn hình (Display Arrangement)"
              >
                <LayoutGrid size={13} />
                <span>Sắp xếp ({Math.max(1, displayNodes.length)})</span>
              </button>
            </>
          )}
        </div>

        <div className="control-group">
          {isControllingRemotePc ? (
            <>
              <button
                className="btn-pill btn-light"
                style={{ height: 34, padding: '0 11px', fontSize: 11.5 }}
                onClick={() => onSendRemotePcControl({ type: 'rotate_screen', rotation: 'next' })}
              >
                <RotateCw size={13} />
                <span>{t.rotateBtn}</span>
              </button>
              <button
                className="btn-pill btn-dark"
                style={{ height: 34, padding: '0 13px', fontSize: 11.5 }}
                onClick={onDisconnectRemotePc}
              >
                <Unplug size={12} />
                <span>{t.disconnectRemotePc}</span>
              </button>
            </>
          ) : (
            <>
              {peer && (
                <button
                  className="btn-pill btn-light"
                  style={{ height: 34, padding: '0 11px', fontSize: 11.5 }}
                  onClick={() => onWakePeer(peer.peerId)}
                  title={t.wakeBtn}
                >
                  <Zap size={13} color="#D95D24" />
                  <span>{t.wakeBtn}</span>
                </button>
              )}

              <button
                className="btn-pill btn-light"
                style={{ height: 34, padding: '0 11px', fontSize: 11.5 }}
                disabled={!peer}
                onClick={onRotateControlled}
              >
                <RotateCw size={13} />
                <span>{t.rotateBtn}</span>
              </button>

              {isControllingRemotePc && (
                <button
                  className={`btn-pill ${viewOnlyLocked ? 'btn-accent' : 'btn-light'}`}
                  style={{ height: 34, padding: '0 12px', fontSize: 11.5 }}
                  onClick={() => setViewOnlyLocked((v) => !v)}
                  title="Khóa chạm/chuột/phím để chỉ theo dõi màn hình đang xem"
                >
                  {viewOnlyLocked ? <Lock size={13} /> : <LockOpen size={13} />}
                  <span>{viewOnlyLocked ? 'Đã khóa (Chỉ xem)' : 'Khóa điều khiển'}</span>
                </button>
              )}

              {!hasRealMultiDisplay && displayNodes.some((n) => n.mode === 'extend') && (
                <button
                  className="btn-pill btn-accent"
                  style={{ height: 34, padding: '0 12px', fontSize: 11.5 }}
                  disabled={installingVdd}
                  onClick={() => onInstallVdd(Math.max(2, peers.length))}
                >
                  <Download size={13} />
                  <span>{installingVdd ? t.installingVddBtn : t.installVddBtn}</span>
                </button>
              )}

              <button
                className={`btn-pill ${showBatteryOverlay ? 'btn-dark' : 'btn-light'}`}
                style={{ height: 34, padding: '0 10px', fontSize: 11 }}
                onClick={() => onToggleBatteryOverlay(!showBatteryOverlay)}
                title="Bật/tắt hiển thị % pin màn hình phụ (Extend / Duplicate)"
              >
                {localBatteryCharging ? <BatteryCharging size={13} /> : <Battery size={13} />}
                <span>% Pin</span>
              </button>

              <button
                className={`btn-pill ${settings.includeAudio ? 'btn-dark' : 'btn-light'}`}
                style={{ height: 34, padding: '0 11px', fontSize: 11.5 }}
                onClick={() => onUpdateSettings({ ...settings, includeAudio: !settings.includeAudio }, false)}
              >
                {settings.includeAudio ? <Volume2 size={13} /> : <VolumeX size={13} />}
                <span>{t.audioBtn}</span>
              </button>

              {peer && (
                <button
                  className="btn-pill btn-light"
                  style={{ height: 34, padding: '0 10px', fontSize: 11 }}
                  onClick={() => {
                    const targetIds =
                      controlledPeerIds.length > 0
                        ? controlledPeerIds
                        : peers.filter((p) => p.os === 'android').slice(0, 1).map((p) => p.peerId);
                    void window.duo?.openFloatingControlWindow?.(targetIds);
                  }}
                  title="Mở cửa sổ nổi điều khiển thiết bị (Co kéo · Chia màn hình · Fullscreen)"
                >
                  <ExternalLink size={12} />
                  <span>Cửa sổ nổi</span>
                </button>
              )}

              <button
                className={`btn-pill ${showAdvanced ? 'btn-dark' : 'btn-light'}`}
                style={{ height: 34, padding: '0 10px' }}
                onClick={() => setShowAdvanced((v) => !v)}
                title={t.advancedSettings}
              >
                <SlidersHorizontal size={13} />
              </button>

              {telemetry.active || isControllingAndroid || isCastingWindows ? (
                <button
                  className="btn-pill btn-dark"
                  style={{ height: 34, padding: '0 15px' }}
                  onClick={onStopStream}
                >
                  <Square size={11} fill="currentColor" />
                  <span>{t.stopBtn}</span>
                </button>
              ) : (
                <button
                  className="btn-pill btn-accent"
                  style={{ height: 34, padding: '0 15px' }}
                  disabled={!peer}
                  onClick={() => {
                    if (direction === 'android_to_win') openAndroidControlPicker();
                    else onStartStream(direction);
                  }}
                >
                  <Play size={12} fill="currentColor" />
                  <span>{t.startBtn}</span>
                </button>
              )}
            </>
          )}
        </div>

        {/* Collapsible Quality Popover */}
        {showAdvanced && !isControllingRemotePc && (
          <div
            style={{
              position: 'absolute',
              top: 'calc(100% + 8px)',
              right: 0,
              zIndex: 40,
              background: '#FFFFFF',
              border: '1px solid var(--border-hairline)',
              borderRadius: 18,
              padding: 16,
              boxShadow: '0 18px 48px rgba(0,0,0,0.14)',
              display: 'flex',
              flexDirection: 'column',
              gap: 10,
              minWidth: 300,
            }}
          >
            <div style={{ fontSize: 12, fontWeight: 700, color: 'var(--ink-primary)' }}>{t.advancedSettings}</div>

            {direction === 'win_to_android' && displays.length > 1 && (
              <select
                className="minimal-select"
                value={selectedDisplayId}
                onChange={(e) => onSelectDisplay(e.target.value)}
              >
                {displays.map((d) => (
                  <option key={d.id} value={d.id}>
                    {d.name} ({d.width}×{d.height})
                  </option>
                ))}
              </select>
            )}

            <select
              className="minimal-select"
              value={settings.mode}
              onChange={(e) => onUpdateSettings({ ...settings, mode: e.target.value as ResolutionMode }, telemetry.active)}
            >
              <option value="auto">Tự động (Mặc định)</option>
              <option value="360p">360p (640×360)</option>
              <option value="480p">480p (854×480)</option>
              <option value="720p">720p (1280×720)</option>
              <option value="1080p">1080p (1920×1080)</option>
              <option value="2k">2K (2560×1440)</option>
              <option value="4k">4K (3840×2160)</option>
              <option value="portrait_720">Portrait 720×1280</option>
              <option value="portrait_1080">Portrait 1080×1920</option>
              <option value="native">Native</option>
              <option value="custom">Custom W × H</option>
            </select>

            {settings.mode === 'custom' && (
              <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                <input
                  type="number"
                  className="minimal-input"
                  style={{ flex: 1 }}
                  value={settings.customWidth}
                  onChange={(e) => onUpdateSettings({ ...settings, customWidth: Number(e.target.value) || 1280 }, false)}
                />
                <button
                  className="win-btn"
                  onClick={() =>
                    onUpdateSettings(
                      { ...settings, customWidth: settings.customHeight, customHeight: settings.customWidth },
                      telemetry.active
                    )
                  }
                >
                  <ArrowLeftRight size={12} />
                </button>
                <input
                  type="number"
                  className="minimal-input"
                  style={{ flex: 1 }}
                  value={settings.customHeight}
                  onChange={(e) => onUpdateSettings({ ...settings, customHeight: Number(e.target.value) || 720 }, false)}
                />
              </div>
            )}

            <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 8 }}>
              <select
                className="minimal-select"
                value={settings.fps}
                onChange={(e) => onUpdateSettings({ ...settings, fps: Number(e.target.value) }, telemetry.active)}
              >
                <option value={30}>30 FPS</option>
                <option value={60}>60 FPS</option>
                <option value={90}>90 FPS</option>
                <option value={120}>120 FPS</option>
              </select>
              <select
                className="minimal-select"
                value={settings.bitrateMbps}
                onChange={(e) => onUpdateSettings({ ...settings, bitrateMbps: Number(e.target.value) }, telemetry.active)}
              >
                <option value={4}>4 Mbps</option>
                <option value={10}>10 Mbps</option>
                <option value={18}>18 Mbps</option>
                <option value={30}>30 Mbps</option>
              </select>
            </div>
          </div>
        )}
      </div>
      )}

      {/* 4-Mode Network Bonding Selector shown during KVM or single/multi-device control */}
      {!minimalOverlayMode && !isFullscreen && (projectMode === 'kvm' || isControllingAndroid || isControllingRemotePc) && (
        <MeshModeBar
          mesh={mesh || host?.mesh || null}
          compact
          onChangeMode={(mode) => {
            if (onSetMeshMode) onSetMeshMode(mode);
            else void window.duo.setMeshMode(mode);
          }}
        />
      )}

      {/* Windows Settings-Style Interactive Multi-Display Arrangement Canvas (Drag & Drop + Snap-to-Edge + Custom Alias + Identify) */}
      {!minimalOverlayMode && showArrangement && !isFullscreen && !isControllingRemotePc && (
        <DisplayArrangementPanel
          nodes={
            displayNodes.length > 0
              ? displayNodes
              : [
                  {
                    deviceId: 'windows-host',
                    customName: host?.deviceName || 'Windows PC',
                    deviceName: host?.deviceName || 'Windows PC',
                    displayIndex: 1,
                    width: host?.screenWidth || 1920,
                    height: host?.screenHeight || 1080,
                    refreshRate: 60,
                    x: 0,
                    y: 0,
                    platform: 'windows',
                    isPrimary: true,
                    connected: true,
                    mode: 'source_only',
                    backingType: 'os_monitor',
                  },
                ]
          }
          selectedDeviceId={selectedArrangeId}
          onSelectDevice={(id) => {
            setSelectedArrangeId(id);
            if (id !== 'windows-host') onSelectPeer(id);
          }}
          onApplyLayout={onApplyDisplayLayout}
          onRenameAlias={onRenameDisplayAlias}
          onIdentify={onIdentifyDisplays}
          onSetDeviceMode={onSetDeviceProjectMode}
          onSetDeviceMinFps={onSetDeviceMinFps}
          onExtendAll={onExtendAllPeers}
          onKvmAll={onKvmAllPeers}
          kvmFocusedDeviceId={kvmFocusedDeviceId}
          loadingDevices={loadingDevices}
          onClose={() => setShowArrangement(false)}
        />
      )}

      {/* Per-Device Hardware Volume Mixer directly below Display Arrangement in Share Windows mode */}
      {!minimalOverlayMode && !isFullscreen && !isControllingAndroid && !isControllingRemotePc && direction === 'win_to_android' && (
        <DeviceVolumePanel
          hostName={host?.deviceName || 'Windows PC'}
          sourceWinVolume={sourceWinVolume}
          sourceWinMuted={sourceWinMuted}
          peers={peers}
          peerVolumes={peerVolumes}
          syncAllVolumes={syncAllVolumes}
          onToggleSyncAll={onToggleSyncAllVolumes}
          onSetSourceWinVolume={onSetSourceWinVolume}
          onToggleSourceWinMute={onToggleSourceWinMute}
          onSetPeerVolume={onSetPeerVolume}
          onTogglePeerMute={onTogglePeerMute}
          onSetAllVolumes={onSetAllVolumes}
          onToggleAllMute={onToggleAllMute}
          title="Âm lượng từng thiết bị"
          compact
        />
      )}

      {/* Main Viewport Stage — Kept mounted so Fullscreen enters immediately on user click; hidden cleanly during Display Arrangement */}
      <div
        className="stage-viewport"
        ref={stageRef}
        style={
          minimalOverlayMode
            ? {
                flex: 1,
                height: '100%',
                background: '#0D0D0D',
                border: 'none',
                borderRadius: 0,
              }
            : isControllingAndroid || isControllingRemotePc
              ? {
                  background: '#0D0D0D',
                  border: isFullscreen ? 'none' : '1px solid var(--border-hairline)',
                  borderRadius: isFullscreen ? 0 : undefined,
                }
              : showArrangement && peer
                ? {
                    flex: '0 0 0px',
                    height: 0,
                    minHeight: 0,
                    opacity: 0,
                    pointerEvents: 'none',
                    border: 'none',
                    overflow: 'hidden',
                  }
                : {
                    background: '#FFFFFF',
                    border: '1px solid var(--border-hairline)',
                    minHeight: 260,
                  }
        }
      >
        {/* Subtle Minimalist Overlay Return Pill (returns straight back to Thiết bị without ever opening Màn hình) */}
        {minimalOverlayMode && onMinimizeOverlay && (
          <div
            style={{
              position: 'absolute',
              top: 10,
              left: 12,
              zIndex: 35,
              display: 'inline-flex',
              alignItems: 'center',
              gap: 6,
            }}
          >
            <button
              type="button"
              className="hud-pill"
              onClick={onMinimizeOverlay}
              title="Thu nhỏ về giao diện Thiết bị"
              style={{ cursor: 'pointer', padding: '0 11px', height: 28, fontSize: 11.5, fontWeight: 600 }}
            >
              <Minimize2 size={12} color="#EA6526" />
              <span>Thiết bị</span>
            </button>
            <button
              type="button"
              className="hud-pill"
              onClick={() => {
                if (isControllingRemotePc) onDisconnectRemotePc();
                else onStopStream();
                onMinimizeOverlay();
              }}
              title="Ngắt kết nối điều khiển"
              style={{ cursor: 'pointer', padding: '0 10px', height: 28, fontSize: 11.5, fontWeight: 600, color: '#FF8A65' }}
            >
              <Unplug size={12} />
              <span>Ngắt</span>
            </button>
          </div>
        )}
        {/* Subtle top-left battery watermark when this device displays another PC's secondary screen */}
        {showBatteryOverlay &&
          isControllingRemotePc &&
          (projectMode === 'extend' || projectMode === 'duplicate' || projectMode === 'second_only') &&
          localBatteryPct !== null && (
            <div
              style={{
                position: 'absolute',
                top: 10,
                left: 10,
                zIndex: 18,
                pointerEvents: 'none',
                opacity: 0.45,
                display: 'inline-flex',
                alignItems: 'center',
                gap: 4,
                padding: '3px 8px',
                borderRadius: 999,
                background: 'rgba(0,0,0,0.42)',
                border: '1px solid rgba(255,255,255,0.2)',
                color: '#FFFFFF',
                fontSize: 11,
                fontWeight: 600,
              }}
            >
              {localBatteryCharging ? <BatteryCharging size={11} /> : <Battery size={11} />}
              <span>{localBatteryPct}%</span>
            </div>
          )}

        {/* Live Video Canvas (Remote Host -> Windows Secondary Display / Control) */}
        <canvas
          ref={canvasRef}
          tabIndex={0}
          className="remote-canvas"
          style={{
            display: isControllingRemotePc && remotePcSession?.projectMode !== 'kvm' ? 'block' : 'none',
            aspectRatio:
              telemetry.width > 0 && telemetry.height > 0
                ? `${telemetry.width} / ${telemetry.height}`
                : undefined,
            cursor: viewOnlyLocked ? (lockedViewTransform.scale > 1.01 ? 'grab' : 'zoom-in') : undefined,
            touchAction: 'none',
            transform: viewOnlyLocked
              ? `translate(${lockedViewTransform.panX}px, ${lockedViewTransform.panY}px) scale(${lockedViewTransform.scale})`
              : undefined,
            transformOrigin: 'center center',
            willChange: viewOnlyLocked ? 'transform' : undefined,
          }}
          onContextMenu={(e) => e.preventDefault()}
          onPointerDown={handlePointerDown}
          onPointerMove={handlePointerMove}
          onPointerUp={handlePointerUp}
          onPointerCancel={handlePointerUp}
          onWheel={handleWheel}
          onDoubleClick={handleDoubleClick}
          onKeyDown={handleKeyDown}
        />

        {isControllingRemotePc && viewOnlyLocked && lockedViewTransform.scale > 1.02 && (
          <button
            type="button"
            className="hud-pill"
            onClick={() => {
              const reset = { scale: 1, panX: 0, panY: 0 };
              lockedViewRef.current = reset;
              setLockedViewTransform(reset);
            }}
            style={{
              position: 'absolute',
              bottom: 14,
              left: 14,
              zIndex: 25,
              cursor: 'pointer',
              background: 'rgba(13, 13, 15, 0.9)',
              border: '1px solid #EA6526',
              color: '#FF8A3D',
              fontWeight: 700,
            }}
          >
            {lockedViewTransform.scale.toFixed(1)}× · Đặt lại
          </button>
        )}

        {/* KVM Client Status Banner when an Android/Windows Host is driving THIS Windows PC via KVM */}
        {isControllingRemotePc && remotePcSession?.projectMode === 'kvm' && (
          <div
            style={{
              display: 'flex',
              flexDirection: 'column',
              alignItems: 'center',
              justifyContent: 'center',
              gap: 10,
              padding: 32,
              textAlign: 'center',
              color: '#F4F2ED',
            }}
          >
            <div style={{ fontSize: 11, fontWeight: 700, letterSpacing: '0.12em', color: '#D95D24', textTransform: 'uppercase' }}>
              ◀ KVM ĐANG HOẠT ĐỘNG · MÁY PHỤ #{remotePcSession.displaySlot} ▶
            </div>
            <div style={{ fontSize: 22, fontWeight: 700 }}>
              {remotePcSession.hostName} đang dùng chuột & phím điều khiển PC này
            </div>
            <div style={{ fontSize: 13, color: '#A7A39D', maxWidth: 480 }}>
              Bạn có thể thu nhỏ DUO xuống chạy nền và sử dụng mọi phần mềm Windows bình thường bằng chuột/bàn phím từ {remotePcSession.hostName}.
            </div>
          </div>
        )}

        {/* Multi-Android Screen Auto-Grid (1 or N independent Android displays with top status bar per screen) */}
        {isControllingAndroid && controlledPeers.length > 0 && (
          <div
            style={{
              width: '100%',
              height: '100%',
              padding: 8,
              display: 'grid',
              gap: 8,
              gridTemplateColumns: `repeat(${gridLayout.cols}, minmax(0, 1fr))`,
              gridTemplateRows: `repeat(${gridLayout.rows}, minmax(0, 1fr))`,
              background: '#080808',
            }}
          >
            {controlledPeers.map((cp) => {
              const node = displayNodes.find((n) => n.deviceId === cp.peerId);
              return (
                <AndroidScreenCell
                  key={cp.peerId}
                  peer={cp}
                  displayIndex={node?.displayIndex || cp.displaySlot}
                  customName={node?.customName || cp.deviceName}
                  locked={Boolean(lockedScreens[cp.peerId])}
                  showBatteryOverlay={showBatteryOverlay}
                  networkSpeedMbps={networkSpeedMbps}
                  t={t}
                  onToggleLock={(pid) =>
                    setLockedScreens((prev) => ({ ...prev, [pid]: !prev[pid] }))
                  }
                  onCloseScreen={(pid) => {
                    setLockedScreens((prev) => {
                      const next = { ...prev };
                      delete next[pid];
                      return next;
                    });
                    onCloseAndroidScreen(pid);
                  }}
                  onRotateScreen={(pid) =>
                    onSendControl({ type: 'rotate_screen', targetPeerId: pid, rotation: 'next' })
                  }
                  onSendControl={onSendControl}
                  onVideoDimensions={(pid, w, h) =>
                    setLiveDims((prev) =>
                      prev[pid]?.w === w && prev[pid]?.h === h ? prev : { ...prev, [pid]: { w, h } }
                    )
                  }
                />
              );
            })}
          </div>
        )}

        {/* Fullscreen toggle shortcut for Remote PC or quick exit when Multi-Android active */}
        {isControllingAndroid && (
          <button
            type="button"
            className="hud-pill"
            onClick={toggleFullscreen}
            style={{
              position: 'absolute',
              bottom: 10,
              right: 12,
              zIndex: 30,
              cursor: 'pointer',
              background: 'rgba(20, 20, 20, 0.85)',
              color: '#FFFFFF',
              border: '1px solid rgba(255,255,255,0.16)',
            }}
          >
            {isFullscreen ? <Minimize2 size={13} /> : <Maximize2 size={13} />}
            <span>{isFullscreen ? t.exitBtn : t.fullscreenBtn}</span>
          </button>
        )}

        {/* Simple Standby Stage when waiting for devices or when Arrangement is hidden */}
        {!isControllingAndroid && !isControllingRemotePc && (!showArrangement || !peer) && (
          <div style={{ textAlign: 'center', color: '#0B0B0B', padding: 32, maxWidth: 480 }}>
            <div className="editorial-kicker" style={{ marginBottom: 12 }}>
              <span className="tri-left" />
              <span>{t.navDisplay}</span>
              <span className="tri-right" />
            </div>
            <h2 style={{ margin: '0 0 10px', fontSize: 26, fontWeight: 700, letterSpacing: '-0.02em' }}>
              {peer ? peer.deviceName : t.awaitingDevices}
            </h2>
            <p style={{ margin: '0 0 22px', fontSize: 13.5, color: 'var(--ink-secondary)', lineHeight: 1.55 }}>
              {peer ? t.displayStandbyConnected : t.displayStandbyDisconnected}
            </p>
            {peer && (
              <div style={{ display: 'inline-flex', gap: 10, flexWrap: 'wrap', justifyContent: 'center' }}>
                <button className="btn-pill btn-dark" style={{ height: 44, padding: '0 22px' }} onClick={openAndroidControlPicker}>
                  <Play size={14} fill="currentColor" />
                  <span>{t.controlAndroid}</span>
                </button>
                <button className="btn-pill btn-accent" style={{ height: 44, padding: '0 22px' }} onClick={onOpenProjectDrawer}>
                  <Monitor size={14} />
                  <span>{t.shareWindows} (Win+P)</span>
                </button>
              </div>
            )}
          </div>
        )}

        {/* Minimal Top HUD (during Live Remote PC Control) */}
        {isControllingRemotePc && (
          <div className="stage-hud-top">
            <div style={{ display: 'flex', alignItems: 'center', gap: 8, pointerEvents: 'none' }}>
              <div className="hud-pill">
                <span className="status-dot online" style={{ width: 6, height: 6 }} />
                <span>{remotePcSession?.hostName}</span>
                {(remotePcSession?.rttMs || 0) > 0 && (
                  <span style={{ color: 'var(--accent)' }}>{remotePcSession?.rttMs} ms</span>
                )}
              </div>
            </div>

            <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
              {/* Protocol Switcher (DUO <-> Windows RDP) */}
              <div style={{ position: 'relative' }}>
                <button
                  type="button"
                  className="hud-pill"
                  style={{
                    cursor: 'pointer',
                    background: 'rgba(217, 93, 36, 0.22)',
                    border: '1px solid rgba(217, 93, 36, 0.85)',
                    color: '#FF9A66',
                    fontWeight: 800,
                    padding: '0 10px',
                    height: 30,
                  }}
                  onClick={() => setShowRemoteProtocolMenu((v) => !v)}
                  title="Chọn giao thức điều khiển (DUO / Windows RDP)"
                >
                  <span>DUO ▾</span>
                </button>
                {showRemoteProtocolMenu && (
                  <div
                    style={{
                      position: 'absolute',
                      top: 36,
                      right: 0,
                      zIndex: 65,
                      minWidth: 215,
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
                    <button
                      type="button"
                      onClick={() => setShowRemoteProtocolMenu(false)}
                      style={{
                        display: 'flex',
                        alignItems: 'center',
                        justifyContent: 'space-between',
                        padding: '7px 10px',
                        borderRadius: 8,
                        border: 'none',
                        background: 'rgba(234, 101, 38, 0.16)',
                        color: '#FF8B57',
                        fontSize: 12,
                        fontWeight: 700,
                        cursor: 'pointer',
                      }}
                    >
                      <span>DUO H.264</span>
                      <Check size={13} color="#EA6526" />
                    </button>
                    <button
                      type="button"
                      disabled={remotePcSession?.hostOs !== 'windows' || !onSwitchRemoteToRdp}
                      onClick={() => {
                        setShowRemoteProtocolMenu(false);
                        onSwitchRemoteToRdp?.();
                      }}
                      style={{
                        display: 'flex',
                        alignItems: 'center',
                        justifyContent: 'space-between',
                        padding: '7px 10px',
                        borderRadius: 8,
                        border: 'none',
                        background: 'transparent',
                        color: remotePcSession?.hostOs === 'windows' && onSwitchRemoteToRdp ? '#F4F2ED' : '#6A6A74',
                        fontSize: 12,
                        fontWeight: 500,
                        cursor: remotePcSession?.hostOs === 'windows' && onSwitchRemoteToRdp ? 'pointer' : 'not-allowed',
                      }}
                    >
                      <span>Windows RDP</span>
                    </button>
                  </div>
                )}
              </div>

              {/* Icon-only Lock */}
              <button
                type="button"
                className="hud-pill"
                style={{
                  cursor: 'pointer',
                  width: 30,
                  height: 30,
                  padding: 0,
                  justifyContent: 'center',
                  background: viewOnlyLocked ? 'rgba(217, 93, 36, 0.96)' : undefined,
                  color: viewOnlyLocked ? '#FFFFFF' : undefined,
                }}
                onClick={() => setViewOnlyLocked((v) => !v)}
                title={viewOnlyLocked ? 'Đã khóa (Chỉ xem)' : 'Khóa cảm ứng (Chỉ xem)'}
              >
                {viewOnlyLocked ? <Lock size={13} /> : <LockOpen size={13} />}
              </button>

              {/* Icon-only Rotate */}
              <button
                type="button"
                className="hud-pill"
                style={{ cursor: 'pointer', width: 30, height: 30, padding: 0, justifyContent: 'center' }}
                onClick={() => onSendRemotePcControl({ type: 'rotate_screen', rotation: 'next' })}
                title={t.rotateBtn}
              >
                <RotateCw size={13} />
              </button>

              {/* Icon-only Screen Resolution Menu with Numeric Presets + Orange Recommendation Dot */}
              <div style={{ position: 'relative' }}>
                <button
                  type="button"
                  className="hud-pill"
                  style={{
                    cursor: 'pointer',
                    width: 30,
                    height: 30,
                    padding: 0,
                    justifyContent: 'center',
                    background: remoteScreenPreset !== 'auto' ? 'rgba(217, 93, 36, 0.96)' : undefined,
                    color: remoteScreenPreset !== 'auto' ? '#FFFFFF' : undefined,
                  }}
                  onClick={() => setShowRemoteScreenMenu((v) => !v)}
                  title="Độ phân giải màn hình"
                >
                  <Monitor size={13} />
                </button>
                {showRemoteScreenMenu && (
                  <div
                    style={{
                      position: 'absolute',
                      top: 36,
                      right: 0,
                      zIndex: 60,
                      minWidth: 195,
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
                    {REMOTE_SCREEN_PRESETS.map((opt) => {
                      const active = remoteScreenPreset === opt.id;
                      const recommended = recommendedRemotePresetId === opt.id;
                      return (
                        <button
                          key={opt.id}
                          type="button"
                          onClick={() => applyRemoteScreenPreset(opt.id)}
                          style={{
                            display: 'flex',
                            alignItems: 'center',
                            justifyContent: 'space-between',
                            gap: 8,
                            width: '100%',
                            padding: '7px 10px',
                            borderRadius: 8,
                            border: 'none',
                            background: active ? 'rgba(234, 101, 38, 0.16)' : 'transparent',
                            color: active ? '#FF8B57' : '#F4F2ED',
                            fontSize: 12,
                            fontWeight: active || recommended ? 700 : 500,
                            textAlign: 'left',
                            cursor: 'pointer',
                            whiteSpace: 'nowrap',
                          }}
                        >
                          <span style={{ display: 'inline-flex', alignItems: 'center', gap: 6 }}>
                            <span>{opt.label}</span>
                            <span style={{ fontSize: 10.5, color: '#9C9A96', fontWeight: 400 }}>{opt.detail}</span>
                            {recommended && (
                              <span
                                title="Khuyến nghị theo tốc độ mạng hiện tại"
                                style={{ width: 6.5, height: 6.5, borderRadius: '50%', background: '#EA6526', display: 'inline-block' }}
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

              {/* Icon-only Fullscreen / Minimize */}
              <button
                type="button"
                className="hud-pill"
                style={{ cursor: 'pointer', width: 30, height: 30, padding: 0, justifyContent: 'center' }}
                onClick={() => {
                  if (minimalOverlayMode && !isFullscreen && onMinimizeOverlay) {
                    onMinimizeOverlay();
                  } else {
                    toggleFullscreen();
                  }
                }}
                title={minimalOverlayMode && !isFullscreen ? 'Thu nhỏ về Thiết bị' : isFullscreen ? t.exitBtn : t.fullscreenBtn}
              >
                {isFullscreen || minimalOverlayMode ? <Minimize2 size={13} /> : <Maximize2 size={13} />}
              </button>
            </div>
          </div>
        )}

        {/* Bottom Shortcut Bar: Android Nav when Host is Android, Windows Shortcuts when Host is Windows! */}
        {isControllingRemotePc && !viewOnlyLocked && (
          <div className="stage-hud-bottom">
            {remotePcSession?.hostOs === 'android' ? (
              <>
                <button className="nav-key-btn" onClick={() => onSendRemotePcControl({ type: 'android_action', action: 'back' })}>
                  <span>← Lùi</span>
                </button>
                <button className="nav-key-btn" onClick={() => onSendRemotePcControl({ type: 'android_action', action: 'home' })}>
                  <span>○ Home</span>
                </button>
                <button className="nav-key-btn" onClick={() => onSendRemotePcControl({ type: 'android_action', action: 'recents' })}>
                  <span>□ Đa nhiệm</span>
                </button>
                <button className="nav-key-btn" onClick={() => onSendRemotePcControl({ type: 'rotate_screen', rotation: 'next' })}>
                  <span>↻ Xoay</span>
                </button>
                <button className="nav-key-btn" onClick={() => onRemotePcProjectMode('duplicate')}>
                  <span>Duplicate</span>
                </button>
                <button className="nav-key-btn" onClick={() => onRemotePcProjectMode('extend')}>
                  <Monitor size={13} />
                  <span>Extend #{remotePcSession.displaySlot}</span>
                </button>
                <button className="nav-key-btn" onClick={() => onRemotePcProjectMode('kvm')}>
                  <span>KVM</span>
                </button>
              </>
            ) : (
              <>
                <button className="nav-key-btn" onClick={() => onSendRemotePcControl({ type: 'win_shortcut', shortcut: 'win' })}>
                  <span>Win</span>
                </button>
                <button className="nav-key-btn" onClick={() => onSendRemotePcControl({ type: 'win_shortcut', shortcut: 'alt_tab' })}>
                  <span>Alt+Tab</span>
                </button>
                <button className="nav-key-btn" onClick={() => onSendRemotePcControl({ type: 'win_shortcut', shortcut: 'copy' })}>
                  <span>Ctrl+C</span>
                </button>
                <button className="nav-key-btn" onClick={() => onSendRemotePcControl({ type: 'win_shortcut', shortcut: 'cut' })}>
                  <span>Ctrl+X</span>
                </button>
                <button
                  className="nav-key-btn"
                  onClick={() => {
                    const readClip = window.duo?.readClipboardText;
                    if (readClip) {
                      void readClip()
                        .then((clipText) => {
                          if (clipText) onSendRemotePcControl({ type: 'clipboard_sync', text: clipText, ts: Date.now() });
                          onSendRemotePcControl({ type: 'win_shortcut', shortcut: 'paste', text: clipText || '' });
                        })
                        .catch(() => onSendRemotePcControl({ type: 'win_shortcut', shortcut: 'paste' }));
                    } else {
                      onSendRemotePcControl({ type: 'win_shortcut', shortcut: 'paste' });
                    }
                  }}
                >
                  <span>Ctrl+V</span>
                </button>
                <button className="nav-key-btn" onClick={() => onSendRemotePcControl({ type: 'win_shortcut', shortcut: 'task_manager' })}>
                  <span>Task Mgr</span>
                </button>
                <button className="nav-key-btn" onClick={() => onRemotePcProjectMode('extend')}>
                  <Monitor size={13} />
                  <span>{t.actAsMonitor2}</span>
                </button>
              </>
            )}
          </div>
        )}
      </div>

      {/* Android Single / Multi-Screen Selection Modal */}
      <AndroidScreenPickerModal
        open={showScreenPicker}
        peers={peers}
        displayNodes={displayNodes}
        activePeerId={peer?.peerId}
        onCancel={() => setShowScreenPicker(false)}
        onConfirm={(selectedIds) => {
          setShowScreenPicker(false);
          setShowArrangement(false);
          setLockedScreens({});
          onStartMultiAndroid(selectedIds);
          window.requestAnimationFrame(() => {
            if (stageRef.current && !document.fullscreenElement) {
              void stageRef.current.requestFullscreen().catch(() => undefined);
            }
          });
        }}
      />
    </div>
  );
};
