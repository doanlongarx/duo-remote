import React from 'react';
import { DownloadCloud, Minus, Square, X } from 'lucide-react';
import { NavSection, OnlineUpdateInfo, PeerInfo } from '../types';

interface TitleBarProps {
  section: NavSection;
  onSelectSection: (s: NavSection) => void;
  peer: PeerInfo | null;
  peers: PeerInfo[];
  rttMs: number;
  updateInfo: OnlineUpdateInfo | null;
  onCheckUpdate: () => void;
}

const NAV_ITEMS: { id: NavSection; num: string; label: string }[] = [
  { id: 'connect', num: '01', label: 'Connect' },
  { id: 'display', num: '02', label: 'Display' },
  { id: 'files', num: '03', label: 'Files' },
  { id: 'music', num: '04', label: 'Music' },
];

export const TitleBar: React.FC<TitleBarProps> = ({
  section,
  onSelectSection,
  peer,
  peers,
  rttMs,
  updateInfo,
  onCheckUpdate,
}) => {
  return (
    <header className="duo-titlebar">
      <div className="duo-brand">
        <div className="duo-logo-mark" aria-hidden="true">
          <span className="dot-dark" />
          <span className="dot-light" />
        </div>
        <span className="duo-wordmark">DUO</span>
        <span style={{ fontSize: 10.5, color: 'var(--ink-muted)', fontFamily: 'var(--font-mono)' }}>
          v{updateInfo?.currentVersion || '2.1.0'}
        </span>
      </div>

      <nav className="duo-nav" aria-label="Primary navigation">
        {NAV_ITEMS.map((item) => (
          <button
            key={item.id}
            className={`duo-nav-btn ${section === item.id ? 'active' : ''}`}
            onClick={() => onSelectSection(item.id)}
          >
            <span className="duo-nav-num">{item.num}</span>
            <span>{item.label}</span>
          </button>
        ))}
      </nav>

      <div className="duo-titlebar-right">
        <button
          className="status-pill"
          style={{
            cursor: 'pointer',
            borderColor: updateInfo?.updateAvailable ? 'var(--accent)' : 'var(--border-hairline)',
            color: updateInfo?.updateAvailable ? 'var(--accent)' : 'var(--ink-secondary)',
          }}
          onClick={onCheckUpdate}
          title="Check GitHub Online Update"
        >
          <DownloadCloud size={13} />
          <span>{updateInfo?.updateAvailable ? `Update v${updateInfo.latestVersion}` : 'Online Update'}</span>
        </button>

        <div className="status-pill">
          <span className={`status-dot ${peers.length > 0 ? 'online' : ''}`} />
          {peers.length > 1 ? (
            <span>
              {peers.length} Devices Connected{rttMs > 0 ? ` · ${rttMs}ms` : ''}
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
            <span>Awaiting Devices</span>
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
