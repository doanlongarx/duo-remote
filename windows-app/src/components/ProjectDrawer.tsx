import React, { useEffect } from 'react';
import { Check, Download, ExternalLink, Monitor, ShieldCheck, X } from 'lucide-react';
import { RemotePcSession } from '../codecs/remotePcClient';
import { DuoStrings } from '../i18n';
import { ExtendedPosition, PeerInfo, ProjectMode, StreamDirection, VddStatusSnapshot } from '../types';

interface ProjectDrawerProps {
  open: boolean;
  t: DuoStrings;
  direction: StreamDirection;
  activeMode: ProjectMode;
  position: ExtendedPosition;
  peer: PeerInfo | null;
  peers: PeerInfo[];
  vddStatus: VddStatusSnapshot | null;
  installingVdd: boolean;
  vddAlert: string;
  remotePcSession: RemotePcSession | null;
  onSelectPeer: (peerId: string) => void;
  onChangeDirection: (d: StreamDirection) => void;
  onChangePosition: (pos: ExtendedPosition) => void;
  onSelectMode: (mode: ProjectMode) => void;
  onRemotePcSelectMode: (mode: ProjectMode) => void;
  onInstallVdd: (count?: number) => void;
  onSetVddCount: (count: number) => void;
  onOpenWinDisplaySettings: () => void;
  onClose: () => void;
}

