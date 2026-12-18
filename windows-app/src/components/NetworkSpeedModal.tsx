import React from 'react';
import { Gauge, RefreshCw, X } from 'lucide-react';
import { NetworkSpeedSnapshot } from '../types';

const SPEED_DOT_PALETTE = ['#7A7770', '#988473', '#B87852', '#CF6936', '#D95D24'];
const SPEED_TIER_LABELS = ['Rất kém', 'Kém', 'Trung bình', 'Tốt', 'Rất tốt'];

export function speedColorForScore(score: number): string {
  const s = Math.max(0, Math.min(1, score || 0));
  const r = Math.round(0x7a + (0xd9 - 0x7a) * s);
  const g = Math.round(0x77 + (0x5d - 0x77) * s);
  const b = Math.round(0x70 + (0x24 - 0x70) * s);
  return `rgb(${r}, ${g}, ${b})`;
}

interface NetworkSpeedModalProps {
  open: boolean;
  snapshot: NetworkSpeedSnapshot;
  onRetest: () => void;
  onClose: () => void;
}

export const NetworkSpeedModal: React.FC<NetworkSpeedModalProps> = ({
  open,
  snapshot,
  onRetest,
  onClose,
}) => {
  if (!open) return null;
  const activeColor = speedColorForScore(snapshot.score);

  return (
    <div
      style={{
        position: 'fixed',
        inset: 0,
        background: 'rgba(11, 11, 11, 0.52)',
        backdropFilter: 'blur(6px)',
        zIndex: 155,
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        padding: 20,
      }}
      onClick={onClose}
    >
      <div
        onClick={(e) => e.stopPropagation()}
        style={{
          width: 560,
          maxWidth: '94vw',
          background: 'var(--bg-canvas)',
          border: '1px solid var(--border-hairline)',
          borderRadius: 24,
          boxShadow: '0 26px 68px rgba(0, 0, 0, 0.34)',
          padding: 22,
          display: 'flex',
          flexDirection: 'column',
          gap: 14,
        }}
      >
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10 }}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
            <div
              style={{
                width: 36,
                height: 36,
                borderRadius: '50%',
                background: '#FFFFFF',
                border: `1.5px solid ${activeColor}`,
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'center',
                color: activeColor,
              }}
            >
              <Gauge size={18} />
            </div>
            <div>
              <div style={{ fontSize: 16, fontWeight: 700, color: '#0B0B0B' }}>Kiểm tra tốc độ mạng</div>
              <div style={{ fontSize: 11.5, color: 'var(--ink-secondary)' }}>{snapshot.linkType}</div>
            </div>
          </div>
          <button
            type="button"
            className="win-btn"
            style={{
              width: 32,
              height: 32,
              borderRadius: '50%',
              border: '1px solid var(--border-hairline)',
              background: '#FFFFFF',
            }}
            onClick={onClose}
          >
            <X size={15} />
          </button>
        </div>

        {/* Dot Rating Bar (Gray -> Orange) */}
        <div
          style={{
            background: '#FFFFFF',
            border: `1.5px solid ${activeColor}`,
            borderRadius: 18,
            padding: '14px 16px',
            display: 'flex',
            flexDirection: 'column',
            gap: 12,
          }}
        >
          <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
            <span style={{ fontSize: 10.5, fontWeight: 700, letterSpacing: '0.09em', color: 'var(--ink-muted)' }}>
              ĐÁNH GIÁ CHẤT LƯỢNG MẠNG
            </span>
            <span
              style={{
                padding: '4px 11px',
                borderRadius: 99,
                fontSize: 11.5,
                fontWeight: 700,
                background: activeColor,
                color: '#FFFFFF',
              }}
            >
              {snapshot.testing ? 'Đang kiểm tra...' : snapshot.ratingLabel}
            </span>
          </div>

          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(5, 1fr)', gap: 8 }}>
            {SPEED_TIER_LABELS.map((label, idx) => {
              const reached = !snapshot.testing && idx <= snapshot.ratingTier;
              const isCurrent = !snapshot.testing && idx === snapshot.ratingTier;
              return (
                <div
                  key={label}
                  style={{
                    display: 'flex',
                    flexDirection: 'column',
                    alignItems: 'center',
                    gap: 5,
                  }}
                >
                  <span
                    style={{
                      width: isCurrent ? 16 : 12,
                      height: isCurrent ? 16 : 12,
                      borderRadius: '50%',
                      background: reached ? SPEED_DOT_PALETTE[idx] : '#DAD6CE',
                      transition: 'all 180ms ease',
                    }}
                  />
                  <span
                    style={{
                      fontSize: 10.5,
                      fontWeight: isCurrent ? 700 : 500,
                      color: isCurrent ? activeColor : 'var(--ink-secondary)',
                      textAlign: 'center',
                    }}
                  >
                    {label}
                  </span>
                </div>
              );
            })}
          </div>
        </div>

        {/* 7 Metrics Grid */}
        <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 10 }}>
          <div className="speed-card" style={{ background: '#FFFFFF', border: '1px solid var(--border-hairline)', borderRadius: 14, padding: '10px 14px' }}>
            <div style={{ fontSize: 11, color: 'var(--ink-secondary)' }}>Download</div>
            <div style={{ fontSize: 17, fontWeight: 700, color: activeColor }}>{snapshot.downloadMbps.toFixed(1)} Mbps</div>
          </div>
          <div className="speed-card" style={{ background: '#FFFFFF', border: '1px solid var(--border-hairline)', borderRadius: 14, padding: '10px 14px' }}>
            <div style={{ fontSize: 11, color: 'var(--ink-secondary)' }}>Upload</div>
            <div style={{ fontSize: 17, fontWeight: 700, color: activeColor }}>{snapshot.uploadMbps.toFixed(1)} Mbps</div>
          </div>
        </div>

        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(3, 1fr)', gap: 10 }}>
          <div style={{ background: '#FFFFFF', border: '1px solid var(--border-hairline)', borderRadius: 14, padding: '10px 12px' }}>
            <div style={{ fontSize: 11, color: 'var(--ink-secondary)' }}>Ping</div>
            <div style={{ fontSize: 15, fontWeight: 700, color: '#0B0B0B' }}>{snapshot.pingMs} ms</div>
          </div>
          <div style={{ background: '#FFFFFF', border: '1px solid var(--border-hairline)', borderRadius: 14, padding: '10px 12px' }}>
            <div style={{ fontSize: 11, color: 'var(--ink-secondary)' }}>Jitter</div>
            <div style={{ fontSize: 15, fontWeight: 700, color: '#0B0B0B' }}>{snapshot.jitterMs.toFixed(1)} ms</div>
          </div>
          <div style={{ background: '#FFFFFF', border: '1px solid var(--border-hairline)', borderRadius: 14, padding: '10px 12px' }}>
            <div style={{ fontSize: 11, color: 'var(--ink-secondary)' }}>Packet loss</div>
            <div style={{ fontSize: 15, fontWeight: 700, color: '#0B0B0B' }}>{snapshot.packetLossPct.toFixed(1)} %</div>
          </div>
        </div>

        <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 10 }}>
          <div style={{ background: '#FFFFFF', border: '1px solid var(--border-hairline)', borderRadius: 14, padding: '10px 14px' }}>
            <div style={{ fontSize: 11, color: 'var(--ink-secondary)' }}>RSSI (dBm)</div>
            <div style={{ fontSize: 15, fontWeight: 700, color: '#0B0B0B' }}>
              {snapshot.rssiDbm !== null ? `${snapshot.rssiDbm} dBm` : 'LAN / N/A'}
            </div>
          </div>
          <div style={{ background: '#FFFFFF', border: '1px solid var(--border-hairline)', borderRadius: 14, padding: '10px 14px' }}>
            <div style={{ fontSize: 11, color: 'var(--ink-secondary)' }}>SNR (dB)</div>
            <div style={{ fontSize: 15, fontWeight: 700, color: '#0B0B0B' }}>
              {snapshot.snrDb !== null ? `${snapshot.snrDb} dB` : 'LAN / N/A'}
            </div>
          </div>
        </div>

        <button
          type="button"
          className="btn-pill btn-accent"
          disabled={snapshot.testing}
          onClick={onRetest}
          style={{ height: 42, fontSize: 13, fontWeight: 700, width: '100%' }}
        >
          <RefreshCw size={14} />
          <span>{snapshot.testing ? 'Đang kiểm tra tốc độ Internet...' : 'Kiểm tra lại tốc độ'}</span>
        </button>
      </div>
    </div>
  );
};
