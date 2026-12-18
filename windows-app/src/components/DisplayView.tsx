import React, { useEffect, useRef, useState } from 'react';
import {
  ArrowLeft,
  ArrowLeftRight,
  Battery,
  BatteryCharging,
  Bell,
  Circle,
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
  Volume1,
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
  PeerInfo,
  ProjectMode,
  ResolutionMode,
  StreamDirection,
  StreamSettings,
  StreamTelemetry,
  VddStatusSnapshot,
} from '../types';

import { DisplayArrangementPanel } from './DisplayArrangementPanel';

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
  onExtendAllPeers: () => Promise<void>;
  onKvmAllPeers: () => Promise<void>;
  kvmFocusedDeviceId?: string;
  onFocusKvmPeer?: (peerId: string | null) => Promise<void>;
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
  canvasRef: React.RefObject<HTMLCanvasElement | null>;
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
  onExtendAllPeers,
  onKvmAllPeers,
  kvmFocusedDeviceId,
  onFocusKvmPeer,
  onInstallVdd,
  onOpenWinDisplaySettings,
  onWakePeer,
  onSelectPeer,
  onRotateControlled,
  displays,
  selectedDisplayId,
  onSelectDisplay,
  direction,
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
  canvasRef,
}) => {
  const stageRef = useRef<HTMLDivElement | null>(null);
  const pointerDownRef = useRef(false);
  const activeMouseBtnRef = useRef<'left' | 'right' | 'middle'>('left');
  const lastMoveTsRef = useRef(0);
  const androidHoldTimersRef = useRef<Map<string, { timer: number; repeater?: number; held: boolean }>>(new Map());
  const [isFullscreen, setIsFullscreen] = useState(false);
  const [showAdvanced, setShowAdvanced] = useState(false);
  const [showArrangement, setShowArrangement] = useState(true);
  const [selectedArrangeId, setSelectedArrangeId] = useState('windows-host');
  const [touchRipple, setTouchRipple] = useState<{ left: number; top: number; dragging: boolean } | null>(null);
  const [viewOnlyLocked, setViewOnlyLocked] = useState(false);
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

  const updateRipple = (ev: React.PointerEvent<HTMLCanvasElement>, dragging: boolean) => {
    const stage = stageRef.current;
    if (!stage) return;
    const sr = stage.getBoundingClientRect();
    setTouchRipple({ left: ev.clientX - sr.left, top: ev.clientY - sr.top, dragging });
  };

  const selectedPeerNode = peer ? displayNodes.find((n) => n.deviceId === peer.peerId) : undefined;
  const effectivePeerMode: ProjectMode = selectedPeerNode?.mode || peer?.projectMode || projectMode;
  const isControllingRemotePc = Boolean(remotePcSession?.connected);
  const isControllingAndroid =
    !isControllingRemotePc &&
    telemetry.active &&
    direction === 'android_to_win' &&
    telemetry.direction === 'android_to_win';
  const isCastingWindows =
    !isControllingRemotePc &&
    direction === 'win_to_android' &&
    (telemetry.active ||
      Boolean(peer) ||
      effectivePeerMode === 'extend' ||
      effectivePeerMode === 'duplicate' ||
      effectivePeerMode === 'second_only' ||
      effectivePeerMode === 'kvm');
  const showLiveCanvas = isControllingRemotePc || isControllingAndroid;
  const hasRealMultiDisplay = Boolean(vddStatus && (vddStatus.driverInstalled || vddStatus.osDisplayCount >= 2));

  const formatPeerModeBadge = (m: ProjectMode, slot: number) => {
    switch (m) {
      case 'extend':
        return `Extend #${slot}`;
      case 'duplicate':
        return 'Duplicate';
      case 'kvm':
        return 'KVM (Chuột)';
      case 'second_only':
        return 'Chỉ màn phụ';
      default:
        return 'Chỉ PC (Tắt)';
    }
  };

  const mapButton = (btn: number): 'left' | 'right' | 'middle' =>
    btn === 2 ? 'right' : btn === 1 ? 'middle' : 'left';

  const handlePointerDown = (ev: React.PointerEvent<HTMLCanvasElement>) => {
    if (!showLiveCanvas || viewOnlyLocked) return;
    ev.currentTarget.focus();
    const { x, y } = getNormalizedCoords(ev);

    if (isControllingRemotePc) {
      ev.preventDefault();
      ev.currentTarget.setPointerCapture(ev.pointerId);
      const b = mapButton(ev.button);
      activeMouseBtnRef.current = b;
      pointerDownRef.current = true;
      onSendRemotePcControl({ type: 'mouse_button', button: b, action: 'down', x, y });
      return;
    }

    if (ev.button === 2) {
      ev.preventDefault();
      sendToPeer({ type: 'android_action', action: 'back' });
      return;
    }
    ev.currentTarget.setPointerCapture(ev.pointerId);
    pointerDownRef.current = true;
    updateRipple(ev, true);
    sendToPeer({ type: 'touch', action: 'down', pointerId: 0, x, y });
  };

  const handlePointerMove = (ev: React.PointerEvent<HTMLCanvasElement>) => {
    if (!showLiveCanvas || viewOnlyLocked) return;
    const now = performance.now();
    if (now - lastMoveTsRef.current < 14) return;
    lastMoveTsRef.current = now;
    const { x, y } = getNormalizedCoords(ev);

    if (isControllingRemotePc) {
      onSendRemotePcControl({ type: 'mouse_move', x, y });
      return;
    }

    if (!pointerDownRef.current) return;
    updateRipple(ev, true);
    sendToPeer({ type: 'touch', action: 'move', pointerId: 0, x, y });
  };

  const handlePointerUp = (ev: React.PointerEvent<HTMLCanvasElement>) => {
    if (!pointerDownRef.current) return;
    pointerDownRef.current = false;
    try { ev.currentTarget.releasePointerCapture(ev.pointerId); } catch { /* ignore */ }
    if (viewOnlyLocked) return;
    const { x, y } = getNormalizedCoords(ev);

    if (isControllingRemotePc) {
      onSendRemotePcControl({ type: 'mouse_button', button: activeMouseBtnRef.current, action: 'up', x, y });
      return;
    }

    updateRipple(ev, false);
    setTimeout(() => setTouchRipple((prev) => (prev && !prev.dragging ? null : prev)), 220);
    sendToPeer({ type: 'touch', action: 'up', pointerId: 0, x, y });
  };

  const handleWheel = (ev: React.WheelEvent<HTMLCanvasElement>) => {
    if (!showLiveCanvas || viewOnlyLocked) return;
    ev.preventDefault();
    const { x, y } = getNormalizedCoords(ev);
    const dx = Math.abs(ev.deltaX) > 2 ? (ev.deltaX > 0 ? -1 : 1) : 0;
    const dy = Math.abs(ev.deltaY) > 2 ? (ev.deltaY > 0 ? -1 : 1) : 0;
    if (isControllingRemotePc) {
      onSendRemotePcControl({ type: 'mouse_scroll', dx: dx * 2, dy: dy * 2, x, y });
    } else {
      sendToPeer({ type: 'mouse_scroll', dx, dy, x, y });
    }
  };

  const handleKeyDown = (ev: React.KeyboardEvent<HTMLCanvasElement>) => {
    if (!showLiveCanvas || viewOnlyLocked) return;
    if (isControllingRemotePc) {
      ev.preventDefault();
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
      return;
    }

    if (ev.key === 'Escape') {
      ev.preventDefault();
      if (!ev.repeat) sendToPeer({ type: 'key', action: 'press', code: ev.code, key: 'EscapeHomeOrRecentsClose' });
      return;
    }
    if (ev.key === 'Backspace') {
      ev.preventDefault();
      sendToPeer({ type: 'key', action: 'press', code: 'Backspace', key: 'Backspace' });
      return;
    }
    if (ev.key === 'Insert') {
      ev.preventDefault();
      sendToPeer({ type: 'android_action', action: 'back' });
      return;
    }
    if (ev.key === 'PrintScreen') {
      ev.preventDefault();
      sendToPeer({ type: 'key', action: 'press', code: 'PrintScreen', key: 'TakeScreenshot' });
      return;
    }
    if (ev.ctrlKey && !ev.altKey && !ev.metaKey) {
      const k = ev.key.toLowerCase();
      const ctrlMap: Record<string, string> = {
        c: 'Copy',
        x: 'Cut',
        v: 'Paste',
        a: 'SelectAll',
        z: 'Undo',
        s: 'Save',
        n: 'New',
        o: 'OpenFile',
        p: 'Print',
      };
      if (ctrlMap[k]) {
        ev.preventDefault();
        sendToPeer({ type: 'key', action: 'press', code: ev.code, key: ctrlMap[k] });
        return;
      }
    }
    if (ev.metaKey && !ev.ctrlKey && !ev.altKey) {
      const k = ev.key.toLowerCase();
      if (k === 'e') {
        ev.preventDefault();
        sendToPeer({ type: 'key', action: 'press', code: ev.code, key: 'OpenFilesManager' });
        return;
      }
      if (k === 'i') {
        ev.preventDefault();
        sendToPeer({ type: 'key', action: 'press', code: ev.code, key: 'OpenSettings' });
        return;
      }
      if (ev.key === 'Tab') {
        ev.preventDefault();
        sendToPeer({ type: 'key', action: 'press', code: 'Tab', key: 'RecentsOpen' });
        return;
      }
    }
    if (ev.altKey && !ev.ctrlKey && !ev.metaKey) {
      if (ev.key === 'Tab') {
        ev.preventDefault();
        sendToPeer({ type: 'key', action: 'press', code: 'Tab', key: 'RecentsOpen' });
        return;
      }
      if (ev.key === 'F4') {
        ev.preventDefault();
        sendToPeer({ type: 'key', action: 'press', code: 'F4', key: 'CloseCurrentApp' });
        return;
      }
    }
    if (ev.key === 'Meta') {
      ev.preventDefault();
      if (!ev.repeat) sendToPeer({ type: 'key', action: 'press', code: ev.code, key: 'VoiceAssist' });
      return;
    }
    if (ev.key === 'PageUp' || ev.key === 'PageDown') {
      ev.preventDefault();
      const mapKey = ev.key;
      if (androidHoldTimersRef.current.has(mapKey)) return;
      const isPgUp = mapKey === 'PageUp';
      const entry: { timer: number; repeater?: number; held: boolean } = {
        held: false,
        timer: window.setTimeout(() => {
          entry.held = true;
          const seekKey = isPgUp ? 'MediaRewind' : 'MediaFastForward';
          sendToPeer({ type: 'key', action: 'repeat', code: mapKey, key: seekKey });
          entry.repeater = window.setInterval(() => {
            sendToPeer({ type: 'key', action: 'repeat', code: mapKey, key: seekKey });
          }, 220);
        }, 300),
      };
      androidHoldTimersRef.current.set(mapKey, entry);
      return;
    }
    const androidSpecialMap: Record<string, string> = {
      Enter: 'DPadCenter',
      ArrowUp: 'DPadUp',
      ArrowDown: 'DPadDown',
      ArrowLeft: 'DPadLeft',
      ArrowRight: 'DPadRight',
      Home: 'MediaPlayPause',
      End: 'MediaStop',
      F1: 'VolumeMute',
      F2: 'VolumeDown',
      F3: 'VolumeUp',
      F4: 'MicMuteToggle',
      F5: 'BrightnessDown',
      F6: 'BrightnessUp',
      F7: 'ToggleAutoRotate',
      F8: 'F8',
      F9: 'F9',
      F10: 'F10',
      F11: 'F11',
      F12: 'F12',
      Tab: 'RecentsOpen',
      Delete: 'Delete',
    };
    const mappedAndroidKey = androidSpecialMap[ev.key];
    if (mappedAndroidKey) {
      ev.preventDefault();
      if (ev.repeat && ev.key.startsWith('F')) return;
      sendToPeer({ type: 'key', action: 'press', code: ev.code, key: mappedAndroidKey });
      return;
    }
    if (ev.key.length === 1 && !ev.ctrlKey && !ev.altKey && !ev.metaKey) {
      ev.preventDefault();
      sendToPeer({ type: 'text', text: ev.key });
      return;
    }
  };

  const handleKeyUp = (ev: React.KeyboardEvent<HTMLCanvasElement>) => {
    if (!showLiveCanvas || viewOnlyLocked || isControllingRemotePc) return;
    if (ev.key === 'PageUp' || ev.key === 'PageDown') {
      const entry = androidHoldTimersRef.current.get(ev.key);
      if (entry) {
        window.clearTimeout(entry.timer);
        if (entry.repeater) window.clearInterval(entry.repeater);
        androidHoldTimersRef.current.delete(ev.key);
        if (!entry.held) {
          sendToPeer({
            type: 'key',
            action: 'press',
            code: ev.key,
            key: ev.key === 'PageUp' ? 'MediaPrevious' : 'MediaNext',
          });
        }
      }
    }
  };

  const handleSwitchDirectionInstant = (nextDir: StreamDirection) => {
    onChangeDirection(nextDir);
    if (peer) {
      setTimeout(() => onStartStream(nextDir), 30);
    }
  };

  return (
    <div className="display-layout">
      {/* Ultra-Clean Minimal Top Bar */}
      <div className="control-strip" style={{ position: 'relative' }}>
        <div className="control-group">
          {isControllingRemotePc && remotePcSession ? (
            <>
              <div className="status-pill" style={{ background: '#0B0B0B', color: '#FFFFFF', borderColor: '#0B0B0B' }}>
                <span className="status-dot online" />
                <span>PC ↔ PC · {remotePcSession.hostName}</span>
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

              {showLiveCanvas && (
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

              <button
                className={`btn-pill ${showAdvanced ? 'btn-dark' : 'btn-light'}`}
                style={{ height: 34, padding: '0 10px' }}
                onClick={() => setShowAdvanced((v) => !v)}
                title={t.advancedSettings}
              >
                <SlidersHorizontal size={13} />
              </button>

              {telemetry.active || isCastingWindows ? (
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
                  onClick={() => onStartStream(direction)}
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
              <option value="auto">Auto</option>
              <option value="720p">720p (1280×720)</option>
              <option value="1080p">1080p (1920×1080)</option>
              <option value="1440p">1440p (2560×1440)</option>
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

      {/* Windows Settings-Style Interactive Multi-Display Arrangement Canvas (Drag & Drop + Snap-to-Edge + Custom Alias + Identify) */}
      {showArrangement && !isFullscreen && !isControllingRemotePc && (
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
          onExtendAll={onExtendAllPeers}
          onKvmAll={onKvmAllPeers}
          kvmFocusedDeviceId={kvmFocusedDeviceId}
          onClose={() => setShowArrangement(false)}
        />
      )}

      {/* Main Viewport Stage */}
      <div
        className="stage-viewport"
        ref={stageRef}
        style={{
          background: showLiveCanvas ? '#0D0D0D' : '#FFFFFF',
          border: '1px solid var(--border-hairline)',
          minHeight: showArrangement && !isFullscreen && !isControllingRemotePc ? 340 : undefined,
        }}
      >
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

        {/* Live Video Canvas (Android Control OR Remote PC-to-PC Control / Monitor #2!) */}
        <canvas
          ref={canvasRef}
          tabIndex={0}
          className="remote-canvas"
          style={{
            display: showLiveCanvas ? 'block' : 'none',
            aspectRatio:
              telemetry.width > 0 && telemetry.height > 0
                ? `${telemetry.width} / ${telemetry.height}`
                : undefined,
          }}
          onContextMenu={(e) => e.preventDefault()}
          onPointerDown={handlePointerDown}
          onPointerMove={handlePointerMove}
          onPointerUp={handlePointerUp}
          onPointerCancel={handlePointerUp}
          onWheel={handleWheel}
          onKeyDown={handleKeyDown}
          onKeyUp={handleKeyUp}
        />

        {/* Clean Warm Visual Card when Casting Windows -> Peer (True Native OS Multi-Display!) */}
        {isCastingWindows && peer && (
          <div style={{ textAlign: 'center', color: '#0B0B0B', padding: 32, maxWidth: 620, display: 'flex', flexDirection: 'column', alignItems: 'center', gap: 16 }}>
            <div
              style={{
                width: 82,
                height: 82,
                borderRadius: '50%',
                background: '#0A0A0A',
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'center',
                boxShadow: '0 16px 40px rgba(0,0,0,0.12)',
              }}
            >
              <Monitor size={30} color="#D95D24" />
            </div>

            <div>
              <div className="editorial-kicker" style={{ marginBottom: 8 }}>
                <span className="tri-left" />
                <span>
                  {effectivePeerMode === 'kvm'
                    ? `KVM CHUỘT & PHÍM CHUNG · MONITOR #${peer.displaySlot}`
                    : effectivePeerMode === 'extend'
                      ? `${t.projectExtendTitle} · Monitor #${peer.displaySlot}`
                      : effectivePeerMode === 'duplicate'
                        ? `${t.projectDuplicateTitle} · Monitor #${peer.displaySlot}`
                        : effectivePeerMode === 'second_only'
                          ? `${t.projectSecondOnlyTitle} · Monitor #${peer.displaySlot}`
                          : `${t.projectPcOnlyTitle} · Monitor #${peer.displaySlot}`}
                </span>
                <span className="tri-right" />
              </div>
              <h2 style={{ margin: 0, fontSize: 24, fontWeight: 700, letterSpacing: '-0.02em' }}>
                {effectivePeerMode === 'kvm'
                  ? `${host?.deviceName || 'Windows'} ↔ ${peer.deviceName} (Màn riêng giữ nguyên)`
                  : effectivePeerMode === 'source_only'
                    ? `${peer.deviceName} (Màn phụ #${peer.displaySlot} đang tắt)`
                    : `${host?.deviceName || 'Windows'} → ${peer.deviceName}`}
              </h2>
              <p style={{ margin: '8px 0 0', fontSize: 13.5, color: 'var(--ink-secondary)', lineHeight: 1.55 }}>
                {effectivePeerMode === 'kvm'
                  ? 'Màn hình gốc của các thiết bị giữ nguyên hoàn toàn. Di chuột xuyên qua mép màn hình trong bảng Sắp xếp để chuyển toàn quyền chuột, bàn phím, D-Pad & phím tắt sang máy đó (Ctrl+Alt+Home để kéo về #1).'
                  : effectivePeerMode === 'extend'
                    ? hasRealMultiDisplay
                      ? t.castingExtendDesc
                      : vddAlert || t.vddNeededHint
                    : effectivePeerMode === 'second_only'
                      ? t.castingSecondOnlyDesc
                      : effectivePeerMode === 'duplicate'
                        ? t.liveDesktopDesc
                        : `Màn phụ #${peer.displaySlot} (${peer.deviceName}) hiện chưa bật trình chiếu. Chọn chế độ bên dưới để áp dụng riêng cho màn hình này.`}
              </p>
            </div>

            {peers.length > 0 && (
              <div style={{ display: 'flex', flexWrap: 'wrap', justifyContent: 'center', gap: 6 }}>
                {peers.map((p) => {
                  const pNode = displayNodes.find((n) => n.deviceId === p.peerId);
                  const pMode: ProjectMode = pNode?.mode || p.projectMode || 'source_only';
                  const isCur = p.peerId === peer.peerId;
                  return (
                    <button
                      key={p.peerId}
                      className={`btn-pill ${isCur ? 'btn-dark' : 'btn-light'}`}
                      style={{
                        height: 30,
                        padding: '0 11px',
                        fontSize: 11,
                        borderColor: isCur ? '#D95D24' : undefined,
                      }}
                      onClick={() => onSelectPeer(p.peerId)}
                    >
                      <span>#{pNode?.displayIndex || p.displaySlot} {pNode?.customName || p.deviceName}</span>
                      <span
                        style={{
                          marginLeft: 4,
                          padding: '1px 6px',
                          borderRadius: 99,
                          fontSize: 9.5,
                          fontWeight: 700,
                          background: pMode === 'source_only' ? 'rgba(0,0,0,0.08)' : '#D95D24',
                          color: pMode === 'source_only' ? (isCur ? '#CBC6BE' : '#706D67') : '#FFFFFF',
                        }}
                      >
                        {formatPeerModeBadge(pMode, pNode?.displayIndex || p.displaySlot)}
                      </span>
                    </button>
                  );
                })}
              </div>
            )}

            {effectivePeerMode === 'kvm' && onFocusKvmPeer && (
              <div style={{ display: 'flex', flexWrap: 'wrap', justifyContent: 'center', gap: 6 }}>
                <button
                  className={`btn-pill ${!kvmFocusedDeviceId || kvmFocusedDeviceId === 'windows-host' ? 'btn-dark' : 'btn-light'}`}
                  style={{ height: 30, padding: '0 12px', fontSize: 11 }}
                  onClick={() => void onFocusKvmPeer('windows-host')}
                >
                  <span>Focus #1 · {host?.deviceName || 'Primary'}</span>
                </button>
                {peers.map((p) => (
                  <button
                    key={p.peerId}
                    className={`btn-pill ${kvmFocusedDeviceId === p.peerId ? 'btn-accent' : 'btn-light'}`}
                    style={{ height: 30, padding: '0 12px', fontSize: 11 }}
                    onClick={() => void onFocusKvmPeer(p.peerId)}
                  >
                    <span>Focus #{p.displaySlot} · {p.deviceName}</span>
                  </button>
                ))}
              </div>
            )}

            {/* Direct 1-Click 5-Mode Project Switcher Pills (per-selected secondary screen!) */}
            <div style={{ display: 'flex', flexWrap: 'wrap', justifyContent: 'center', gap: 8, marginTop: 4 }}>
              {(
                [
                  ['source_only', t.projectPcOnlyTitle],
                  ['duplicate', t.projectDuplicateTitle],
                  ['extend', t.projectExtendTitle],
                  ['kvm', 'Chuột chung (KVM)'],
                  ['second_only', t.projectSecondOnlyTitle],
                ] as [ProjectMode, string][]
              ).map(([m, label]) => (
                <button
                  key={m}
                  className={`btn-pill ${effectivePeerMode === m ? 'btn-accent' : 'btn-light'}`}
                  style={{ height: 38, padding: '0 16px', fontSize: 12.5 }}
                  onClick={() => onQuickProjectMode(m, peer)}
                >
                  {label}
                </button>
              ))}
            </div>

            {/* Real OS Virtual Display Driver Action Button (NO fake window!) */}
            {effectivePeerMode === 'extend' && !hasRealMultiDisplay ? (
              <button
                className="btn-pill btn-accent"
                style={{ height: 42, padding: '0 20px' }}
                disabled={installingVdd}
                onClick={() => onInstallVdd(2)}
              >
                <Download size={14} />
                <span>{installingVdd ? t.installingVddBtn : t.installVddBtn}</span>
              </button>
            ) : (
              <button
                className="btn-pill btn-dark"
                style={{ height: 40, padding: '0 18px' }}
                onClick={onOpenWinDisplaySettings}
              >
                <ExternalLink size={14} />
                <span>{t.openWinDisplayBtn}</span>
              </button>
            )}
          </div>
        )}

        {/* Simple Standby Stage */}
        {!showLiveCanvas && !isCastingWindows && (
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
                <button className="btn-pill btn-dark" style={{ height: 44, padding: '0 22px' }} onClick={() => onStartStream('android_to_win')}>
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

        {/* Click ripple while controlling Android */}
        {touchRipple && isControllingAndroid && (
          <div
            style={{
              position: 'absolute',
              left: touchRipple.left - 13,
              top: touchRipple.top - 13,
              width: 26,
              height: 26,
              borderRadius: '50%',
              border: '2px solid var(--accent)',
              background: touchRipple.dragging ? 'rgba(217, 93, 36, 0.28)' : 'rgba(217, 93, 36, 0.12)',
              pointerEvents: 'none',
              zIndex: 11,
            }}
          />
        )}

        {/* Minimal Top HUD (during Live Control of Android OR Remote PC) */}
        {showLiveCanvas && (
          <div className="stage-hud-top">
            <div style={{ display: 'flex', alignItems: 'center', gap: 8, pointerEvents: 'none' }}>
              <div className="hud-pill">
                <span className="status-dot online" style={{ width: 6, height: 6 }} />
                <span>{isControllingRemotePc ? remotePcSession?.hostName : peer?.deviceName || 'Android'}</span>
                {(isControllingRemotePc ? remotePcSession?.rttMs || 0 : telemetry.rttMs) > 0 && (
                  <span style={{ color: 'var(--accent)' }}>
                    {isControllingRemotePc ? remotePcSession?.rttMs : telemetry.rttMs} ms
                  </span>
                )}
              </div>

              {isControllingAndroid && peer && peer.accessibilityEnabled === false && (
                <button
                  className="hud-pill"
                  style={{
                    cursor: 'pointer',
                    background: 'rgba(217, 93, 36, 0.94)',
                    color: '#FFFFFF',
                    fontWeight: 600,
                    pointerEvents: 'auto',
                  }}
                  onClick={() => sendToPeer({ type: 'enable_accessibility' })}
                >
                  <span>{t.touchControlOff}</span>
                </button>
              )}
            </div>

            <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
              <button
                className="hud-pill"
                style={{
                  cursor: 'pointer',
                  background: viewOnlyLocked ? 'rgba(217, 93, 36, 0.96)' : undefined,
                  color: viewOnlyLocked ? '#FFFFFF' : undefined,
                  fontWeight: viewOnlyLocked ? 700 : undefined,
                }}
                onClick={() => setViewOnlyLocked((v) => !v)}
                title="Khóa chạm/chuột/phím để chỉ theo dõi màn hình đang xem"
              >
                {viewOnlyLocked ? <Lock size={13} /> : <LockOpen size={13} />}
                <span>{viewOnlyLocked ? 'Đã khóa (Mở khóa)' : 'Chỉ xem'}</span>
              </button>
              <button className="hud-pill" style={{ cursor: 'pointer' }} onClick={toggleFullscreen}>
                {isFullscreen ? <Minimize2 size={13} /> : <Maximize2 size={13} />}
                <span>{isFullscreen ? t.exitBtn : t.fullscreenBtn}</span>
              </button>
            </div>
          </div>
        )}

        {/* Bottom Android System Navigation Bar (STRICTLY ONLY when controlling Android and unlocked!) */}
        {isControllingAndroid && !viewOnlyLocked && (
          <div className="stage-hud-bottom">
            <button className="nav-key-btn" onClick={() => sendToPeer({ type: 'android_action', action: 'back' })}>
              <ArrowLeft size={13} />
              <span>{t.backKey}</span>
            </button>
            <button className="nav-key-btn" onClick={() => sendToPeer({ type: 'android_action', action: 'home' })}>
              <Circle size={12} />
              <span>{t.homeKey}</span>
            </button>
            <button className="nav-key-btn" onClick={() => sendToPeer({ type: 'android_action', action: 'recents' })}>
              <Square size={11} />
              <span>{t.recentsKey}</span>
            </button>
            <button className="nav-key-btn" onClick={() => sendToPeer({ type: 'android_action', action: 'notifications' })}>
              <Bell size={13} />
              <span>{t.shadeKey}</span>
            </button>
            <button className="nav-key-btn" onClick={onRotateControlled}>
              <RotateCw size={13} />
              <span>{t.rotateBtn}</span>
            </button>
            <button className="nav-key-btn" onClick={() => sendToPeer({ type: 'android_action', action: 'volume_down' })}>
              <Volume1 size={13} />
            </button>
            <button className="nav-key-btn" onClick={() => sendToPeer({ type: 'android_action', action: 'volume_up' })}>
              <Volume2 size={13} />
            </button>
          </div>
        )}

        {/* Bottom Windows Shortcut Bar (STRICTLY ONLY when controlling a Remote Windows PC and unlocked!) */}
        {isControllingRemotePc && !viewOnlyLocked && (
          <div className="stage-hud-bottom">
            <button className="nav-key-btn" onClick={() => onSendRemotePcControl({ type: 'win_shortcut', shortcut: 'win' })}>
              <span>Win</span>
            </button>
            <button className="nav-key-btn" onClick={() => onSendRemotePcControl({ type: 'win_shortcut', shortcut: 'alt_tab' })}>
              <span>Alt+Tab</span>
            </button>
            <button className="nav-key-btn" onClick={() => onSendRemotePcControl({ type: 'win_shortcut', shortcut: 'copy' })}>
              <span>Ctrl+C</span>
            </button>
            <button className="nav-key-btn" onClick={() => onSendRemotePcControl({ type: 'win_shortcut', shortcut: 'paste' })}>
              <span>Ctrl+V</span>
            </button>
            <button className="nav-key-btn" onClick={() => onSendRemotePcControl({ type: 'win_shortcut', shortcut: 'task_manager' })}>
              <span>Task Mgr</span>
            </button>
            <button className="nav-key-btn" onClick={() => onRemotePcProjectMode('extend')}>
              <Monitor size={13} />
              <span>{t.actAsMonitor2}</span>
            </button>
          </div>
        )}
      </div>
    </div>
  );
};
