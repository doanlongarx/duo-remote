import React from 'react';
import { Check, Laptop, Smartphone, Volume2, VolumeX } from 'lucide-react';
import { PeerInfo } from '../types';

export interface PeerVolumeMap {
  [peerId: string]: { level: number; muted: boolean };
}

interface DeviceVolumePanelProps {
  hostName: string;
  sourceWinVolume: number;
  sourceWinMuted: boolean;
  peers: PeerInfo[];
  peerVolumes: PeerVolumeMap;
  syncAllVolumes: boolean;
  onToggleSyncAll: (sync: boolean) => void;
  onSetSourceWinVolume: (pct: number) => void;
  onToggleSourceWinMute: () => void;
  onSetPeerVolume: (peerId: string, pct: number) => void;
  onTogglePeerMute: (peerId: string) => void;
  onSetAllVolumes: (pct: number) => void;
  onToggleAllMute: (muted: boolean) => void;
  onRetryPeerSync?: (peerId: string) => void;
  title?: string;
  compact?: boolean;
}

/**
 * Reusable Multi-Device Hardware Volume Mixer:
 * - Shows #1 Windows Host + EVERY connected secondary device (#2, #3, #4, ...)
 * - Each device has its own Mute/Unmute toggle + 0-100% volume slider
 * - "Tích toàn bộ" (Sync All) links all sliders & mute toggles together so dragging one adjusts every device simultaneously!
 */
