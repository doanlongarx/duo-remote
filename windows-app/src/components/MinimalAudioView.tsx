import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  FolderPlus,
  Headphones,
  Laptop,
  ListMusic,
  Loader2,
  Maximize2,
  Mic,
  Minus,
  Music2,
  Pause,
  Play,
  Plus,
  Radio,
  RotateCcw,
  Ruler,
  SkipBack,
  SkipForward,
  Smartphone,
  Speaker,
  Tablet,
  Tv,
  Volume2,
  VolumeX,
  X,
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
import { LiveAudioDirection, MusicTrack, PeerInfo, SpatialAudioConfig, SpatialSpeakerConfig } from '../types';
import { classifyDeviceFormFactor } from '../utils/superDeviceEngine';
import { PeerVolumeMap } from './DeviceVolumePanel';
import { SpatialCalibrationUiState, SpatialSpeakerDevice } from './SpatialSpeakerArrangement';

interface MinimalAudioViewProps {
  hostName: string;
  peers: PeerInfo[];
  windowsTracks: MusicTrack[];
  androidTracks: MusicTrack[];
  currentTrack: MusicTrack | null;
  isPlaying: boolean;
  positionSec: number;
  durationSec: number;
  audioLevel: number;
  allSyncing?: boolean;
  allSyncStatus?: string;
  sourceWinVolume: number;
  sourceWinMuted: boolean;
  peerVolumes: PeerVolumeMap;
  liveBridgeDirection: LiveAudioDirection;
  spatialDevices: SpatialSpeakerDevice[];
  spatialConfig: SpatialAudioConfig;
  spatialCalibrationState?: SpatialCalibrationUiState;
  onChangeSpatialConfig: (next: SpatialAudioConfig, options?: { delayImmediate?: boolean }) => void;
  onResetSpatialLayout: () => void;
  onRunSpatialCalibration?: () => void;
  onRunSpatialVerification?: () => void;
  onHeadphonesFullSync?: () => void;
  onAddMusicFiles?: () => void;
  onPlayTrack: (track: MusicTrack) => void;
  onTogglePlay: () => void;
  onSeek: (sec: number) => void;
  onNext: () => void;
  onPrev: () => void;
  onSetSourceWinVolume: (vol: number) => void;
  onToggleSourceWinMute: () => void;
  onSetPeerVolume: (peerId: string, vol: number) => void;
  onTogglePeerMute: (peerId: string) => void;
  onSetAllVolumes: (vol: number) => void;
  onToggleAllMute: (muted: boolean) => void;
  onTogglePeerAudioSync: (peerId: string, enabled: boolean) => void;
  onToggleLiveBridge: (dir: LiveAudioDirection) => void;
}

const BASE_CELL_PX = 42;
const WAVE_BAR_COUNT = 60;

function formatClock(sec: number): string {
  if (!Number.isFinite(sec) || sec <= 0) return '0:00';
  const total = Math.floor(sec);
  const m = Math.floor(total / 60);
  const s = total % 60;
  return `${m}:${s < 10 ? '0' : ''}${s}`;
}

function buildTrackWaveBars(seedStr: string, count: number): number[] {
  let h = 2166136261;
  for (let i = 0; i < seedStr.length; i++) {
    h ^= seedStr.charCodeAt(i);
    h = Math.imul(h, 16777619);
  }
  const bars: number[] = [];
  for (let i = 0; i < count; i++) {
    const t = i / Math.max(1, count - 1);
    const x = Math.sin((h % 97) * 0.13 + i * 0.62) * 0.32 + Math.cos(i * 1.19 + (h & 31) * 0.2) * 0.24;
    const envelope = 0.68 + 0.32 * Math.sin(t * Math.PI);
    const val = clamp((0.46 + x) * envelope, 0.18, 0.96);
    bars.push(val);
  }
  return bars;
}

