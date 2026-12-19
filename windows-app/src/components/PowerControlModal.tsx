import React, { useState } from 'react';
import { Clock, Power, RotateCcw, X, XCircle } from 'lucide-react';
import { PowerAction } from '../types';

interface PowerControlModalProps {
  targetPeerId: string;
  targetName: string;
  targetOs: 'android' | 'windows';
  onExecute: (opts: {
    targetPeerId: string;
    action: PowerAction;
    delaySec?: number;
  }) => Promise<{ ok: boolean; message: string; scheduledFor?: number }>;
  onClose: () => void;
}

const PRESET_MINUTES = [5, 15, 30, 60];

export const PowerControlModal: React.FC<PowerControlModalProps> = ({
  targetPeerId,
  targetName,
  targetOs,
  onExecute,
  onClose,
}) => {
  const [minutes, setMinutes] = useState(15);
  const [busy, setBusy] = useState(false);
  const [statusMsg, setStatusMsg] = useState('');

  const run = async (action: PowerAction, delaySec = 0) => {
    setBusy(true);
    setStatusMsg('');
    try {
      const res = await onExecute({ targetPeerId, action, delaySec });
      setStatusMsg(res.message || (res.ok ? 'Đã gửi lệnh.' : 'Thất bại.'));
    } catch (err) {
      setStatusMsg(err instanceof Error ? err.message : 'Lỗi khi gửi lệnh nguồn');
    } finally {
      setBusy(false);
    }
  };

  return (
    <div
      style={{
        position: 'fixed',
        inset: 0,
        zIndex: 1200,
        background: 'rgba(11, 11, 11, 0.56)',
        backdropFilter: 'blur(6px)',
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        padding: 16,
      }}
      onClick={onClose}
    >
      <div
        className="card"
        style={{
          width: '100%',
          maxWidth: 420,
          background: 'var(--bg-surface)',
          border: '1px solid var(--border-hairline)',
          borderRadius: 24,
          padding: 22,
          display: 'flex',
          flexDirection: 'column',
          gap: 14,
          boxShadow: '0 24px 60px rgba(0,0,0,0.3)',
        }}
        onClick={(e) => e.stopPropagation()}
      >
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10 }}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
            <div
              style={{
                width: 36,
                height: 36,
                borderRadius: 999,
                background: 'rgba(232, 93, 26, 0.14)',
                color: 'var(--accent)',
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'center',
              }}
            >
              <Power size={18} />
            </div>
            <div>
              <div style={{ fontSize: 15, fontWeight: 700, color: 'var(--ink-primary)' }}>
                Nguồn thiết bị phụ
              </div>
              <div style={{ fontSize: 11.5, color: 'var(--ink-muted)' }}>
                {targetName} · {targetOs === 'windows' ? 'Windows PC' : 'Android'}
              </div>
            </div>
          </div>
          <button
            type="button"
            className="btn-icon"
            style={{ width: 32, height: 32 }}
            onClick={onClose}
            aria-label="Đóng"
          >
            <X size={16} />
          </button>
        </div>

        {/* Immediate Actions */}
        <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 10 }}>
          <button
            type="button"
            className="btn-pill btn-dark"
            style={{ height: 42, justifyContent: 'center', fontSize: 12.5 }}
            disabled={busy}
            onClick={() => void run('shutdown', 0)}
          >
            <Power size={14} />
            <span>Tắt máy ngay</span>
          </button>
          <button
            type="button"
            className="btn-pill btn-accent"
            style={{ height: 42, justifyContent: 'center', fontSize: 12.5 }}
            disabled={busy}
            onClick={() => void run('restart', 0)}
          >
            <RotateCcw size={14} />
            <span>Khởi động lại</span>
          </button>
        </div>

        {/* Timer Selector */}
        <div
          style={{
            borderTop: '1px solid var(--border-hairline)',
            paddingTop: 12,
            display: 'flex',
            flexDirection: 'column',
            gap: 10,
          }}
        >
          <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', fontSize: 12, color: 'var(--ink-secondary)' }}>
            <span style={{ display: 'inline-flex', alignItems: 'center', gap: 5, fontWeight: 600 }}>
              <Clock size={13} color="var(--accent)" />
              Hẹn giờ (phút)
            </span>
            <input
              type="number"
              min={1}
              max={1440}
              value={minutes}
              onChange={(e) => setMinutes(Math.max(1, Math.min(1440, Number(e.target.value) || 1)))}
              className="minimal-input"
              style={{ width: 76, height: 30, fontSize: 12, textAlign: 'center' }}
            />
          </div>
          <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
            {PRESET_MINUTES.map((m) => (
              <button
                key={m}
                type="button"
                className={`btn-pill ${minutes === m ? 'btn-accent' : 'btn-light'}`}
                style={{ height: 28, padding: '0 10px', fontSize: 11 }}
                onClick={() => setMinutes(m)}
              >
                {m} phút
              </button>
            ))}
          </div>
          <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 8 }}>
            <button
              type="button"
              className="btn-pill btn-light"
              style={{ height: 36, justifyContent: 'center', fontSize: 11.5 }}
              disabled={busy}
              onClick={() => void run('shutdown', minutes * 60)}
            >
              <Clock size={12} />
              <span>Hẹn tắt ({minutes}p)</span>
            </button>
            <button
              type="button"
              className="btn-pill btn-light"
              style={{ height: 36, justifyContent: 'center', fontSize: 11.5 }}
              disabled={busy}
              onClick={() => void run('restart', minutes * 60)}
            >
              <RotateCcw size={12} />
              <span>Hẹn restart ({minutes}p)</span>
            </button>
          </div>
          <button
            type="button"
            className="btn-pill btn-light"
            style={{ height: 34, justifyContent: 'center', fontSize: 11.5, color: 'var(--ink-secondary)' }}
            disabled={busy}
            onClick={() => void run('cancel_timer', 0)}
          >
            <XCircle size={13} />
            <span>Hủy hẹn giờ nguồn</span>
          </button>
        </div>

        {statusMsg && (
          <div
            style={{
              padding: '8px 12px',
              borderRadius: 12,
              background: 'rgba(232, 93, 26, 0.1)',
              border: '1px solid rgba(232, 93, 26, 0.25)',
              fontSize: 12,
              color: 'var(--ink-primary)',
            }}
          >
            {statusMsg}
          </div>
        )}
      </div>
    </div>
  );
};
