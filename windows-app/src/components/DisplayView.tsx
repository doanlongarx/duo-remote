import React, { useEffect, useRef, useState } from 'react';
import {
  ArrowLeft,
  ArrowLeftRight,
  Bell,
  Circle,
  ExternalLink,
  Maximize2,
  Minimize2,
  Monitor,
  Play,
  RotateCw,
  SlidersHorizontal,
  Square,
  Volume1,
  Volume2,
  VolumeX,
  Zap,
} from 'lucide-react';
import { DuoStrings } from '../i18n';
import {
  DisplaySource,
  HostInfo,
  PeerInfo,
  ProjectMode,
  ResolutionMode,
  StreamDirection,
  StreamSettings,
  StreamTelemetry,
} from '../types';

interface DisplayViewProps {
  t: DuoStrings;
  host: HostInfo | null;
  peer: PeerInfo | null;
  peers: PeerInfo[];
  projectMode: ProjectMode;
  onOpenProjectDrawer: () => void;
  onQuickProjectMode: (mode: ProjectMode) => void;
  onFocusExtendedWindow: (peerId: string) => void;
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
  canvasRef: React.RefObject<HTMLCanvasElement | null>;
}

export const DisplayView: React.FC<DisplayViewProps> = ({
  t,
  host,
  peer,
  peers,
  projectMode,
  onOpenProjectDrawer,
  onQuickProjectMode,
  onFocusExtendedWindow,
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
  canvasRef,
}) => {
  const stageRef = useRef<HTMLDivElement | null>(null);
  const pointerDownRef = useRef(false);
  const lastMoveTsRef = useRef(0);
  const [isFullscreen, setIsFullscreen] = useState(false);
  const [showAdvanced, setShowAdvanced] = useState(false);
  const [touchRipple, setTouchRipple] = useState<{ left: number; top: number; dragging: boolean } | null>(null);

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

  const isControllingAndroid = telemetry.active && direction === 'android_to_win' && telemetry.direction === 'android_to_win';
  const isCastingWindows = direction === 'win_to_android' && (telemetry.active || projectMode === 'extend' || projectMode === 'duplicate' || projectMode === 'second_only');

  const handlePointerDown = (ev: React.PointerEvent<HTMLCanvasElement>) => {
    if (!isControllingAndroid) return;
    ev.currentTarget.focus();
    if (ev.button === 2) {
      ev.preventDefault();
      sendToPeer({ type: 'android_action', action: 'back' });
      return;
    }
    ev.currentTarget.setPointerCapture(ev.pointerId);
    pointerDownRef.current = true;
    const { x, y } = getNormalizedCoords(ev);
    updateRipple(ev, true);
    sendToPeer({ type: 'touch', action: 'down', pointerId: 0, x, y });
  };

  const handlePointerMove = (ev: React.PointerEvent<HTMLCanvasElement>) => {
    if (!pointerDownRef.current || !isControllingAndroid) return;
    const now = performance.now();
    if (now - lastMoveTsRef.current < 16) return;
    lastMoveTsRef.current = now;
    const { x, y } = getNormalizedCoords(ev);
    updateRipple(ev, true);
    sendToPeer({ type: 'touch', action: 'move', pointerId: 0, x, y });
  };

  const handlePointerUp = (ev: React.PointerEvent<HTMLCanvasElement>) => {
    if (!pointerDownRef.current) return;
    pointerDownRef.current = false;
    try { ev.currentTarget.releasePointerCapture(ev.pointerId); } catch { /* ignore */ }
    const { x, y } = getNormalizedCoords(ev);
    updateRipple(ev, false);
    setTimeout(() => setTouchRipple((prev) => (prev && !prev.dragging ? null : prev)), 220);
    sendToPeer({ type: 'touch', action: 'up', pointerId: 0, x, y });
  };

  const handleWheel = (ev: React.WheelEvent<HTMLCanvasElement>) => {
    if (!isControllingAndroid) return;
    ev.preventDefault();
    const { x, y } = getNormalizedCoords(ev);
    const dx = Math.abs(ev.deltaX) > 2 ? (ev.deltaX > 0 ? -1 : 1) : 0;
    const dy = Math.abs(ev.deltaY) > 2 ? (ev.deltaY > 0 ? -1 : 1) : 0;
    sendToPeer({ type: 'mouse_scroll', dx, dy, x, y });
  };

  const handleKeyDown = (ev: React.KeyboardEvent<HTMLCanvasElement>) => {
    if (!isControllingAndroid) return;
    if (ev.key === 'Escape') {
      ev.preventDefault();
      sendToPeer({ type: 'android_action', action: 'back' });
      return;
    }
    if (ev.key.length === 1 && !ev.ctrlKey && !ev.altKey && !ev.metaKey) {
      ev.preventDefault();
      sendToPeer({ type: 'text', text: ev.key });
      return;
    }
    if (['Backspace', 'Enter', 'Tab', 'Delete', 'ArrowUp', 'ArrowDown', 'ArrowLeft', 'ArrowRight'].includes(ev.key)) {
      ev.preventDefault();
      sendToPeer({ type: 'key', action: 'press', code: ev.code, key: ev.key });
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
      {/* Ultra-Clean Minimal Top Bar — ZERO technical dropdown clutter! */}
      <div className="control-strip" style={{ position: 'relative' }}>
        <div className="control-group">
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
        </div>

        <div className="control-group">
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

          <button
            className={`btn-pill ${settings.includeAudio ? 'btn-dark' : 'btn-light'}`}
            style={{ height: 34, padding: '0 11px', fontSize: 11.5 }}
            onClick={() => onUpdateSettings({ ...settings, includeAudio: !settings.includeAudio }, false)}
          >
            {settings.includeAudio ? <Volume2 size={13} /> : <VolumeX size={13} />}
            <span>{t.audioBtn}</span>
          </button>

          {/* Advanced Resolution/FPS/Bitrate tucked cleanly behind 1 icon! */}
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
        </div>

        {/* Clean Collapsible Advanced Quality Popover (Hidden by default!) */}
        {showAdvanced && (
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

      {/* Main Viewport Stage — Crystal-Clear, Zero Confusion! */}
      <div
        className="stage-viewport"
        ref={stageRef}
        style={{
          background: isControllingAndroid ? '#0D0D0D' : '#FFFFFF',
          border: '1px solid var(--border-hairline)',
        }}
      >
        {/* Live Android Screen Canvas (ONLY shown when actively controlling Android!) */}
        <canvas
          ref={canvasRef}
          tabIndex={0}
          className="remote-canvas"
          style={{
            display: isControllingAndroid ? 'block' : 'none',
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
        />

        {/* Clean Warm Visual Card when Casting Windows -> Android (Duplicate / Extend / Second Screen Only) */}
        {isCastingWindows && peer && (
          <div style={{ textAlign: 'center', color: '#0B0B0B', padding: 32, maxWidth: 580, display: 'flex', flexDirection: 'column', alignItems: 'center', gap: 16 }}>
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
                  {projectMode === 'extend'
                    ? `${t.projectExtendTitle} · #${peer.displaySlot}`
                    : projectMode === 'second_only'
                      ? t.projectSecondOnlyTitle
                      : t.projectDuplicateTitle}
                </span>
                <span className="tri-right" />
              </div>
              <h2 style={{ margin: 0, fontSize: 24, fontWeight: 700, letterSpacing: '-0.02em' }}>
                {host?.deviceName || 'Windows'} → {peer.deviceName}
              </h2>
              <p style={{ margin: '8px 0 0', fontSize: 13.5, color: 'var(--ink-secondary)', lineHeight: 1.55 }}>
                {projectMode === 'extend'
                  ? t.castingExtendDesc
                  : projectMode === 'second_only'
                    ? t.castingSecondOnlyDesc
                    : t.liveDesktopDesc}
              </p>
            </div>

            {/* Direct 1-Click 4-Mode Project Switcher Pills right inside the stage! */}
            <div style={{ display: 'flex', flexWrap: 'wrap', justifyContent: 'center', gap: 8, marginTop: 4 }}>
              {(
                [
                  ['source_only', t.projectPcOnlyTitle],
                  ['duplicate', t.projectDuplicateTitle],
                  ['extend', t.projectExtendTitle],
                  ['second_only', t.projectSecondOnlyTitle],
                ] as [ProjectMode, string][]
              ).map(([m, label]) => (
                <button
                  key={m}
                  className={`btn-pill ${projectMode === m ? 'btn-accent' : 'btn-light'}`}
                  style={{ height: 38, padding: '0 16px', fontSize: 12.5 }}
                  onClick={() => onQuickProjectMode(m)}
                >
                  {label}
                </button>
              ))}
            </div>

            {projectMode === 'extend' && (
              <button
                className="btn-pill btn-dark"
                style={{ height: 40, padding: '0 18px' }}
                onClick={() => onFocusExtendedWindow(peer.peerId)}
              >
                <ExternalLink size={14} />
                <span>{t.openExtendedWinBtn}</span>
              </button>
            )}
          </div>
        )}

        {/* Simple Standby Stage — Just 2 Big 1-Click Buttons! */}
        {!isControllingAndroid && !isCastingWindows && (
          <div style={{ textAlign: 'center', color: '#0B0B0B', padding: 32, maxWidth: 460 }}>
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

        {/* Minimal Top HUD (ONLY shown during live Android control!) */}
        {isControllingAndroid && (
          <div className="stage-hud-top">
            <div style={{ display: 'flex', alignItems: 'center', gap: 8, pointerEvents: 'none' }}>
              <div className="hud-pill">
                <span className="status-dot online" style={{ width: 6, height: 6 }} />
                <span>{peer?.deviceName || 'Android'}</span>
                {telemetry.rttMs > 0 && <span style={{ color: 'var(--accent)' }}>{telemetry.rttMs} ms</span>}
              </div>

              {peer && peer.accessibilityEnabled === false && (
                <button
                  className="hud-pill"
                  style={{
                    cursor: 'pointer',
                    background: 'rgba(217, 93, 36, 0.94)',
                    color: '#FFFFFF',
                    fontWeight: 600,
                  }}
                  onClick={() => sendToPeer({ type: 'enable_accessibility' })}
                >
                  <span>{t.touchControlOff}</span>
                </button>
              )}
            </div>

            <button className="hud-pill" style={{ cursor: 'pointer' }} onClick={toggleFullscreen}>
              {isFullscreen ? <Minimize2 size={13} /> : <Maximize2 size={13} />}
              <span>{isFullscreen ? t.exitBtn : t.fullscreenBtn}</span>
            </button>
          </div>
        )}

        {/* Bottom Android System Navigation Bar (STRICTLY ONLY when controlling Android!) */}
        {isControllingAndroid && (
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
      </div>
    </div>
  );
};
