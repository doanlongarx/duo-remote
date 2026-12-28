import React, { useEffect, useRef, useState } from 'react';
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

  // Smooth jump-free drag + mouse-wheel speaker icon volume badge
  const [dragLevels, setDragLevels] = useState<Record<string, number>>({});
  const [holdAllLevel, setHoldAllLevel] = useState<number | null>(null);
  const holdAllTimerRef = useRef<number | null>(null);
  const throttleMapRef = useRef<Record<string, number>>({});
  const [wheelBadge, setWheelBadge] = useState<{ key: string; pct: number } | null>(null);
  const wheelBadgeTimerRef = useRef<number | null>(null);
  const wheelOptRef = useRef<Record<string, { pct: number; ts: number }>>({});

  useEffect(() => {
    return () => {
      if (holdAllTimerRef.current !== null) window.clearTimeout(holdAllTimerRef.current);
      if (wheelBadgeTimerRef.current !== null) window.clearTimeout(wheelBadgeTimerRef.current);
    };
  }, []);

  const dispatchAllSmooth = (pct: number, immediate: boolean) => {
    const clamped = Math.max(0, Math.min(100, Math.round(pct)));
    setHoldAllLevel(clamped);
    if (holdAllTimerRef.current !== null) window.clearTimeout(holdAllTimerRef.current);
    holdAllTimerRef.current = window.setTimeout(() => setHoldAllLevel(null), 950);
    const now = performance.now();
    if (immediate || now - (throttleMapRef.current.__all__ || 0) >= 75) {
      throttleMapRef.current.__all__ = now;
      onSetAllVolumes(clamped);
    }
  };

  const handleWheelOnSpeaker = (
    ev: React.WheelEvent,
    badgeKey: string,
    target: 'all' | 'host' | string,
    currentPct: number
  ) => {
    ev.preventDefault();
    ev.stopPropagation();
    const now = Date.now();
    const prev = wheelOptRef.current[target];
    const base = prev && now - prev.ts < 1200 ? prev.pct : currentPct;
    const next = Math.max(0, Math.min(100, Math.round(base + (ev.deltaY < 0 ? 4 : -4))));
    wheelOptRef.current[target] = { pct: next, ts: now };
    setWheelBadge({ key: badgeKey, pct: next });
    if (wheelBadgeTimerRef.current !== null) window.clearTimeout(wheelBadgeTimerRef.current);
    wheelBadgeTimerRef.current = window.setTimeout(() => setWheelBadge(null), 1100);

    if (target === 'all') dispatchAllSmooth(next, true);
    else if (target === 'host') onSetSourceWinVolume(next);
    else onSetPeerVolume(target, next);
  };

  const renderWheelBadge = (badgeKey: string) => {
    if (!wheelBadge || wheelBadge.key !== badgeKey) return null;
    return (
      <span
        style={{
          position: 'absolute',
          top: -24,
          left: '50%',
          transform: 'translateX(-50%)',
          padding: '2px 6px',
          borderRadius: 999,
          background: 'rgba(17, 17, 21, 0.94)',
          border: '1px solid rgba(217, 93, 36, 0.8)',
          color: '#FF8A4C',
          fontSize: 9.5,
          fontFamily: 'var(--font-mono)',
          fontWeight: 800,
          lineHeight: 1.2,
          whiteSpace: 'nowrap',
          pointerEvents: 'none',
          zIndex: 40,
        }}
      >
        {wheelBadge.pct}%
      </span>
    );
  };

  const avgAllPct = Math.round(
    [
      sourceWinMuted ? 0 : sourceWinVolume,
      ...sortedPeers.map((p) => {
        const pv = peerVolumes[p.peerId];
        const m = pv ? pv.muted : Boolean(p.volumeMuted);
        return m ? 0 : (pv ? pv.level : (p.volumeLevel ?? 80));
      }),
    ].reduce((a, b) => a + b, 0) / Math.max(1, 1 + sortedPeers.length)
  );
  const hostDisplayVal =
    dragLevels.__host__ ?? (syncAllVolumes && holdAllLevel !== null ? holdAllLevel : (sourceWinMuted ? 0 : sourceWinVolume));

  return (
    <div
      className="bridge-card"
      style={{
        gap: compact ? 8 : 10,
        padding: compact ? '12px 14px' : undefined,
      }}
    >
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10, flexWrap: 'wrap' }}>
        <div
          style={{ position: 'relative', display: 'flex', alignItems: 'center', gap: 7, fontSize: 12.5, fontWeight: 600 }}
          onWheel={(e) => handleWheelOnSpeaker(e, 'hdr-all', 'all', holdAllLevel ?? avgAllPct)}
          title="Lăn chuột trên biểu tượng loa để chỉnh âm lượng tổng thể"
        >
          {renderWheelBadge('hdr-all')}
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
            <div
              style={{ position: 'relative', display: 'inline-flex' }}
              onWheel={(e) => handleWheelOnSpeaker(e, 'btn-all', 'all', holdAllLevel ?? avgAllPct)}
            >
              {renderWheelBadge('btn-all')}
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
                title="Tắt/Bật tiếng tất cả thiết bị (lăn chuột chỉnh âm lượng tổng thể)"
              >
                {allMuted ? <VolumeX size={12} /> : <Volume2 size={12} />}
                <span>{allMuted ? 'Bật tất cả' : 'Tắt tất cả'}</span>
              </button>
            </div>
          )}
        </div>
      </div>

      {/* #1 Windows Host Volume Row */}
      <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
        <div
          style={{ position: 'relative', display: 'inline-flex', flexShrink: 0 }}
          onWheel={(e) => handleWheelOnSpeaker(e, 'row-host', syncAllVolumes ? 'all' : 'host', hostDisplayVal)}
        >
          {renderWheelBadge('row-host')}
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
            title={sourceWinMuted ? 'Bật tiếng Windows (lăn chuột chỉnh âm lượng)' : 'Tắt tiếng Windows (lăn chuột chỉnh âm lượng)'}
          >
            {sourceWinMuted ? <VolumeX size={13} /> : <Volume2 size={13} />}
          </button>
        </div>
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
          value={hostDisplayVal}
          onChange={(e) => {
            const v = Number(e.target.value);
            setDragLevels((prev) => ({ ...prev, __host__: v }));
            if (syncAllVolumes) {
              dispatchAllSmooth(v, false);
            } else {
              const now = performance.now();
              if (now - (throttleMapRef.current.__host__ || 0) >= 75) {
                throttleMapRef.current.__host__ = now;
                onSetSourceWinVolume(v);
              }
            }
          }}
          onPointerUp={(e) => {
            const v = Number((e.currentTarget as HTMLInputElement).value);
            if (syncAllVolumes) dispatchAllSmooth(v, true);
            else onSetSourceWinVolume(v);
            setDragLevels((prev) => {
              const next = { ...prev };
              delete next.__host__;
              return next;
            });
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
          {sourceWinMuted && hostDisplayVal === 0 ? 'MUTE' : `${hostDisplayVal}%`}
        </span>
      </div>

      {/* #2..#N Every Connected Secondary Device Row */}
      {sortedPeers.map((p) => {
        const pv = peerVolumes[p.peerId];
        const lvl = pv ? pv.level : (p.volumeLevel ?? 80);
        const muted = pv ? pv.muted : Boolean(p.volumeMuted);
        const isWin = p.os === 'windows';
        const lagSkipped = Boolean(p.audioSyncLagSkipped);
        const peerDisplayVal =
          dragLevels[p.peerId] ?? (syncAllVolumes && holdAllLevel !== null ? holdAllLevel : (muted ? 0 : lvl));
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
            <div
              style={{ position: 'relative', display: 'inline-flex', flexShrink: 0 }}
              onWheel={(e) => handleWheelOnSpeaker(e, `row-${p.peerId}`, syncAllVolumes ? 'all' : p.peerId, peerDisplayVal)}
            >
              {renderWheelBadge(`row-${p.peerId}`)}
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
                title={muted ? `Bật tiếng ${p.deviceName} (lăn chuột chỉnh âm lượng)` : `Tắt tiếng ${p.deviceName} (lăn chuột chỉnh âm lượng)`}
              >
                {muted || lagSkipped ? <VolumeX size={13} /> : <Volume2 size={13} />}
              </button>
            </div>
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
              value={peerDisplayVal}
              onChange={(e) => {
                const v = Number(e.target.value);
                setDragLevels((prev) => ({ ...prev, [p.peerId]: v }));
                if (syncAllVolumes) {
                  dispatchAllSmooth(v, false);
                } else {
                  const now = performance.now();
                  if (now - (throttleMapRef.current[p.peerId] || 0) >= 75) {
                    throttleMapRef.current[p.peerId] = now;
                    onSetPeerVolume(p.peerId, v);
                  }
                }
              }}
              onPointerUp={(e) => {
                const v = Number((e.currentTarget as HTMLInputElement).value);
                if (syncAllVolumes) dispatchAllSmooth(v, true);
                else onSetPeerVolume(p.peerId, v);
                setDragLevels((prev) => {
                  const next = { ...prev };
                  delete next[p.peerId];
                  return next;
                });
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
              {muted && peerDisplayVal === 0 ? 'MUTE' : `${peerDisplayVal}%`}
            </span>
          </div>
        );
      })}
    </div>
  );
};
