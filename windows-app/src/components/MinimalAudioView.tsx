import React, { useMemo, useState } from 'react';
import {
  Laptop,
  ListMusic,
  Music2,
  Pause,
  Play,
  Radio,
  SkipBack,
  SkipForward,
  Smartphone,
  Speaker,
  Tablet,
  Tv,
  Volume2,
  VolumeX,
  X,
} from 'lucide-react';
import { LiveAudioDirection, MusicTrack, PeerInfo } from '../types';
import { classifyDeviceFormFactor } from '../utils/superDeviceEngine';

interface MinimalAudioViewProps {
  hostName: string;
  peers: PeerInfo[];
  windowsTracks: MusicTrack[];
  androidTracks: MusicTrack[];
  currentTrack: MusicTrack | null;
  isPlaying: boolean;
  sourceWinVolume: number;
  sourceWinMuted: boolean;
  peerVolumes: Record<string, { volume: number; muted: boolean }>;
  liveBridgeDirection: LiveAudioDirection;
  onPlayTrack: (track: MusicTrack) => void;
  onTogglePlay: () => void;
  onNext: () => void;
  onPrev: () => void;
  onSetSourceWinVolume: (vol: number) => void;
  onToggleSourceWinMute: () => void;
  onSetPeerVolume: (peerId: string, vol: number) => void;
  onTogglePeerMute: (peerId: string) => void;
  onTogglePeerAudioSync: (peerId: string, enabled: boolean) => void;
  onToggleLiveBridge: (dir: LiveAudioDirection) => void;
}

