import React, { useEffect, useRef, useState } from 'react';
import {
  ArrowLeft,
  ArrowLeftRight,
  Bell,
  Circle,
  Maximize2,
  Minimize2,
  Monitor,
  Play,
  RotateCw,
  Square,
  Volume1,
  Volume2,
  VolumeX,
} from 'lucide-react';
import {
  DisplaySource,
  HostInfo,
  PeerInfo,
  ResolutionMode,
  StreamDirection,
  StreamSettings,
  StreamTelemetry,
} from '../types';

interface DisplayViewProps {
  host: HostInfo | null;
  peer: PeerInfo | null;
  peers: PeerInfo[];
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
  host,
  peer,
  peers,
  onSelectPeer,
  onAssignExtended,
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

  useEffect(() => {
    const onFs = () => setIsFullscreen(Boolean(document.fullscreenElement));
    document.addEventListener('fullscreenchange', onFs);
    return () => document.removeEventListener('fullscreenchange', onFs);
  }, []);

  const toggleFullscreen = () => {
    if (!stageRef.current) return;
    if (document.fullscreenElement) {
      void document.exitFullscreen();
    } else {
      void stageRef.current.requestFullscreen();
    }
  };

  const getNormalizedCoords = (ev: React.PointerEvent<HTMLCanvasElement> | React.WheelEvent<HTMLCanvasElement>) => {
    const el = canvasRef.current;
    if (!el) return { x: 0.5, y: 0.5 };
    const rect = el.getBoundingClientRect();
    const x = Math.max(0, Math.min(1, (ev.clientX - rect.left) / Math.max(1, rect.width)));
    const y = Math.max(0, Math.min(1, (ev.clientY - rect.top) / Math.max(1, rect.height)));
    return { x, y };
  };

  const handlePointerDown = (ev: React.PointerEvent<HTMLCanvasElement>) => {
    if (!telemetry.active || telemetry.direction !== 'android_to_win') return;
    ev.currentTarget.focus();
    if (ev.button === 2) {
      ev.preventDefault();
      onSendControl({ type: 'android_action', action: 'back' });
      return;
    }
    ev.currentTarget.setPointerCapture(ev.pointerId);
    pointerDownRef.current = true;
    const { x, y } = getNormalizedCoords(ev);
    onSendControl({ type: 'touch', action: 'down', pointerId: 0, x, y });
  };

  const handlePointerMove = (ev: React.PointerEvent<HTMLCanvasElement>) => {
    if (!pointerDownRef.current || !telemetry.active || telemetry.direction !== 'android_to_win') return;
    const now = performance.now();
    if (now - lastMoveTsRef.current < 12) return; // ~80Hz smooth drag
    lastMoveTsRef.current = now;
    const { x, y } = getNormalizedCoords(ev);
    onSendControl({ type: 'touch', action: 'move', pointerId: 0, x, y });
  };

  const handlePointerUp = (ev: React.PointerEvent<HTMLCanvasElement>) => {
    if (!pointerDownRef.current) return;
    pointerDownRef.current = false;
    try {
      ev.currentTarget.releasePointerCapture(ev.pointerId);
    } catch {
      // ignore
    }
    const { x, y } = getNormalizedCoords(ev);
    onSendControl({ type: 'touch', action: 'up', pointerId: 0, x, y });
  };

  const handleWheel = (ev: React.WheelEvent<HTMLCanvasElement>) => {
    if (!telemetry.active || telemetry.direction !== 'android_to_win') return;
    ev.preventDefault();
    const { x, y } = getNormalizedCoords(ev);
    const dx = Math.abs(ev.deltaX) > 2 ? (ev.deltaX > 0 ? -1 : 1) : 0;
    const dy = Math.abs(ev.deltaY) > 2 ? (ev.deltaY > 0 ? -1 : 1) : 0;
    onSendControl({ type: 'mouse_scroll', dx, dy, x, y });
  };

