import React, { useMemo, useState } from 'react';
import {
  ArrowDown,
  ArrowUp,
  CheckCircle2,
  Disc3,
  FolderPlus,
  HardDriveDownload,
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
  X,
} from 'lucide-react';
import { DuoStrings } from '../i18n';
import { SyncMusicTelemetry } from '../codecs/syncMusicEngine';
import { AudioOutputTarget, AudioQualityMode, MusicTrack, PeerInfo, SpatialAudioConfig } from '../types';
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
}) => {
  const [tab, setTab] = useState<'windows' | 'android'>('windows');
  const [showSpatial, setShowSpatial] = useState(true);
  const [query, setQuery] = useState('');
  const [sortBy, setSortBy] = useState<MusicSortKey>('quality');
  const [sortAsc, setSortAsc] = useState(false);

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

              <div style={{ display: 'flex', alignItems: 'center', gap: 8, width: '78%' }}>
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
    </div>
  );
};