export const DeviceVolumePanel: React.FC<DeviceVolumePanelProps> = ({
  hostName,
  sourceWinVolume,
  sourceWinMuted,
  peers,
  peerVolumes,
  syncAllVolumes,
  onToggleSyncAll,
  onSetSourceWinVolume,
  onToggleSourceWinMute,
  onSetPeerVolume,
  onTogglePeerMute,
  onSetAllVolumes,
  onToggleAllMute,
  onRetryPeerSync,
  title = 'Âm lượng thiết bị (Hệ thống)',
  compact = false,
}) => {
  const sortedPeers = [...peers].sort((a, b) => (a.displaySlot || 2) - (b.displaySlot || 2));
  const allMuted =
    sourceWinMuted &&
    sortedPeers.every((p) => {
      const pv = peerVolumes[p.peerId];
      return pv ? pv.muted : Boolean(p.volumeMuted);
    });

  return (
    <div
      className="bridge-card"
      style={{
        gap: compact ? 8 : 10,
        padding: compact ? '12px 14px' : undefined,
      }}
    >
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10, flexWrap: 'wrap' }}>
        <div style={{ display: 'flex', alignItems: 'center', gap: 7, fontSize: 12.5, fontWeight: 600 }}>
          <Volume2 size={14} color="var(--accent)" />
          <span>{title}</span>
          <span style={{ fontSize: 11, color: 'var(--ink-muted)', fontWeight: 500 }}>
            ({1 + sortedPeers.length} thiết bị)
          </span>
        </div>

        <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
          <button
            type="button"
            className="btn-pill btn-light"
            style={{
              height: 26,
              padding: '0 10px',
              fontSize: 11,
              gap: 6,
              borderColor: syncAllVolumes ? '#D95D24' : undefined,
              background: syncAllVolumes ? 'rgba(217, 93, 36, 0.14)' : undefined,
              color: syncAllVolumes ? '#D95D24' : undefined,
              fontWeight: 600,
            }}
            onClick={() => onToggleSyncAll(!syncAllVolumes)}
            title="Tích toàn bộ để kéo tăng giảm hoặc tắt âm thanh tất cả thiết bị cùng lúc"
          >
            <span
              style={{
                width: 14,
                height: 14,
                borderRadius: 4,
                background: syncAllVolumes ? '#D95D24' : 'transparent',
                border: syncAllVolumes ? '1px solid #D95D24' : '1px solid var(--ink-muted)',
                display: 'inline-flex',
                alignItems: 'center',
                justifyContent: 'center',
                color: '#FFFFFF',
                flexShrink: 0,
              }}
            >
              {syncAllVolumes && <Check size={10} strokeWidth={3} />}
            </span>
            <span>Tích toàn bộ</span>
          </button>

          {syncAllVolumes && (
            <button
              type="button"
              className="btn-pill btn-light"
              style={{
                height: 26,
                padding: '0 10px',
                fontSize: 11,
                gap: 5,
                background: allMuted ? '#D95D24' : undefined,
                borderColor: allMuted ? '#D95D24' : undefined,
                color: allMuted ? '#FFFFFF' : undefined,
              }}
              onClick={() => onToggleAllMute(!allMuted)}
              title="Tắt/Bật tiếng tất cả thiết bị cùng lúc"
            >
              {allMuted ? <VolumeX size={12} /> : <Volume2 size={12} />}
              <span>{allMuted ? 'Bật tất cả' : 'Tắt tất cả'}</span>
            </button>
          )}
        </div>
      </div>

      {/* #1 Windows Host Volume Row */}
      <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
        <button
          type="button"
          className="win-btn"
          style={{
            width: 28,
            height: 28,
            border: '1px solid var(--border-hairline)',
            background: sourceWinMuted ? '#D95D24' : undefined,
            color: sourceWinMuted ? '#FFFFFF' : undefined,
            flexShrink: 0,
          }}
          onClick={() => {
            if (syncAllVolumes) onToggleAllMute(!allMuted);
            else onToggleSourceWinMute();
          }}
          title={sourceWinMuted ? 'Bật tiếng Windows' : 'Tắt tiếng Windows'}
        >
          {sourceWinMuted ? <VolumeX size={13} /> : <Volume2 size={13} />}
        </button>
        <span
          style={{
            width: 24,
            textAlign: 'center',
            fontSize: 11,
            fontWeight: 700,
            color: 'var(--accent)',
            flexShrink: 0,
          }}
        >
          #1
        </span>
        <Laptop size={13} color="var(--ink-secondary)" style={{ flexShrink: 0 }} />
        <span
          style={{
            fontSize: 11.5,
            color: 'var(--ink-primary)',
            fontWeight: 600,
            minWidth: 110,
            maxWidth: 150,
            overflow: 'hidden',
            textOverflow: 'ellipsis',
            whiteSpace: 'nowrap',
          }}
          title={hostName}
        >
          {hostName || 'Windows PC'}
        </span>
        <input
          type="range"
          className="duo-slider"
          style={{ flex: 1, minWidth: 80 }}
          min={0}
          max={100}
          step={1}
          value={sourceWinMuted ? 0 : sourceWinVolume}
          onChange={(e) => {
            const v = Number(e.target.value);
            if (syncAllVolumes) onSetAllVolumes(v);
            else onSetSourceWinVolume(v);
          }}
        />
        <span
          style={{
            fontSize: 11,
            fontFamily: 'var(--font-mono)',
            minWidth: 38,
            textAlign: 'right',
            color: sourceWinMuted ? '#D95D24' : 'var(--ink-secondary)',
            fontWeight: 600,
          }}
        >
          {sourceWinMuted ? 'MUTE' : `${sourceWinVolume}%`}
        </span>
      </div>

      {/* #2..#N Every Connected Secondary Device Row */}
      {sortedPeers.map((p) => {
        const pv = peerVolumes[p.peerId];
        const lvl = pv ? pv.level : (p.volumeLevel ?? 80);
        const muted = pv ? pv.muted : Boolean(p.volumeMuted);
        const isWin = p.os === 'windows';
        const lagSkipped = Boolean(p.audioSyncLagSkipped);
        return (
          <div
            key={p.peerId}
            style={{
              display: 'flex',
              alignItems: 'center',
              gap: 8,
              padding: lagSkipped ? '4px 6px' : undefined,
              borderRadius: lagSkipped ? 10 : undefined,
              background: lagSkipped ? 'rgba(239, 68, 68, 0.12)' : undefined,
              border: lagSkipped ? '1px solid rgba(239, 68, 68, 0.45)' : '1px solid transparent',
            }}
            title={lagSkipped ? `Thiết bị quá lag, tạm bỏ qua khỏi đồng bộ (${p.audioSyncLagReason || 'timeout'})` : undefined}
          >
            <button
              type="button"
              className="win-btn"
              style={{
                width: 28,
                height: 28,
                border: lagSkipped ? '1px solid rgba(239, 68, 68, 0.55)' : '1px solid var(--border-hairline)',
                background: lagSkipped ? '#EF4444' : muted ? '#D95D24' : undefined,
                color: lagSkipped || muted ? '#FFFFFF' : undefined,
                flexShrink: 0,
              }}
              onClick={() => {
                if (syncAllVolumes) onToggleAllMute(!allMuted);
                else onTogglePeerMute(p.peerId);
              }}
              title={muted ? `Bật tiếng ${p.deviceName}` : `Tắt tiếng ${p.deviceName}`}
            >
              {muted || lagSkipped ? <VolumeX size={13} /> : <Volume2 size={13} />}
            </button>
            <span
              style={{
                width: 24,
                textAlign: 'center',
                fontSize: 11,
                fontWeight: 700,
                color: lagSkipped ? '#EF4444' : 'var(--accent)',
                flexShrink: 0,
              }}
            >
              #{p.displaySlot}
            </span>
            {isWin ? (
              <Laptop size={13} color={lagSkipped ? '#EF4444' : 'var(--ink-secondary)'} style={{ flexShrink: 0 }} />
            ) : (
              <Smartphone size={13} color={lagSkipped ? '#EF4444' : '#D95D24'} style={{ flexShrink: 0 }} />
            )}
            <span
              style={{
                fontSize: 11.5,
                color: lagSkipped ? '#EF4444' : 'var(--ink-primary)',
                fontWeight: lagSkipped ? 700 : 500,
                minWidth: 110,
                maxWidth: 150,
                overflow: 'hidden',
                textOverflow: 'ellipsis',
                whiteSpace: 'nowrap',
              }}
              title={`${p.deviceName} (${p.remoteIp})`}
            >
              {p.deviceName}
            </span>
            <input
              type="range"
              className="duo-slider"
              style={{ flex: 1, minWidth: 80, accentColor: lagSkipped ? '#EF4444' : undefined }}
              min={0}
              max={100}
              step={1}
              value={muted ? 0 : lvl}
              onChange={(e) => {
                const v = Number(e.target.value);
                if (syncAllVolumes) onSetAllVolumes(v);
                else onSetPeerVolume(p.peerId, v);
              }}
            />
            {lagSkipped && (
              <button
                type="button"
                onClick={() => onRetryPeerSync?.(p.peerId)}
                style={{
                  height: 20,
                  padding: '0 7px',
                  borderRadius: 99,
                  border: '1px solid rgba(239, 68, 68, 0.55)',
                  background: '#EF4444',
                  color: '#FFFFFF',
                  fontSize: 9.5,
                  fontWeight: 700,
                  cursor: 'pointer',
                  flexShrink: 0,
                  whiteSpace: 'nowrap',
                }}
                title="Bấm để đồng bộ lại thiết bị này"
              >
                LAG · Thử lại
              </button>
            )}
            <span
              style={{
                fontSize: 11,
                fontFamily: 'var(--font-mono)',
                minWidth: 38,
                textAlign: 'right',
                color: lagSkipped ? '#EF4444' : muted ? '#D95D24' : 'var(--ink-secondary)',
                fontWeight: 600,
              }}
            >
              {muted ? 'MUTE' : `${lvl}%`}
            </span>
          </div>
        );
      })}
    </div>
  );
};