  const handleKeyDown = (ev: React.KeyboardEvent<HTMLCanvasElement>) => {
    if (!telemetry.active || telemetry.direction !== 'android_to_win') return;
    if (ev.key === 'Escape') {
      ev.preventDefault();
      onSendControl({ type: 'android_action', action: 'back' });
      return;
    }
    if (ev.key.length === 1 && !ev.ctrlKey && !ev.altKey && !ev.metaKey) {
      ev.preventDefault();
      onSendControl({ type: 'text', text: ev.key });
      return;
    }
    if (['Backspace', 'Enter', 'Tab', 'Delete', 'ArrowUp', 'ArrowDown', 'ArrowLeft', 'ArrowRight'].includes(ev.key)) {
      ev.preventDefault();
      onSendControl({ type: 'key', action: 'press', code: ev.code, key: ev.key });
    }
  };

  const setMode = (mode: ResolutionMode) => {
    const next = { ...settings, mode };
    onUpdateSettings(next, telemetry.active);
  };

  return (
    <div className="display-layout">
      <div className="control-strip">
        <div className="control-group">
          <div className="segmented">
            <button
              className={direction === 'android_to_win' ? 'active' : ''}
              onClick={() => onChangeDirection('android_to_win')}
            >
              Control Android
            </button>
            <button
              className={direction === 'win_to_android' ? 'active' : ''}
              onClick={() => onChangeDirection('win_to_android')}
            >
              Share Windows
            </button>
          </div>

          {peers.length > 1 && peer && (
            <select
              className="minimal-select"
              value={peer.peerId}
              onChange={(e) => onSelectPeer(e.target.value)}
              title="Select Connected Device"
            >
              {peers.map((p) => (
                <option key={p.peerId} value={p.peerId}>
                  Monitor #{p.displaySlot} · {p.deviceName} ({p.remoteIp})
                </option>
              ))}
            </select>
          )}

          {direction === 'win_to_android' && peer && (
            <button
              className={`btn-pill ${peer.displayMode === 'extend' ? 'btn-accent' : 'btn-light'}`}
              style={{ height: 34, padding: '0 12px', fontSize: 11.5 }}
              onClick={() => onAssignExtended(peer, peer.displayMode === 'extend' ? 'mirror' : 'extend')}
              title="Turn this Android device into an Extended Secondary Monitor (#2, #3, ...)"
            >
              <Monitor size={13} />
              <span>{peer.displayMode === 'extend' ? `Extended #${peer.displaySlot}` : `Extend #${peer.displaySlot}`}</span>
            </button>
          )}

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
        </div>

        <div className="control-group">
          {/* Resolution Auto or Custom (Supports ALL Landscape & Portrait resolutions!) */}
          <select
            className="minimal-select"
            value={settings.mode}
            onChange={(e) => setMode(e.target.value as ResolutionMode)}
            title="Resolution Mode"
          >
            <option value="auto">Resolution: Auto (Exact Aspect)</option>
            <option value="720p">Landscape 720p (1280×720)</option>
            <option value="1080p">Landscape 1080p (1920×1080)</option>
            <option value="1440p">Landscape 1440p (2560×1440)</option>
            <option value="4k">Landscape 4K (3840×2160)</option>
            <option value="portrait_720">Portrait 720×1280</option>
            <option value="portrait_1080">Portrait 1080×1920</option>
            <option value="native">Native Device</option>
            <option value="custom">Custom W × H</option>
          </select>

          {settings.mode === 'custom' && (
            <>
              <input
                type="number"
                className="minimal-input"
                style={{ width: 74 }}
                min={320}
                max={3840}
                step={2}
                value={settings.customWidth}
                onChange={(e) =>
                  onUpdateSettings({ ...settings, customWidth: Number(e.target.value) || 1280 }, false)
                }
                placeholder="Width"
              />
              <button
                className="win-btn"
                style={{ width: 26, height: 26 }}
                title="Swap Portrait ↔ Landscape (W ↔ H)"
                onClick={() =>
                  onUpdateSettings(
                    {
                      ...settings,
                      customWidth: settings.customHeight,
                      customHeight: settings.customWidth,
                    },
                    telemetry.active
                  )
                }
              >
                <ArrowLeftRight size={12} />
              </button>
              <input
                type="number"
                className="minimal-input"
                style={{ width: 74 }}
                min={240}
                max={3840}
                step={2}
                value={settings.customHeight}
                onChange={(e) =>
                  onUpdateSettings({ ...settings, customHeight: Number(e.target.value) || 720 }, false)
                }
                placeholder="Height"
              />
              {telemetry.active && (
                <button
                  className="btn-pill btn-light"
                  style={{ height: 34, padding: '0 12px', fontSize: 11.5 }}
                  onClick={() => onUpdateSettings(settings, true)}
                >
                  Apply
                </button>
              )}
            </>
          )}

          <select
            className="minimal-select"
            value={settings.fps}
            onChange={(e) => onUpdateSettings({ ...settings, fps: Number(e.target.value) }, telemetry.active)}
            title="Target Frame Rate"
          >
            <option value={30}>30 FPS</option>
            <option value={60}>60 FPS</option>
            <option value={90}>90 FPS</option>
            <option value={120}>120 FPS</option>
          </select>

          <select
            className="minimal-select"
            value={settings.bitrateMbps}
            onChange={(e) =>
              onUpdateSettings({ ...settings, bitrateMbps: Number(e.target.value) }, telemetry.active)
            }
            title="Video Bitrate"
          >
            <option value={4}>4 Mbps</option>
            <option value={10}>10 Mbps</option>
            <option value={18}>18 Mbps</option>
            <option value={30}>30 Mbps</option>
          </select>

          <button
            className="btn-pill btn-light"
            style={{ height: 34, padding: '0 11px', fontSize: 11.5 }}
            disabled={!peer}
            onClick={onRotateControlled}
            title="Rotate Controlled Screen 90°"
          >
            <RotateCw size={13} />
            <span>Rotate</span>
          </button>

          <button
            className={`btn-pill ${settings.includeAudio ? 'btn-dark' : 'btn-light'}`}
            style={{ height: 34, padding: '0 12px', fontSize: 11.5 }}
            onClick={() => onUpdateSettings({ ...settings, includeAudio: !settings.includeAudio }, false)}
            title="Stream system audio alongside screen"
          >
            {settings.includeAudio ? <Volume2 size={14} /> : <VolumeX size={14} />}
            <span>Audio</span>
          </button>

          {!telemetry.active ? (
            <button
              className="btn-pill btn-accent"
              style={{ height: 34, padding: '0 16px' }}
              disabled={!peer}
              onClick={() => onStartStream(direction)}
            >
              <Play size={13} fill="currentColor" />
              <span>Start</span>
            </button>
          ) : (
            <button
              className="btn-pill btn-dark"
              style={{ height: 34, padding: '0 16px' }}
              onClick={onStopStream}
            >
              <Square size={12} fill="currentColor" />
              <span>Stop</span>
            </button>
          )}
        </div>
      </div>

      {/* Main Viewport Stage */}
      <div className="stage-viewport" ref={stageRef}>
        {/* Android Mirror Canvas — preserves exact Portrait or Landscape aspect ratio! */}
        <canvas
          ref={canvasRef}
          tabIndex={0}
          className="remote-canvas"
          style={{
            display: telemetry.active && telemetry.direction === 'android_to_win' ? 'block' : 'none',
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

        {/* Sharing Windows -> Android Live Minimal Visual */}
        {telemetry.active && telemetry.direction === 'win_to_android' && (
          <div style={{ textAlign: 'center', color: '#F6F4F0', padding: 32, maxWidth: 440 }}>
            <div
              style={{
                width: 112,
                height: 112,
                borderRadius: '50%',
                margin: '0 auto 24px',
                border: '1.5px solid rgba(255,255,255,0.18)',
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'center',
                position: 'relative',
              }}
            >
              <div
                style={{
                  width: 16,
                  height: 16,
                  borderRadius: '50%',
                  background: 'var(--accent)',
                  boxShadow: '0 0 28px var(--accent)',
                }}
              />
            </div>
            <div className="editorial-kicker" style={{ color: '#F6F4F0', marginBottom: 10 }}>
              <span className="tri-left" />
              <span>Live Desktop Cast</span>
              <span className="tri-right" />
            </div>
            <h2 style={{ margin: '0 0 10px', fontSize: 24, fontWeight: 400 }}>
              Sharing <strong>{host?.deviceName || 'Windows'}</strong> to <strong>{peer?.deviceName}</strong>
            </h2>
            <p style={{ margin: 0, fontSize: 13, color: '#9F9C96', lineHeight: 1.55 }}>
              Touchpad, direct touch, keyboard, and shortcuts on Android now control this Windows PC in real time.
            </p>
          </div>
        )}

        {/* Standby State */}
        {!telemetry.active && (
          <div style={{ textAlign: 'center', color: '#F6F4F0', padding: 32, maxWidth: 460 }}>
            <div className="editorial-kicker" style={{ color: '#F6F4F0', marginBottom: 14 }}>
              <span className="tri-left" />
              <span>Zero-Latency Display</span>
              <span className="tri-right" />
            </div>
            <h2 style={{ margin: '0 0 10px', fontSize: 26, fontWeight: 300 }}>
              Hardware <strong>H.264</strong> · Instant <strong>Control</strong>
            </h2>
            <p style={{ margin: '0 0 22px', fontSize: 13, color: '#9D9A94', lineHeight: 1.55 }}>
              {peer
                ? `Connected to ${peer.deviceName}. Choose Auto or Custom resolution above and click Start.`
                : 'Connect your Android device on the Connect tab first to begin bidirectional remote control.'}
            </p>
            {peer && (
              <div style={{ display: 'inline-flex', gap: 10 }}>
                <button className="btn-pill btn-accent" onClick={() => onStartStream('android_to_win')}>
                  Control {peer.deviceName}
                </button>
                <button className="btn-pill btn-light" onClick={() => onStartStream('win_to_android')}>
                  Share Windows
                </button>
              </div>
            )}
          </div>
        )}

        {/* Top Telemetry HUD */}
        <div className="stage-hud-top">
          <div className="hud-pill">
            <span
              className={`status-dot ${telemetry.active ? 'online' : ''}`}
              style={{ width: 6, height: 6 }}
            />
            <span>
              {telemetry.active
                ? `${telemetry.width}×${telemetry.height} · ${telemetry.fps} fps · ${telemetry.bitrateMbps} Mbps · ${telemetry.encoderLabel}`
                : 'Standby'}
            </span>
            {telemetry.rttMs > 0 && <span style={{ color: 'var(--accent)' }}>{telemetry.rttMs} ms</span>}
          </div>

          <button className="hud-pill" style={{ cursor: 'pointer' }} onClick={toggleFullscreen}>
            {isFullscreen ? <Minimize2 size={13} /> : <Maximize2 size={13} />}
            <span>{isFullscreen ? 'Exit' : 'Fullscreen'}</span>
          </button>
        </div>

        {/* Bottom Android System Navigation Bar (when controlling Android) */}
        {telemetry.active && telemetry.direction === 'android_to_win' && (
          <div className="stage-hud-bottom">
            <button
              className="nav-key-btn"
              onClick={() => onSendControl({ type: 'android_action', action: 'back' })}
            >
              <ArrowLeft size={13} />
              <span>Back</span>
            </button>
            <button
              className="nav-key-btn"
              onClick={() => onSendControl({ type: 'android_action', action: 'home' })}
            >
              <Circle size={12} />
              <span>Home</span>
            </button>
            <button
              className="nav-key-btn"
              onClick={() => onSendControl({ type: 'android_action', action: 'recents' })}
            >
              <Square size={11} />
              <span>Recents</span>
            </button>
            <button
              className="nav-key-btn"
              onClick={() => onSendControl({ type: 'android_action', action: 'notifications' })}
            >
              <Bell size={13} />
              <span>Shade</span>
            </button>
            <button
              className="nav-key-btn"
              onClick={onRotateControlled}
              title="Rotate Android Screen 90°"
            >
              <RotateCw size={13} />
              <span>Rotate</span>
            </button>
            <button
              className="nav-key-btn"
              onClick={() => onSendControl({ type: 'android_action', action: 'volume_down' })}
              title="Volume Down"
            >
              <Volume1 size={13} />
            </button>
            <button
              className="nav-key-btn"
              onClick={() => onSendControl({ type: 'android_action', action: 'volume_up' })}
              title="Volume Up"
            >
              <Volume2 size={13} />
            </button>
          </div>
        )}
      </div>
    </div>
  );
};
