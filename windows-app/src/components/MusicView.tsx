import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  ArrowDown,
  ArrowUp,
  Bluetooth,
  CheckCircle2,
  Disc3,
  FolderPlus,
  HardDriveDownload,
  Loader2,
  Music,
  Pause,
  Play,
  Plus,
  Radio,
  RefreshCw,
  Search,
  SkipBack,
  SkipForward,
  Volume2,
  VolumeX,
  Wifi,
  X,
} from 'lucide-react';
import { DuoStrings } from '../i18n';
import { SyncMusicTelemetry } from '../codecs/syncMusicEngine';
import { AudioOutputTarget, AudioQualityMode, MusicTrack, PeerInfo, SpatialAudioConfig, WifiDirectApSnapshot } from '../types';
import { DeviceVolumePanel, PeerVolumeMap } from './DeviceVolumePanel';
import {
  SpatialCalibrationUiState,
  SpatialSpeakerArrangement,
  SpatialSpeakerDevice,
} from './SpatialSpeakerArrangement';

interface MusicViewProps {
  t: DuoStrings;
  hostName?: string;
  peer: PeerInfo | null;
  peers: PeerInfo[];
  windowsTracks: MusicTrack[];
  androidTracks: MusicTrack[];
  currentTrack: MusicTrack | null;
  isPlaying: boolean;
  positionSec: number;
  durationSec: number;
  volume: number;
  sourceWinVolume: number;
  sourceWinMuted: boolean;
  peerVolumes: PeerVolumeMap;
  syncAllVolumes: boolean;
  onToggleSyncAllVolumes: (sync: boolean) => void;
  outputTarget: AudioOutputTarget;
  qualityMode: AudioQualityMode;
  liveBridgeDirection: 'off' | 'win_to_android' | 'android_to_win';
  audioLevel: number;
  syncTelemetry?: SyncMusicTelemetry | null;
  onPlayTrack: (track: MusicTrack) => void;
  onTogglePlay: () => void;
  onNext: () => void;
  onPrev: () => void;
  onSeek: (sec: number) => void;
  onVolumeChange: (v: number) => void;
  onSetSourceWinVolume: (pct: number) => void;
  onToggleSourceWinMute: () => void;
  onSetPeerVolume: (peerId: string, pct: number) => void;
  onTogglePeerMute: (peerId: string) => void;
  onSetAllVolumes: (pct: number) => void;
  onToggleAllMute: (muted: boolean) => void;
  onOutputChange: (target: AudioOutputTarget) => void;
  onQualityModeChange: (mode: AudioQualityMode) => void;
  onTogglePeerAudioSync: (peerId: string, enabled: boolean) => void;
  onRetryPeerSync?: (peerId: string) => void;
  onPrecacheCurrentQueue: () => void;
  onToggleLiveBridge: (dir: 'win_to_android' | 'android_to_win') => void;
  onAddMusicFolder: () => void;
  onAddMusicFiles: () => void;
  onRescanMusic: () => void;
  spatialDevices?: SpatialSpeakerDevice[];
  spatialConfig?: SpatialAudioConfig;
  onChangeSpatialConfig?: (next: SpatialAudioConfig, options?: { delayImmediate?: boolean }) => void;
  onResetSpatialLayout?: () => void;
  onResetSpatialMicCalibration?: () => void;
  onRefreshMics?: () => void;
  onRunSpatialCalibration?: () => void;
  onRunSpatialVerification?: () => void;
  spatialCalibrationState?: SpatialCalibrationUiState;
  onAllSync?: () => void;
  allSyncing?: boolean;
  allSyncStatus?: string;
  hasExternalNetwork?: boolean;
  softAp?: WifiDirectApSnapshot | null;
  onStartSoftAp?: () => Promise<void>;
  onStopSoftAp?: () => Promise<void>;
  onOpenBluetoothAudioSettings?: () => void;
}

type MusicSortKey = 'quality' | 'name' | 'size' | 'album';

function musicQualityScore(t: MusicTrack): number {
  const sr = t.sampleRateHz || 44100;
  const bd = t.bitDepth || 16;
  const tier = t.isDsd ? 3 : t.isLossless ? 2 : 1;
  return tier * 100_000_000 + sr * bd;
}

function fmtTime(sec: number): string {
  if (!Number.isFinite(sec) || sec < 0) return '0:00';
  const m = Math.floor(sec / 60);
  const s = Math.floor(sec % 60);
  return `${m}:${s.toString().padStart(2, '0')}`;
}

