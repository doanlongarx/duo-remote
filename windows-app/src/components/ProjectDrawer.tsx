import React, { useEffect } from 'react';
import { Check, Monitor, X } from 'lucide-react';
import { DuoStrings } from '../i18n';
import { ExtendedPosition, PeerInfo, ProjectMode, StreamDirection } from '../types';

interface ProjectDrawerProps {
  open: boolean;
  t: DuoStrings;
  direction: StreamDirection;
  activeMode: ProjectMode;
  position: ExtendedPosition;
  peer: PeerInfo | null;
  peers: PeerInfo[];
  onSelectPeer: (peerId: string) => void;
  onChangeDirection: (d: StreamDirection) => void;
  onChangePosition: (pos: ExtendedPosition) => void;
  onSelectMode: (mode: ProjectMode) => void;
  onClose: () => void;
}

function ProjectModeSchematic({ mode, active }: { mode: ProjectMode; active: boolean }) {
  const accent = '#D95D24';
  const strokeMain = active ? '#FFFFFF' : '#0B0B0B';
  const muted = active ? 'rgba(255,255,255,0.28)' : '#CFC9BE';
  const fillPrimary =
    mode === 'second_only' ? 'none' : active ? '#FFFFFF' : '#0B0B0B';
  const fillSecondary =
    mode === 'source_only' ? 'none' : mode === 'second_only' ? accent : active ? accent : '#D95D24';

  if (mode === 'source_only') {
    // 1 Primary Monitor lit, second outline muted/off
    return (
      <svg width="56" height="36" viewBox="0 0 56 36" fill="none" aria-hidden="true">
        <rect x="3" y="5" width="24" height="19" rx="3" fill={fillPrimary} stroke={strokeMain} strokeWidth="1.8" />
        <line x1="10" y1="28" x2="20" y2="28" stroke={strokeMain} strokeWidth="2" strokeLinecap="round" />
        <rect x="32" y="9" width="20" height="15" rx="3" stroke={muted} strokeWidth="1.5" strokeDasharray="3 2.5" />
      </svg>
    );
  }

  if (mode === 'duplicate') {
    // 2 Overlapping identical monitors
    return (
      <svg width="56" height="36" viewBox="0 0 56 36" fill="none" aria-hidden="true">
        <rect x="5" y="4" width="27" height="19" rx="3" fill={fillPrimary} stroke={strokeMain} strokeWidth="1.7" />
        <rect x="22" y="12" width="27" height="19" rx="3" fill={fillSecondary} stroke={active ? '#0B0B0B' : '#FFFFFF'} strokeWidth="1.7" />
        <circle cx="35.5" cy="21.5" r="2.6" fill="#FFFFFF" />
      </svg>
    );
  }

  if (mode === 'extend') {
    // 2 Side-by-side Extended Monitors (#1 | #2)
    return (
      <svg width="56" height="36" viewBox="0 0 56 36" fill="none" aria-hidden="true">
        <rect x="2" y="6" width="24" height="19" rx="3" fill={fillPrimary} stroke={strokeMain} strokeWidth="1.7" />
        <rect x="30" y="6" width="24" height="19" rx="3" fill={fillSecondary} stroke={accent} strokeWidth="1.7" />
        <line x1="9" y1="29" x2="19" y2="29" stroke={strokeMain} strokeWidth="1.8" strokeLinecap="round" />
        <line x1="37" y1="29" x2="47" y2="29" stroke={accent} strokeWidth="1.8" strokeLinecap="round" />
        <text x="14" y="19" textAnchor="middle" fontSize="9" fontWeight="700" fill={active ? '#0B0B0B' : '#FFFFFF'}>1</text>
        <text x="42" y="19" textAnchor="middle" fontSize="9" fontWeight="700" fill="#FFFFFF">2</text>
      </svg>
    );
  }

  // second_only: Primary dimmed/off dashed, Second screen bright terracotta
  return (
    <svg width="56" height="36" viewBox="0 0 56 36" fill="none" aria-hidden="true">
      <rect x="3" y="8" width="20" height="16" rx="3" stroke={muted} strokeWidth="1.5" strokeDasharray="3 2.5" />
      <rect x="28" y="5" width="25" height="19" rx="3" fill={accent} stroke={accent} strokeWidth="1.8" />
      <line x1="35" y1="28" x2="46" y2="28" stroke={accent} strokeWidth="2" strokeLinecap="round" />
      <circle cx="40.5" cy="14.5" r="3" fill="#FFFFFF" />
    </svg>
  );
}

