import React, { useEffect, useRef, useState } from 'react';
import { Check, DownloadCloud, Globe, HelpCircle, Minus, Monitor, Square, X } from 'lucide-react';
import { AppLangCode, AppLangPref, DuoStrings, LANG_OPTIONS } from '../i18n';
import { NavSection, OnlineUpdateInfo, PeerInfo, ProjectMode } from '../types';

interface TitleBarProps {
  t: DuoStrings;
  section: NavSection;
  onSelectSection: (s: NavSection) => void;
  peer: PeerInfo | null;
  peers: PeerInfo[];
  rttMs: number;
  updateInfo: OnlineUpdateInfo | null;
  onCheckUpdate: () => void;
  langPref: AppLangPref;
  effectiveLang: AppLangCode;
  syncLangAll: boolean;
  onChangeLang: (pref: AppLangPref) => void;
  onToggleSyncLangAll: (sync: boolean) => void;
  onOpenGuide: () => void;
  projectMode: ProjectMode;
  onOpenProjectDrawer: () => void;
  errorCount?: number;
}

export const TitleBar: React.FC<TitleBarProps> = ({
  t,
  section,
  onSelectSection,
  peer,
  peers,
  rttMs,
  updateInfo,
  onCheckUpdate,
  langPref,
  effectiveLang,
  syncLangAll,
  onChangeLang,
  onToggleSyncLangAll,
  onOpenGuide,
  projectMode,
  onOpenProjectDrawer,
  errorCount = 0,
}) => {
  const [langMenuOpen, setLangMenuOpen] = useState(false);
  const langMenuRef = useRef<HTMLDivElement | null>(null);

  useEffect(() => {
    if (!langMenuOpen) return;
    const onOutsideClick = (ev: MouseEvent) => {
      if (langMenuRef.current && !langMenuRef.current.contains(ev.target as Node)) {
        setLangMenuOpen(false);
      }
    };
    document.addEventListener('mousedown', onOutsideClick);
    return () => document.removeEventListener('mousedown', onOutsideClick);
  }, [langMenuOpen]);

  const navItems: { id: NavSection; num: string; label: string }[] = [
    { id: 'connect', num: '01', label: t.navConnect },
    { id: 'display', num: '02', label: t.navDisplay },
    { id: 'files', num: '03', label: t.navFiles },
    { id: 'music', num: '04', label: t.navMusic },
    { id: 'logs', num: '05', label: t.navLogs },
  ];

  const activeLangPill =
    langPref === 'auto' ? `AUTO · ${effectiveLang.toUpperCase()}` : effectiveLang.toUpperCase();

  return (
    <header className="duo-titlebar">
      <div className="duo-brand">
        <div className="duo-logo-mark" aria-hidden="true">
          <span className="dot-dark" />
          <span className="dot-light" />
        </div>
        <span className="duo-wordmark">DUO</span>
        <span style={{ fontSize: 10.5, color: 'var(--ink-muted)', fontFamily: 'var(--font-mono)' }}>
          v{updateInfo?.currentVersion || '4.5.0'}
        </span>
      </div>

      <nav className="duo-nav" aria-label="Primary navigation">
        {navItems.map((item) => (
          <button
            key={item.id}
            className={`duo-nav-btn ${section === item.id ? 'active' : ''}`}
            onClick={() => onSelectSection(item.id)}
          >
            <span className="duo-nav-num">{item.num}</span>
            <span>{item.label}</span>
            {item.id === 'logs' && errorCount > 0 && (
              <span
                style={{
                  marginLeft: 4,
                  width: 6,
                  height: 6,
                  borderRadius: '50%',
                  background: '#D95D24',
                  display: 'inline-block',
                }}
              />
            )}
          </button>
        ))}
      </nav>

      <div className="duo-titlebar-right" style={{ gap: 8 }}>
        {/* Windows Win+P Style Project Mode Button */}
        <button
          className="status-pill"
          style={{
            cursor: 'pointer',
            borderColor: projectMode !== 'source_only' ? 'var(--accent)' : 'var(--border-hairline)',
            background: projectMode !== 'source_only' ? '#0B0B0B' : 'var(--bg-surface)',
            color: projectMode !== 'source_only' ? '#FFFFFF' : 'var(--ink-primary)',
          }}
          onClick={onOpenProjectDrawer}
          title={`${t.projectTitle} (Ctrl+Shift+P)`}
        >
          <Monitor size={13} color={projectMode !== 'source_only' ? '#D95D24' : 'var(--accent)'} />
          <span style={{ fontWeight: 600 }}>{t.projectBtn}</span>
        </button>

        {/* Language Selector Pill with Fleet-Wide All-Device Sync */}
        <div ref={langMenuRef} style={{ position: 'relative' }}>
          <button
            className="status-pill"
            style={{
              cursor: 'pointer',
              borderColor: langMenuOpen ? 'var(--ink-primary)' : 'var(--border-hairline)',
              color: 'var(--ink-primary)',
            }}
            onClick={() => setLangMenuOpen((v) => !v)}
            title={t.languageLabel}
          >
            <Globe size={13} color="var(--accent)" />
            <span style={{ fontWeight: 600 }}>{activeLangPill}</span>
          </button>

          {langMenuOpen && (
            <div
              style={{
                position: 'absolute',
                top: 'calc(100% + 8px)',
                right: 0,
                width: 230,
                background: '#FFFFFF',
                border: '1px solid var(--border-hairline)',
                borderRadius: 16,
                boxShadow: '0 18px 48px rgba(0, 0, 0, 0.14)',
                padding: 8,
                zIndex: 5000,
                display: 'flex',
                flexDirection: 'column',
                gap: 4,
              }}
            >
              <div
                style={{
                  fontSize: 10.5,
                  fontWeight: 700,
                  letterSpacing: '0.08em',
                  textTransform: 'uppercase',
                  color: 'var(--ink-muted)',
                  padding: '4px 8px 6px',
                }}
              >
                {t.languageLabel}
              </div>

              {LANG_OPTIONS.map((opt) => {
                const selected = langPref === opt.code;
                return (
                  <button
                    key={opt.code}
                    onClick={() => {
                      onChangeLang(opt.code);
                      setLangMenuOpen(false);
                    }}
                    style={{
                      display: 'flex',
                      alignItems: 'center',
                      justifyContent: 'space-between',
                      padding: '7px 10px',
                      borderRadius: 10,
                      border: 'none',
                      background: selected ? '#0B0B0B' : 'transparent',
                      color: selected ? '#FFFFFF' : 'var(--ink-primary)',
                      fontSize: 12,
                      fontWeight: selected ? 600 : 500,
                      cursor: 'pointer',
                      textAlign: 'left',
                    }}
                  >
                    <span>{opt.code === 'auto' ? t.autoSystem : opt.nativeLabel}</span>
                    <span style={{ display: 'inline-flex', alignItems: 'center', gap: 5, fontSize: 10.5, opacity: 0.8 }}>
                      <span>{opt.shortLabel}</span>
                      {selected && <Check size={12} color="#D95D24" />}
                    </span>
                  </button>
                );
              })}

              <div className="divider-line" style={{ margin: '4px 0' }} />

              <label
                style={{
                  display: 'flex',
                  alignItems: 'center',
                  gap: 8,
                  padding: '5px 8px',
                  fontSize: 11.5,
                  color: 'var(--ink-secondary)',
                  cursor: 'pointer',
                }}
              >
                <input
                  type="checkbox"
                  checked={syncLangAll}
                  onChange={(e) => onToggleSyncLangAll(e.target.checked)}
                />
                <span>{t.syncAllDevices}</span>
              </label>
            </div>
          )}
        </div>

        {/* Visual Quick Guide Re-open Button */}
        <button
          className="win-btn"
          style={{
            border: '1px solid var(--border-hairline)',
            background: 'var(--bg-surface)',
          }}
          onClick={onOpenGuide}
          title={t.guideTooltip}
        >
          <HelpCircle size={14} strokeWidth={1.8} />
        </button>

        <button
          className="status-pill"
          style={{
            cursor: 'pointer',
            borderColor: updateInfo?.updateAvailable ? 'var(--accent)' : 'var(--border-hairline)',
            color: updateInfo?.updateAvailable ? 'var(--accent)' : 'var(--ink-secondary)',
          }}
          onClick={onCheckUpdate}
          title={t.onlineUpdate}
        >
          <DownloadCloud size={13} />
          <span>
            {updateInfo?.updateAvailable
              ? `${t.updateAvailable} v${updateInfo.latestVersion}`
              : t.onlineUpdate}
          </span>
        </button>

        <div className="status-pill">
          <span className={`status-dot ${peers.length > 0 ? 'online' : ''}`} />
          {peers.length > 1 ? (
            <span>
              {peers.length} {t.devicesConnected}
              {rttMs > 0 ? ` · ${rttMs}ms` : ''}
            </span>
          ) : peer ? (
            <span>
              {peer.deviceName} ·{' '}
              {peer.transport === 'usb'
                ? 'USB 0ms'
                : peer.transport === 'p2p'
                  ? 'Wi-Fi Direct'
                  : peer.transport === 'cloud'
                    ? 'Global WAN'
                    : 'LAN'}
              {rttMs > 0 ? ` · ${rttMs}ms` : ''}
            </span>
          ) : (
            <span>{t.awaitingDevices}</span>
          )}
        </div>

        <div className="win-controls">
          <button className="win-btn" onClick={() => void window.duo?.minimizeWindow()} title="Minimize">
            <Minus size={14} strokeWidth={1.7} />
          </button>
          <button className="win-btn" onClick={() => void window.duo?.toggleMaximizeWindow()} title="Maximize">
            <Square size={12} strokeWidth={1.7} />
          </button>
          <button className="win-btn close" onClick={() => void window.duo?.closeWindow()} title="Close">
            <X size={14} strokeWidth={1.7} />
          </button>
        </div>
      </div>
    </header>
  );
};