function ProjectModeSchematic({ mode, active }: { mode: ProjectMode; active: boolean }) {
  const accent = '#D95D24';
  const strokeMain = active ? '#FFFFFF' : '#0B0B0B';
  const muted = active ? 'rgba(255,255,255,0.28)' : '#CFC9BE';
  const fillPrimary = mode === 'second_only' ? 'none' : active ? '#FFFFFF' : '#0B0B0B';
  const fillSecondary = mode === 'source_only' ? 'none' : accent;

  if (mode === 'source_only') {
    return (
      <svg width="56" height="36" viewBox="0 0 56 36" fill="none" aria-hidden="true">
        <rect x="3" y="5" width="24" height="19" rx="3" fill={fillPrimary} stroke={strokeMain} strokeWidth="1.8" />
        <line x1="10" y1="28" x2="20" y2="28" stroke={strokeMain} strokeWidth="2" strokeLinecap="round" />
        <rect x="32" y="9" width="20" height="15" rx="3" stroke={muted} strokeWidth="1.5" strokeDasharray="3 2.5" />
      </svg>
    );
  }

  if (mode === 'duplicate') {
    return (
      <svg width="56" height="36" viewBox="0 0 56 36" fill="none" aria-hidden="true">
        <rect x="5" y="4" width="27" height="19" rx="3" fill={fillPrimary} stroke={strokeMain} strokeWidth="1.7" />
        <rect x="22" y="12" width="27" height="19" rx="3" fill={fillSecondary} stroke={active ? '#0B0B0B' : '#FFFFFF'} strokeWidth="1.7" />
        <circle cx="35.5" cy="21.5" r="2.6" fill="#FFFFFF" />
      </svg>
    );
  }

  if (mode === 'extend') {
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

  if (mode === 'kvm') {
    return (
      <svg width="56" height="36" viewBox="0 0 56 36" fill="none" aria-hidden="true">
        <rect x="2" y="6" width="22" height="19" rx="3" stroke={strokeMain} strokeWidth="1.7" />
        <rect x="32" y="6" width="22" height="19" rx="3" stroke={accent} strokeWidth="1.7" />
        <line x1="18" y1="15.5" x2="37" y2="15.5" stroke={accent} strokeWidth="1.8" strokeLinecap="round" />
        <circle cx="39" cy="15.5" r="2.6" fill={accent} />
        <line x1="9" y1="29" x2="17" y2="29" stroke={strokeMain} strokeWidth="1.7" strokeLinecap="round" />
        <line x1="39" y1="29" x2="47" y2="29" stroke={accent} strokeWidth="1.7" strokeLinecap="round" />
      </svg>
    );
  }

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
  peer,
  peers,
  vddStatus,
  installingVdd,
  vddAlert,
  remotePcSession,
  onSelectPeer,
  onChangeDirection,
  onSelectMode,
  onRemotePcSelectMode,
  onInstallVdd,
  onSetVddCount,
  onOpenWinDisplaySettings,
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

  const isRemotePcMode = Boolean(remotePcSession?.connected && !peer);
  const effectiveMode = isRemotePcMode ? remotePcSession!.projectMode : activeMode;
  const isPcSource = isRemotePcMode || direction === 'win_to_android';
  const hasRealMultiDisplay = Boolean(vddStatus && (vddStatus.driverInstalled || vddStatus.osDisplayCount >= 2));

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
    {
      id: 'kvm',
      title: 'Chuột & Phím chung (KVM)',
      desc: 'Giữ nguyên màn hình riêng từng thiết bị; 1 chuột, bàn phím & D-Pad điều khiển xuyên biên giới qua lại giữa các máy.',
    },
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
          maxWidth: 430,
          height: '100%',
          background: '#F6F4F0',
          borderLeft: '1px solid #E4E0D8',
          boxShadow: '-24px 0 60px rgba(0, 0, 0, 0.22)',
          display: 'flex',
          flexDirection: 'column',
          padding: 24,
          gap: 14,
          overflowY: 'auto',
        }}
      >
        {/* Header */}
        <div style={{ display: 'flex', alignItems: 'flex-start', justifyContent: 'space-between', gap: 12 }}>
          <div>
            <div className="editorial-kicker" style={{ marginBottom: 6 }}>
              <span className="tri-left" />
              <span>WIN + P · NATIVE OS DISPLAY</span>
              <span className="tri-right" />
            </div>
            <h2 style={{ margin: 0, fontSize: 22, fontWeight: 700, letterSpacing: '-0.02em' }}>
              {t.projectTitle}
            </h2>
            <div style={{ fontSize: 11.5, color: 'var(--ink-secondary)', marginTop: 3 }}>
              {isRemotePcMode ? `${remotePcSession?.hostName} → This PC` : t.projectSubtitle}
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

        {/* Real Windows OS Multi-Display Driver Status Card (spacedesk-identical!) */}
        {!isRemotePcMode && (
          <div
            style={{
              background: hasRealMultiDisplay ? '#FFFFFF' : '#FFF7F3',
              border: hasRealMultiDisplay ? '1px solid #E4E0D8' : '1.5px solid #D95D24',
              borderRadius: 16,
              padding: 14,
              display: 'flex',
              flexDirection: 'column',
              gap: 10,
            }}
          >
            <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8 }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                <ShieldCheck size={16} color={hasRealMultiDisplay ? '#2F8A4E' : '#D95D24'} />
                <span style={{ fontSize: 12.5, fontWeight: 700, color: '#0B0B0B' }}>
                  {hasRealMultiDisplay
                    ? `${t.vddReady} (${vddStatus?.osDisplayCount || 2} ${t.vddMonitorsDetected})`
                    : t.vddNotInstalled}
                </span>
              </div>
              <button
                className="btn-pill btn-light"
                style={{ height: 26, padding: '0 9px', fontSize: 10.5 }}
                onClick={onOpenWinDisplaySettings}
                title={t.openWinDisplayBtn}
              >
                <ExternalLink size={11} />
                <span>Windows</span>
              </button>
            </div>

            {!hasRealMultiDisplay ? (
              <>
                <div style={{ fontSize: 11.5, lineHeight: 1.45, color: '#5F5C57' }}>
                  {vddAlert || t.vddNeededHint}
                </div>
                <button
                  className="btn-pill btn-accent"
                  style={{ height: 38, width: '100%', fontSize: 12.5 }}
                  disabled={installingVdd}
                  onClick={() => onInstallVdd(2)}
                >
                  <Download size={14} />
                  <span>{installingVdd ? t.installingVddBtn : t.installVddBtn}</span>
                </button>
              </>
            ) : (
              <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8 }}>
                <span style={{ fontSize: 11, color: 'var(--ink-secondary)' }}>
                  {vddStatus?.osDisplays.map((d) => `#${d.index} (${d.width}×${d.height})`).join(' · ')}
                </span>
                {vddStatus?.driverInstalled && (
                  <div className="segmented" style={{ flexShrink: 0 }}>
                    {[1, 2, 3, 4].map((cnt) => (
                      <button
                        key={cnt}
                        style={{ padding: '3px 8px', fontSize: 10.5 }}
                        disabled={installingVdd}
                        onClick={() => onSetVddCount(cnt)}
                        title={`${t.monitorsCountLabel} ${cnt}`}
                      >
                        +{cnt}
                      </button>
                    ))}
                  </div>
                )}
              </div>
            )}
          </div>
        )}

        {/* Source Direction Toggle (only when local peer is Android) */}
        {!isRemotePcMode && peer?.os !== 'windows' && (
          <div className="segmented" style={{ width: '100%', display: 'grid', gridTemplateColumns: '1fr 1fr' }}>
            <button className={isPcSource ? 'active' : ''} onClick={() => onChangeDirection('win_to_android')}>
              {t.projectSourcePc}
            </button>
            <button className={!isPcSource ? 'active' : ''} onClick={() => onChangeDirection('android_to_win')}>
              {t.projectSourceAndroid}
            </button>
          </div>
        )}

        {/* Target Device Selector */}
        {!isRemotePcMode && peers.length > 0 && (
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
                  Monitor #{p.displaySlot} · {p.deviceName} ({p.os === 'windows' ? 'PC' : 'Android'})
                </option>
              ))}
            </select>
          </div>
        )}

        {/* 4 Real Windows Win+P Project Mode Cards */}
        <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
          {options.map((opt) => {
            const active = effectiveMode === opt.id;
            const disabled = false;
            return (
              <button
                key={opt.id}
                disabled={disabled}
                onClick={() => {
                  if (isRemotePcMode) onRemotePcSelectMode(opt.id);
                  else onSelectMode(opt.id);
                }}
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

        <div style={{ marginTop: 'auto', fontSize: 11, color: 'var(--ink-muted)', textAlign: 'center' }}>
          {t.projectEscHint}
        </div>
      </div>
    </div>
  );
};