export const MusicView: React.FC<MusicViewProps> = ({
  t,
  hostName,
  peer,
  peers,
  windowsTracks,
  androidTracks,
  currentTrack,
  isPlaying,
  positionSec,
  durationSec,
  volume,
  sourceWinVolume,
  sourceWinMuted,
  peerVolumes,
  syncAllVolumes,
  onToggleSyncAllVolumes,
  outputTarget,
  qualityMode,
  liveBridgeDirection,
  audioLevel,
  syncTelemetry,
  onPlayTrack,
  onTogglePlay,
  onNext,
  onPrev,
  onSeek,
  onVolumeChange,
  onSetSourceWinVolume,
  onToggleSourceWinMute,
  onSetPeerVolume,
  onTogglePeerMute,
  onSetAllVolumes,
  onToggleAllMute,
  onOutputChange,
  onQualityModeChange,
  onTogglePeerAudioSync,
  onRetryPeerSync,
  onPrecacheCurrentQueue,
  onToggleLiveBridge,
  onAddMusicFolder,
  onAddMusicFiles,
  onRescanMusic,
  spatialDevices,
  spatialConfig,
  onChangeSpatialConfig,
  onResetSpatialLayout,
  onResetSpatialMicCalibration,
  onRefreshMics,
  onRunSpatialCalibration,
  onRunSpatialVerification,
  spatialCalibrationState,
  onAllSync,
  allSyncing = false,
  allSyncStatus = '',
  hasExternalNetwork = true,
  softAp = null,
  onStartSoftAp,
  onStopSoftAp,
  onOpenBluetoothAudioSettings,
}) => {
  const [tab, setTab] = useState<'windows' | 'android'>('windows');
  const [showSpatial, setShowSpatial] = useState(true);
  const [showOfflineMultiroomModal, setShowOfflineMultiroomModal] = useState(false);
  const [offlineModeTab, setOfflineModeTab] = useState<'hotspot' | 'auracast'>('hotspot');
  const [query, setQuery] = useState('');
  const [sortBy, setSortBy] = useState<MusicSortKey>('quality');
  const [sortAsc, setSortAsc] = useState(false);
  const [appWheelPct, setAppWheelPct] = useState<number | null>(null);
  const appWheelTimerRef = useRef<number | null>(null);
  const appWheelOptRef = useRef<{ pct: number; ts: number }>({ pct: Math.round(volume * 100), ts: 0 });

  useEffect(() => {
    return () => {
      if (appWheelTimerRef.current !== null) window.clearTimeout(appWheelTimerRef.current);
    };
  }, []);

  const avgAllVolPct = useMemo(() => {
    const vals = [
      sourceWinMuted ? 0 : sourceWinVolume,
      ...peers.map((p) => {
        const pv = peerVolumes[p.peerId];
        const m = pv ? pv.muted : Boolean(p.volumeMuted);
        return m ? 0 : (pv ? pv.level : (p.volumeLevel ?? 80));
      }),
    ];
    return Math.round(vals.reduce((a, b) => a + b, 0) / Math.max(1, vals.length));
  }, [peers, peerVolumes, sourceWinMuted, sourceWinVolume]);

  const list = tab === 'windows' ? windowsTracks : androidTracks;
  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase();
    const matched = !q
      ? [...list]
      : list.filter(
          (item) =>
            item.title.toLowerCase().includes(q) ||
            item.artist.toLowerCase().includes(q) ||
            item.album.toLowerCase().includes(q) ||
            (item.formatBadge || '').toLowerCase().includes(q) ||
            (item.ext || '').toLowerCase().includes(q)
        );
    const dir = sortAsc ? 1 : -1;
    matched.sort((a, b) => {
      let cmp = 0;
      switch (sortBy) {
        case 'quality':
          cmp = musicQualityScore(a) - musicQualityScore(b);
          if (cmp === 0) cmp = a.size - b.size;
          break;
        case 'size':
          cmp = a.size - b.size;
          break;
        case 'album':
          cmp = (a.album || '').localeCompare(b.album || '', undefined, { sensitivity: 'base' });
          break;
        case 'name':
        default:
          cmp = (a.title || '').localeCompare(b.title || '', undefined, { sensitivity: 'base' });
          break;
      }
      if (cmp === 0) {
        return (a.title || '').localeCompare(b.title || '', undefined, { sensitivity: 'base' });
      }
      return cmp * dir;
    });
    return matched;
  }, [list, query, sortBy, sortAsc]);

  const handleSortClick = (key: MusicSortKey) => {
    if (sortBy === key) {
      setSortAsc((prev) => !prev);
    } else {
      setSortBy(key);
      // Quality & Size default descending (highest first); Name & Album default ascending (A→Z)
      setSortAsc(key === 'name' || key === 'album');
    }
  };

  const pulseScale = 1 + Math.min(0.12, audioLevel * 0.16);
  const syncedPeersCount = peers.filter((p) => p.audioSyncEnabled).length;

  return (
    <div style={{ display: 'flex', flexDirection: 'column', flex: 1, minHeight: 0 }}>
      <div className="section-header-row" style={{ marginBottom: 16 }}>
        <div>
          <div className="editorial-kicker" style={{ marginBottom: 10 }}>
            <span className="tri-left" />
            <span>{t.musicKicker}</span>
            <span className="tri-right" />
          </div>
          <h1 className="editorial-headline">
            {t.musicHeadline1}
            <strong>{t.musicHeadlineBold1}</strong>
            {t.musicHeadline2}
            <strong>{t.musicHeadlineBold2}</strong>
          </h1>
        </div>
        <div style={{ display: 'flex', flexDirection: 'column', alignItems: 'flex-end', gap: 8 }}>
          <div className="editorial-index">
            <span>04</span>
            <span className="rule" />
            <span className="total">04</span>
          </div>
          <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap', justifyContent: 'flex-end' }}>
            {onAllSync && (
              <button
                type="button"
                className="btn-pill btn-accent"
                style={{ height: 30, padding: '0 12px', fontSize: 11.5, fontWeight: 700 }}
                disabled={allSyncing}
                onClick={onAllSync}
                title="Căn lại độ trễ toàn bộ thiết bị ngay lập tức để triệt tiêu lệch nhịp / vang (echo)"
              >
                {allSyncing ? <Loader2 size={13} className="duo-spin" /> : <Radio size={13} />}
                <span>{allSyncing ? 'Đang All Sync...' : 'All Sync'}</span>
              </button>
            )}
            {!hasExternalNetwork && (
              <button
                type="button"
                className="btn-pill btn-dark"
                style={{ height: 30, padding: '0 12px', fontSize: 11.5, fontWeight: 700 }}
                onClick={() => setShowOfflineMultiroomModal(true)}
                title="Phát nhạc tới nhiều thiết bị khi không có Internet, Wi-Fi, 4G/5G hay mạng dây"
              >
                <Wifi size={13} />
                <span>Phát nhạc đa phòng offline</span>
              </button>
            )}
            {spatialConfig && onChangeSpatialConfig && onResetSpatialLayout && onResetSpatialMicCalibration && (
              <button
                type="button"
                className={`btn-pill ${showSpatial ? 'btn-accent' : 'btn-light'}`}
                style={{ height: 30, padding: '0 12px', fontSize: 11.5, fontWeight: 700 }}
                onClick={() => setShowSpatial((v) => !v)}
              >
                <span>{showSpatial ? 'Thu gọn Bố trí loa 2D & Micro' : 'Mở Bố trí loa 2D & Micro Host'}</span>
              </button>
            )}
            <select
              className="minimal-select"
              style={{ height: 30, fontSize: 11.5 }}
              value={qualityMode}
              onChange={(e) => onQualityModeChange(e.target.value as AudioQualityMode)}
              title="Hi-Res Stream Resolution"
            >
              <option value="bit_perfect">Quality: Bit-Perfect (DSD / FLAC / Lossless)</option>
              <option value="hires_192">Quality: Hi-Res 24-bit / 192 kHz</option>
              <option value="studio_96">Quality: Studio 24-bit / 96 kHz</option>
              <option value="cd_48">Quality: CD 16-bit / 48 kHz</option>
            </select>
          </div>
          {allSyncStatus && (
            <div style={{ fontSize: 11, fontWeight: 600, color: 'var(--accent)', textAlign: 'right' }}>
              {allSyncStatus}
            </div>
          )}
        </div>
      </div>

      <div
        className={`music-layout${
          showSpatial && spatialConfig && onChangeSpatialConfig && onResetSpatialLayout && onResetSpatialMicCalibration
            ? ' spatial-expanded'
            : ''
        }`}
      >
        {/* Left: Overlapping Circular Deck + Multi-Room Pre-Cache Sync + Live System Audio Bridge */}
        <div className="music-deck-col" style={{ overflow: 'auto' }}>
          <div className="music-circles-deck" style={{ height: 266 }}>
            <div className="vinyl-circle-dark" style={{ width: 210, height: 210, padding: 24 }}>
              <div className="vinyl-ring" style={{ transform: `scale(${pulseScale})` }} />
              <div className="circle-tag" style={{ color: currentTrack?.isDsd || currentTrack?.isLossless ? 'var(--accent)' : undefined, opacity: 1 }}>
                {currentTrack?.formatBadge || 'HI-RES DECK'}
              </div>
              <div
                style={{
                  fontSize: 17,
                  fontWeight: 600,
                  lineHeight: 1.25,
                  marginBottom: 5,
                  overflow: 'hidden',
                  display: '-webkit-box',
                  WebkitLineClamp: 2,
                  WebkitBoxOrient: 'vertical',
                }}
              >
                {currentTrack ? currentTrack.title : t.selectDsdFlac}
              </div>
              <div style={{ fontSize: 12, color: '#A3A09A' }}>
                {currentTrack ? currentTrack.artist : 'Multi-Room Pre-Cached Sync'}
              </div>
            </div>

            <div className="deck-circle-light" style={{ width: 226, height: 226, padding: 22 }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 12 }}>
                <button className="win-btn" onClick={onPrev} title="Previous">
                  <SkipBack size={17} />
                </button>
                <button
                  className="btn-pill btn-dark"
                  style={{ width: 48, height: 48, padding: 0 }}
                  onClick={onTogglePlay}
                  disabled={!currentTrack}
                  title={isPlaying ? 'Pause' : 'Play'}
                >
                  {isPlaying ? <Pause size={18} fill="currentColor" /> : <Play size={18} fill="currentColor" />}
                </button>
                <button className="win-btn" onClick={onNext} title="Next">
                  <SkipForward size={17} />
                </button>
              </div>

              <div style={{ width: '84%', display: 'flex', flexDirection: 'column', gap: 4 }}>
                <input
                  type="range"
                  className="duo-slider"
                  min={0}
                  max={Math.max(1, durationSec)}
                  step={0.5}
                  value={Math.min(positionSec, Math.max(1, durationSec))}
                  onChange={(e) => onSeek(Number(e.target.value))}
                />
                <div
                  style={{
                    display: 'flex',
                    justifyContent: 'space-between',
                    fontSize: 10.5,
                    color: 'var(--ink-secondary)',
                    fontVariantNumeric: 'tabular-nums',
                  }}
                >
                  <span>{fmtTime(positionSec)}</span>
                  <span>{fmtTime(durationSec)}</span>
                </div>
              </div>

              <div
                style={{ position: 'relative', display: 'flex', alignItems: 'center', gap: 8, width: '78%' }}
                onWheel={(ev) => {
                  ev.preventDefault();
                  ev.stopPropagation();
                  const now = Date.now();
                  const base = now - appWheelOptRef.current.ts < 1200 ? appWheelOptRef.current.pct : Math.round(volume * 100);
                  const next = Math.max(0, Math.min(100, Math.round(base + (ev.deltaY < 0 ? 4 : -4))));
                  appWheelOptRef.current = { pct: next, ts: now };
                  setAppWheelPct(next);
                  if (appWheelTimerRef.current !== null) window.clearTimeout(appWheelTimerRef.current);
                  appWheelTimerRef.current = window.setTimeout(() => setAppWheelPct(null), 1100);
                  onVolumeChange(next / 100);
                }}
                title="Lăn chuột trên biểu tượng loa để chỉnh âm lượng"
              >
                {appWheelPct !== null && (
                  <span
                    style={{
                      position: 'absolute',
                      top: -22,
                      left: -6,
                      padding: '2px 6px',
                      borderRadius: 999,
                      background: 'rgba(17, 17, 21, 0.94)',
                      border: '1px solid rgba(217, 93, 36, 0.8)',
                      color: '#FF8A4C',
                      fontSize: 9.5,
                      fontFamily: 'var(--font-mono)',
                      fontWeight: 800,
                      pointerEvents: 'none',
                      zIndex: 30,
                    }}
                  >
                    {appWheelPct}%
                  </span>
                )}
                <Volume2 size={13} color="var(--ink-secondary)" />
                <input
                  type="range"
                  className="duo-slider"
                  min={0}
                  max={1}
                  step={0.02}
                  value={volume}
                  onChange={(e) => onVolumeChange(Number(e.target.value))}
                />
              </div>

              <div className="segmented" style={{ transform: 'scale(0.88)' }}>
                {(['windows', 'android', 'both'] as AudioOutputTarget[]).map((target) => (
                  <button
                    key={target}
                    className={outputTarget === target ? 'active' : ''}
                    onClick={() => onOutputChange(target)}
                    disabled={target !== 'windows' && peers.length === 0}
                  >
                    {target === 'windows' ? 'PC' : target === 'android' ? `Peers (${syncedPeersCount})` : `All Sync`}
                  </button>
                ))}
              </div>
            </div>
          </div>

          {/* Multi-Room Pre-Cache & Full-Time Sync Fleet Card */}
          <div className="bridge-card" style={{ gap: 10 }}>
            <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 7, fontSize: 12.5, fontWeight: 600 }}>
                <HardDriveDownload size={14} color="var(--accent)" />
                <span>{t.multiRoomSync} ({syncedPeersCount})</span>
                {syncTelemetry?.active && (
                  <span
                    style={{
                      fontFamily: 'var(--font-mono)',
                      fontSize: 10.5,
                      color: Math.abs(syncTelemetry.phaseErrorUs) < 1000 ? 'var(--accent)' : 'var(--ink-secondary)',
                      padding: '1px 6px',
                      borderRadius: 999,
                      border: '1px solid var(--border-hairline)',
                    }}
                  >
                    PTP {syncTelemetry.phaseErrorUs >= 0 ? '+' : ''}
                    {syncTelemetry.phaseErrorUs}µs · {syncTelemetry.skewPpm >= 0 ? '+' : ''}
                    {syncTelemetry.skewPpm}ppm
                  </span>
                )}
              </div>
              <button
                className="btn-pill btn-light"
                style={{ height: 26, padding: '0 10px', fontSize: 11 }}
                disabled={peers.length === 0 || windowsTracks.length === 0}
                onClick={onPrecacheCurrentQueue}
              >
                {t.precacheQueue}
              </button>
            </div>
            {peers.length === 0 ? (
              <div style={{ fontSize: 11.5, color: 'var(--ink-muted)' }}>
                Connect Android devices to pre-cache DSD/FLAC locally on every receiver for zero-stutter synchronized multi-room playback.
              </div>
            ) : (
              <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
                {peers.map((p) => {
                  const pct = currentTrack ? p.cachedTracks[currentTrack.id] ?? 0 : 0;
                  return (
                    <div
                      key={p.peerId}
                      style={{
                        display: 'flex',
                        alignItems: 'center',
                        justifyContent: 'space-between',
                        padding: '7px 10px',
                        borderRadius: 10,
                        background: 'var(--bg-canvas)',
                        border: '1px solid var(--border-hairline)',
                        fontSize: 11.5,
                      }}
                    >
                      <div style={{ display: 'flex', alignItems: 'center', gap: 7 }}>
                        <input
                          type="checkbox"
                          checked={p.audioSyncEnabled}
                          onChange={(e) => onTogglePeerAudioSync(p.peerId, e.target.checked)}
                        />
                        <span>
                          <strong>{p.deviceName}</strong>{' '}
                          <span style={{ color: 'var(--ink-muted)' }}>#{p.displaySlot}</span>
                        </span>
                      </div>
                      <span
                        style={{
                          fontFamily: 'var(--font-mono)',
                          fontSize: 11,
                          color: p.audioSyncLagSkipped ? '#EF4444' : pct >= 100 ? 'var(--accent)' : 'var(--ink-secondary)',
                          fontWeight: p.audioSyncLagSkipped ? 700 : 500,
                          display: 'inline-flex',
                          alignItems: 'center',
                          gap: 4,
                        }}
                      >
                        {!p.audioSyncLagSkipped && pct >= 100 && <CheckCircle2 size={12} />}
                        {p.audioSyncLagSkipped
                          ? 'Quá lag · Bỏ qua'
                          : typeof p.audioSyncErrorUs === 'number' && Math.abs(p.audioSyncErrorUs) > 0
                            ? `${p.audioSyncErrorUs >= 0 ? '+' : ''}${p.audioSyncErrorUs}µs · ${p.audioSyncSkewPpm || 0}ppm`
                            : currentTrack
                              ? pct >= 100
                                ? t.cachedSynced
                                : `Cache ${pct}%`
                              : 'Ready'}
                      </span>
                    </div>
                  );
                })}
              </div>
            )}
          </div>

          {/* Full Multi-Device Hardware Volume Mixer (Windows Host + EVERY connected device!) */}
          <DeviceVolumePanel
            hostName={hostName || 'Windows PC'}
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
            onRetryPeerSync={onRetryPeerSync}
            title={t.sourceVolumeLabel}
          />

          {/* Live System Audio Bridge */}
          <div className="bridge-card" style={{ gap: 10 }}>
            <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 8, fontSize: 12.5, fontWeight: 600 }}>
                <Radio size={14} color="var(--accent)" />
                <span>{t.liveAudioBridge}</span>
              </div>
              <span style={{ fontSize: 11, color: 'var(--ink-muted)' }}>Multi-Peer</span>
            </div>
            <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 8 }}>
              <button
                className={`btn-pill ${liveBridgeDirection === 'win_to_android' ? 'btn-accent' : 'btn-dark'}`}
                style={{ height: 34, fontSize: 11.5 }}
                disabled={!peer}
                onClick={() => onToggleLiveBridge('win_to_android')}
              >
                {liveBridgeDirection === 'win_to_android' ? t.stopPcAudio : t.pcAudioAllPeers}
              </button>
              <button
                className={`btn-pill ${liveBridgeDirection === 'android_to_win' ? 'btn-accent' : 'btn-light'}`}
                style={{ height: 34, fontSize: 11.5 }}
                disabled={!peer}
                onClick={() => onToggleLiveBridge('android_to_win')}
              >
                {liveBridgeDirection === 'android_to_win' ? t.stopAndroidAudio : t.androidAudioToPc}
              </button>
            </div>
            <button
              className="btn-pill btn-light"
              style={{ height: 32, fontSize: 11.5, width: '100%' }}
              onClick={() => {
                if (liveBridgeDirection !== 'win_to_android' && peer) {
                  onToggleLiveBridge('win_to_android');
                }
                void window.duo?.minimizeWindow?.();
              }}
              title="Thu nhỏ xuống khay hệ thống và tiếp tục phát âm thanh từ bất kỳ ứng dụng nào trên máy"
            >
              <span>Chạy nền & Stream mọi ứng dụng</span>
            </button>
          </div>
        </div>

        {/* Center (largest panel): Collapsible 2D Spatial Speaker Arrangement & Host Mic Calibration */}
        {showSpatial && spatialConfig && onChangeSpatialConfig && onResetSpatialLayout && onResetSpatialMicCalibration && (
          <div className="music-spatial-col">
            <SpatialSpeakerArrangement
              devices={spatialDevices || []}
              config={spatialConfig}
              onChangeConfig={onChangeSpatialConfig}
              onResetLayout={onResetSpatialLayout}
              onResetMicCalibration={onResetSpatialMicCalibration}
              onRefreshMics={onRefreshMics}
              onRunCalibration={onRunSpatialCalibration}
              onRunVerification={onRunSpatialVerification}
              calibrationState={spatialCalibrationState}
              allVolumePct={avgAllVolPct}
              onWheelAllVolume={(pct) => onSetAllVolumes(pct)}
              getSpeakerVolumePct={(deviceId, isHost) => {
                if (isHost) return sourceWinMuted ? 0 : sourceWinVolume;
                const pv = peerVolumes[deviceId];
                const pObj = peers.find((x) => x.peerId === deviceId);
                const m = pv ? pv.muted : Boolean(pObj?.volumeMuted);
                return m ? 0 : (pv ? pv.level : (pObj?.volumeLevel ?? 80));
              }}
              onWheelSpeakerVolume={(deviceId, isHost, nextPct) => {
                if (isHost) onSetSourceWinVolume(nextPct);
                else onSetPeerVolume(deviceId, nextPct);
              }}
            />
          </div>
        )}

        {/* Right: Unified Hi-Res Music Library (DSD, FLAC, WAV, ALAC, AIFF, MP3, ...) */}
        <div className="library-card">
          <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
            <div className="segmented">
              <button className={tab === 'windows' ? 'active' : ''} onClick={() => setTab('windows')}>
                Windows ({windowsTracks.length})
              </button>
              <button className={tab === 'android' ? 'active' : ''} onClick={() => setTab('android')}>
                Android ({androidTracks.length})
              </button>
            </div>

            <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
              {tab === 'windows' && (
                <>
                  <button
                    className="btn-pill btn-light"
                    style={{ height: 32, padding: '0 12px', fontSize: 11.5 }}
                    onClick={onAddMusicFolder}
                  >
                    <FolderPlus size={13} />
                    <span>{t.folderBtn}</span>
                  </button>
                  <button
                    className="btn-pill btn-light"
                    style={{ height: 32, padding: '0 12px', fontSize: 11.5 }}
                    onClick={onAddMusicFiles}
                  >
                    <Plus size={13} />
                    <span>{t.filesBtn}</span>
                  </button>
                  <button className="win-btn" onClick={onRescanMusic} title="Rescan Library">
                    <RefreshCw size={13} />
                  </button>
                </>
              )}
            </div>
          </div>

          <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
            <div style={{ position: 'relative', display: 'flex', alignItems: 'center' }}>
              <Search
                size={13}
                color="var(--ink-muted)"
                style={{ position: 'absolute', left: 11, pointerEvents: 'none' }}
              />
              <input
                className="minimal-input"
                style={{ width: '100%', paddingLeft: 32, paddingRight: query ? 30 : 12 }}
                placeholder={t.filterTracksPlaceholder || 'Tìm bài hát, nghệ sĩ, album, định dạng...'}
                value={query}
                onChange={(e) => setQuery(e.target.value)}
              />
              {query && (
                <button
                  type="button"
                  onClick={() => setQuery('')}
                  title="Xóa tìm kiếm"
                  style={{
                    position: 'absolute',
                    right: 8,
                    border: 'none',
                    background: 'transparent',
                    color: 'var(--ink-muted)',
                    cursor: 'pointer',
                    padding: 2,
                    display: 'inline-flex',
                  }}
                >
                  <X size={13} />
                </button>
              )}
            </div>

            <div style={{ display: 'flex', alignItems: 'center', gap: 6, flexWrap: 'wrap' }}>
              <span style={{ fontSize: 10.5, color: 'var(--ink-muted)', fontWeight: 600 }}>Sắp xếp:</span>
              {([
                { key: 'quality', label: 'Chất lượng' },
                { key: 'name', label: 'Name' },
                { key: 'size', label: 'Size' },
                { key: 'album', label: 'Album' },
              ] as Array<{ key: MusicSortKey; label: string }>).map((opt) => {
                const active = sortBy === opt.key;
                return (
                  <button
                    key={opt.key}
                    type="button"
                    className={`btn-pill ${active ? 'btn-accent' : 'btn-light'}`}
                    style={{ height: 24, padding: '0 9px', fontSize: 10.5, gap: 4 }}
                    onClick={() => handleSortClick(opt.key)}
                  >
                    <span>{opt.label}</span>
                    {active && (sortAsc ? <ArrowUp size={10} /> : <ArrowDown size={10} />)}
                  </button>
                );
              })}
            </div>
          </div>

          <div className="track-list">
            {filtered.length === 0 ? (
              <div
                style={{
                  flex: 1,
                  display: 'flex',
                  flexDirection: 'column',
                  alignItems: 'center',
                  justifyContent: 'center',
                  color: 'var(--ink-muted)',
                  gap: 10,
                  padding: 36,
                  textAlign: 'center',
                  fontSize: 13,
                }}
              >
                <Music size={24} strokeWidth={1.4} />
                <span>
                  {tab === 'windows' ? t.noTracksWin : t.noTracksAnd}
                </span>
              </div>
            ) : (
              filtered.map((track, idx) => {
                const active = currentTrack?.id === track.id && currentTrack?.source === track.source;
                return (
                  <div
                    key={`${track.source}:${track.id}`}
                    className={`track-row ${active ? 'active' : ''}`}
                    onClick={() => onPlayTrack(track)}
                  >
                    <div style={{ display: 'flex', alignItems: 'center', gap: 12, minWidth: 0 }}>
                      <span
                        style={{
                          width: 24,
                          fontSize: 11,
                          fontVariantNumeric: 'tabular-nums',
                          color: active ? 'var(--accent)' : 'var(--ink-muted)',
                        }}
                      >
                        {(idx + 1).toString().padStart(2, '0')}
                      </span>
                      <div style={{ minWidth: 0 }}>
                        <div
                          style={{
                            fontSize: 13,
                            fontWeight: 600,
                            overflow: 'hidden',
                            textOverflow: 'ellipsis',
                            whiteSpace: 'nowrap',
                          }}
                        >
                          {track.title}
                        </div>
                        <div className="track-sub">{track.artist}</div>
                      </div>
                    </div>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexShrink: 0 }}>
                      <span
                        style={{
                          fontSize: 10.5,
                          fontFamily: 'var(--font-mono)',
                          fontWeight: track.isDsd || track.isLossless ? 600 : 400,
                          padding: '3px 8px',
                          borderRadius: 999,
                          background: track.isDsd
                            ? 'rgba(217,93,36,0.16)'
                            : active
                              ? 'rgba(255,255,255,0.12)'
                              : 'var(--bg-canvas)',
                          color: track.isDsd ? 'var(--accent)' : active ? '#FFFFFF' : 'var(--ink-secondary)',
                          display: 'inline-flex',
                          alignItems: 'center',
                          gap: 4,
                        }}
                      >
                        {track.isDsd && <Disc3 size={11} />}
                        {track.formatBadge || track.ext.replace('.', '').toUpperCase()}
                      </span>
                    </div>
                  </div>
                );
              })
            )}
          </div>
        </div>
      </div>

      {/* Offline Multi-room Audio Modal (visible when triggered offline: Bluetooth Auracast + HotspotAudio) */}
      {showOfflineMultiroomModal && (
        <div
          style={{
            position: 'fixed',
            inset: 0,
            zIndex: 99980,
            background: 'rgba(0,0,0,0.68)',
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'center',
            padding: 20,
          }}
          onClick={() => setShowOfflineMultiroomModal(false)}
        >
          <div
            style={{
              width: 560,
              maxWidth: '100%',
              maxHeight: '90vh',
              overflowY: 'auto',
              background: '#161619',
              color: '#FFFFFF',
              border: '1px solid #35353D',
              borderRadius: 20,
              padding: 20,
              boxShadow: '0 24px 60px rgba(0,0,0,0.55)',
              display: 'flex',
              flexDirection: 'column',
              gap: 14,
            }}
            onClick={(e) => e.stopPropagation()}
          >
            <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10 }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
                <div
                  style={{
                    width: 34,
                    height: 34,
                    borderRadius: 10,
                    background: '#D95D24',
                    color: '#0B0B0B',
                    display: 'grid',
                    placeItems: 'center',
                  }}
                >
                  <Radio size={17} />
                </div>
                <div>
                  <div style={{ fontSize: 15, fontWeight: 700, color: '#FFFFFF' }}>
                    Phát nhạc đa phòng offline
                  </div>
                  <div style={{ fontSize: 11.5, color: '#B0B0BA' }}>
                    Hoạt động không cần Internet, Wi-Fi, 4G/5G hay mạng dây
                  </div>
                </div>
              </div>
              <button
                type="button"
                className="icon-btn"
                onClick={() => setShowOfflineMultiroomModal(false)}
                style={{ width: 32, height: 32, color: '#FFFFFF', background: '#26262C' }}
                title="Đóng"
              >
                <X size={15} />
              </button>
            </div>

            {/* 2 Mode Selector Tabs */}
            <div
              style={{
                display: 'grid',
                gridTemplateColumns: '1fr 1fr',
                gap: 8,
                padding: 4,
                borderRadius: 12,
                background: '#0F0F12',
                border: '1px solid #2A2A32',
              }}
            >
              <button
                type="button"
                onClick={() => setOfflineModeTab('hotspot')}
                style={{
                  border: 'none',
                  borderRadius: 9,
                  padding: '9px 12px',
                  fontSize: 12.5,
                  fontWeight: 700,
                  cursor: 'pointer',
                  display: 'inline-flex',
                  alignItems: 'center',
                  justifyContent: 'center',
                  gap: 6,
                  background: offlineModeTab === 'hotspot' ? '#D95D24' : 'transparent',
                  color: offlineModeTab === 'hotspot' ? '#0B0B0B' : '#FFFFFF',
                }}
              >
                <Wifi size={14} />
                HotspotAudio
              </button>
              <button
                type="button"
                onClick={() => setOfflineModeTab('auracast')}
                style={{
                  border: 'none',
                  borderRadius: 9,
                  padding: '9px 12px',
                  fontSize: 12.5,
                  fontWeight: 700,
                  cursor: 'pointer',
                  display: 'inline-flex',
                  alignItems: 'center',
                  justifyContent: 'center',
                  gap: 6,
                  background: offlineModeTab === 'auracast' ? '#D95D24' : 'transparent',
                  color: offlineModeTab === 'auracast' ? '#0B0B0B' : '#FFFFFF',
                }}
              >
                <Bluetooth size={14} />
                Bluetooth Auracast (LE Audio)
              </button>
            </div>

            {offlineModeTab === 'hotspot' ? (
              <div
                style={{
                  background: '#1E1E24',
                  border: '1px solid #2E2E37',
                  borderRadius: 14,
                  padding: 14,
                  display: 'flex',
                  flexDirection: 'column',
                  gap: 12,
                }}
              >
                <div style={{ fontSize: 12.5, color: '#E4E4EA', lineHeight: 1.5 }}>
                  <strong>HotspotAudio</strong> tạo điểm phát Wi-Fi cục bộ (<em>HotspotSync</em>) ngay trên máy này để các thiết bị DUO khác kết nối và phát nhạc đồng bộ <strong>y hệt mục Truyền âm thanh</strong> (hỗ trợ Hi-Res PTP, Bố trí loa 2D và nút <strong>All Sync</strong>).
                </div>

                {softAp?.active ? (
                  <div
                    style={{
                      display: 'flex',
                      gap: 14,
                      alignItems: 'center',
                      flexWrap: 'wrap',
                      background: '#121216',
                      border: '1px solid rgba(217,93,36,0.55)',
                      borderRadius: 12,
                      padding: 12,
                    }}
                  >
                    {softAp.wifiQrDataUrl && (
                      <div style={{ background: '#FFFFFF', padding: 8, borderRadius: 10, flexShrink: 0 }}>
                        <img
                          src={softAp.wifiQrDataUrl}
                          alt="Wi-Fi QR HotspotAudio"
                          style={{ width: 124, height: 124, display: 'block' }}
                        />
                      </div>
                    )}
                    <div style={{ flex: 1, minWidth: 200, display: 'flex', flexDirection: 'column', gap: 6, fontSize: 12.5 }}>
                      <div style={{ display: 'inline-flex', alignItems: 'center', gap: 6, color: '#4ADE80', fontWeight: 700 }}>
                        <CheckCircle2 size={14} />
                        HotspotAudio đang phát
                      </div>
                      <div>
                        <span style={{ color: '#A0A0AA' }}>Tên Wi-Fi (SSID): </span>
                        <strong style={{ fontFamily: 'var(--font-mono)', color: '#FFFFFF' }}>{softAp.ssid}</strong>
                      </div>
                      <div>
                        <span style={{ color: '#A0A0AA' }}>Mật khẩu: </span>
                        <strong style={{ fontFamily: 'var(--font-mono)', color: '#FFFFFF' }}>{softAp.password}</strong>
                      </div>
                      <div>
                        <span style={{ color: '#A0A0AA' }}>Địa chỉ Host: </span>
                        <strong style={{ fontFamily: 'var(--font-mono)', color: '#FFFFFF' }}>{softAp.hostIp}:19840</strong>
                      </div>
                      <div style={{ fontSize: 11, color: '#A0A0AA' }}>
                        Quét mã QR hoặc kết nối Wi-Fi trên các thiết bị khác rồi chọn phát nhạc ngay tại DUO.
                      </div>
                    </div>
                  </div>
                ) : (
                  <div style={{ fontSize: 12, color: '#A6A6B2' }}>
                    {softAp?.error
                      ? `Lỗi Hotspot: ${softAp.error}`
                      : 'Nhấn nút bên dưới để tự động bật HotspotAudio (HotspotSync) trên thiết bị Host này.'}
                  </div>
                )}

                <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'flex-end', gap: 8 }}>
                  {softAp?.active ? (
                    <button
                      type="button"
                      className="btn-pill btn-dark"
                      style={{ height: 34, padding: '0 14px', fontSize: 12.5 }}
                      onClick={() => void onStopSoftAp?.()}
                    >
                      Tắt HotspotAudio
                    </button>
                  ) : (
                    <button
                      type="button"
                      className="btn-pill btn-accent"
                      style={{ height: 34, padding: '0 16px', fontSize: 12.5, fontWeight: 700, color: '#0B0B0B' }}
                      onClick={() => void onStartSoftAp?.()}
                    >
                      <Wifi size={14} />
                      Bật HotspotAudio (HotspotSync)
                    </button>
                  )}
                </div>
              </div>
            ) : (
              <div
                style={{
                  background: '#1E1E24',
                  border: '1px solid #2E2E37',
                  borderRadius: 14,
                  padding: 14,
                  display: 'flex',
                  flexDirection: 'column',
                  gap: 12,
                }}
              >
                <div style={{ fontSize: 12.5, color: '#E4E4EA', lineHeight: 1.55 }}>
                  <strong>Bluetooth Auracast (LE Audio)</strong> cho phép thiết bị đời mới (Bluetooth 5.2+ LE Audio Broadcast) phát sóng âm thanh tới <strong>không giới hạn</strong> tai nghe, loa hoặc điện thoại hỗ trợ Auracast cùng lúc mà không cần mạng Wi-Fi hay ghép đôi từng chiếc.
                </div>
                <div
                  style={{
                    background: '#121216',
                    border: '1px solid #2A2A32',
                    borderRadius: 10,
                    padding: 10,
                    fontSize: 11.5,
                    color: '#C0C0CA',
                    lineHeight: 1.5,
                  }}
                >
                  • Trên Windows 11 (24H2+ có card Bluetooth LE Audio): mở <strong>Bluetooth &amp; devices → Audio / LE Audio Broadcast</strong> để phát sóng Auracast.<br />
                  • Các thiết bị nhận hỗ trợ Auracast chỉ cần mở danh sách sóng Auracast (Audio Sharing) để nghe chung tức thì.
                </div>
                <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'flex-end', gap: 8 }}>
                  <button
                    type="button"
                    className="btn-pill btn-accent"
                    style={{ height: 34, padding: '0 16px', fontSize: 12.5, fontWeight: 700, color: '#0B0B0B' }}
                    onClick={() => onOpenBluetoothAudioSettings?.()}
                  >
                    <Bluetooth size={14} />
                    Mở cài đặt Bluetooth Auracast (LE Audio)
                  </button>
                </div>
              </div>
            )}
          </div>
        </div>
      )}
    </div>
  );
};