export const MinimalAudioView: React.FC<MinimalAudioViewProps> = ({
  hostName,
  peers,
  windowsTracks,
  androidTracks,
  currentTrack,
  isPlaying,
  positionSec,
  durationSec,
  audioLevel,
  allSyncing = false,
  allSyncStatus = '',
  sourceWinVolume,
  sourceWinMuted,
  peerVolumes,
  liveBridgeDirection,
  spatialDevices,
  spatialConfig,
  spatialCalibrationState,
  onChangeSpatialConfig,
  onResetSpatialLayout,
  onRunSpatialCalibration,
  onRunSpatialVerification,
  onHeadphonesFullSync,
  onAddMusicFiles,
  onPlayTrack,
  onTogglePlay,
  onSeek,
  onNext,
  onPrev,
  onSetSourceWinVolume,
  onToggleSourceWinMute,
  onSetPeerVolume,
  onTogglePeerMute,
  onSetAllVolumes,
  onToggleAllMute,
  onTogglePeerAudioSync,
  onToggleLiveBridge,
}) => {
  const stageRef = useRef<HTMLDivElement | null>(null);
  const waveBarRef = useRef<HTMLDivElement | null>(null);
  const [stageSize, setStageSize] = useState({ width: 960, height: 560 });
  const [zoom, setZoom] = useState(1.0);
  const [draggingId, setDraggingId] = useState<string | null>(null);
  const [selectedSpeakerId, setSelectedSpeakerId] = useState<string | null>(null);
  const [masterVolumeOpen, setMasterVolumeOpen] = useState(false);
  const [tracksOpen, setTracksOpen] = useState(false);
  const [dismissedCalText, setDismissedCalText] = useState('');
  const [scrubRatio, setScrubRatio] = useState<number | null>(null);
  const [waveTick, setWaveTick] = useState(0);
  // Smooth, jump-free slider dragging + mouse-wheel volume badge state
  const [masterDragVal, setMasterDragVal] = useState<number | null>(null);
  const [masterHoldVal, setMasterHoldVal] = useState<number | null>(null);
  const masterHoldTimerRef = useRef<number | null>(null);
  const masterThrottleRef = useRef<number>(0);
  const masterLatestRef = useRef<number>(80);

  const [peerDragMap, setPeerDragMap] = useState<Record<string, number>>({});
  const peerThrottleRef = useRef<Record<string, number>>({});

  const [wheelBadge, setWheelBadge] = useState<{ targetId: string; pct: number } | null>(null);
  const wheelBadgeTimerRef = useRef<number | null>(null);
  const wheelOptimisticRef = useRef<Record<string, { pct: number; ts: number }>>({});

  const dragMetaRef = useRef<{ id: string; startX: number; startY: number; moved: boolean } | null>(null);
  const autoFittedRef = useRef(false);

  useEffect(() => {
    return () => {
      if (masterHoldTimerRef.current !== null) window.clearTimeout(masterHoldTimerRef.current);
      if (wheelBadgeTimerRef.current !== null) window.clearTimeout(wheelBadgeTimerRef.current);
    };
  }, []);

  const allTracks = useMemo(() => [...windowsTracks, ...androidTracks], [windowsTracks, androidTracks]);
  const isLiveAppMode = liveBridgeDirection !== 'off';
  const activeSpeakers = peers.filter((p) => p.audioSyncEnabled !== false);
  const isAudioLive = isPlaying || isLiveAppMode;
  const isBusyCalOrSync = Boolean(spatialCalibrationState?.running || allSyncing);

  const baseWaveBars = useMemo(
    () => buildTrackWaveBars(currentTrack?.id || currentTrack?.title || 'duo-spatial-audio', WAVE_BAR_COUNT),
    [currentTrack?.id, currentTrack?.title]
  );

  useEffect(() => {
    if (!isAudioLive) return;
    const id = window.setInterval(() => setWaveTick((t) => (t + 1) % 3600), 90);
    return () => window.clearInterval(id);
  }, [isAudioLive]);

  const masterVolSummary = useMemo(() => {
    const levels: number[] = [sourceWinMuted ? 0 : sourceWinVolume];
    let allMuted = sourceWinMuted;
    for (const p of peers) {
      const pv = peerVolumes[p.peerId];
      const muted = pv ? pv.muted : Boolean(p.volumeMuted);
      const lvl = pv ? pv.level : (p.volumeLevel ?? 80);
      levels.push(muted ? 0 : lvl);
      if (!muted) allMuted = false;
    }
    const avg = Math.round(levels.reduce((a, b) => a + b, 0) / Math.max(1, levels.length));
    return { level: avg, allMuted };
  }, [peers, peerVolumes, sourceWinMuted, sourceWinVolume]);

  const effectiveMasterLevel =
    masterDragVal !== null
      ? masterDragVal
      : masterHoldVal !== null
        ? masterHoldVal
        : masterVolSummary.level;
  masterLatestRef.current = effectiveMasterLevel;

  const commitMasterVolumeSmooth = (nextPct: number, immediate: boolean) => {
    const clamped = clamp(Math.round(nextPct), 0, 100);
    masterLatestRef.current = clamped;
    setMasterHoldVal(clamped);
    if (masterHoldTimerRef.current !== null) window.clearTimeout(masterHoldTimerRef.current);
    masterHoldTimerRef.current = window.setTimeout(() => {
      setMasterHoldVal(null);
    }, 950);
    const now = performance.now();
    if (immediate || now - masterThrottleRef.current >= 75) {
      masterThrottleRef.current = now;
      onSetAllVolumes(clamped);
    }
  };

  const showWheelPctBadge = (targetId: string, pct: number) => {
    setWheelBadge({ targetId, pct });
    if (wheelBadgeTimerRef.current !== null) window.clearTimeout(wheelBadgeTimerRef.current);
    wheelBadgeTimerRef.current = window.setTimeout(() => {
      setWheelBadge(null);
    }, 1100);
  };

  const handleWheelSpeakerAdjust = (
    ev: React.WheelEvent,
    badgeKey: string,
    target: 'master' | 'host' | string,
    fallbackCurrentPct: number
  ) => {
    ev.preventDefault();
    ev.stopPropagation();
    const now = Date.now();
    const cached = wheelOptimisticRef.current[target];
    const base = cached && now - cached.ts < 1200 ? cached.pct : fallbackCurrentPct;
    const step = ev.deltaY < 0 ? 4 : -4;
    const next = clamp(Math.round(base + step), 0, 100);
    wheelOptimisticRef.current[target] = { pct: next, ts: now };
    showWheelPctBadge(badgeKey, next);

    if (target === 'master') {
      commitMasterVolumeSmooth(next, true);
    } else if (target === 'host') {
      onSetSourceWinVolume(next);
    } else {
      onSetPeerVolume(target, next);
    }
  };

  const renderWheelBadge = (badgeKey: string, topOffset = -28) => {
    if (!wheelBadge || wheelBadge.targetId !== badgeKey) return null;
    return (
      <div
        style={{
          position: 'absolute',
          top: topOffset,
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
          lineHeight: 1.25,
          whiteSpace: 'nowrap',
          pointerEvents: 'none',
          boxShadow: '0 4px 12px rgba(0,0,0,0.3)',
          zIndex: 50,
        }}
      >
        {wheelBadge.pct}%
      </div>
    );
  };

  useEffect(() => {
    const el = stageRef.current;
    if (!el) return;
    const ro = new ResizeObserver((entries) => {
      const r = entries[0]?.contentRect;
      if (r && r.width > 120 && r.height > 120) {
        setStageSize({ width: r.width, height: r.height });
      }
    });
    ro.observe(el);
    return () => ro.disconnect();
  }, []);

  const effectiveDevices = useMemo<SpatialSpeakerDevice[]>(() => {
    if (spatialDevices.length > 0) return spatialDevices;
    return [
      {
        deviceId: 'windows-host',
        name: hostName || 'Windows PC',
        os: 'windows',
        isHost: true,
        baseSyncDelayMs: 0,
        active: true,
      },
    ];
  }, [spatialDevices, hostName]);

  const gridCellMeters = spatialConfig.gridCellMeters || DEFAULT_GRID_CELL_M;

  const viewport = useMemo(
    () => ({
      widthPx: stageSize.width,
      heightPx: stageSize.height,
      gridCellMeters,
      baseCellPx: BASE_CELL_PX,
      zoom,
    }),
    [stageSize, gridCellMeters, zoom]
  );

  const resolvedSpeakers = useMemo(() => {
    let clientIdx = 0;
    return effectiveDevices.map((d) => {
      const sp = ensureSpeakerConfig(spatialConfig, d.deviceId, d.isHost, d.isHost ? -1 : clientIdx++);
      return { device: d, cfg: sp };
    });
  }, [effectiveDevices, spatialConfig]);

  const computedById = useMemo(() => {
    const list = computeSpatialParams(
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
        mode: spatialConfig.mode,
        attenuationK: spatialConfig.attenuationK || DEFAULT_ATTENUATION_K,
        masterGainDb: spatialConfig.masterGainDb || 0,
      }
    );
    const map = new Map<string, ComputedSpeakerParams>();
    for (const c of list) map.set(c.deviceId, c);
    return map;
  }, [resolvedSpeakers, spatialConfig.mode, spatialConfig.attenuationK, spatialConfig.masterGainDb]);

  const handleAutoFitZoom = () => {
    if (resolvedSpeakers.length === 0) {
      setZoom(1.0);
      return;
    }
    const maxAbsX = Math.max(0.8, ...resolvedSpeakers.map((s) => Math.abs(s.cfg.xMeters)));
    const maxAbsY = Math.max(0.8, ...resolvedSpeakers.map((s) => Math.abs(s.cfg.yMeters)));
    const availHalfW = Math.max(100, stageSize.width * 0.5 - 92);
    const availHalfH = Math.max(90, stageSize.height * 0.5 - 115);
    const fitPxPerMeter = Math.min(availHalfW / maxAbsX, availHalfH / maxAbsY);
    const targetZoom = (fitPxPerMeter * gridCellMeters) / BASE_CELL_PX;
    setZoom(clamp(Math.round(targetZoom * 100) / 100, 0.25, 2.5));
  };

  useEffect(() => {
    if (!autoFittedRef.current && stageSize.width > 200 && resolvedSpeakers.length > 0) {
      autoFittedRef.current = true;
      handleAutoFitZoom();
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [stageSize.width, stageSize.height, resolvedSpeakers.length]);

  const updateSpeaker = (
    deviceId: string,
    patch: Partial<SpatialSpeakerConfig>,
    delayImmediate = false
  ) => {
    const found = resolvedSpeakers.find((r) => r.device.deviceId === deviceId);
    if (!found) return;
    onChangeSpatialConfig(
      {
        ...spatialConfig,
        speakers: {
          ...spatialConfig.speakers,
          [deviceId]: { ...found.cfg, ...patch, deviceId },
        },
      },
      { delayImmediate }
    );
  };

  const triggerPlayPause = () => {
    if (isLiveAppMode) {
      onToggleLiveBridge('off');
    } else if (currentTrack) {
      onTogglePlay();
    } else if (allTracks.length > 0) {
      onPlayTrack(allTracks[0]);
    } else {
      onToggleLiveBridge('win_to_android');
    }
  };

  const handlePointerDownSpeaker = (ev: React.PointerEvent, deviceId: string) => {
    if (ev.button !== 0) return;
    ev.stopPropagation();
    (ev.currentTarget as HTMLElement).setPointerCapture(ev.pointerId);
    dragMetaRef.current = { id: deviceId, startX: ev.clientX, startY: ev.clientY, moved: false };
    setDraggingId(deviceId);
  };

  const handlePointerMoveSpeaker = (ev: React.PointerEvent, deviceId: string) => {
    const meta = dragMetaRef.current;
    if (!meta || meta.id !== deviceId || !stageRef.current) return;
    if (!meta.moved && Math.hypot(ev.clientX - meta.startX, ev.clientY - meta.startY) >= 5) {
      meta.moved = true;
    }
    if (!meta.moved) return;
    const rect = stageRef.current.getBoundingClientRect();
    const pos = pixelsToMeters(ev.clientX - rect.left, ev.clientY - rect.top, viewport, true);
    updateSpeaker(deviceId, { xMeters: pos.xMeters, yMeters: pos.yMeters }, false);
  };

  const handlePointerUpSpeaker = (ev: React.PointerEvent, deviceId: string, isHost: boolean) => {
    const meta = dragMetaRef.current;
    dragMetaRef.current = null;
    try {
      (ev.currentTarget as HTMLElement).releasePointerCapture(ev.pointerId);
    } catch {
      // ignore
    }
    setDraggingId(null);
    if (!meta || meta.id !== deviceId) return;

    if (meta.moved && stageRef.current) {
      const rect = stageRef.current.getBoundingClientRect();
      const pos = pixelsToMeters(ev.clientX - rect.left, ev.clientY - rect.top, viewport, true);
      updateSpeaker(deviceId, { xMeters: pos.xMeters, yMeters: pos.yMeters }, true);
    } else {
      if (isHost) {
        triggerPlayPause();
      } else {
        setMasterVolumeOpen(false);
        setSelectedSpeakerId((cur) => (cur === deviceId ? null : deviceId));
      }
    }
  };

  const handleWheelZoom = (ev: React.WheelEvent<HTMLDivElement>) => {
    ev.preventDefault();
    const step = ev.deltaY < 0 ? 0.1 : -0.1;
    setZoom((z) => clamp(Math.round((z + step) * 100) / 100, 0.25, 3.0));
  };

  const renderFormIcon = (name: string, os: string, size: number) => {
    const ff = classifyDeviceFormFactor(name, os as 'windows' | 'android');
    switch (ff) {
      case 'laptop':
        return <Laptop size={size} strokeWidth={1.7} />;
      case 'tablet':
        return <Tablet size={size} strokeWidth={1.7} />;
      case 'tv':
        return <Tv size={size} strokeWidth={1.7} />;
      case 'speaker':
        return <Speaker size={size} strokeWidth={1.7} />;
      default:
        return <Smartphone size={size} strokeWidth={1.7} />;
    }
  };

  const listenerPx = metersToPixels(0, 0, viewport);
  const hostEntry = resolvedSpeakers.find((s) => s.device.isHost) || resolvedSpeakers[0];
  const hostPx = hostEntry ? metersToPixels(hostEntry.cfg.xMeters, hostEntry.cfg.yMeters, viewport) : listenerPx;
  const hostClampedLeft = clamp(hostPx.px, 54, Math.max(54, stageSize.width - 54));
  const hostClampedTop = clamp(hostPx.py, 76, Math.max(76, stageSize.height - 120));

  const cellPx = Math.max(14, Math.round(BASE_CELL_PX * zoom));
  const pxPerMeter = (BASE_CELL_PX * zoom) / gridCellMeters;
  const scaleRingsM = [0.5, 1, 2, 3, 5];

  const selectedEntry = selectedSpeakerId
    ? resolvedSpeakers.find((r) => r.device.deviceId === selectedSpeakerId) || null
    : null;
  const selectedPeer =
    selectedEntry && !selectedEntry.device.isHost
      ? peers.find((p) => p.peerId === selectedEntry.device.deviceId) || null
      : null;
  const selectedComp = selectedEntry ? computedById.get(selectedEntry.device.deviceId) : undefined;

  const calText =
    spatialCalibrationState?.running
      ? spatialCalibrationState.progressText || 'Đang đo khoảng cách & cân bằng loa...'
      : allSyncing
        ? allSyncStatus || 'Đang đồng bộ âm thanh All Sync...'
        : allSyncStatus || spatialCalibrationState?.errorText || spatialCalibrationState?.progressText || '';
  const showCalPill = Boolean(calText && (isBusyCalOrSync || calText !== dismissedCalText));

  const effectiveDurationSec = durationSec > 0 ? durationSec : Math.max(0, (currentTrack?.durationMs || 0) / 1000);
  const playRatio =
    scrubRatio !== null
      ? scrubRatio
      : effectiveDurationSec > 0
        ? clamp(positionSec / effectiveDurationSec, 0, 1)
        : 0;

  const ratioFromClientX = (clientX: number): number => {
    const rect = waveBarRef.current?.getBoundingClientRect();
    if (!rect || rect.width <= 1) return 0;
    return clamp((clientX - rect.left) / rect.width, 0, 1);
  };

  return (
    <div
      ref={stageRef}
      className="duo-super-stage"
      onWheel={handleWheelZoom}
      onClick={() => {
        setSelectedSpeakerId(null);
        setMasterVolumeOpen(false);
      }}
      style={{
        position: 'relative',
        width: '100%',
        height: '100%',
        overflow: 'hidden',
        userSelect: 'none',
        touchAction: 'none',
        background: 'var(--bg-canvas)',
        backgroundImage: `radial-gradient(var(--border-hairline) 1px, transparent 1px)`,
        backgroundSize: `${Math.max(14, Math.round(cellPx / 2))}px ${Math.max(14, Math.round(cellPx / 2))}px`,
        backgroundPosition: 'center center',
      }}
    >
      {/* 1. Minimalist 2D Metric Rings, Ambient Host Glow & Acoustic Rays */}
      <svg
        width={stageSize.width}
        height={stageSize.height}
        style={{ position: 'absolute', inset: 0, pointerEvents: 'none' }}
      >
        <defs>
          <radialGradient id="duoMinimalHostGlow" cx="50%" cy="50%" r="50%">
            <stop offset="0%" stopColor="rgba(217, 93, 36, 0.24)" />
            <stop offset="55%" stopColor="rgba(217, 93, 36, 0.05)" />
            <stop offset="100%" stopColor="rgba(217, 93, 36, 0)" />
          </radialGradient>
        </defs>

        {/* Warm ambient glow anchored at Host's live 2D position */}
        <circle
          cx={hostClampedLeft}
          cy={hostClampedTop}
          r={Math.min(stageSize.width, stageSize.height) * 0.36}
          fill="url(#duoMinimalHostGlow)"
          opacity={isAudioLive ? 1 : 0.58}
        />

        {/* Concentric metric distance rings around Listener (0, 0) */}
        {scaleRingsM.map((rM) => {
          const rPx = rM * pxPerMeter;
          if (rPx < 24 || rPx > Math.max(stageSize.width, stageSize.height)) return null;
          const isMajor = rM === 1 || rM === 2 || rM === 5;
          return (
            <g key={`ring-${rM}`}>
              <circle
                cx={listenerPx.px}
                cy={listenerPx.py}
                r={rPx}
                fill="none"
                stroke={isMajor ? 'var(--duo-super-ring)' : 'var(--border-hairline)'}
                strokeDasharray="5 5"
                strokeWidth={isMajor ? 1.25 : 1}
              />
              <text
                x={listenerPx.px + rPx + 5}
                y={listenerPx.py + 3}
                fill="var(--ink-muted)"
                fontSize="9.5"
                fontFamily="var(--font-mono)"
                opacity={isMajor ? 0.72 : 0.45}
              >
                {rM}m
              </text>
            </g>
          );
        })}

        {/* Thin dashed acoustic rays from Listener (0, 0) to every speaker */}
        {resolvedSpeakers.map(({ device, cfg }) => {
          const p = metersToPixels(cfg.xMeters, cfg.yMeters, viewport);
          const lx = clamp(p.px, 54, Math.max(54, stageSize.width - 54));
          const ly = clamp(p.py, 76, Math.max(76, stageSize.height - 120));
          const activeLine = draggingId === device.deviceId || selectedSpeakerId === device.deviceId;
          return (
            <line
              key={device.deviceId}
              x1={listenerPx.px}
              y1={listenerPx.py}
              x2={lx}
              y2={ly}
              stroke={activeLine ? '#D95D24' : 'var(--border-hairline)'}
              strokeWidth={activeLine ? 2 : 1.2}
              strokeDasharray="4 4"
              opacity={activeLine ? 0.9 : 0.75}
            />
          );
        })}
      </svg>

      {/* 2. Expanding Acoustic Wave Ripple radiating OUTWARD from Host's exact 2D position when Playing! */}
      {isAudioLive && (
        <>
          <div
            className="duo-audio-host-ripple"
            style={{
              left: hostClampedLeft,
              top: hostClampedTop,
              width: 72,
              height: 72,
            }}
          />
          <div
            className="duo-audio-host-ripple delayed"
            style={{
              left: hostClampedLeft,
              top: hostClampedTop,
              width: 72,
              height: 72,
            }}
          />
        </>
      )}

      {/* 3. Interactive Listener Sweet-Spot Marker at (0, 0) — Click to Measure Distance + Mic Balance + All Sync */}
      <button
        type="button"
        disabled={isBusyCalOrSync}
        onClick={(e) => {
          e.stopPropagation();
          onHeadphonesFullSync?.();
        }}
        title="Nhấn vào tai nghe để tự đo khoảng cách loa, cân bằng loa & đồng bộ âm thanh All Sync"
        style={{
          position: 'absolute',
          left: listenerPx.px,
          top: listenerPx.py,
          transform: 'translate(-50%, -50%)',
          width: 44,
          height: 44,
          borderRadius: '50%',
          background: isBusyCalOrSync ? 'var(--accent)' : '#131317',
          color: '#FFFFFF',
          border: isBusyCalOrSync
            ? '2px solid rgba(255,255,255,0.65)'
            : '1.8px solid rgba(217, 93, 36, 0.92)',
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'center',
          boxShadow: isBusyCalOrSync
            ? '0 0 0 8px rgba(217, 93, 36, 0.22), 0 8px 24px rgba(217, 93, 36, 0.45)'
            : '0 6px 20px rgba(0,0,0,0.28)',
          zIndex: 16,
          cursor: isBusyCalOrSync ? 'wait' : 'pointer',
          padding: 0,
        }}
      >
        <div
          style={{
            position: 'absolute',
            top: -8,
            width: 0,
            height: 0,
            borderLeft: '5px solid transparent',
            borderRight: '5px solid transparent',
            borderBottom: '7px solid #D95D24',
            pointerEvents: 'none',
          }}
        />
        {isBusyCalOrSync ? (
          <Loader2 size={18} color="#FFFFFF" className="duo-spin" />
        ) : (
          <Headphones size={18} color="#FFFFFF" />
        )}
      </button>

      {/* 4. Stationary Draggable 2D Speaker Orbs (ZERO floating/bobbing animation!) */}
      {resolvedSpeakers.map(({ device, cfg }) => {
        const p = metersToPixels(cfg.xMeters, cfg.yMeters, viewport);
        const comp = computedById.get(device.deviceId);
        const roleShort = classifySpeakerPositionRole(cfg.xMeters, cfg.yMeters);
        const clampedLeft = clamp(p.px, 54, Math.max(54, stageSize.width - 54));
        const clampedTop = clamp(p.py, 76, Math.max(76, stageSize.height - 120));
        const isDragging = draggingId === device.deviceId;
        const isSelected = selectedSpeakerId === device.deviceId;
        const peerObj = !device.isHost ? peers.find((x) => x.peerId === device.deviceId) : undefined;
        const spActive = device.isHost ? !sourceWinMuted : peerObj?.audioSyncEnabled !== false;
        const pv = peerObj ? peerVolumes[peerObj.peerId] || { level: peerObj.volumeLevel ?? 80, muted: Boolean(peerObj.volumeMuted) } : null;
        const orbSize = device.isHost ? 68 : 54;
        const orbVolPct = device.isHost
          ? (sourceWinMuted ? 0 : sourceWinVolume)
          : (pv?.muted ? 0 : (pv?.level ?? 80));
        const orbBadgeKey = `orb:${device.deviceId}`;

        return (
          <div
            key={device.deviceId}
            onPointerDown={(e) => handlePointerDownSpeaker(e, device.deviceId)}
            onPointerMove={(e) => handlePointerMoveSpeaker(e, device.deviceId)}
            onPointerUp={(e) => handlePointerUpSpeaker(e, device.deviceId, device.isHost)}
            onPointerCancel={(e) => handlePointerUpSpeaker(e, device.deviceId, device.isHost)}
            onWheel={(e) =>
              handleWheelSpeakerAdjust(
                e,
                orbBadgeKey,
                device.isHost ? 'host' : device.deviceId,
                orbVolPct
              )
            }
            onClick={(e) => e.stopPropagation()}
            onContextMenu={(e) => {
              e.preventDefault();
              e.stopPropagation();
              setSelectedSpeakerId(device.deviceId);
            }}
            style={{
              position: 'absolute',
              left: clampedLeft,
              top: clampedTop,
              transform: 'translate(-50%, -50%)',
              display: 'flex',
              flexDirection: 'column',
              alignItems: 'center',
              gap: 4,
              cursor: isDragging ? 'grabbing' : 'grab',
              zIndex: isDragging ? 24 : device.isHost ? 14 : 11,
            }}
            title={
              device.isHost
                ? `${device.name} (Host) · Nhấn Phát/Tạm dừng · Lăn chuột chỉnh âm lượng (${orbVolPct}%) · Kéo đặt vị trí 2D`
                : `${device.name} · Lăn chuột chỉnh âm lượng (${orbVolPct}%) · Kéo đặt vị trí 2D · Nhấn chỉnh chi tiết`
            }
          >
            {renderWheelBadge(orbBadgeKey, -24)}
            <div
              style={{
                position: 'relative',
                width: orbSize,
                height: orbSize,
                borderRadius: '50%',
                background: device.isHost
                  ? 'radial-gradient(circle at 35% 30%, #F48144, #D95D24 68%, #B34212)'
                  : 'var(--bg-surface)',
                border: device.isHost
                  ? '1.8px solid rgba(255,255,255,0.42)'
                  : isDragging || isSelected
                    ? '1.8px solid var(--accent)'
                    : '1px solid var(--border-hairline)',
                color: device.isHost ? '#FFFFFF' : 'var(--ink-primary)',
                display: 'inline-flex',
                alignItems: 'center',
                justifyContent: 'center',
                boxShadow: device.isHost
                  ? '0 10px 28px rgba(217, 93, 36, 0.38)'
                  : isDragging
                    ? '0 12px 26px rgba(217, 93, 36, 0.28)'
                    : '0 6px 16px rgba(0, 0, 0, 0.16)',
                opacity: !device.isHost && !spActive ? 0.56 : 1,
              }}
            >
              {device.isHost ? (
                isLiveAppMode ? (
                  <Radio size={28} strokeWidth={1.9} />
                ) : isPlaying ? (
                  <Pause size={28} strokeWidth={1.9} />
                ) : (
                  <Play size={28} strokeWidth={1.9} style={{ marginLeft: 3 }} />
                )
              ) : (
                renderFormIcon(device.name, device.os, 22)
              )}

              {device.isHost && activeSpeakers.length > 0 && (
                <span
                  style={{
                    position: 'absolute',
                    top: -2,
                    right: -2,
                    width: 21,
                    height: 21,
                    borderRadius: '50%',
                    background: 'var(--bg-surface)',
                    border: '1.5px solid var(--accent)',
                    color: 'var(--accent)',
                    fontSize: 10,
                    fontWeight: 800,
                    display: 'inline-flex',
                    alignItems: 'center',
                    justifyContent: 'center',
                  }}
                >
                  {activeSpeakers.length}
                </span>
              )}

              {!device.isHost && (
                <span
                  style={{
                    position: 'absolute',
                    right: -1,
                    bottom: -1,
                    width: 11,
                    height: 11,
                    borderRadius: '50%',
                    background: spActive && !pv?.muted ? '#22C55E' : '#8E8A82',
                    border: '2px solid var(--bg-canvas)',
                  }}
                />
              )}
            </div>

            <div style={{ textAlign: 'center', lineHeight: 1.2, pointerEvents: 'none', maxWidth: 122 }}>
              <div
                style={{
                  fontSize: 11.5,
                  fontWeight: device.isHost || isSelected ? 700 : 600,
                  color: 'var(--ink-primary)',
                  overflow: 'hidden',
                  textOverflow: 'ellipsis',
                  whiteSpace: 'nowrap',
                }}
              >
                {device.name}
              </div>
              <div
                style={{
                  fontSize: 9.5,
                  fontFamily: 'var(--font-mono)',
                  fontWeight: isDragging ? 700 : 500,
                  color: isDragging || isSelected ? 'var(--accent)' : 'var(--ink-muted)',
                  whiteSpace: 'nowrap',
                }}
              >
                {isDragging
                  ? `${(comp?.distanceM ?? 1.0).toFixed(1)}m · ${(comp?.acousticDelayMs ?? 0).toFixed(1)}ms`
                  : `${(comp?.distanceM ?? 1.0).toFixed(1)}m · ${roleShort}`}
              </div>
            </div>
          </div>
        );
      })}

      {/* 5. Top Floating Minimalist Bar (Left: Distance/Mic · Center: Library/All Apps · Right: Zoom/Fit/Reset) */}
      <div
        style={{
          position: 'absolute',
          top: 12,
          left: 16,
          right: 16,
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'space-between',
          pointerEvents: 'none',
          zIndex: 20,
        }}
      >
        <div
          style={{ display: 'inline-flex', alignItems: 'center', gap: 6, pointerEvents: 'auto' }}
          onClick={(e) => e.stopPropagation()}
        >
          {onRunSpatialVerification && (
            <button
              type="button"
              disabled={isBusyCalOrSync}
              onClick={onRunSpatialVerification}
              title="Đo vị trí & khoảng cách loa bằng sóng âm"
              style={{
                height: 32,
                padding: '0 12px',
                borderRadius: 999,
                background: 'var(--bg-surface)',
                border: `1px solid ${spatialCalibrationState?.running ? 'var(--accent)' : 'var(--border-hairline)'}`,
                color: 'var(--accent)',
                display: 'inline-flex',
                alignItems: 'center',
                gap: 6,
                fontSize: 11.5,
                fontWeight: 700,
                cursor: isBusyCalOrSync ? 'wait' : 'pointer',
              }}
            >
              {spatialCalibrationState?.running ? <Loader2 size={13} className="duo-spin" /> : <Ruler size={13} />}
              <span>{spatialCalibrationState?.running ? 'Đang đo...' : 'Đo vị trí loa'}</span>
            </button>
          )}
          {onRunSpatialCalibration && (
            <button
              type="button"
              className="win-btn"
              disabled={isBusyCalOrSync}
              onClick={onRunSpatialCalibration}
              title="Đo & cân bằng âm lượng / độ trễ bằng micro Host"
              style={{
                width: 32,
                height: 32,
                borderRadius: '50%',
                background: 'var(--bg-surface)',
                border: '1px solid var(--border-hairline)',
                color: 'var(--ink-primary)',
              }}
            >
              <Mic size={14} />
            </button>
          )}
        </div>

        <div
          style={{
            display: 'inline-flex',
            gap: 4,
            padding: 3,
            borderRadius: 999,
            background: 'var(--bg-surface)',
            border: '1px solid var(--border-hairline)',
            pointerEvents: 'auto',
          }}
          onClick={(e) => e.stopPropagation()}
        >
          {(
            [
              [false, 'Thư viện'],
              [true, 'Mọi ứng dụng'],
            ] as const
          ).map(([appMode, label]) => {
            const active = isLiveAppMode === appMode;
            return (
              <button
                key={label}
                type="button"
                onClick={() => {
                  if (appMode && !isLiveAppMode) onToggleLiveBridge('win_to_android');
                  else if (!appMode && isLiveAppMode) onToggleLiveBridge('off');
                }}
                style={{
                  border: 'none',
                  borderRadius: 999,
                  padding: '5px 13px',
                  fontSize: 12,
                  fontWeight: 600,
                  cursor: 'pointer',
                  background: active ? 'var(--accent)' : 'transparent',
                  color: active ? '#FFFFFF' : 'var(--ink-secondary)',
                }}
              >
                {label}
              </button>
            );
          })}
        </div>

        <div
          style={{ display: 'inline-flex', alignItems: 'center', gap: 5, pointerEvents: 'auto' }}
          onClick={(e) => e.stopPropagation()}
        >
          <button
            type="button"
            className="win-btn"
            onClick={() => setZoom((z) => clamp(Math.round((z - 0.15) * 100) / 100, 0.25, 3.0))}
            title="Thu nhỏ 2D"
            style={{ width: 29, height: 29, borderRadius: '50%', background: 'var(--bg-surface)', border: '1px solid var(--border-hairline)' }}
          >
            <ZoomOut size={13} />
          </button>
          <button
            type="button"
            className="win-btn"
            onClick={handleAutoFitZoom}
            title="Vừa khung toàn bộ loa"
            style={{ width: 29, height: 29, borderRadius: '50%', background: 'var(--bg-surface)', border: '1px solid var(--border-hairline)' }}
          >
            <Maximize2 size={12} />
          </button>
          <button
            type="button"
            className="win-btn"
            onClick={() => setZoom((z) => clamp(Math.round((z + 0.15) * 100) / 100, 0.25, 3.0))}
            title="Phóng to 2D"
            style={{ width: 29, height: 29, borderRadius: '50%', background: 'var(--bg-surface)', border: '1px solid var(--border-hairline)' }}
          >
            <ZoomIn size={13} />
          </button>
          <button
            type="button"
            className="win-btn"
            onClick={() => {
              onResetSpatialLayout();
              window.setTimeout(handleAutoFitZoom, 60);
            }}
            title="Đặt lại bố trí loa 2D"
            style={{ width: 29, height: 29, borderRadius: '50%', background: 'var(--bg-surface)', border: '1px solid var(--border-hairline)', color: 'var(--accent)' }}
          >
            <RotateCcw size={13} />
          </button>
        </div>
      </div>

      {/* Live Acoustic Ranging / Mic Calibration Pill (only visible while measuring or reporting result) */}
      {showCalPill && (
        <div
          onClick={(e) => e.stopPropagation()}
          style={{
            position: 'absolute',
            top: 54,
            left: '50%',
            transform: 'translateX(-50%)',
            zIndex: 22,
            display: 'inline-flex',
            alignItems: 'center',
            gap: 8,
            padding: '5px 13px',
            borderRadius: 999,
            background: 'var(--bg-surface)',
            border: '1px solid rgba(217, 93, 36, 0.5)',
            boxShadow: '0 8px 24px rgba(0,0,0,0.16)',
            fontSize: 11.5,
            fontWeight: 600,
            color: 'var(--ink-primary)',
            maxWidth: '82vw',
          }}
        >
          <span style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>{calText}</span>
          {!isBusyCalOrSync && (
            <button
              type="button"
              className="win-btn"
              style={{ width: 18, height: 18 }}
              onClick={() => setDismissedCalText(calText)}
            >
              <X size={12} />
            </button>
          )}
        </div>
      )}

      {/* 6a. Overall Master Volume Pill (opened by Speaker button on bottom dock — smooth jump-free drag + wheel!) */}
      {masterVolumeOpen && !selectedEntry && (
        <div
          onClick={(e) => e.stopPropagation()}
          onWheel={(e) => handleWheelSpeakerAdjust(e, 'master-pill', 'master', effectiveMasterLevel)}
          style={{
            position: 'absolute',
            bottom: 102,
            left: '50%',
            transform: 'translateX(-50%)',
            width: 460,
            maxWidth: '92vw',
            padding: '10px 15px',
            borderRadius: 18,
            background: 'var(--bg-surface)',
            border: '1px solid rgba(217, 93, 36, 0.48)',
            boxShadow: '0 14px 36px rgba(0,0,0,0.22)',
            display: 'flex',
            alignItems: 'center',
            gap: 10,
            zIndex: 22,
          }}
        >
          <div style={{ position: 'relative', display: 'inline-flex' }}>
            {renderWheelBadge('master-pill', -28)}
            <button
              type="button"
              className="win-btn"
              onClick={() => onToggleAllMute(!masterVolSummary.allMuted)}
              title={masterVolSummary.allMuted ? 'Bật tiếng tất cả loa (lăn chuột chỉnh âm lượng)' : 'Tắt tiếng tất cả loa (lăn chuột chỉnh âm lượng)'}
            >
              {masterVolSummary.allMuted || effectiveMasterLevel === 0 ? (
                <VolumeX size={16} color="var(--accent)" />
              ) : (
                <Volume2 size={16} color="var(--accent)" />
              )}
            </button>
          </div>
          <div style={{ minWidth: 112 }}>
            <div style={{ fontSize: 12, fontWeight: 700, color: 'var(--ink-primary)' }}>Âm lượng tổng thể</div>
            <div style={{ fontSize: 10, color: 'var(--ink-muted)' }}>{resolvedSpeakers.length} thiết bị đồng bộ</div>
          </div>
          <input
            type="range"
            min={0}
            max={100}
            step={1}
            value={effectiveMasterLevel}
            onPointerDown={() => setMasterDragVal(effectiveMasterLevel)}
            onChange={(e) => {
              const v = Number(e.target.value);
              setMasterDragVal(v);
              commitMasterVolumeSmooth(v, false);
            }}
            onPointerUp={(e) => {
              const v = Number((e.currentTarget as HTMLInputElement).value);
              setMasterDragVal(null);
              commitMasterVolumeSmooth(v, true);
            }}
            onPointerCancel={() => setMasterDragVal(null)}
            onKeyUp={(e) => {
              const v = Number((e.currentTarget as HTMLInputElement).value);
              setMasterDragVal(null);
              commitMasterVolumeSmooth(v, true);
            }}
            style={{ flex: 1, accentColor: '#D95D24', cursor: 'pointer' }}
          />
          <span style={{ fontSize: 11.5, fontFamily: 'var(--font-mono)', fontWeight: 700, color: 'var(--accent)', minWidth: 34, textAlign: 'right' }}>
            {effectiveMasterLevel}%
          </span>
          <button type="button" className="win-btn" style={{ width: 22, height: 22 }} onClick={() => setMasterVolumeOpen(false)}>
            <X size={12} />
          </button>
        </div>
      )}

      {/* 6b. Selected Speaker Quick Control Pill (Distance, Trim, Independent Volume & On/Off) */}
      {selectedEntry && (
        <div
          onClick={(e) => e.stopPropagation()}
          style={{
            position: 'absolute',
            bottom: 102,
            left: '50%',
            transform: 'translateX(-50%)',
            width: 520,
            maxWidth: '92vw',
            padding: '9px 14px',
            borderRadius: 18,
            background: 'var(--bg-surface)',
            border: '1px solid rgba(217, 93, 36, 0.48)',
            boxShadow: '0 14px 36px rgba(0,0,0,0.22)',
            display: 'flex',
            alignItems: 'center',
            gap: 10,
            flexWrap: 'wrap',
            zIndex: 22,
          }}
        >
          <div style={{ minWidth: 92, maxWidth: 130 }}>
            <div style={{ fontSize: 12, fontWeight: 700, color: 'var(--ink-primary)', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
              {selectedEntry.device.name}
            </div>
            <div style={{ fontSize: 10, color: 'var(--ink-muted)' }}>
              {classifySpeakerPositionRole(selectedEntry.cfg.xMeters, selectedEntry.cfg.yMeters)} · {(selectedComp?.acousticDelayMs ?? 0).toFixed(1)}ms
            </div>
          </div>

          {/* Independent Volume & Mute (smooth jump-free drag + mouse wheel on speaker icon!) */}
          <div style={{ display: 'flex', alignItems: 'center', gap: 6, flex: 1, minWidth: 130 }}>
            {selectedPeer ? (() => {
              const curPeerLvl =
                peerDragMap[selectedPeer.peerId] ??
                (peerVolumes[selectedPeer.peerId]?.level ?? selectedPeer.volumeLevel ?? 80);
              const curPeerMuted = peerVolumes[selectedPeer.peerId]?.muted ?? Boolean(selectedPeer.volumeMuted);
              return (
              <>
                <div
                  style={{ position: 'relative', display: 'inline-flex' }}
                  onWheel={(e) => handleWheelSpeakerAdjust(e, `sel:${selectedPeer.peerId}`, selectedPeer.peerId, curPeerMuted ? 0 : curPeerLvl)}
                >
                  {renderWheelBadge(`sel:${selectedPeer.peerId}`, -28)}
                  <button type="button" className="win-btn" onClick={() => onTogglePeerMute(selectedPeer.peerId)} title="Tắt/bật tiếng (lăn chuột chỉnh âm lượng)">
                    {curPeerMuted ? (
                      <VolumeX size={14} color="var(--accent)" />
                    ) : (
                      <Volume2 size={14} color="var(--accent)" />
                    )}
                  </button>
                </div>
                <input
                  type="range"
                  min={0}
                  max={100}
                  step={1}
                  value={curPeerLvl}
                  onChange={(e) => {
                    const v = Number(e.target.value);
                    setPeerDragMap((prev) => ({ ...prev, [selectedPeer.peerId]: v }));
                    const now = performance.now();
                    if (now - (peerThrottleRef.current[selectedPeer.peerId] || 0) >= 75) {
                      peerThrottleRef.current[selectedPeer.peerId] = now;
                      onSetPeerVolume(selectedPeer.peerId, v);
                    }
                  }}
                  onPointerUp={(e) => {
                    const v = Number((e.currentTarget as HTMLInputElement).value);
                    onSetPeerVolume(selectedPeer.peerId, v);
                    setPeerDragMap((prev) => {
                      const next = { ...prev };
                      delete next[selectedPeer.peerId];
                      return next;
                    });
                  }}
                  style={{ flex: 1, accentColor: '#D95D24', cursor: 'pointer' }}
                />
                <span style={{ fontSize: 10.5, fontWeight: 700, minWidth: 28, color: 'var(--ink-secondary)' }}>
                  {curPeerLvl}%
                </span>
              </>
              );
            })() : (() => {
              const curHostLvl = peerDragMap['__host__'] ?? sourceWinVolume;
              return (
              <>
                <div
                  style={{ position: 'relative', display: 'inline-flex' }}
                  onWheel={(e) => handleWheelSpeakerAdjust(e, 'sel:__host__', 'host', sourceWinMuted ? 0 : curHostLvl)}
                >
                  {renderWheelBadge('sel:__host__', -28)}
                  <button type="button" className="win-btn" onClick={onToggleSourceWinMute} title="Tắt/bật tiếng Host (lăn chuột chỉnh âm lượng)">
                    {sourceWinMuted ? <VolumeX size={14} color="var(--accent)" /> : <Volume2 size={14} color="var(--accent)" />}
                  </button>
                </div>
                <input
                  type="range"
                  min={0}
                  max={100}
                  step={1}
                  value={curHostLvl}
                  onChange={(e) => {
                    const v = Number(e.target.value);
                    setPeerDragMap((prev) => ({ ...prev, __host__: v }));
                    const now = performance.now();
                    if (now - (peerThrottleRef.current.__host__ || 0) >= 75) {
                      peerThrottleRef.current.__host__ = now;
                      onSetSourceWinVolume(v);
                    }
                  }}
                  onPointerUp={(e) => {
                    const v = Number((e.currentTarget as HTMLInputElement).value);
                    onSetSourceWinVolume(v);
                    setPeerDragMap((prev) => {
                      const next = { ...prev };
                      delete next.__host__;
                      return next;
                    });
                  }}
                  style={{ flex: 1, accentColor: '#D95D24', cursor: 'pointer' }}
                />
                <span style={{ fontSize: 10.5, fontWeight: 700, minWidth: 28, color: 'var(--ink-secondary)' }}>
                  {curHostLvl}%
                </span>
              </>
              );
            })()}
          </div>

          {/* Quick Distance ±0.1m & Trim ±0.5dB */}
          <div style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
            <button
              type="button"
              className="win-btn"
              style={{ width: 22, height: 22, border: '1px solid var(--border-hairline)', borderRadius: '50%' }}
              onClick={() => {
                const nextD = clamp((selectedComp?.distanceM ?? 1.0) - 0.1, MIN_DISTANCE_M, MAX_DISTANCE_M);
                updateSpeaker(
                  selectedEntry.device.deviceId,
                  setSpeakerDistance(selectedEntry.cfg.xMeters, selectedEntry.cfg.yMeters, nextD),
                  true
                );
              }}
            >
              <Minus size={11} />
            </button>
            <span style={{ fontSize: 10.5, fontFamily: 'var(--font-mono)', fontWeight: 700, color: 'var(--accent)', minWidth: 34, textAlign: 'center' }}>
              {(selectedComp?.distanceM ?? 1.0).toFixed(1)}m
            </span>
            <button
              type="button"
              className="win-btn"
              style={{ width: 22, height: 22, border: '1px solid var(--border-hairline)', borderRadius: '50%' }}
              onClick={() => {
                const nextD = clamp((selectedComp?.distanceM ?? 1.0) + 0.1, MIN_DISTANCE_M, MAX_DISTANCE_M);
                updateSpeaker(
                  selectedEntry.device.deviceId,
                  setSpeakerDistance(selectedEntry.cfg.xMeters, selectedEntry.cfg.yMeters, nextD),
                  true
                );
              }}
            >
              <Plus size={11} />
            </button>

            <button
              type="button"
              className="win-btn"
              style={{ width: 22, height: 22, border: '1px solid var(--border-hairline)', borderRadius: '50%', marginLeft: 4 }}
              onClick={() =>
                updateSpeaker(
                  selectedEntry.device.deviceId,
                  { manualTrimDb: snapMeters(clamp(selectedEntry.cfg.manualTrimDb - 0.5, -12, 12)) },
                  true
                )
              }
            >
              <Minus size={11} />
            </button>
            <span style={{ fontSize: 10.5, fontFamily: 'var(--font-mono)', fontWeight: 700, color: 'var(--ink-primary)', minWidth: 38, textAlign: 'center' }}>
              {selectedEntry.cfg.manualTrimDb >= 0 ? '+' : ''}
              {selectedEntry.cfg.manualTrimDb.toFixed(1)}dB
            </span>
            <button
              type="button"
              className="win-btn"
              style={{ width: 22, height: 22, border: '1px solid var(--border-hairline)', borderRadius: '50%' }}
              onClick={() =>
                updateSpeaker(
                  selectedEntry.device.deviceId,
                  { manualTrimDb: snapMeters(clamp(selectedEntry.cfg.manualTrimDb + 0.5, -12, 12)) },
                  true
                )
              }
            >
              <Plus size={11} />
            </button>

            {selectedPeer && (
              <button
                type="button"
                onClick={() => onTogglePeerAudioSync(selectedPeer.peerId, selectedPeer.audioSyncEnabled === false)}
                style={{
                  marginLeft: 4,
                  border: 'none',
                  borderRadius: 999,
                  padding: '4px 9px',
                  fontSize: 10.5,
                  fontWeight: 700,
                  cursor: 'pointer',
                  background: selectedPeer.audioSyncEnabled !== false ? 'var(--accent)' : 'var(--bg-canvas)',
                  color: selectedPeer.audioSyncEnabled !== false ? '#FFFFFF' : 'var(--ink-secondary)',
                }}
              >
                {selectedPeer.audioSyncEnabled !== false ? 'Đang bật' : 'Đã tắt'}
              </button>
            )}

            <button type="button" className="win-btn" style={{ width: 22, height: 22 }} onClick={() => setSelectedSpeakerId(null)}>
              <X size={12} />
            </button>
          </div>
        </div>
      )}

      {/* 7. Minimalist Floating Bottom Now-Playing Dock with Integrated Sound-Wave Seek Bar & Overall Master Volume */}
      <div
        style={{
          position: 'absolute',
          bottom: 14,
          left: '50%',
          transform: 'translateX(-50%)',
          width: 540,
          maxWidth: '94vw',
          padding: '8px 14px 9px',
          borderRadius: 24,
          background: 'var(--bg-surface)',
          border: '1px solid var(--border-hairline)',
          boxShadow: '0 12px 32px rgba(0,0,0,0.2)',
          display: 'flex',
          flexDirection: 'column',
          gap: 6,
          zIndex: 20,
        }}
        onClick={(e) => e.stopPropagation()}
      >
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10 }}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 10, minWidth: 0, flex: 1 }}>
            <button
              type="button"
              className="win-btn"
              style={{ border: '1px solid var(--border-hairline)', borderRadius: '50%' }}
              onClick={() => setTracksOpen(true)}
              title="Chọn bài nhạc"
            >
              <ListMusic size={15} color="var(--accent)" />
            </button>
            <div style={{ minWidth: 0, flex: 1 }}>
              <div style={{ fontSize: 12.5, fontWeight: 600, color: 'var(--ink-primary)', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                {isLiveAppMode ? 'Đang truyền âm thanh mọi ứng dụng' : currentTrack?.title || `${allTracks.length} bài nhạc`}
              </div>
              <div style={{ fontSize: 10.5, color: 'var(--ink-muted)', fontFamily: !isLiveAppMode && effectiveDurationSec > 0 ? 'var(--font-mono)' : undefined }}>
                {isLiveAppMode
                  ? `${resolvedSpeakers.length} loa 2D · Sóng âm trực tiếp`
                  : effectiveDurationSec > 0
                    ? `${formatClock(playRatio * effectiveDurationSec)} / ${formatClock(effectiveDurationSec)} · ${resolvedSpeakers.length} loa 2D`
                    : `${resolvedSpeakers.length} loa 2D · Kéo loa để bố trí vị trí`}
              </div>
            </div>
          </div>

          <div style={{ display: 'flex', alignItems: 'center', gap: 4 }}>
            <button type="button" className="win-btn" onClick={onPrev} title="Bài trước">
              <SkipBack size={15} />
            </button>
            <button
              type="button"
              onClick={triggerPlayPause}
              style={{
                width: 34,
                height: 34,
                borderRadius: '50%',
                border: 'none',
                background: 'var(--accent)',
                color: '#FFFFFF',
                display: 'inline-flex',
                alignItems: 'center',
                justifyContent: 'center',
                cursor: 'pointer',
              }}
              title={isAudioLive ? 'Tạm dừng' : 'Phát nhạc & All Sync'}
            >
              {isAudioLive ? <Pause size={16} /> : <Play size={16} style={{ marginLeft: 2 }} />}
            </button>
            <button type="button" className="win-btn" onClick={onNext} title="Bài tiếp">
              <SkipForward size={15} />
            </button>
            <div
              style={{ position: 'relative', display: 'inline-flex' }}
              onWheel={(e) => handleWheelSpeakerAdjust(e, 'dock-master', 'master', effectiveMasterLevel)}
            >
              {renderWheelBadge('dock-master', -28)}
              <button
                type="button"
                className="win-btn"
                style={{
                  color: masterVolumeOpen ? 'var(--accent)' : 'var(--ink-secondary)',
                  background: masterVolumeOpen ? 'rgba(217, 93, 36, 0.14)' : undefined,
                  borderRadius: '50%',
                }}
                onClick={() => {
                  setSelectedSpeakerId(null);
                  setMasterVolumeOpen((v) => !v);
                }}
                title={`Âm lượng tổng thể (${effectiveMasterLevel}%) · Lăn chuột để tăng/giảm nhanh`}
              >
                {masterVolSummary.allMuted || effectiveMasterLevel === 0 ? <VolumeX size={15} /> : <Volume2 size={15} />}
              </button>
            </div>
          </div>
        </div>

        {/* Integrated Sound-Wave Seek Bar */}
        <div
          ref={waveBarRef}
          role="slider"
          aria-label="Thanh tua kết hợp sóng âm"
          aria-valuemin={0}
          aria-valuemax={Math.round(effectiveDurationSec)}
          aria-valuenow={Math.round(playRatio * effectiveDurationSec)}
          onPointerDown={(ev) => {
            if (isLiveAppMode || effectiveDurationSec <= 0) return;
            ev.stopPropagation();
            (ev.currentTarget as HTMLElement).setPointerCapture(ev.pointerId);
            setScrubRatio(ratioFromClientX(ev.clientX));
          }}
          onPointerMove={(ev) => {
            if (scrubRatio === null) return;
            setScrubRatio(ratioFromClientX(ev.clientX));
          }}
          onPointerUp={(ev) => {
            if (scrubRatio === null) return;
            const r = ratioFromClientX(ev.clientX);
            setScrubRatio(null);
            try {
              (ev.currentTarget as HTMLElement).releasePointerCapture(ev.pointerId);
            } catch {
              // ignore
            }
            if (effectiveDurationSec > 0) onSeek(r * effectiveDurationSec);
          }}
          onPointerCancel={() => setScrubRatio(null)}
          style={{
            height: 26,
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
            gap: 2.5,
            padding: '0 2px',
            cursor: isLiveAppMode || effectiveDurationSec <= 0 ? 'default' : 'pointer',
            touchAction: 'none',
          }}
        >
          {baseWaveBars.map((baseH, idx) => {
            const barPos = (idx + 0.5) / WAVE_BAR_COUNT;
            const played = isLiveAppMode ? true : barPos <= playRatio;
            const distHead = Math.abs(barPos - playRatio);
            const liveAmp = clamp(audioLevel * 2.1, 0, 1);
            const livePulse = isLiveAppMode
              ? clamp(
                  0.18 +
                    liveAmp *
                      (0.35 + 0.65 * Math.abs(Math.sin(waveTick * 0.24 + idx * 0.42))) *
                      (0.65 + 0.35 * Math.sin((idx / WAVE_BAR_COUNT) * Math.PI)),
                  0.16,
                  1
                )
              : isPlaying
                ? clamp(
                    baseH *
                      (0.76 +
                        liveAmp * 0.42 * (distHead < 0.14 ? 1.0 : 0.45) *
                          (0.6 + 0.4 * Math.sin(waveTick * 0.28 + idx * 0.55))),
                    0.18,
                    1
                  )
                : baseH * 0.85;
            const isPlayhead = !isLiveAppMode && effectiveDurationSec > 0 && distHead < 0.5 / WAVE_BAR_COUNT;
            return (
              <div
                key={idx}
                style={{
                  width: 3,
                  height: `${Math.round(livePulse * 100)}%`,
                  minHeight: 4,
                  borderRadius: 999,
                  background: isPlayhead
                    ? '#FF8A4C'
                    : played
                      ? isLiveAppMode
                        ? `rgba(217, 93, 36, ${0.42 + livePulse * 0.58})`
                        : 'var(--accent)'
                      : 'var(--border-hairline)',
                  opacity: played ? 1 : 0.82,
                  transition: scrubRatio !== null ? 'none' : 'height 85ms linear',
                }}
              />
            );
          })}
        </div>
      </div>

      {/* Compact Track Picker Modal */}
      {tracksOpen && (
        <div
          style={{
            position: 'fixed',
            inset: 0,
            zIndex: 130,
            background: 'rgba(11, 11, 13, 0.5)',
            backdropFilter: 'blur(8px)',
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'center',
            padding: 20,
          }}
          onClick={() => setTracksOpen(false)}
        >
          <div
            style={{
              width: 440,
              maxWidth: '92vw',
              maxHeight: '72vh',
              background: 'var(--bg-surface)',
              border: '1px solid var(--border-hairline)',
              borderRadius: 22,
              padding: 18,
              display: 'flex',
              flexDirection: 'column',
              gap: 10,
            }}
            onClick={(e) => e.stopPropagation()}
          >
            <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8 }}>
              <div style={{ fontSize: 14.5, fontWeight: 700, color: 'var(--ink-primary)' }}>
                Thư viện âm thanh ({allTracks.length})
              </div>
              <div style={{ display: 'inline-flex', alignItems: 'center', gap: 6 }}>
                {onAddMusicFiles && (
                  <button
                    type="button"
                    className="btn-pill btn-light"
                    style={{ height: 28, padding: '0 10px', fontSize: 11.5 }}
                    onClick={onAddMusicFiles}
                  >
                    <FolderPlus size={13} />
                    <span>Thêm nhạc</span>
                  </button>
                )}
                <button type="button" className="win-btn" onClick={() => setTracksOpen(false)}>
                  <X size={15} />
                </button>
              </div>
            </div>
            <div style={{ overflowY: 'auto', display: 'flex', flexDirection: 'column', gap: 6 }}>
              {allTracks.length === 0 ? (
                <div style={{ padding: 28, textAlign: 'center', fontSize: 12, color: 'var(--ink-muted)' }}>
                  Chưa có bài nhạc nào. Dùng nút “Thêm nhạc” hoặc chuyển sang “Mọi ứng dụng”.
                </div>
              ) : (
                allTracks.map((tr) => {
                  const isCur = currentTrack?.id === tr.id && currentTrack.source === tr.source;
                  return (
                    <button
                      key={`${tr.source}:${tr.id}`}
                      type="button"
                      onClick={() => {
                        onPlayTrack(tr);
                        setTracksOpen(false);
                      }}
                      style={{
                        display: 'flex',
                        alignItems: 'center',
                        gap: 10,
                        padding: '9px 12px',
                        borderRadius: 12,
                        border: `1px solid ${isCur ? 'var(--accent)' : 'var(--border-hairline)'}`,
                        background: isCur ? 'rgba(217, 93, 36, 0.12)' : 'var(--bg-canvas)',
                        color: 'var(--ink-primary)',
                        cursor: 'pointer',
                        textAlign: 'left',
                      }}
                    >
                      <Music2 size={15} color={isCur ? 'var(--accent)' : 'var(--ink-muted)'} />
                      <div style={{ minWidth: 0, flex: 1 }}>
                        <div style={{ fontSize: 12.5, fontWeight: isCur ? 700 : 500, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                          {tr.title}
                        </div>
                        <div style={{ fontSize: 10.5, color: 'var(--ink-muted)' }}>
                          {tr.artist || tr.source.toUpperCase()} · {tr.ext.toUpperCase()}
                        </div>
                      </div>
                    </button>
                  );
                })
              )}
            </div>
          </div>
        </div>
      )}
    </div>
  );
};
