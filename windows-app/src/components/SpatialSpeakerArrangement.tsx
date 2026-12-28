import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  Headphones,
  Laptop,
  Mic,
  Minus,
  Plus,
  RotateCcw,
  Ruler,
  ShieldCheck,
  Smartphone,
  Speaker,
  ZoomIn,
  ZoomOut,
} from 'lucide-react';
import {
  ComputedSpeakerParams,
  DEFAULT_ATTENUATION_K,
  DEFAULT_GRID_CELL_M,
  MAX_DISTANCE_M,
  MIN_DISTANCE_M,
  clamp,
  classifySpeakerPositionRole,
  computeSpatialParams,
  ensureSpeakerConfig,
  metersToPixels,
  pixelsToMeters,
  setSpeakerDistance,
  snapMeters,
} from '../audio/spatialAudioEngine';
import { SpatialAudioConfig, SpatialSpeakerConfig } from '../types';

export interface SpatialSpeakerDevice {
  deviceId: string;
  name: string;
  os: 'windows' | 'android';
  isHost: boolean;
  baseSyncDelayMs: number;
  active: boolean;
}

export interface SpatialCalibrationUiState {
  running: boolean;
  mode: 'calibrate' | 'distance' | 'verify' | null;
  progressText: string;
  errorText: string;
  noiseFloorDb?: number;
  mics: Array<{ deviceId: string; label: string }>;
  summaryRows: Array<{
    deviceId: string;
    name: string;
    stable: boolean;
    measuredRmsDb: number;
    snrDb: number;
    residualMs: number;
    spreadMs: number;
    gainOffsetDb?: number;
    delayOffsetMs?: number;
    hardwareVolumePct?: number;
    rawDeltaDb?: number;
    measuredDistanceM?: number;
    distanceSpreadCm?: number;
    distanceBand?: string;
    distanceNote?: string;
    azimuthDeg?: number;
    speakerRole?: string;
    directionMethod?: 'trilateration_2d' | 'stereo_tdoa' | 'distance_only';
    distanceOnly?: boolean;
    warning?: string;
  }>;
}

interface SpatialSpeakerArrangementProps {
  devices: SpatialSpeakerDevice[];
  config: SpatialAudioConfig;
  onChangeConfig: (next: SpatialAudioConfig, options?: { delayImmediate?: boolean }) => void;
  onResetLayout: () => void;
  onResetMicCalibration: () => void;
  onRefreshMics?: () => void;
  onRunCalibration?: () => void;
  onRunVerification?: () => void;
  calibrationState?: SpatialCalibrationUiState;
  getSpeakerVolumePct?: (deviceId: string, isHost: boolean) => number;
  onWheelSpeakerVolume?: (deviceId: string, isHost: boolean, nextPct: number) => void;
  onWheelAllVolume?: (nextPct: number) => void;
  allVolumePct?: number;
}

const BASE_CELL_PX = 42;