export const MinimalAudioView: React.FC<MinimalAudioViewProps> = ({
  hostName,
  peers,
  windowsTracks,
  androidTracks,
  currentTrack,
  isPlaying,
  sourceWinVolume,
  sourceWinMuted,
  peerVolumes,
  liveBridgeDirection,
  onPlayTrack,
  onTogglePlay,
  onNext,
  onPrev,
  onSetSourceWinVolume,
  onToggleSourceWinMute,
  onSetPeerVolume,
  onTogglePeerMute,
  onTogglePeerAudioSync,
  onToggleLiveBridge,
}) => {
  const [selectedVolumeId, setSelectedVolumeId] = useState<string | null>(null);
  const [tracksOpen, setTracksOpen] = useState(false);

  const allTracks = useMemo(() => [...windowsTracks, ...androidTracks], [windowsTracks, androidTracks]);
  const isLiveAppMode = liveBridgeDirection !== 'off';
  const activeSpeakers = peers.filter((p) => p.audioSyncEnabled !== false);
  const isAudioLive = isPlaying || isLiveAppMode;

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

  const selectedPeer = selectedVolumeId && selectedVolumeId !== 'host'
    ? peers.find((p) => p.peerId === selectedVolumeId) || null
    : null;

  return (
    <div
      className="duo-super-stage"
      style={{
        position: 'relative',
        width: '100%',
        height: '100%',
        display: 'flex',
        flexDirection: 'column',
        alignItems: 'center',
        justifyContent: 'center',
        overflow: 'hidden',
      }}
      onClick={() => setSelectedVolumeId(null)}
    >
      {/* Top compact audio mode switch (Thư viện <-> Mọi ứng dụng) */}
      <div
        style={{
          position: 'absolute',
          top: 14,
          left: '50%',
          transform: 'translateX(-50%)',
          display: 'inline-flex',
          gap: 4,
          padding: 3,
          borderRadius: 999,
          background: 'var(--bg-surface)',
          border: '1px solid var(--border-hairline)',
          zIndex: 10,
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
                padding: '6px 14px',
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

      {/* Warm terracotta orbital rings */}
      <div
        style={{
          position: 'relative',
          width: 480,
          height: 360,
          maxWidth: '92vw',
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'center',
          marginTop: -24,
        }}
      >
        {[170, 260, 350].map((d, i) => (
          <div
            key={d}
            style={{
              position: 'absolute',
              width: d,
              height: d,
              borderRadius: '50%',
              border: '1px solid var(--duo-super-ring)',
              background: i === 0 ? 'rgba(217, 93, 36, 0.08)' : i === 1 ? 'rgba(217, 93, 36, 0.035)' : 'none',
              pointerEvents: 'none',
            }}
          />
        ))}

        {/* Center Host Audio Orb */}
        <button
          type="button"
          className={`duo-super-center-orb ${isAudioLive ? 'has-connected' : ''}`}
          style={{
            position: 'relative',
            left: 'auto',
            top: 'auto',
            transform: 'none',
            width: 106,
            height: 106,
          }}
          title={isAudioLive ? 'Tạm dừng âm thanh' : 'Phát nhạc / Phát mọi ứng dụng'}
          onClick={(e) => {
            e.stopPropagation();
            if (isLiveAppMode) {
              onToggleLiveBridge('off');
            } else if (currentTrack) {
              onTogglePlay();
            } else if (allTracks.length > 0) {
              onPlayTrack(allTracks[0]);
            } else {
              onToggleLiveBridge('win_to_android');
            }
          }}
          onContextMenu={(e) => {
            e.preventDefault();
            e.stopPropagation();
            setSelectedVolumeId('host');
          }}
        >
          {isLiveAppMode ? (
            <Radio size={38} strokeWidth={1.9} />
          ) : isPlaying ? (
            <Pause size={38} strokeWidth={1.9} />
          ) : (
            <Play size={38} strokeWidth={1.9} style={{ marginLeft: 3 }} />
          )}
          {activeSpeakers.length > 0 && (
            <span
              style={{
                position: 'absolute',
                top: -2,
                right: -2,
                width: 24,
                height: 24,
                borderRadius: '50%',
                background: 'var(--bg-surface)',
                border: '1.5px solid var(--accent)',
                color: 'var(--accent)',
                fontSize: 11,
                fontWeight: 800,
                display: 'inline-flex',
                alignItems: 'center',
                justifyContent: 'center',
              }}
            >
              {activeSpeakers.length}
            </span>
          )}
        </button>

        <div
          style={{
            position: 'absolute',
            top: 'calc(50% + 66px)',
            fontSize: 12,
            fontWeight: 600,
            color: 'var(--ink-secondary)',
            maxWidth: 240,
            overflow: 'hidden',
            textOverflow: 'ellipsis',
            whiteSpace: 'nowrap',
            textAlign: 'center',
          }}
        >
          {isLiveAppMode ? 'Đang phát nền mọi ứng dụng' : currentTrack?.title || hostName}
        </div>

        {/* Surrounding Speaker Orbs */}
        {peers.map((p, idx) => {
          const angleDeg =
            peers.length === 1
              ? -90
              : peers.length === 2
                ? idx === 0
                  ? -145
                  : -35
                : -165 + (150 * idx) / Math.max(1, peers.length - 1);
          const rad = (angleDeg * Math.PI) / 180;
          const r = 132;
          const x = Math.cos(rad) * r;
          const y = Math.sin(rad) * r;
          const spActive = p.audioSyncEnabled !== false;
          const pv = peerVolumes[p.peerId] || { volume: 100, muted: false };

          return (
            <div
              key={p.peerId}
              style={{
                position: 'absolute',
                left: `calc(50% + ${Math.round(x)}px)`,
                top: `calc(50% + ${Math.round(y)}px)`,
                transform: 'translate(-50%, -50%)',
                display: 'flex',
                flexDirection: 'column',
                alignItems: 'center',
                gap: 5,
              }}
              onClick={(e) => e.stopPropagation()}
            >
              <button
                type="button"
                onClick={() => onTogglePeerAudioSync(p.peerId, !spActive)}
                onContextMenu={(e) => {
                  e.preventDefault();
                  setSelectedVolumeId(p.peerId);
                }}
                title={`${p.deviceName} · Nhấn để bật/tắt loa · Chuột phải chỉnh âm lượng độc lập`}
                style={{
                  position: 'relative',
                  width: 60,
                  height: 60,
                  borderRadius: '50%',
                  border: spActive ? '1.5px solid rgba(255,255,255,0.3)' : '1px solid var(--border-hairline)',
                  background: spActive
                    ? 'radial-gradient(circle at 35% 30%, #F0834A, #D95D24)'
                    : 'var(--bg-surface)',
                  color: spActive ? '#FFFFFF' : 'var(--ink-primary)',
                  display: 'inline-flex',
                  alignItems: 'center',
                  justifyContent: 'center',
                  cursor: 'pointer',
                  boxShadow: spActive ? '0 8px 22px rgba(217, 93, 36, 0.35)' : '0 6px 16px rgba(0,0,0,0.22)',
                }}
              >
                {renderFormIcon(p.deviceName, p.os, 24)}
                <span
                  style={{
                    position: 'absolute',
                    right: -1,
                    bottom: -1,
                    width: 12,
                    height: 12,
                    borderRadius: '50%',
                    background: spActive && !pv.muted ? '#22C55E' : '#8E8A82',
                    border: '2px solid var(--bg-canvas)',
                  }}
                />
              </button>
              <button
                type="button"
                onClick={() => setSelectedVolumeId(selectedVolumeId === p.peerId ? null : p.peerId)}
                style={{
                  border: 'none',
                  background: 'transparent',
                  color: 'var(--ink-primary)',
                  fontSize: 11.5,
                  fontWeight: 600,
                  cursor: 'pointer',
                  maxWidth: 110,
                  overflow: 'hidden',
                  textOverflow: 'ellipsis',
                  whiteSpace: 'nowrap',
                }}
              >
                {p.deviceName} · {pv.muted ? 'Tắt' : `${pv.volume}%`}
              </button>
            </div>
          );
        })}
      </div>

      {/* Floating Independent Per-Device Volume Pill */}
      {(selectedVolumeId === 'host' || selectedPeer) && (
        <div
          style={{
            position: 'absolute',
            bottom: 84,
            left: '50%',
            transform: 'translateX(-50%)',
            width: 340,
            maxWidth: '90vw',
            padding: '10px 14px',
            borderRadius: 18,
            background: 'var(--bg-surface)',
            border: '1px solid var(--border-hairline)',
            boxShadow: '0 14px 36px rgba(0,0,0,0.22)',
            display: 'flex',
            alignItems: 'center',
            gap: 10,
            zIndex: 20,
          }}
          onClick={(e) => e.stopPropagation()}
        >
          {selectedPeer ? (
            <>
              <button
                type="button"
                className="win-btn"
                onClick={() => onTogglePeerMute(selectedPeer.peerId)}
                title="Tắt/Bật tiếng loa này"
              >
                {(peerVolumes[selectedPeer.peerId]?.muted ?? false) ? (
                  <VolumeX size={15} color="var(--accent)" />
                ) : (
                  <Volume2 size={15} color="var(--accent)" />
                )}
              </button>
              <span style={{ fontSize: 11.5, fontWeight: 600, maxWidth: 96, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                {selectedPeer.deviceName}
              </span>
              <input
                type="range"
                min={0}
                max={100}
                value={peerVolumes[selectedPeer.peerId]?.volume ?? 100}
                onChange={(e) => onSetPeerVolume(selectedPeer.peerId, Number(e.target.value))}
                style={{ flex: 1, accentColor: '#D95D24' }}
              />
              <span style={{ fontSize: 11, fontWeight: 700, minWidth: 32, textAlign: 'right', color: 'var(--ink-secondary)' }}>
                {peerVolumes[selectedPeer.peerId]?.volume ?? 100}%
              </span>
            </>
          ) : (
            <>
              <button type="button" className="win-btn" onClick={onToggleSourceWinMute} title="Tắt/Bật tiếng loa Host (độc lập)">
                {sourceWinMuted ? <VolumeX size={15} color="var(--accent)" /> : <Volume2 size={15} color="var(--accent)" />}
              </button>
              <span style={{ fontSize: 11.5, fontWeight: 600 }}>Loa Host</span>
              <input
                type="range"
                min={0}
                max={100}
                value={sourceWinVolume}
                onChange={(e) => onSetSourceWinVolume(Number(e.target.value))}
                style={{ flex: 1, accentColor: '#D95D24' }}
              />
              <span style={{ fontSize: 11, fontWeight: 700, minWidth: 32, textAlign: 'right', color: 'var(--ink-secondary)' }}>
                {sourceWinVolume}%
              </span>
            </>
          )}
        </div>
      )}

      {/* Minimalist Floating Bottom Now-Playing Dock */}
      <div
        style={{
          position: 'absolute',
          bottom: 18,
          left: '50%',
          transform: 'translateX(-50%)',
          width: 480,
          maxWidth: '92vw',
          padding: '8px 14px',
          borderRadius: 999,
          background: 'var(--bg-surface)',
          border: '1px solid var(--border-hairline)',
          boxShadow: '0 12px 32px rgba(0,0,0,0.18)',
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'space-between',
          gap: 10,
          zIndex: 15,
        }}
        onClick={(e) => e.stopPropagation()}
      >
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
            <div style={{ fontSize: 10.5, color: 'var(--ink-muted)' }}>
              {activeSpeakers.length > 0 ? `${activeSpeakers.length} loa phụ đang phát` : 'Chạm loa để bật/tắt · Chuột phải chỉnh âm lượng'}
            </div>
          </div>
        </div>

        <div style={{ display: 'flex', alignItems: 'center', gap: 4 }}>
          <button type="button" className="win-btn" onClick={onPrev} title="Bài trước">
            <SkipBack size={15} />
          </button>
          <button
            type="button"
            onClick={() => {
              if (currentTrack) onTogglePlay();
              else if (allTracks.length > 0) onPlayTrack(allTracks[0]);
              else onToggleLiveBridge(isLiveAppMode ? 'off' : 'win_to_android');
            }}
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
          >
            {isPlaying ? <Pause size={16} /> : <Play size={16} style={{ marginLeft: 2 }} />}
          </button>
          <button type="button" className="win-btn" onClick={onNext} title="Bài tiếp">
            <SkipForward size={15} />
          </button>
          <button
            type="button"
            className="win-btn"
            style={{
              color: selectedVolumeId === 'host' ? 'var(--accent)' : 'var(--ink-secondary)',
            }}
            onClick={() => setSelectedVolumeId(selectedVolumeId === 'host' ? null : 'host')}
            title="Âm lượng loa Host (độc lập)"
          >
            {sourceWinMuted ? <VolumeX size={15} /> : <Volume2 size={15} />}
          </button>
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
            <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
              <div style={{ fontSize: 14.5, fontWeight: 700, color: 'var(--ink-primary)' }}>
                Thư viện âm thanh ({allTracks.length})
              </div>
              <button type="button" className="win-btn" onClick={() => setTracksOpen(false)}>
                <X size={15} />
              </button>
            </div>
            <div style={{ overflowY: 'auto', display: 'flex', flexDirection: 'column', gap: 6 }}>
              {allTracks.length === 0 ? (
                <div style={{ padding: 28, textAlign: 'center', fontSize: 12, color: 'var(--ink-muted)' }}>
                  Chưa có bài nhạc nào. Dùng chế độ “Mọi ứng dụng” để truyền âm thanh từ YouTube / Spotify.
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