export const ProjectDrawer: React.FC<ProjectDrawerProps> = ({
  open,
  t,
  direction,
  activeMode,
  position,
  peer,
  peers,
  onSelectPeer,
  onChangeDirection,
  onChangePosition,
  onSelectMode,
  onClose,
}) => {
  useEffect(() => {
    if (!open) return;
    const onKey = (ev: KeyboardEvent) => {
      if (ev.key === 'Escape') {
        ev.preventDefault();
        onClose();
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [open, onClose]);

  if (!open) return null;

  const isPcSource = direction === 'win_to_android';

  const options: { id: ProjectMode; title: string; desc: string }[] = [
    {
      id: 'source_only',
      title: isPcSource ? t.projectPcOnlyTitle : t.projectAndroidOnlyTitle,
      desc: isPcSource ? t.projectPcOnlyDesc : t.projectAndroidOnlyDesc,
    },
    {
      id: 'duplicate',
      title: t.projectDuplicateTitle,
      desc: t.projectDuplicateDesc,
    },
    {
      id: 'extend',
      title: t.projectExtendTitle,
      desc: t.projectExtendDesc,
    },
    {
      id: 'second_only',
      title: t.projectSecondOnlyTitle,
      desc: t.projectSecondOnlyDesc,
    },
  ];

  const posOptions: { id: ExtendedPosition; label: string }[] = [
    { id: 'right', label: t.projectPosRight },
    { id: 'left', label: t.projectPosLeft },
    { id: 'top', label: t.projectPosTop },
    { id: 'bottom', label: t.projectPosBottom },
  ];

  return (
    <div
      role="dialog"
      aria-modal="true"
      aria-label={t.projectTitle}
      onClick={onClose}
      style={{
        position: 'fixed',
        inset: 0,
        zIndex: 9000,
        background: 'rgba(11, 11, 11, 0.36)',
        backdropFilter: 'blur(4px)',
        display: 'flex',
        justifyContent: 'flex-end',
      }}
    >
      <div
        onClick={(e) => e.stopPropagation()}
        style={{
          width: '100%',
          maxWidth: 420,
          height: '100%',
          background: '#F6F4F0',
          borderLeft: '1px solid #E4E0D8',
          boxShadow: '-24px 0 60px rgba(0, 0, 0, 0.22)',
          display: 'flex',
          flexDirection: 'column',
          padding: 24,
          gap: 16,
          overflowY: 'auto',
        }}
      >
        {/* Header */}
        <div style={{ display: 'flex', alignItems: 'flex-start', justifyContent: 'space-between', gap: 12 }}>
          <div>
            <div className="editorial-kicker" style={{ marginBottom: 6 }}>
              <span className="tri-left" />
              <span>WIN + P</span>
              <span className="tri-right" />
            </div>
            <h2 style={{ margin: 0, fontSize: 22, fontWeight: 700, letterSpacing: '-0.02em' }}>
              {t.projectTitle}
            </h2>
            <div style={{ fontSize: 11.5, color: 'var(--ink-secondary)', marginTop: 3 }}>
              {t.projectSubtitle}
            </div>
          </div>
          <button
            className="win-btn"
            style={{ background: '#FFFFFF', border: '1px solid #E4E0D8' }}
            onClick={onClose}
            title="Close (Esc)"
          >
            <X size={15} />
          </button>
        </div>

        {/* Source Direction Toggle (PC -> Android vs Android -> PC) */}
        <div className="segmented" style={{ width: '100%', display: 'grid', gridTemplateColumns: '1fr 1fr' }}>
          <button
            className={isPcSource ? 'active' : ''}
            onClick={() => onChangeDirection('win_to_android')}
          >
            {t.projectSourcePc}
          </button>
          <button
            className={!isPcSource ? 'active' : ''}
            onClick={() => onChangeDirection('android_to_win')}
          >
            {t.projectSourceAndroid}
          </button>
        </div>

        {/* Target Device Selector (when 2+ Android devices connected!) */}
        {peers.length > 0 && (
          <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
            <Monitor size={14} color="var(--accent)" />
            <select
              className="minimal-select"
              style={{ flex: 1, background: '#FFFFFF' }}
              value={peer?.peerId || ''}
              onChange={(e) => onSelectPeer(e.target.value)}
            >
              {peers.map((p) => (
                <option key={p.peerId} value={p.peerId}>
                  Monitor #{p.displaySlot} · {p.deviceName} ({p.remoteIp})
                </option>
              ))}
            </select>
          </div>
        )}

        {/* 4 Classic Windows Project Mode Cards */}
        <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
          {options.map((opt) => {
            const active = activeMode === opt.id;
            const disabled = !peer && opt.id !== 'source_only';
            return (
              <button
                key={opt.id}
                disabled={disabled}
                onClick={() => onSelectMode(opt.id)}
                style={{
                  width: '100%',
                  display: 'flex',
                  alignItems: 'center',
                  gap: 16,
                  padding: '15px 16px',
                  borderRadius: 18,
                  border: active ? '1.5px solid #0B0B0B' : '1px solid #E4E0D8',
                  background: active ? '#0B0B0B' : '#FFFFFF',
                  color: active ? '#FFFFFF' : '#0B0B0B',
                  cursor: disabled ? 'not-allowed' : 'pointer',
                  opacity: disabled ? 0.45 : 1,
                  textAlign: 'left',
                  transition: 'all 0.16s ease',
                  boxShadow: active ? '0 12px 30px rgba(0, 0, 0, 0.14)' : 'none',
                }}
              >
                <div style={{ flexShrink: 0 }}>
                  <ProjectModeSchematic mode={opt.id} active={active} />
                </div>
                <div style={{ flex: 1, minWidth: 0 }}>
                  <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8 }}>
                    <span style={{ fontSize: 14, fontWeight: 700 }}>{opt.title}</span>
                    {active && <Check size={15} color="#D95D24" strokeWidth={2.5} />}
                  </div>
                  <div
                    style={{
                      fontSize: 11.5,
                      lineHeight: 1.45,
                      marginTop: 3,
                      color: active ? '#B8B4AC' : '#5F5C57',
                    }}
                  >
                    {opt.desc}
                  </div>
                </div>
              </button>
            );
          })}
        </div>

        {/* Extended Monitor Placement (Right / Left / Top / Bottom) */}
        {isPcSource && (
          <div
            style={{
              background: '#FFFFFF',
              border: '1px solid #E4E0D8',
              borderRadius: 14,
              padding: '10px 12px',
              display: 'flex',
              alignItems: 'center',
              justifyContent: 'space-between',
              gap: 8,
            }}
          >
            <span style={{ fontSize: 11.5, fontWeight: 600, color: 'var(--ink-secondary)' }}>
              {t.projectPositionLabel}
            </span>
            <div className="segmented">
              {posOptions.map((p) => (
                <button
                  key={p.id}
                  className={position === p.id ? 'active' : ''}
                  style={{ padding: '4px 9px', fontSize: 11 }}
                  onClick={() => onChangePosition(p.id)}
                >
                  {p.label}
                </button>
              ))}
            </div>
          </div>
        )}

        <div style={{ marginTop: 'auto', fontSize: 11, color: 'var(--ink-muted)', textAlign: 'center' }}>
          {t.projectEscHint}
        </div>
      </div>
    </div>
  );
};