export const SpatialSpeakerArrangement: React.FC<SpatialSpeakerArrangementProps> = ({
  devices,
  config,
  onChangeConfig,
  onResetLayout,
  onResetMicCalibration,
  onRefreshMics,
  onRunCalibration,
  onRunVerification,
  calibrationState,
  getSpeakerVolumePct,
  onWheelSpeakerVolume,
  onWheelAllVolume,
  allVolumePct = 80,
}) => {
  const canvasRef = useRef<HTMLDivElement | null>(null);
  const [canvasSize, setCanvasSize] = useState({ width: 680, height: 340 });
  const [zoom, setZoom] = useState(1.0);
  const [draggingId, setDraggingId] = useState<string | null>(null);
  const [editingDistId, setEditingDistId] = useState<string | null>(null);
  const [distInput, setDistInput] = useState('');
  const [wheelBadge, setWheelBadge] = useState<{ key: string; pct: number } | null>(null);
  const wheelBadgeTimerRef = useRef<number | null>(null);
  const wheelOptRef = useRef<Record<string, { pct: number; ts: number }>>({});

  useEffect(() => {
    return () => {
      if (wheelBadgeTimerRef.current !== null) window.clearTimeout(wheelBadgeTimerRef.current);
    };
  }, []);

  const triggerSpeakerWheel = (
    ev: React.WheelEvent,
    key: string,
    currentPct: number,
    apply: (nextPct: number) => void
  ) => {
    ev.preventDefault();
    ev.stopPropagation();
    const now = Date.now();
    const cached = wheelOptRef.current[key];
    const base = cached && now - cached.ts < 1200 ? cached.pct : currentPct;
    const next = clamp(Math.round(base + (ev.deltaY < 0 ? 4 : -4)), 0, 100);
    wheelOptRef.current[key] = { pct: next, ts: now };
    setWheelBadge({ key, pct: next });
    if (wheelBadgeTimerRef.current !== null) window.clearTimeout(wheelBadgeTimerRef.current);
    wheelBadgeTimerRef.current = window.setTimeout(() => setWheelBadge(null), 1100);
    apply(next);
  };

  useEffect(() => {
    const el = canvasRef.current;
    if (!el) return;
    const ro = new ResizeObserver((entries) => {
      const r = entries[0]?.contentRect;
      if (r && r.width > 120 && r.height > 120) {
        setCanvasSize({ width: r.width, height: r.height });
      }
    });
    ro.observe(el);
    return () => ro.disconnect();
  }, []);

  useEffect(() => {
    onRefreshMics?.();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const gridCellMeters = config.gridCellMeters || DEFAULT_GRID_CELL_M;

  const viewport = useMemo(
    () => ({
      widthPx: canvasSize.width,
      heightPx: canvasSize.height,
      gridCellMeters,
      baseCellPx: BASE_CELL_PX,
      zoom,
    }),
    [canvasSize, gridCellMeters, zoom]
  );

  const resolvedSpeakers = useMemo(() => {
    let clientIdx = 0;
    return devices.map((d) => {
      const sp = ensureSpeakerConfig(config, d.deviceId, d.isHost, d.isHost ? -1 : clientIdx++);
      return { device: d, cfg: sp };
    });
  }, [devices, config]);

  const computedList = useMemo<ComputedSpeakerParams[]>(() => {
    return computeSpatialParams(
      resolvedSpeakers.map((item) => ({
        deviceId: item.device.deviceId,
        xMeters: item.cfg.xMeters,
        yMeters: item.cfg.yMeters,
        manualTrimDb: item.cfg.manualTrimDb,
        micGainOffsetDb: item.cfg.micGainOffsetDb,
        micDelayOffsetMs: item.cfg.micDelayOffsetMs,
        baseSyncDelayMs: item.device.baseSyncDelayMs,
        isMicCalibrated: Boolean(item.cfg.lastCalibration?.stable),
      })),
      {
        mode: config.mode,
        attenuationK: config.attenuationK || DEFAULT_ATTENUATION_K,
        masterGainDb: config.masterGainDb || 0,
      }
    );
  }, [resolvedSpeakers, config.mode, config.attenuationK, config.masterGainDb]);

  const computedById = useMemo(() => {
    const map = new Map<string, ComputedSpeakerParams>();
    for (const c of computedList) map.set(c.deviceId, c);
    return map;
  }, [computedList]);

  const updateSpeaker = (
    deviceId: string,
    patch: Partial<SpatialSpeakerConfig>,
    delayImmediate = false
  ) => {
    const found = resolvedSpeakers.find((r) => r.device.deviceId === deviceId);
    if (!found) return;
    const nextSpeaker: SpatialSpeakerConfig = {
      ...found.cfg,
      ...patch,
      deviceId,
    };
    onChangeConfig(
      {
        ...config,
        speakers: {
          ...config.speakers,
          [deviceId]: nextSpeaker,
        },
      },
      { delayImmediate }
    );
  };

  const handlePointerDownSpeaker = (ev: React.PointerEvent, deviceId: string) => {
    if ((ev.target as HTMLElement).closest('button,input,select')) return;
    ev.stopPropagation();
    (ev.currentTarget as HTMLElement).setPointerCapture(ev.pointerId);
    setDraggingId(deviceId);
  };

  const handlePointerMoveSpeaker = (ev: React.PointerEvent, deviceId: string) => {
    if (draggingId !== deviceId || !canvasRef.current) return;
    const rect = canvasRef.current.getBoundingClientRect();
    const px = ev.clientX - rect.left;
    const py = ev.clientY - rect.top;
    const pos = pixelsToMeters(px, py, viewport, true);
    updateSpeaker(deviceId, { xMeters: pos.xMeters, yMeters: pos.yMeters }, false);
  };

  const handlePointerUpSpeaker = (ev: React.PointerEvent, deviceId: string) => {
    if (draggingId !== deviceId || !canvasRef.current) return;
    try {
      (ev.currentTarget as HTMLElement).releasePointerCapture(ev.pointerId);
    } catch {
      // ignore
    }
    setDraggingId(null);
    const rect = canvasRef.current.getBoundingClientRect();
    const px = ev.clientX - rect.left;
    const py = ev.clientY - rect.top;
    const pos = pixelsToMeters(px, py, viewport, true);
    updateSpeaker(deviceId, { xMeters: pos.xMeters, yMeters: pos.yMeters }, true);
  };

  const commitDistanceEdit = (deviceId: string, cfg: SpatialSpeakerConfig) => {
    const num = Number(distInput.replace(',', '.'));
    setEditingDistId(null);
    if (!Number.isFinite(num)) return;
    const nextPos = setSpeakerDistance(cfg.xMeters, cfg.yMeters, clamp(num, MIN_DISTANCE_M, MAX_DISTANCE_M));
    updateSpeaker(deviceId, nextPos, true);
  };

  const handleAutoFitZoom = () => {
    if (resolvedSpeakers.length === 0) {
      setZoom(1.0);
      return;
    }
    const maxAbsX = Math.max(0.8, ...resolvedSpeakers.map((s) => Math.abs(s.cfg.xMeters)));
    const maxAbsY = Math.max(0.8, ...resolvedSpeakers.map((s) => Math.abs(s.cfg.yMeters)));
    const availHalfW = Math.max(80, canvasSize.width * 0.5 - 88);
    const availHalfH = Math.max(80, canvasSize.height * 0.5 - 56);
    const fitPxPerMeter = Math.min(availHalfW / maxAbsX, availHalfH / maxAbsY);
    const targetZoom = (fitPxPerMeter * gridCellMeters) / BASE_CELL_PX;
    setZoom(clamp(Math.round(targetZoom * 100) / 100, 0.25, 3.0));
  };

  const handleWheelZoom = (ev: React.WheelEvent<HTMLDivElement>) => {
    ev.preventDefault();
    const step = ev.deltaY < 0 ? 0.1 : -0.1;
    setZoom((z) => clamp(Math.round((z + step) * 100) / 100, 0.25, 3.0));
  };

  const listenerPx = metersToPixels(0, 0, viewport);
  const cellPx = Math.max(12, Math.round(BASE_CELL_PX * zoom));
  const pxPerMeter = (BASE_CELL_PX * zoom) / gridCellMeters;
  const scaleRingsM = [0.5, 1, 2, 3, 5, 10];

  return (
    <div
      className="bridge-card"
      style={{
        display: 'flex',
        flexDirection: 'column',
        gap: 10,
        padding: 14,
        borderRadius: 18,
        flex: 1,
        minHeight: 0,
        height: '100%',
      }}
    >
      {/* Header Row */}
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10, flexWrap: 'wrap' }}>
        <div>
          <div
            style={{ position: 'relative', display: 'flex', alignItems: 'center', gap: 7, fontSize: 12.5, fontWeight: 700 }}
            onWheel={
              onWheelAllVolume
                ? (e) => triggerSpeakerWheel(e, 'spatial-all', allVolumePct, onWheelAllVolume)
                : undefined
            }
            title={onWheelAllVolume ? 'Lăn chuột trên biểu tượng loa để chỉnh âm lượng tổng thể' : undefined}
          >
            {wheelBadge?.key === 'spatial-all' && (
              <span
                style={{
                  position: 'absolute',
                  top: -24,
                  left: 0,
                  padding: '2px 7px',
                  borderRadius: 999,
                  background: 'rgba(17, 17, 21, 0.94)',
                  border: '1px solid rgba(217, 93, 36, 0.8)',
                  color: '#FF8A4C',
                  fontSize: 9.5,
                  fontFamily: 'var(--font-mono)',
                  fontWeight: 800,
                  pointerEvents: 'none',
                  zIndex: 40,
                }}
              >
                {wheelBadge.pct}%
              </span>
            )}
            <Speaker size={14} color="var(--accent)" />
            <span>BỐ TRÍ LOA KHÔNG GIAN 2D ({devices.length})</span>
          </div>
          <div style={{ fontSize: 10.5, color: 'var(--ink-muted)' }}>
            Mô hình 2D phẳng (1 ô = {gridCellMeters} m, snap 0.1 m, phạm vi 0.1–10.0 m) — chưa tính độ cao
          </div>
        </div>

        <div style={{ display: 'flex', alignItems: 'center', gap: 6, flexWrap: 'wrap' }}>
          <div className="segmented" style={{ transform: 'scale(0.92)' }}>
            <button
              className={config.mode === 'auto' ? 'active' : ''}
              onClick={() => onChangeConfig({ ...config, mode: 'auto' }, { delayImmediate: true })}
            >
              Tự động theo vị trí
            </button>
            <button
              className={config.mode === 'manual' ? 'active' : ''}
              onClick={() => onChangeConfig({ ...config, mode: 'manual' }, { delayImmediate: true })}
            >
              Tinh chỉnh tay
            </button>
          </div>
          <button
            type="button"
            className="btn-pill btn-light"
            style={{ height: 28, padding: '0 8px' }}
            onClick={() => setZoom((z) => clamp(Math.round((z - 0.15) * 100) / 100, 0.25, 3.0))}
            title="Thu nhỏ"
          >
            <ZoomOut size={12} />
          </button>
          <input
            type="range"
            className="duo-slider"
            min={0.25}
            max={3.0}
            step={0.05}
            value={zoom}
            onChange={(e) => setZoom(clamp(Number(e.target.value), 0.25, 3.0))}
            style={{ width: 68 }}
            title="Kéo để zoom tỉ lệ (25% – 300%)"
          />
          <button
            type="button"
            className="btn-pill btn-light"
            style={{ height: 28, padding: '0 7px', fontSize: 10.5, fontFamily: 'var(--font-mono)', minWidth: 44 }}
            onClick={() => setZoom(1.0)}
            title="Đặt lại 100%"
          >
            {Math.round(zoom * 100)}%
          </button>
          <button
            type="button"
            className="btn-pill btn-light"
            style={{ height: 28, padding: '0 8px' }}
            onClick={() => setZoom((z) => clamp(Math.round((z + 0.15) * 100) / 100, 0.25, 3.0))}
            title="Phóng to"
          >
            <ZoomIn size={12} />
          </button>
          <button
            type="button"
            className="btn-pill btn-light"
            style={{ height: 28, padding: '0 9px', fontSize: 10.5, fontWeight: 600 }}
            onClick={handleAutoFitZoom}
            title="Tự động thu phóng để thấy toàn bộ loa"
          >
            <span>Vừa khung</span>
          </button>
          <button
            type="button"
            className="btn-pill btn-light"
            style={{ height: 28, padding: '0 10px', fontSize: 11 }}
            onClick={onResetLayout}
            title="Đặt lại vị trí & trim"
          >
            <RotateCcw size={11} />
            <span>Reset vị trí & trim</span>
          </button>
        </div>
      </div>

      {/* Master Gain & k Attenuation Sliders */}
      <div
        style={{
          display: 'grid',
          gridTemplateColumns: '1fr 1fr',
          gap: 10,
          padding: '8px 10px',
          borderRadius: 12,
          background: 'var(--bg-canvas)',
          border: '1px solid var(--border-hairline)',
        }}
      >
        <div style={{ display: 'flex', flexDirection: 'column', gap: 3 }}>
          <div style={{ display: 'flex', justifyContent: 'space-between', fontSize: 11, fontWeight: 600 }}>
            <span>Master Gain / Makeup</span>
            <span style={{ fontFamily: 'var(--font-mono)', color: 'var(--accent)' }}>
              {config.masterGainDb >= 0 ? '+' : ''}
              {config.masterGainDb.toFixed(1)} dB
            </span>
          </div>
          <input
            type="range"
            className="duo-slider"
            min={-12}
            max={12}
            step={0.5}
            value={config.masterGainDb}
            onChange={(e) => onChangeConfig({ ...config, masterGainDb: Number(e.target.value) }, { delayImmediate: false })}
          />
        </div>

        <div style={{ display: 'flex', flexDirection: 'column', gap: 3 }}>
          <div style={{ display: 'flex', justifyContent: 'space-between', fontSize: 11, fontWeight: 600 }}>
            <span>Hệ số suy giảm khoảng cách (k)</span>
            <span style={{ fontFamily: 'var(--font-mono)', color: 'var(--accent)' }}>
              {(config.attenuationK || DEFAULT_ATTENUATION_K).toFixed(2)}
            </span>
          </div>
          <input
            type="range"
            className="duo-slider"
            min={0.5}
            max={1.0}
            step={0.05}
            value={config.attenuationK || DEFAULT_ATTENUATION_K}
            onChange={(e) =>
              onChangeConfig({ ...config, attenuationK: Number(e.target.value) }, { delayImmediate: false })
            }
          />
        </div>
      </div>

      {/* Dotted 2D Spatial Grid Canvas — matches DisplayArrangementPanel 100% */}
      <div
        ref={canvasRef}
        className="duo-arrangement-canvas"
        onWheel={handleWheelZoom}
        style={{
          position: 'relative',
          flex: 1,
          minHeight: 360,
          borderRadius: 18,
          background: '#DAD8D3',
          backgroundImage: `radial-gradient(rgba(11,11,11,0.16) 1px, transparent 1px), linear-gradient(to right, rgba(11,11,11,0.06) 1px, transparent 1px), linear-gradient(to bottom, rgba(11,11,11,0.06) 1px, transparent 1px)`,
          backgroundSize: `${Math.max(10, Math.round(cellPx / 2))}px ${Math.max(10, Math.round(cellPx / 2))}px, ${cellPx}px ${cellPx}px, ${cellPx}px ${cellPx}px`,
          backgroundPosition: 'center center',
          border: '1px solid #BDBAB3',
          overflow: 'hidden',
          userSelect: 'none',
          touchAction: 'none',
        }}
      >
        {/* SVG concentric distance scale rings & rays connecting (0,0) listener to each speaker */}
        <svg
          width={canvasSize.width}
          height={canvasSize.height}
          style={{ position: 'absolute', inset: 0, pointerEvents: 'none' }}
        >
          {scaleRingsM.map((rM) => {
            const rPx = rM * pxPerMeter;
            if (rPx < 22 || rPx > Math.max(canvasSize.width, canvasSize.height)) return null;
            const isMajor = rM === 1 || rM === 2 || rM === 5;
            return (
              <g key={`ring-${rM}`}>
                <circle
                  cx={listenerPx.px}
                  cy={listenerPx.py}
                  r={rPx}
                  fill="none"
                  stroke={isMajor ? 'rgba(217,93,36,0.24)' : 'rgba(11,11,11,0.10)'}
                  strokeDasharray={isMajor ? '5 4' : '3 5'}
                  strokeWidth={isMajor ? 1.2 : 1}
                />
                <text
                  x={listenerPx.px + rPx + 4}
                  y={listenerPx.py + 3}
                  fill={isMajor ? 'rgba(217,93,36,0.85)' : 'rgba(11,11,11,0.45)'}
                  fontSize="9.5"
                  fontFamily="monospace"
                  fontWeight={isMajor ? 700 : 500}
                >
                  {rM}m
                </text>
              </g>
            );
          })}
          {resolvedSpeakers.map(({ device, cfg }) => {
            const p = metersToPixels(cfg.xMeters, cfg.yMeters, viewport);
            return (
              <line
                key={device.deviceId}
                x1={listenerPx.px}
                y1={listenerPx.py}
                x2={p.px}
                y2={p.py}
                stroke={draggingId === device.deviceId ? '#D95D24' : 'rgba(11,11,11,0.32)'}
                strokeWidth={draggingId === device.deviceId ? 2 : 1.3}
                strokeDasharray="4 3"
              />
            );
          })}
        </svg>

        {/* Distance pills along rays (clickable to enter exact 0.1m value) */}
        {resolvedSpeakers.map(({ device, cfg }) => {
          const p = metersToPixels(cfg.xMeters, cfg.yMeters, viewport);
          const comp = computedById.get(device.deviceId);
          const midX = (listenerPx.px + p.px) * 0.5;
          const midY = (listenerPx.py + p.py) * 0.5;
          const isEditing = editingDistId === device.deviceId;
          return (
            <div
              key={`dist-${device.deviceId}`}
              style={{
                position: 'absolute',
                left: midX,
                top: midY,
                transform: 'translate(-50%, -50%)',
                zIndex: 8,
              }}
            >
              {isEditing ? (
                <input
                  autoFocus
                  type="number"
                  min={MIN_DISTANCE_M}
                  max={MAX_DISTANCE_M}
                  step={0.1}
                  value={distInput}
                  onChange={(e) => setDistInput(e.target.value)}
                  onBlur={() => commitDistanceEdit(device.deviceId, cfg)}
                  onKeyDown={(e) => {
                    if (e.key === 'Enter') commitDistanceEdit(device.deviceId, cfg);
                    if (e.key === 'Escape') setEditingDistId(null);
                  }}
                  style={{
                    width: 62,
                    height: 22,
                    borderRadius: 999,
                    border: '1.5px solid #D95D24',
                    background: '#FFFFFF',
                    color: '#0B0B0B',
                    fontSize: 10.5,
                    fontWeight: 700,
                    fontFamily: 'var(--font-mono)',
                    textAlign: 'center',
                    outline: 'none',
                  }}
                />
              ) : (
                <button
                  type="button"
                  onClick={() => {
                    setEditingDistId(device.deviceId);
                    setDistInput((comp?.distanceM ?? 1.0).toFixed(1));
                  }}
                  title="Bấm để nhập khoảng cách (0.1–10.0 m)"
                  style={{
                    padding: '2px 7px',
                    borderRadius: 999,
                    border: '1px solid #D95D24',
                    background: '#FFFFFF',
                    color: '#D95D24',
                    fontSize: 10,
                    fontWeight: 700,
                    fontFamily: 'var(--font-mono)',
                    cursor: 'pointer',
                    boxShadow: '0 2px 6px rgba(0,0,0,0.08)',
                  }}
                >
                  {(comp?.distanceM ?? 1.0).toFixed(1)} m
                </button>
              )}
            </div>
          );
        })}

        {/* Fixed Listener Node at (0, 0) */}
        <div
          style={{
            position: 'absolute',
            left: listenerPx.px,
            top: listenerPx.py,
            transform: 'translate(-50%, -50%)',
            width: 54,
            height: 54,
            borderRadius: '50%',
            background: '#0B0B0B',
            color: '#FFFFFF',
            border: '2px solid #D95D24',
            display: 'flex',
            flexDirection: 'column',
            alignItems: 'center',
            justifyContent: 'center',
            boxShadow: '0 6px 18px rgba(0,0,0,0.22)',
            zIndex: 6,
            pointerEvents: 'none',
          }}
        >
          {/* Forward facing triangle (+Y front) */}
          <div
            style={{
              position: 'absolute',
              top: -8,
              width: 0,
              height: 0,
              borderLeft: '6px solid transparent',
              borderRight: '6px solid transparent',
              borderBottom: '8px solid #D95D24',
            }}
          />
          <Headphones size={18} color="#FFFFFF" />
          <span style={{ fontSize: 8.5, fontWeight: 700, letterSpacing: 0.4, marginTop: 1 }}>0,0</span>
        </div>

        {/* Draggable Speaker Cards */}
        {resolvedSpeakers.map(({ device, cfg }) => {
          const p = metersToPixels(cfg.xMeters, cfg.yMeters, viewport);
          const comp = computedById.get(device.deviceId);
          const speakerRole = classifySpeakerPositionRole(cfg.xMeters, cfg.yMeters);
          const isDragging = draggingId === device.deviceId;
          const clampedLeft = clamp(p.px, 74, Math.max(74, canvasSize.width - 74));
          const clampedTop = clamp(p.py, 52, Math.max(52, canvasSize.height - 52));
          const transparencyPct = clamp(Math.round(config.speakerCardTransparencyPct ?? 50), 0, 100);
          const cardBgAlpha = Math.round((100 - transparencyPct) * 100) / 10000;
          return (
            <div
              key={device.deviceId}
              className={`duo-spatial-speaker-card ${device.isHost ? 'is-host' : 'is-peer'}`}
              onPointerDown={(e) => handlePointerDownSpeaker(e, device.deviceId)}
              onPointerMove={(e) => handlePointerMoveSpeaker(e, device.deviceId)}
              onPointerUp={(e) => handlePointerUpSpeaker(e, device.deviceId)}
              onPointerCancel={(e) => handlePointerUpSpeaker(e, device.deviceId)}
              onWheel={
                onWheelSpeakerVolume
                  ? (e) =>
                      triggerSpeakerWheel(
                        e,
                        `card:${device.deviceId}`,
                        getSpeakerVolumePct ? getSpeakerVolumePct(device.deviceId, device.isHost) : 80,
                        (pct) => onWheelSpeakerVolume(device.deviceId, device.isHost, pct)
                      )
                  : undefined
              }
              style={{
                ['--duo-card-alpha' as string]: String(cardBgAlpha),
                position: 'absolute',
                left: clampedLeft,
                top: clampedTop,
                transform: 'translate(-50%, -50%)',
                width: 142,
                padding: '7px 9px',
                borderRadius: 12,
                background: device.isHost
                  ? `rgba(17, 17, 20, ${cardBgAlpha})`
                  : `rgba(255, 255, 255, ${cardBgAlpha})`,
                backdropFilter: cardBgAlpha < 0.99 ? 'blur(4px)' : undefined,
                color: device.isHost ? '#FFFFFF' : '#0B0B0B',
                border: `1.5px solid ${isDragging ? '#D95D24' : device.isHost ? '#D95D24' : '#D5D0C5'}`,
                boxShadow: isDragging
                  ? '0 14px 28px rgba(217,93,36,0.28)'
                  : '0 6px 16px rgba(0,0,0,0.12)',
                cursor: isDragging ? 'grabbing' : 'grab',
                zIndex: isDragging ? 20 : 10,
                display: 'flex',
                flexDirection: 'column',
                gap: 3,
                fontSize: 10,
              }}
            >
              {wheelBadge?.key === `card:${device.deviceId}` && (
                <span
                  style={{
                    position: 'absolute',
                    top: -24,
                    left: '50%',
                    transform: 'translateX(-50%)',
                    padding: '2px 7px',
                    borderRadius: 999,
                    background: 'rgba(17, 17, 21, 0.94)',
                    border: '1px solid rgba(217, 93, 36, 0.8)',
                    color: '#FF8A4C',
                    fontSize: 10,
                    fontFamily: 'var(--font-mono)',
                    fontWeight: 800,
                    whiteSpace: 'nowrap',
                    pointerEvents: 'none',
                    zIndex: 50,
                  }}
                >
                  {wheelBadge.pct}%
                </span>
              )}
              <div style={{ display: 'flex', alignItems: 'center', gap: 5 }}>
                {device.os === 'windows' ? (
                  <Laptop size={11} color="#D95D24" />
                ) : (
                  <Smartphone size={11} color="#D95D24" />
                )}
                <span
                  style={{
                    fontWeight: 700,
                    fontSize: 11,
                    overflow: 'hidden',
                    textOverflow: 'ellipsis',
                    whiteSpace: 'nowrap',
                    flex: 1,
                  }}
                >
                  {device.name}
                </span>
              </div>

              <div
                style={{
                  fontSize: 9.5,
                  fontWeight: 800,
                  color: '#D95D24',
                  letterSpacing: 0.25,
                  lineHeight: 1.15,
                  whiteSpace: 'nowrap',
                  overflow: 'hidden',
                  textOverflow: 'ellipsis',
                }}
              >
                {speakerRole}
              </div>

              <div
                style={{
                  display: 'flex',
                  justifyContent: 'space-between',
                  fontFamily: 'var(--font-mono)',
                  fontSize: 9.5,
                  opacity: 0.9,
                }}
              >
                <span>{(comp?.distanceM ?? 1.0).toFixed(1)} m</span>
                <span style={{ color: '#D95D24', fontWeight: 700 }}>
                  {(comp?.finalGainDb ?? 0) >= 0 ? '+' : ''}
                  {(comp?.finalGainDb ?? 0).toFixed(1)} dB ({comp?.gainPercent ?? 100}%)
                </span>
              </div>

              <div
                style={{
                  display: 'flex',
                  justifyContent: 'space-between',
                  alignItems: 'center',
                  fontFamily: 'var(--font-mono)',
                  fontSize: 9.5,
                  opacity: 0.85,
                }}
              >
                <span>Delay {(comp?.acousticDelayMs ?? 0).toFixed(1)} ms</span>
                <div style={{ display: 'flex', alignItems: 'center', gap: 2 }}>
                  <button
                    type="button"
                    onClick={() =>
                      updateSpeaker(device.deviceId, { manualTrimDb: snapMeters(cfg.manualTrimDb - 0.5) }, true)
                    }
                    title="Giảm trim 0.5 dB"
                    style={{
                      width: 16,
                      height: 16,
                      borderRadius: 4,
                      border: '1px solid rgba(128,128,128,0.35)',
                      background: 'transparent',
                      color: 'inherit',
                      display: 'inline-flex',
                      alignItems: 'center',
                      justifyContent: 'center',
                      cursor: 'pointer',
                      padding: 0,
                    }}
                  >
                    <Minus size={9} />
                  </button>
                  <span style={{ minWidth: 28, textAlign: 'center', fontWeight: 700 }}>
                    {cfg.manualTrimDb >= 0 ? '+' : ''}
                    {cfg.manualTrimDb.toFixed(1)}
                  </span>
                  <button
                    type="button"
                    onClick={() =>
                      updateSpeaker(device.deviceId, { manualTrimDb: snapMeters(cfg.manualTrimDb + 0.5) }, true)
                    }
                    title="Tăng trim 0.5 dB"
                    style={{
                      width: 16,
                      height: 16,
                      borderRadius: 4,
                      border: '1px solid rgba(128,128,128,0.35)',
                      background: 'transparent',
                      color: 'inherit',
                      display: 'inline-flex',
                      alignItems: 'center',
                      justifyContent: 'center',
                      cursor: 'pointer',
                      padding: 0,
                    }}
                  >
                    <Plus size={9} />
                  </button>
                </div>
              </div>
            </div>
          );
        })}
      </div>

      {/* Host Microphone Auto-Calibration Toolbar (Step 3) */}
      <div
        style={{
          display: 'flex',
          flexDirection: 'column',
          gap: 8,
          padding: '10px 12px',
          borderRadius: 12,
          background: 'var(--bg-canvas)',
          border: '1px solid var(--border-hairline)',
        }}
      >
        <div style={{ fontSize: 11, color: 'var(--ink-secondary)', lineHeight: 1.4 }}>
          <strong style={{ color: 'var(--accent)' }}>Hướng dẫn:</strong> Đặt micro (hoặc điện thoại/laptop làm Host)
          đúng tại vị trí người nghe; giữ yên lặng vài giây.
        </div>

        <div style={{ display: 'flex', alignItems: 'center', gap: 6, flexWrap: 'wrap' }}>
          <Mic size={13} color="var(--accent)" />
          <select
            className="minimal-select"
            style={{ height: 30, fontSize: 11, flex: 1, minWidth: 160 }}
            value={config.selectedMicDeviceId || 'default'}
            onFocus={() => onRefreshMics?.()}
            onChange={(e) => onChangeConfig({ ...config, selectedMicDeviceId: e.target.value }, { delayImmediate: false })}
          >
            <option value="default">Micro hệ thống (Mặc định)</option>
            {(calibrationState?.mics || []).map((m) => (
              <option key={m.deviceId} value={m.deviceId}>
                {m.label || `Mic ${m.deviceId.slice(0, 6)}`}
              </option>
            ))}
          </select>

          <label
            title="Dùng sóng âm cận siêu âm 18–20 kHz (đo 2 chiều ping-pong triệt tiêu độ trễ đệm Android/Windows, sai số ~1–5 cm) để tự đo khoảng cách các loa phụ trước khi cân bằng âm"
            style={{
              display: 'inline-flex',
              alignItems: 'center',
              gap: 6,
              height: 30,
              padding: '0 10px',
              borderRadius: 999,
              fontSize: 11,
              fontWeight: 600,
              cursor: calibrationState?.running ? 'not-allowed' : 'pointer',
              userSelect: 'none',
              background: config.measureDistanceBySound ? 'rgba(255,95,31,0.12)' : 'var(--bg-surface)',
              border: `1px solid ${config.measureDistanceBySound ? 'var(--accent)' : 'var(--border-hairline)'}`,
              color: 'var(--ink-primary)',
              opacity: calibrationState?.running ? 0.6 : 1,
            }}
          >
            <input
              type="checkbox"
              checked={Boolean(config.measureDistanceBySound)}
              disabled={Boolean(calibrationState?.running)}
              onChange={(e) =>
                onChangeConfig(
                  { ...config, measureDistanceBySound: e.target.checked },
                  { delayImmediate: false }
                )
              }
              style={{
                width: 13,
                height: 13,
                margin: 0,
                accentColor: 'var(--accent)',
                cursor: calibrationState?.running ? 'not-allowed' : 'pointer',
              }}
            />
            <span>Xác định khoảng cách bằng sóng âm</span>
          </label>

          <button
            type="button"
            className="btn-pill btn-accent"
            style={{ height: 30, padding: '0 12px', fontSize: 11, fontWeight: 700 }}
            disabled={Boolean(calibrationState?.running) || devices.length === 0}
            onClick={onRunCalibration}
          >
            <Mic size={12} />
            <span>{calibrationState?.running && calibrationState.mode === 'calibrate' ? 'Đang đo...' : 'Đo & Cân bằng bằng Micro Host'}</span>
          </button>

          <button
            type="button"
            className="btn-pill btn-dark"
            style={{ height: 30, padding: '0 11px', fontSize: 11, fontWeight: 600 }}
            disabled={Boolean(calibrationState?.running) || devices.length < 2}
            onClick={onRunVerification}
            title="Đo khoảng cách & hướng 2D bằng sóng âm BeepBeep + giao hội (hướng thẳng Centre = nhìn về màn hình Host)"
          >
            <Ruler size={12} />
            <span>{calibrationState?.running && calibrationState.mode === 'distance' ? 'Đang đo khoảng cách...' : 'Đo khoảng cách'}</span>
          </button>

          {devices.length >= 2 && (
            <button
              type="button"
              className="btn-pill btn-light"
              style={{ height: 30, padding: '0 10px', fontSize: 11 }}
              disabled={Boolean(calibrationState?.running)}
              title="Đảo chiều Trước / Sau (Centre ↔ Rear) của các loa phụ trên sơ đồ 2D"
              onClick={() => {
                const nextSpeakers = { ...config.speakers };
                let idx = 0;
                for (const d of devices) {
                  if (d.isHost) continue;
                  const cur = ensureSpeakerConfig(config, d.deviceId, false, idx++);
                  nextSpeakers[d.deviceId] = { ...cur, yMeters: -cur.yMeters };
                }
                onChangeConfig({ ...config, speakers: nextSpeakers }, { delayImmediate: true });
              }}
            >
              <span>↕ Đảo Trước/Sau</span>
            </button>
          )}

          <button
            type="button"
            className="btn-pill btn-light"
            style={{ height: 30, padding: '0 10px', fontSize: 11 }}
            disabled={Boolean(calibrationState?.running)}
            onClick={onResetMicCalibration}
          >
            <span>Reset hiệu chỉnh Micro</span>
          </button>
        </div>

        {calibrationState?.progressText && (
          <div style={{ fontSize: 11, fontWeight: 600, color: 'var(--accent)' }}>{calibrationState.progressText}</div>
        )}
        {calibrationState?.errorText && (
          <div
            style={{
              fontSize: 11,
              fontWeight: 600,
              color: '#DC2626',
              padding: '6px 9px',
              borderRadius: 8,
              background: 'rgba(220,38,38,0.08)',
              border: '1px solid rgba(220,38,38,0.35)',
            }}
          >
            {calibrationState.errorText}
          </div>
        )}

        {calibrationState && calibrationState.summaryRows.length > 0 && (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 4, marginTop: 2 }}>
            {calibrationState.summaryRows.map((row) => (
              <div
                key={row.deviceId}
                style={{
                  display: 'flex',
                  alignItems: 'center',
                  justifyContent: 'space-between',
                  gap: 8,
                  padding: '5px 8px',
                  borderRadius: 8,
                  background: 'var(--bg-surface)',
                  border: `1px solid ${row.stable && !row.warning ? 'var(--border-hairline)' : 'rgba(220,38,38,0.45)'}`,
                  fontSize: 10.5,
                  fontFamily: 'var(--font-mono)',
                }}
              >
                <span style={{ fontWeight: 700, fontFamily: 'inherit' }}>{row.name}</span>
                <span>
                  {row.distanceOnly ? (
                    typeof row.measuredDistanceM === 'number' ? (
                      <>
                        {row.measuredDistanceM.toFixed(2)} m
                        {row.speakerRole ? ` · ${row.speakerRole}` : ''}
                        {typeof row.azimuthDeg === 'number' ? ` (${row.azimuthDeg >= 0 ? '+' : ''}${row.azimuthDeg}°)` : ''}
                        {row.directionMethod === 'trilateration_2d'
                          ? ' · Giao hội 2D'
                          : row.directionMethod === 'stereo_tdoa'
                            ? ' · Hướng L/R'
                            : ''}
                        {typeof row.distanceSpreadCm === 'number' ? ` · ±${row.distanceSpreadCm.toFixed(1)}cm` : ''}
                        {` · SNR ${row.snrDb.toFixed(0)}dB · ✓ 2D`}
                      </>
                    ) : (
                      <>⚠ {row.distanceNote || 'Không đo được — chạm số mét trên sơ đồ để nhập tay'}</>
                    )
                  ) : (
                    <>
                      {typeof row.measuredDistanceM === 'number'
                        ? `${row.measuredDistanceM.toFixed(2)} m${typeof row.distanceSpreadCm === 'number' ? ` (±${row.distanceSpreadCm.toFixed(1)}cm` : ''}${row.distanceBand ? ` · ${row.distanceBand}` : ''}${typeof row.distanceSpreadCm === 'number' ? ')' : ''} · `
                        : row.distanceNote
                          ? `[${row.distanceNote}] · `
                          : ''}
                      {typeof row.hardwareVolumePct === 'number' ? `Vol ${row.hardwareVolumePct}% · ` : ''}
                      RMS {row.measuredRmsDb.toFixed(1)} dB · SNR {row.snrDb.toFixed(1)} dB
                      {typeof row.rawDeltaDb === 'number'
                        ? ` · Δ${row.rawDeltaDb >= 0 ? '+' : ''}${row.rawDeltaDb.toFixed(1)}dB`
                        : ''}
                      {' · '}
                      {row.residualMs >= 0 ? '+' : ''}
                      {row.residualMs.toFixed(2)} ms
                      {row.warning ? ` · ⚠ ${row.warning}` : row.stable ? ' · ✓ Cân bằng' : ' · Không ổn định'}
                    </>
                  )}
                </span>
              </div>
            ))}
          </div>
        )}
      </div>
    </div>
  );
};
